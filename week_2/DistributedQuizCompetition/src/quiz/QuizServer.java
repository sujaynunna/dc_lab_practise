package quiz;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.*;

/**
 * Central quiz server (process "SERVER") with its own Lamport clock.
 *
 * Every remote method is synchronized, so the shared quiz state, the event log
 * and the server clock are updated atomically. Simultaneous answers from
 * different clients are therefore serialised into one consistent server order,
 * while their *logical* relationship (causal / concurrent) is computed from the
 * Lamport timestamps and the "last server timestamp seen" carried by each answer.
 *
 * Events timestamped on the server:
 *   - receipt of every client message            (receive rule  max(C,Tm)+1)
 *   - question distribution (round opened, and each question sent to a player)
 *   - answer validation, score update, round closing  (internal events)
 *   - every reply sent to a client                (send rule      C+1)
 */
public class QuizServer extends UnicastRemoteObject implements QuizInterface {
    private static final long serialVersionUID = 1L;

    public static final String SERVICE_NAME = "DistributedQuiz";
    public static final String SERVER_ID = "SERVER";
    public static final int DEFAULT_PORT = 1099;
    private static final int POINTS_PER_CORRECT = 10;

    private static Registry registryRef; // keep a strong reference so the registry is not GC'd

    private enum State { LOBBY, RUNNING, FINISHED }

    // ---------- data classes ----------
    static final class Question {
        final String text; final String[] options; final String correct;
        Question(String text, String[] options, String correct) {
            this.text = text; this.options = options; this.correct = correct;
        }
    }

    static final class Player {
        final String id, name, processId;
        final Set<Integer> answered = new HashSet<>();
        int score = 0;
        boolean active = true;
        Player(String id, String name, String processId) {
            this.id = id; this.name = name; this.processId = processId;
        }
    }

    /** One accepted answer submission. */
    static final class Submission {
        final Player player;
        final String answer;
        final boolean correct;
        final long clientTs;          // Lamport timestamp of the "submit" event at the client
        final long lastSeenServerTs;  // largest server timestamp the client had seen
        final long serverRecvTs;      // Lamport timestamp of the receive event at the server
        long validationTs, scoreTs;
        Submission(Player p, String answer, boolean correct, long clientTs,
                   long lastSeenServerTs, long serverRecvTs) {
            this.player = p; this.answer = answer; this.correct = correct;
            this.clientTs = clientTs; this.lastSeenServerTs = lastSeenServerTs;
            this.serverRecvTs = serverRecvTs;
        }
    }

    /** Relationship between two submissions of the same round. */
    static final class Relation {
        final Submission earlier, later; // by server arrival order
        final boolean concurrent;
        final String explanation;
        Relation(Submission e, Submission l, boolean c, String x) {
            earlier = e; later = l; concurrent = c; explanation = x;
        }
    }

    // ---------- state ----------
    private final LamportClock clock = new LamportClock();
    private final EventLog log = new EventLog(true);
    private final List<Question> questions = Arrays.asList(
        new Question("What is the capital of India?",
            new String[]{"Mumbai", "New Delhi", "Chennai", "Kolkata"}, "B"),
        new Question("Which language runs on the Java Virtual Machine?",
            new String[]{"C", "Java", "HTML", "SQL"}, "B"),
        new Question("What does RMI stand for?",
            new String[]{"Remote Method Invocation", "Runtime Memory Interface",
                         "Random Machine Instruction", "Remote Module Internet"}, "A"),
        new Question("Which data structure uses FIFO order?",
            new String[]{"Stack", "Tree", "Queue", "Graph"}, "C"),
        new Question("Which keyword is used to inherit a class in Java?",
            new String[]{"implements", "extends", "inherits", "instanceof"}, "B"));

    private final Map<String, Player> players = new LinkedHashMap<>();
    private final Map<Integer, List<Submission>> roundSubs = new TreeMap<>();
    private final Map<Integer, String> roundReports = new TreeMap<>();
    private final Map<Integer, List<Relation>> roundRelations = new TreeMap<>();
    private final int minPlayersToAutoStart;
    private final Path logDir;
    private State state = State.LOBBY;
    private int current = 1;            // 1-based number of the open question
    private int nextPlayerNumber = 1;

    public QuizServer(int minPlayersToAutoStart, Path logDir) throws RemoteException {
        super();
        this.minPlayersToAutoStart = minPlayersToAutoStart;
        this.logDir = logDir;
        internal("Quiz server initialised (lobby open)");
    }

    // ---------- clock + log helpers (always called while holding the monitor) ----------
    private long internal(String what) {
        long t = clock.tick();
        log.add(SERVER_ID, what, t);
        return t;
    }

    private long recvEvent(String from, long carried, String what) {
        long t = clock.receive(carried);
        log.add(SERVER_ID, "RECV " + what + " from " + from + " (carried ts=" + carried + ")", t);
        return t;
    }

    private long sendEvent(String to, String what) {
        long t = clock.tick();
        log.add(SERVER_ID, "SEND " + what + " to " + to, t);
        return t;
    }

    private QuizMessage reply(String to, String type, String status, String text, Player p) {
        long t = sendEvent(to, type + " [" + status + "]");
        return QuizMessage.builder(SERVER_ID, t, type).status(status).text(text)
                .playerId(p == null ? null : p.id)
                .playerName(p == null ? null : p.name)
                .score(p == null ? 0 : p.score)
                .questionNumber(current)
                .finished(state == State.FINISHED).build();
    }

    private static String pid(String s) { return s == null ? "UNKNOWN" : s; }

    // ---------- remote methods ----------
    @Override
    public synchronized QuizMessage registerPlayer(String name, String clientId, long ts)
            throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "REGISTER request");

        String reason = null;
        if (state != State.LOBBY) reason = "quiz already started/finished";
        else if (name == null || name.trim().isEmpty()) reason = "name cannot be empty";
        else {
            for (Player p : players.values()) {
                if (p.name.equalsIgnoreCase(name.trim())) reason = "name already taken";
                if (p.processId.equals(clientId)) reason = "process ID already registered";
            }
        }
        if (reason != null) {
            internal("Registration of '" + name + "' REJECTED: " + reason);
            return reply(clientId, "REGISTER", QuizMessage.REJECTED,
                    "Registration rejected: " + reason, null);
        }

        Player p = new Player("P" + nextPlayerNumber++, name.trim(), clientId);
        players.put(p.id, p);
        internal("Registered " + p.name + " as " + p.id + " (" + clientId + ")");
        QuizMessage r = reply(clientId, "REGISTER", QuizMessage.ACCEPTED,
                "Registration successful. Your ID is " + p.id, p);
        if (minPlayersToAutoStart > 0 && players.size() >= minPlayersToAutoStart) startLocked();
        return r;
    }

    /** Called from the server console (or the test harness). */
    public synchronized boolean startQuiz() {
        if (state != State.LOBBY || activeCount() == 0) return false;
        startLocked();
        return true;
    }

    private void startLocked() {
        state = State.RUNNING;
        internal("QUIZ STARTED with " + activeCount() + " player(s)");
        openRoundLocked();
        notifyAll();
    }

    /** Question distribution event: the round for question 'current' is opened. */
    private void openRoundLocked() {
        internal("QUESTION " + current + " DISTRIBUTION opened (" + activeCount()
                + " active players)");
    }

    @Override
    public synchronized QuizMessage getQuestion(String playerId, String clientId, long ts)
            throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "GET_QUESTION request");
        Player p = players.get(playerId);
        if (p == null || !p.processId.equals(clientId)) {
            internal("GET_QUESTION rejected: unknown player/process");
            return reply(clientId, "QUESTION", QuizMessage.REJECTED, "Unknown player.", null);
        }
        try {
            // Blocking wait (no polling => no clock/log noise).
            while (true) {
                if (state == State.FINISHED) {
                    return reply(clientId, "QUESTION", QuizMessage.ACCEPTED,
                            "Quiz has finished.", p);
                }
                if (!p.active) {
                    return reply(clientId, "QUESTION", QuizMessage.REJECTED,
                            "You have left the quiz.", p);
                }
                if (state == State.RUNNING && !p.answered.contains(current)) break;
                wait();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return reply(clientId, "QUESTION", QuizMessage.REJECTED, "Interrupted.", p);
        }

        Question q = questions.get(current - 1);
        long sent = sendEvent(clientId, "QUESTION " + current + " (distributed to " + p.name + ")");
        return QuizMessage.builder(SERVER_ID, sent, "QUESTION").playerId(p.id)
                .playerName(p.name).questionNumber(current).question(q.text)
                .options(q.options).score(p.score).text("Question received").build();
    }

    @Override
    public synchronized QuizMessage submitAnswer(QuizMessage msg) throws RemoteException {
        if (msg == null) {
            internal("Rejected null answer message");
            return reply("UNKNOWN", "ANSWER_RESULT", QuizMessage.REJECTED, "Invalid message", null);
        }
        String clientId = pid(msg.getProcessId());
        long recv = recvEvent(clientId, msg.getTimestamp(),
                "ANSWER for Q" + msg.getQuestionNumber() + " from " + msg.getPlayerName());

        Player p = players.get(msg.getPlayerId());
        String reason = null;
        if (p == null) reason = "unknown player";
        else if (!p.processId.equals(clientId)) reason = "process ID does not match registered player";
        else if (state != State.RUNNING) reason = "quiz is not running";
        else if (!p.active) reason = "player has left";
        else if (msg.getQuestionNumber() != current) reason = "question " + msg.getQuestionNumber()
                + " is not the open question (open: " + current + ")";
        else if (p.answered.contains(current)) reason = "duplicate answer for question " + current;
        if (reason != null) {
            internal("VALIDATION FAILED for " + (p == null ? msg.getPlayerId() : p.name)
                    + ": " + reason);
            return reply(clientId, "ANSWER_RESULT", QuizMessage.REJECTED,
                    "Answer rejected: " + reason, p);
        }

        String ans = msg.getAnswer() == null ? "" : msg.getAnswer().trim().toUpperCase();
        if (!ans.matches("[A-D]")) {
            internal("VALIDATION FAILED for " + p.name + ": invalid option '" + msg.getAnswer() + "'");
            return reply(clientId, "ANSWER_RESULT", QuizMessage.INVALID_FORMAT,
                    "Invalid answer. Choose A, B, C or D.", p);
        }

        // Valid answer: validation event, then score update event.
        p.answered.add(current);
        boolean correct = questions.get(current - 1).correct.equals(ans);
        Submission s = new Submission(p, ans, correct, msg.getTimestamp(),
                msg.getLastServerTs(), recv);
        s.validationTs = internal("Answer VALIDATED for " + p.name + ": " + ans
                + (correct ? " (correct)" : " (incorrect)"));
        if (correct) p.score += POINTS_PER_CORRECT;
        s.scoreTs = internal("SCORE UPDATED for " + p.name + " -> " + p.score);
        List<Submission> list = roundSubs.get(current);
        if (list == null) { list = new ArrayList<>(); roundSubs.put(current, list); }
        list.add(s);

        QuizMessage r = reply(clientId, "ANSWER_RESULT", QuizMessage.ACCEPTED,
                correct ? "Correct! +" + POINTS_PER_CORRECT + " points." : "Incorrect answer.", p);
        if (roundComplete()) closeRoundLocked();
        return QuizMessage.builder(r.getProcessId(), r.getTimestamp(), r.getType())
                .status(r.getStatus()).text(r.getMessage()).playerId(p.id).playerName(p.name)
                .score(p.score).correct(correct).questionNumber(msg.getQuestionNumber())
                .finished(state == State.FINISHED).build();
    }

    @Override
    public synchronized QuizMessage getScore(String playerId, String clientId, long ts)
            throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "SCORE request");
        Player p = players.get(playerId);
        if (p == null || !p.processId.equals(clientId)) {
            return reply(clientId, "SCORE", QuizMessage.REJECTED,
                    "Unknown player or process ID mismatch", null);
        }
        return reply(clientId, "SCORE", QuizMessage.ACCEPTED, "Current score for " + p.name, p);
    }

    @Override
    public synchronized QuizMessage getLeaderboard(String clientId, long ts) throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "LEADERBOARD request");
        return reply(clientId, "LEADERBOARD", QuizMessage.ACCEPTED, leaderboardText(), null);
    }

    @Override
    public synchronized QuizMessage getRoundResults(int q, String clientId, long ts)
            throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "ROUND_RESULTS request for Q" + q);
        String rep = roundReports.get(q);
        if (rep == null) {
            return reply(clientId, "ROUND_RESULTS", QuizMessage.REJECTED,
                    "Round " + q + " is not closed yet.", null);
        }
        return reply(clientId, "ROUND_RESULTS", QuizMessage.ACCEPTED, rep, null);
    }

    @Override
    public synchronized QuizMessage getEventLog(String clientId, long ts) throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "EVENT_LOG request");
        return reply(clientId, "EVENT_LOG", QuizMessage.ACCEPTED, log.format(true), null);
    }

    @Override
    public synchronized QuizMessage leaveQuiz(String playerId, String clientId, long ts)
            throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "LEAVE request");
        Player p = players.get(playerId);
        if (p == null || !p.processId.equals(clientId)) {
            return reply(clientId, "LEAVE", QuizMessage.REJECTED, "Unknown player", null);
        }
        p.active = false;
        internal(p.name + " LEFT the quiz");
        QuizMessage r = reply(clientId, "LEAVE", QuizMessage.ACCEPTED, "Goodbye " + p.name, p);
        if (state == State.RUNNING) {
            if (activeCount() == 0) finishLocked();
            else if (roundComplete()) closeRoundLocked();
        }
        notifyAll();
        return r;
    }

    // ---------- round management ----------
    private int activeCount() {
        int n = 0;
        for (Player p : players.values()) if (p.active) n++;
        return n;
    }

    private boolean roundComplete() {
        int active = 0;
        for (Player p : players.values()) {
            if (!p.active) continue;
            active++;
            if (!p.answered.contains(current)) return false;
        }
        return active > 0;
    }

    /** Admin action: close the current round even if some players have not answered. */
    public synchronized boolean forceNextRound() {
        if (state != State.RUNNING) return false;
        internal("ADMIN forced round " + current + " to close");
        closeRoundLocked();
        return true;
    }

    private void closeRoundLocked() {
        List<Submission> subs = roundSubs.get(current);
        if (subs == null) subs = new ArrayList<>();
        internal("ROUND " + current + " CLOSED: " + subs.size() + " answer(s) collected");
        buildRoundReport(current, subs);
        current++;
        if (current > questions.size()) finishLocked();
        else openRoundLocked();
        notifyAll();
    }

    private void finishLocked() {
        state = State.FINISHED;
        internal("QUIZ FINISHED");
        try {
            writeReport();
        } catch (IOException e) {
            System.err.println("Could not write report: " + e);
        }
        notifyAll();
    }

    /**
     * Deterministic ordering + concurrency identification for one round.
     *
     * Display order: (Lamport timestamp of the client's submit event, client process ID).
     *
     * Causality between two submissions X (arrived first at the server) and Y:
     * All inter-client communication goes through the server, so X -> Y holds
     * exactly when Y's client had already received a server message that was sent
     * after X was received, i.e. Y.lastSeenServerTs > X.serverRecvTs.
     * Otherwise there is no message path from X to Y (and none from Y to X, since
     * X arrived first) and the two submissions are CONCURRENT.
     * Equal Lamport timestamps on different processes always fall in this case.
     */
    private void buildRoundReport(int q, List<Submission> subs) {
        List<Submission> ordered = new ArrayList<>(subs);
        ordered.sort(Comparator.<Submission>comparingLong(s -> s.clientTs)
                .thenComparing(s -> s.player.processId));
        List<Submission> arrival = new ArrayList<>(subs);
        arrival.sort(Comparator.comparingLong(s -> s.serverRecvTs));

        List<Relation> rels = new ArrayList<>();
        for (int i = 0; i < arrival.size(); i++) {
            for (int j = i + 1; j < arrival.size(); j++) {
                Submission x = arrival.get(i), y = arrival.get(j);
                if (y.lastSeenServerTs > x.serverRecvTs) {
                    rels.add(new Relation(x, y, false, "L(" + y.player.name + " last seen server ts)="
                            + y.lastSeenServerTs + " > L(server recv of " + x.player.name + ")="
                            + x.serverRecvTs + " => message path " + x.player.name + " -> server -> "
                            + y.player.name));
                } else {
                    String note = "no message path in either direction (" + y.player.name
                            + " had only seen server ts " + y.lastSeenServerTs + " <= "
                            + x.serverRecvTs + ")";
                    if (x.clientTs == y.clientTs) note += "; EQUAL Lamport timestamps";
                    else if (x.clientTs < y.clientTs) note += "; note L(" + x.player.name + ")="
                            + x.clientTs + " < L(" + y.player.name + ")=" + y.clientTs
                            + " yet NOT causally ordered";
                    else note += "; note L(" + y.player.name + ")=" + y.clientTs + " < L("
                            + x.player.name + ")=" + x.clientTs + " yet NOT causally ordered";
                    rels.add(new Relation(x, y, true, note));
                }
            }
        }
        roundRelations.put(q, rels);

        StringBuilder sb = new StringBuilder();
        sb.append("ROUND ").append(q).append(" RESULTS - ").append(questions.get(q - 1).text)
          .append(" (correct: ").append(questions.get(q - 1).correct).append(")\n");
        sb.append("Deterministic order = (Lamport submit timestamp, client process ID):\n");
        int rank = 1;
        for (Submission s : ordered) {
            sb.append(String.format("  #%d %-8s %-14s L(submit)=%-3d L(server recv)=%-3d answer=%s %s%n",
                    rank++, s.player.name, s.player.processId, s.clientTs, s.serverRecvTs,
                    s.answer, s.correct ? "CORRECT" : "wrong"));
        }
        for (Player p : players.values()) {
            if (!p.answered.contains(q)) {
                sb.append(String.format("  --  %-8s %-14s no answer (left or timed out by admin)%n",
                        p.name, p.processId));
            }
        }
        sb.append("Causal / concurrent analysis of submissions:\n");
        if (rels.isEmpty()) sb.append("  (fewer than two submissions)\n");
        for (Relation r : rels) {
            sb.append("  ").append(r.earlier.player.name)
              .append(r.concurrent ? " || " : " -> ").append(r.later.player.name)
              .append(r.concurrent ? "  CONCURRENT : " : "  CAUSAL     : ")
              .append(r.explanation).append('\n');
        }
        roundReports.put(q, sb.toString());
    }

    private String leaderboardText() {
        List<Player> sorted = new ArrayList<>(players.values());
        sorted.sort(Comparator.comparingInt((Player p) -> -p.score).thenComparing(p -> p.id));
        StringBuilder sb = new StringBuilder("LEADERBOARD (score desc, then player ID)\n");
        int i = 1;
        for (Player p : sorted) {
            sb.append(String.format("  %d. %-8s (%s) - %d points%s%n", i++, p.name, p.id, p.score,
                    p.active ? "" : "  [left]"));
        }
        return sb.toString();
    }

    // ---------- reporting ----------
    public synchronized String buildReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("==== SERVER EVENT LOG (deterministic order: Lamport ts, process ID) ====\n");
        sb.append(log.format(true));
        for (String r : roundReports.values()) sb.append('\n').append(r);
        sb.append('\n').append(leaderboardText());
        return sb.toString();
    }

    private void writeReport() throws IOException {
        if (logDir == null) return;
        Files.createDirectories(logDir);
        Files.write(logDir.resolve("server_event_log.txt"),
                buildReport().getBytes(StandardCharsets.UTF_8));
    }

    // ---------- accessors for the test harness ----------
    public synchronized String getStateName() { return state.name(); }
    public synchronized List<Relation> getRelations(int q) {
        List<Relation> r = roundRelations.get(q);
        return r == null ? new ArrayList<Relation>() : new ArrayList<>(r);
    }
    public EventLog getEventLog() { return log; }
    public synchronized Map<String, Integer> getScores() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Player p : players.values()) m.put(p.name, p.score);
        return m;
    }

    public static QuizServer start(int port, int minPlayers, Path logDir) throws RemoteException {
        QuizServer server = new QuizServer(minPlayers, logDir);
        registryRef = LocateRegistry.createRegistry(port);
        registryRef.rebind(SERVICE_NAME, server);
        return server;
    }

    public void shutdown() {
        try {
            registryRef.unbind(SERVICE_NAME);
        } catch (Exception ignored) { }
        try { UnicastRemoteObject.unexportObject(this, true); } catch (Exception ignored) { }
        try { UnicastRemoteObject.unexportObject(registryRef, true); } catch (Exception ignored) { }
    }

    // ---------- main ----------
    public static void main(String[] args) {
        int minPlayers = args.length > 0 ? Integer.parseInt(args[0]) : 0;
        int port = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_PORT;
        try {
            final QuizServer server = start(port, minPlayers, Paths.get("logs"));
            System.out.println("Distributed Quiz Server running on port " + port
                    + ", service name '" + SERVICE_NAME + "'");
            System.out.println(minPlayers > 0
                    ? "Quiz auto-starts when " + minPlayers + " players have registered."
                    : "Type 'start' once all players have registered.");
            System.out.println("Console commands: start | next | status | log | report | quit");
            Scanner in = new Scanner(System.in);
            while (in.hasNextLine()) {
                String cmd = in.nextLine().trim().toLowerCase();
                if (cmd.equals("start")) System.out.println(server.startQuiz() ? "started" : "cannot start now");
                else if (cmd.equals("next")) System.out.println(server.forceNextRound() ? "round closed" : "not running");
                else if (cmd.equals("status")) System.out.println(server.getStateName() + " " + server.getScores());
                else if (cmd.equals("log")) System.out.print(server.getEventLog().format(true));
                else if (cmd.equals("report")) System.out.print(server.buildReport());
                else if (cmd.equals("quit")) { server.shutdown(); System.exit(0); }
            }
        } catch (Exception e) {
            System.err.println("Could not start quiz server: " + e);
            e.printStackTrace();
        }
    }
}
