package quiz;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automated end-to-end demonstration. Starts a real RMI server and several real
 * RMI clients (separate Lamport clocks, separate logs) and checks:
 *   1. normal execution
 *   2. concurrent answer submissions (round 1)
 *   3. causally related answer submissions (round 2)
 *   4. invalid operations (empty name, late registration, bad option, duplicate,
 *      wrong question number, unknown player, spoofed process ID)
 *   5. a participant leaving without blocking the quiz
 *   6. Lamport clock rules on every process
 */
public class QuizTestRunner {
    private static final int PORT = 1199;
    private static final String[] CORRECT = {"B", "B", "A", "C", "B"};
    private static int passed = 0, failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) passed++; else failed++;
        System.out.println("   [" + (ok ? "PASS" : "FAIL") + "] " + name);
    }

    /** Scripted participant: answers correctly unless overridden. */
    private static class Scripted implements QuizClient.Behavior {
        public String choose(int q, String question, String[] options, int attempt) throws Exception {
            return CORRECT[q - 1];
        }
    }

    public static void main(String[] args) throws Exception {
        Path logDir = Paths.get("logs");
        System.out.println("=== Starting RMI quiz server (auto-start with 4 players) ===");
        final QuizServer server = QuizServer.start(PORT, 4, logDir);

        // ---------- Invalid operation 1: empty name while in lobby ----------
        System.out.println("\n=== TEST: invalid registration (empty name) ===");
        Registry0 raw = new Registry0();
        QuizMessage bad = raw.stub.registerPlayer("  ", raw.id, raw.clock.tick());
        raw.clock.receive(bad.getTimestamp());
        check("empty name rejected", QuizMessage.REJECTED.equals(bad.getStatus()));

        // ---------- scripted participants ----------
        final CyclicBarrier q1Barrier = new CyclicBarrier(5);   // 4 clients + this test thread: holds round 1 open, makes answers concurrent
        final CountDownLatch aliceAnsweredQ2 = new CountDownLatch(1); // makes round-2 answers causal
        final Map<String, String> duplicateStatus = new HashMap<>();
        final Map<String, String> wrongQStatus = new HashMap<>();
        final List<String> bobAttempts = new ArrayList<>();

        QuizClient alice = new QuizClient("localhost", PORT, "Alice", new Scripted() {
            @Override public String choose(int q, String t, String[] o, int a) throws Exception {
                if (q == 1) q1Barrier.await(30, TimeUnit.SECONDS);
                return super.choose(q, t, o, a);
            }
            @Override public void afterAnswer(QuizClient c, int q, String st) throws Exception {
                if (q == 2) {
                    aliceAnsweredQ2.countDown();
                    duplicateStatus.put("s", c.resubmitLastAnswer().getStatus());      // duplicate
                    wrongQStatus.put("s", c.submitRaw(99, "A").getStatus());           // wrong question no.
                }
            }
        }, true);

        QuizClient bob = new QuizClient("localhost", PORT, "Bob", new Scripted() {
            @Override public String choose(int q, String t, String[] o, int a) throws Exception {
                if (q == 1) q1Barrier.await(30, TimeUnit.SECONDS);
                if (q == 3) { bobAttempts.add(a == 1 ? "Z" : "A"); return a == 1 ? "Z" : "A"; } // invalid then valid
                if (q == 4) return "A";                                                          // wrong answer
                return super.choose(q, t, o, a);
            }
        }, true);

        QuizClient carol = new QuizClient("localhost", PORT, "Carol", new Scripted() {
            @Override public void beforeQuestionRequest(int q) throws Exception {
                if (q == 2) aliceAnsweredQ2.await(30, TimeUnit.SECONDS); // Carol asks only after Alice answered
            }
            @Override public String choose(int q, String t, String[] o, int a) throws Exception {
                if (q == 1) q1Barrier.await(30, TimeUnit.SECONDS);
                return super.choose(q, t, o, a);
            }
        }, true);

        QuizClient dave = new QuizClient("localhost", PORT, "Dave", new Scripted() {
            @Override public String choose(int q, String t, String[] o, int a) throws Exception {
                if (q == 1) q1Barrier.await(30, TimeUnit.SECONDS);
                return super.choose(q, t, o, a);
            }
            @Override public boolean continueAfter(int q) { return q < 1; } // leaves after Q1
        }, true);

        final QuizClient[] all = {alice, bob, carol, dave};
        List<Thread> threads = new ArrayList<>();
        for (final QuizClient c : all) {
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try { c.run(); } catch (Exception e) { e.printStackTrace(); failed++; }
                }
            }, "client-" + c.getName());
            threads.add(t);
        }
        System.out.println("\n=== Starting 4 clients (Alice, Bob, Carol, Dave) ===");
        for (Thread t : threads) { t.start(); Thread.sleep(150); }

        // ---------- Invalid operations 2: late registration, unknown player, spoofing ----------
        while (!server.getStateName().equals("RUNNING")) Thread.sleep(50);
        System.out.println("\n=== TEST: invalid operations while quiz is running ===");
        QuizMessage late = raw.stub.registerPlayer("Eve", raw.id, raw.clock.tick());
        raw.clock.receive(late.getTimestamp());
        check("late registration rejected", QuizMessage.REJECTED.equals(late.getStatus()));

        QuizMessage unk = raw.stub.submitAnswer(QuizMessage.builder(raw.id, raw.clock.tick(), "ANSWER")
                .playerId("P99").playerName("Ghost").questionNumber(1).answer("A").build());
        raw.clock.receive(unk.getTimestamp());
        check("unknown player rejected", QuizMessage.REJECTED.equals(unk.getStatus()));

        QuizMessage spoof = raw.stub.submitAnswer(QuizMessage.builder(raw.id, raw.clock.tick(), "ANSWER")
                .playerId("P1").playerName("Alice").questionNumber(1).answer("A").build());
        raw.clock.receive(spoof.getTimestamp());
        check("spoofed process ID rejected", QuizMessage.REJECTED.equals(spoof.getStatus()));

        q1Barrier.await(30, TimeUnit.SECONDS); // release round 1: the 4 clients now answer simultaneously
        for (Thread t : threads) t.join(60000);
        Thread.sleep(300);

        // ---------- Verify results ----------
        System.out.println("\n=== RESULTS CHECKS ===");
        check("quiz finished", server.getStateName().equals("FINISHED"));

        System.out.println(" Normal execution / scores:");
        Map<String, Integer> sc = server.getScores();
        System.out.println("   final scores = " + sc);
        check("Alice scored 50 (all correct)", sc.get("Alice") == 50);
        check("Bob scored 40 (Q1,Q2,Q3,Q5 correct; Q3 retried after invalid Z; Q4 wrong)", sc.get("Bob") == 40);
        check("Carol scored 50", sc.get("Carol") == 50);
        check("Dave scored 10 (left after Q1)", sc.get("Dave") == 10);

        System.out.println(" Invalid operations:");
        check("bad option 'Z' was retried by Bob", bobAttempts.size() == 2 && bobAttempts.get(0).equals("Z"));
        check("duplicate answer rejected", QuizMessage.REJECTED.equals(duplicateStatus.get("s")));
        check("wrong question number rejected", QuizMessage.REJECTED.equals(wrongQStatus.get("s")));

        System.out.println(" Concurrent events (round 1: every client had the question before any answered):");
        List<QuizServer.Relation> r1 = server.getRelations(1);
        int conc = 0;
        for (QuizServer.Relation r : r1) if (r.concurrent) conc++;
        check("round 1 has 6 submission pairs, all concurrent", r1.size() == 6 && conc == 6);

        System.out.println(" Causal events (round 2: Carol requested Q2 after Alice's answer reached the server):");
        boolean aliceToCarol = false;
        for (QuizServer.Relation r : server.getRelations(2)) {
            if (!r.concurrent && r.earlier.player.name.equals("Alice")
                    && r.later.player.name.equals("Carol")) aliceToCarol = true;
        }
        check("round 2: Alice's submission -> Carol's submission is CAUSAL", aliceToCarol);

        System.out.println(" Lamport clock rules:");
        List<EventLog> logs = new ArrayList<>();
        logs.add(server.getEventLog());
        for (QuizClient c : all) logs.add(c.getEventLog());
        boolean monotonic = true, recvRule = true;
        Pattern carried = Pattern.compile("RECV .*\\(carried ts=(\\d+)\\)");
        for (EventLog l : logs) {
            long prev = 0;
            for (EventLog.Entry e : l.snapshot()) {
                if (e.timestamp <= prev) monotonic = false;
                prev = e.timestamp;
                Matcher m = carried.matcher(e.description);
                if (m.matches() && e.timestamp <= Long.parseLong(m.group(1))) recvRule = false;
            }
        }
        check("each process's timestamps strictly increase", monotonic);
        check("every RECV event timestamp > carried timestamp (max(C,Tm)+1)", recvRule);

        // ---------- Merged global log ----------
        List<EventLog.Entry> merged = new ArrayList<>();
        for (EventLog l : logs) merged.addAll(l.snapshot());
        Collections.sort(merged, EventLog.TOTAL_ORDER);
        StringBuilder sb = new StringBuilder("MERGED EVENT LOG OF ALL PROCESSES (sorted by Lamport ts, then process ID)\n");
        sb.append("Equal timestamps on different processes = concurrent events.\n\n");
        for (EventLog.Entry e : merged) sb.append(e).append('\n');
        Files.createDirectories(logDir);
        write(logDir.resolve("merged_event_log.txt"), sb.toString());
        for (QuizClient c : all) write(logDir.resolve(c.getProcessId() + "_event_log.txt"), c.getEventLog().format(false));

        System.out.println("\n=== SERVER REPORT: deterministic ordering and concurrency analysis ===");
        System.out.println(server.buildReport().substring(server.buildReport().indexOf("ROUND 1 RESULTS")));

        System.out.println("=== Equal-timestamp events across processes (concurrent by Lamport rule) ===");
        Map<Long, Set<String>> byTs = new TreeMap<>();
        for (EventLog.Entry e : merged) {
            Set<String> s = byTs.get(e.timestamp);
            if (s == null) { s = new LinkedHashSet<>(); byTs.put(e.timestamp, s); }
            s.add(e.process);
        }
        int shown = 0;
        for (Map.Entry<Long, Set<String>> en : byTs.entrySet()) {
            if (en.getValue().size() > 1 && shown++ < 8) System.out.println("   L=" + en.getKey() + " -> " + en.getValue());
        }

        System.out.println("\n=== SUMMARY: " + passed + " passed, " + failed + " failed ===");
        System.out.println("Logs written to " + logDir.toAbsolutePath());
        server.shutdown();
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void write(Path p, String s) throws IOException {
        Files.write(p, s.getBytes(StandardCharsets.UTF_8));
    }

    /** A bare RMI caller with its own Lamport clock, used to send invalid requests. */
    private static class Registry0 {
        final LamportClock clock = new LamportClock();
        final String id = "CLIENT-RAW-TESTER";
        final QuizInterface stub;
        Registry0() throws Exception {
            stub = (QuizInterface) java.rmi.registry.LocateRegistry.getRegistry("localhost", PORT)
                    .lookup(QuizServer.SERVICE_NAME);
        }
    }
}
