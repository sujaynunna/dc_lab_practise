package quiz;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.Scanner;

/**
 * One quiz participant = one distributed process with its OWN Lamport clock
 * and its OWN event log.
 *
 * Client events (all timestamped):
 *   internal : answer selected
 *   send     : every request to the server (tick; timestamp travels in the message)
 *   receive  : every server reply  (C := max(C, Tm) + 1)
 */
public class QuizClient {

    /** Decides how a participant behaves (interactive user or scripted test). */
    public interface Behavior {
        String choose(int questionNumber, String question, String[] options, int attempt)
                throws Exception;
        default void beforeQuestionRequest(int questionNumber) throws Exception { }
        default void afterAnswer(QuizClient client, int questionNumber, String status) throws Exception { }
        default boolean continueAfter(int questionNumber) { return true; }
    }

    private final String host;
    private final int port;
    private final String name;
    private final String processId;
    private final Behavior behavior;
    private final boolean showText;

    private final LamportClock clock = new LamportClock();
    private final EventLog log = new EventLog(true);
    private QuizInterface server;
    private String playerId;
    private long lastServerTs = 0;
    private int lastQuestion = 0;
    private String lastAnswer;

    public QuizClient(String host, int port, String name, Behavior behavior, boolean showText) {
        this.host = host;
        this.port = port;
        this.name = name;
        this.processId = "CLIENT-" + name.trim().replaceAll("\\s+", "_");
        this.behavior = behavior;
        this.showText = showText;
    }

    public String getProcessId() { return processId; }
    public String getName() { return name; }
    public EventLog getEventLog() { return log; }
    public long getClockValue() { return clock.getTime(); }

    // ---------- clock helpers ----------
    /** Internal event: C := C + 1. */
    private long internal(String what) {
        long t = clock.tick();
        log.add(processId, what, t);
        return t;
    }

    /** Send event: C := C + 1; the new value is the timestamp carried by the message. */
    private long send(String what) {
        long t = clock.tick();
        log.add(processId, "SEND " + what, t);
        return t;
    }

    /** Receive event: C := max(C, Tm) + 1. */
    private void receive(QuizMessage m, String what) {
        long t = clock.receive(m.getTimestamp());
        log.add(processId, "RECV " + what + " from " + m.getProcessId()
                + " (carried ts=" + m.getTimestamp() + ")", t);
        if (QuizServer.SERVER_ID.equals(m.getProcessId())) {
            lastServerTs = Math.max(lastServerTs, m.getTimestamp());
        }
    }

    private void say(String s) {
        if (showText) System.out.println("    <" + name + "> " + s.replace("\n", "\n    <" + name + "> "));
    }

    // ---------- protocol ----------
    public void run() throws Exception {
        Registry registry = LocateRegistry.getRegistry(host, port);
        server = (QuizInterface) registry.lookup(QuizServer.SERVICE_NAME);

        QuizMessage reg = server.registerPlayer(name, processId, send("REGISTER request"));
        receive(reg, "REGISTER response");
        say(reg.getMessage());
        if (!reg.isAccepted()) return;
        playerId = reg.getPlayerId();

        int prev = 0;
        while (true) {
            behavior.beforeQuestionRequest(prev + 1);
            say(prev == 0 ? "Waiting for the quiz to start..." : "Waiting for the other participants...");
            QuizMessage q = server.getQuestion(playerId, processId, send("GET_QUESTION request"));
            receive(q, "QUESTION message");

            if (prev > 0) showRoundResults(prev);
            if (!q.isAccepted() || q.isQuizFinished() || q.getQuestion() == null) {
                say(q.getMessage());
                break;
            }

            int qn = q.getQuestionNumber();
            String[] opts = q.getOptions();
            StringBuilder disp = new StringBuilder("Question " + qn + ": " + q.getQuestion());
            for (int i = 0; i < opts.length; i++) disp.append("\n  ").append((char) ('A' + i)).append(". ").append(opts[i]);
            say(disp.toString());

            for (int attempt = 1; ; attempt++) {
                String ans = behavior.choose(qn, q.getQuestion(), opts, attempt);
                internal("Answer selected for Q" + qn + ": " + ans);
                QuizMessage res = submitRaw(qn, ans);
                say(res.getMessage() + (res.isAccepted() ? "  Your score: " + res.getScore() : ""));
                behavior.afterAnswer(this, qn, res.getStatus());
                if (!QuizMessage.INVALID_FORMAT.equals(res.getStatus())) break; // retry only invalid format
            }
            prev = qn;
            if (!behavior.continueAfter(qn)) {
                QuizMessage l = server.leaveQuiz(playerId, processId, send("LEAVE request"));
                receive(l, "LEAVE response");
                say(l.getMessage());
                return;
            }
        }

        QuizMessage lb = server.getLeaderboard(processId, send("LEADERBOARD request"));
        receive(lb, "LEADERBOARD response");
        say(lb.getMessage());
    }

    /** Sends an answer message; also used by tests to send deliberately invalid answers. */
    public QuizMessage submitRaw(int questionNumber, String answer) throws Exception {
        long ts = send("ANSWER SUBMIT Q" + questionNumber + " = " + answer);
        QuizMessage m = QuizMessage.builder(processId, ts, "ANSWER").playerId(playerId)
                .playerName(name).questionNumber(questionNumber).answer(answer)
                .lastServerTs(lastServerTs).build();
        lastQuestion = questionNumber;
        lastAnswer = answer;
        QuizMessage res = server.submitAnswer(m);
        receive(res, "ANSWER_RESULT");
        return res;
    }

    /** Re-sends the last answer (used to test duplicate-submission rejection). */
    public QuizMessage resubmitLastAnswer() throws Exception {
        return submitRaw(lastQuestion, lastAnswer);
    }

    private void showRoundResults(int q) throws Exception {
        QuizMessage r = server.getRoundResults(q, processId, send("ROUND_RESULTS request Q" + q));
        receive(r, "ROUND_RESULTS response");
        say(r.getMessage());
    }

    public String fetchServerLog() throws Exception {
        QuizMessage r = server.getEventLog(processId, send("EVENT_LOG request"));
        receive(r, "EVENT_LOG response");
        return r.getMessage();
    }

    // ---------- interactive main ----------
    public static void main(String[] args) {
        try (final Scanner sc = new Scanner(System.in)) {
            String host = args.length > 0 ? args[0] : null;
            if (host == null) {
                System.out.print("Enter Quiz Server IP/hostname (localhost if same PC): ");
                host = sc.nextLine().trim();
            }
            int port = args.length > 1 ? Integer.parseInt(args[1]) : QuizServer.DEFAULT_PORT;
            System.out.print("Enter your name: ");
            String name = sc.nextLine().trim();
            Behavior console = new Behavior() {
                @Override
                public String choose(int q, String question, String[] options, int attempt) {
                    System.out.print("Your answer (A/B/C/D): ");
                    return sc.nextLine().trim();
                }
            };
            new QuizClient(host, port, name, console, true).run();
        } catch (Exception e) {
            System.err.println("Client error: " + e);
            e.printStackTrace();
        }
    }
}
