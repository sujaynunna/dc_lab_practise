package auction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Automated end-to-end demonstration with a real RMI server and 4 real RMI bidders
 * (separate Lamport clocks and logs). Phases:
 *   1. normal + causal bids      (Alice 120 -> Bob 150)
 *   2. concurrent bids           (Carol 200 || Dave 180)
 *   3. equal-amount concurrent bids and deterministic tie-break (Alice 250 || Bob 250)
 *   4. invalid bids              (empty name, unknown bidder, spoofed ID, negative, below start, too low, after close)
 *   5. a bidder leaving, auction termination and winner identification
 *   6. Lamport rules on all processes + consistency of broadcasts
 */
public class AuctionTestRunner {
    private static final int PORT = 1299;
    private static int passed = 0, failed = 0;

    private static void check(String name, boolean ok) {
        if (ok) passed++; else failed++;
        System.out.println("   [" + (ok ? "PASS" : "FAIL") + "] " + name);
    }

    private static AuctionServer.BidRecord find(AuctionServer s, String bidder, long amount) {
        for (AuctionServer.BidRecord r : s.getBids()) if (r.bidderName.equals(bidder) && r.amount == amount) return r;
        return null;
    }

    /**
     * Two bids that are sent without either bidder having seen the other's bid:
     * both messages are built (clock ticks, last-seen server ts frozen) BEFORE either is
     * delivered, so the bids are concurrent by construction. Delivery is simultaneous.
     */
    private static void simultaneously(final AuctionClient a, final long amtA,
                                       final AuctionClient b, final long amtB) throws Exception {
        final AuctionMessage ma = a.prepareBid(amtA);
        final AuctionMessage mb = b.prepareBid(amtB);
        final CyclicBarrier barrier = new CyclicBarrier(2);
        Thread ta = new Thread(new Runnable() { public void run() {
            try { barrier.await(10, TimeUnit.SECONDS); a.submitPrepared(ma); } catch (Exception e) { e.printStackTrace(); failed++; } } });
        Thread tb = new Thread(new Runnable() { public void run() {
            try { barrier.await(10, TimeUnit.SECONDS); b.submitPrepared(mb); } catch (Exception e) { e.printStackTrace(); failed++; } } });
        ta.start(); tb.start(); ta.join(); tb.join();
    }

    public static void main(String[] args) throws Exception {
        Path logDir = Paths.get("logs");
        System.out.println("=== Starting RMI auction server: 'Vintage Laptop', starting price 100 ===");
        final AuctionServer server = AuctionServer.start(PORT, "Vintage Laptop", 100, logDir);

        // raw caller with its own clock, for invalid requests
        final LamportClock rawClock = new LamportClock();
        final String rawId = "CLIENT-RAW-TESTER";
        AuctionInterface raw = (AuctionInterface) java.rmi.registry.LocateRegistry
                .getRegistry("localhost", PORT).lookup(AuctionServer.SERVICE_NAME);

        System.out.println("\n=== TEST: invalid registration ===");
        AuctionMessage m = raw.registerBidder("  ", rawId, rawClock.tick(), null);
        rawClock.receive(m.getTimestamp());
        check("empty name rejected", AuctionMessage.REJECTED.equals(m.getStatus()));

        System.out.println("\n=== Registering 4 bidders ===");
        AuctionClient alice = new AuctionClient("localhost", PORT, "Alice", true);
        AuctionClient bob = new AuctionClient("localhost", PORT, "Bob", true);
        AuctionClient carol = new AuctionClient("localhost", PORT, "Carol", true);
        AuctionClient dave = new AuctionClient("localhost", PORT, "Dave", true);
        final AuctionClient[] all = {alice, bob, carol, dave};
        for (AuctionClient c : all) check(c.getName() + " registered", c.register());

        m = raw.registerBidder("alice", rawId, rawClock.tick(), alice);
        rawClock.receive(m.getTimestamp());
        check("duplicate name rejected", AuctionMessage.REJECTED.equals(m.getStatus()));

        System.out.println("\n=== PHASE 1: normal execution, causally related bids ===");
        check("Alice bid 120 accepted", alice.bid(120).isAccepted());
        for (AuctionClient c : all) check(c.getName() + " received broadcast of Alice 120", c.awaitHighest("Alice", 120, 10));
        check("Bob bid 150 accepted", bob.bid(150).isAccepted());
        for (AuctionClient c : all) c.awaitHighest("Bob", 150, 10);
        AuctionServer.BidRecord a120 = find(server, "Alice", 120), b150 = find(server, "Bob", 150);
        check("Alice(120) -> Bob(150) are CAUSAL (Bob saw a server message sent after Alice's bid arrived)",
                AuctionServer.causallyOrdered(a120, b150));

        System.out.println("\n=== PHASE 2: simultaneous bids (Carol 200 || Dave 180) ===");
        simultaneously(carol, 200, dave, 180);
        for (AuctionClient c : all) c.awaitHighest("Carol", 200, 10);
        AuctionServer.BidRecord c200 = find(server, "Carol", 200), d180 = find(server, "Dave", 180);
        boolean concurrent = c200.serverRecvTs < d180.serverRecvTs
                ? !AuctionServer.causallyOrdered(c200, d180) : !AuctionServer.causallyOrdered(d180, c200);
        check("Carol(200) || Dave(180) are CONCURRENT", concurrent);
        check("highest bid is Carol 200 regardless of arrival order",
                "Carol".equals(server.getHighestBidder()) && server.getHighestAmount() == 200);
        System.out.println("   Dave's bid outcome: " + d180.outcome);

        System.out.println("\n=== PHASE 3: equal amounts, concurrent (Alice 250 || Bob 250) -> tie-break ===");
        simultaneously(alice, 250, bob, 250);
        AuctionServer.BidRecord a250 = find(server, "Alice", 250), b250 = find(server, "Bob", 250);
        String expected = AuctionServer.compareBids(250, a250.clientTs, a250.processId,
                250, b250.clientTs, b250.processId) < 0 ? "Alice" : "Bob";
        System.out.println("   L(submit): Alice=" + a250.clientTs + ", Bob=" + b250.clientTs
                + " -> expected winner by rule (lower L, then lower process ID): " + expected);
        check("tie-break winner is " + expected, expected.equals(server.getHighestBidder()) && server.getHighestAmount() == 250);
        AuctionServer.BidRecord tw = expected.equals("Alice") ? a250 : b250;
        AuctionServer.BidRecord tl = expected.equals("Alice") ? b250 : a250;
        check("loser's bid did not remain highest", !(tl.accepted && !tl.superseded));
        check("winner's bid is the final highest", tw.accepted && !tw.superseded);
        check("equal amount AND equal timestamp: smaller process ID wins",
                AuctionServer.compareBids(250, 40, "CLIENT-Alice", 250, 40, "CLIENT-Bob") < 0
                && AuctionServer.compareBids(250, 40, "CLIENT-Bob", 250, 40, "CLIENT-Alice") > 0);
        check("same result for either argument order (deterministic)",
                AuctionServer.compareBids(250, 31, "CLIENT-Bob", 250, 35, "CLIENT-Alice") < 0);
        for (AuctionClient c : all) c.awaitHighest(expected, 250, 10);

        System.out.println("\n=== PHASE 4: invalid bids ===");
        AuctionMessage r = dave.bid(240);
        check("bid below current highest rejected (bidder had seen it): " + r.getText(),
                !r.isAccepted() && r.getText().contains("too low"));
        r = bob.bid(-5);
        check("negative bid rejected", !r.isAccepted());
        r = carol.bid(50);
        check("bid below starting price rejected", !r.isAccepted());
        m = raw.submitBid(AuctionMessage.builder(rawId, rawClock.tick(), "BID").bidderId("B99")
                .bidderName("Ghost").amount(900).build());
        rawClock.receive(m.getTimestamp());
        check("unknown bidder rejected", AuctionMessage.REJECTED.equals(m.getStatus()));
        m = raw.submitBid(AuctionMessage.builder(rawId, rawClock.tick(), "BID").bidderId(alice.getBidderId())
                .bidderName("Alice").amount(900).build());
        rawClock.receive(m.getTimestamp());
        check("spoofed process ID rejected", AuctionMessage.REJECTED.equals(m.getStatus()));

        System.out.println("\n=== PHASE 5: a bidder leaves, final bid, termination, winner ===");
        dave.leave();
        check("Bob bid 300 accepted", bob.bid(300).isAccepted());
        server.drain();
        check("auction closed", server.closeAuction());
        server.drain();
        for (AuctionClient c : new AuctionClient[]{alice, bob, carol}) {
            check(c.getName() + " received AUCTION_CLOSED with winner Bob", c.awaitClosed(10)
                    && c.getClosedText().contains("Bob") && c.getClosedText().contains("300"));
        }
        check("Dave (left) did not receive the closing broadcast", !dave.isClosed());
        check("server winner = Bob 300", server.getWinnerText().contains("Bob") && server.getWinnerText().contains("300"));
        r = carol.bid(400);
        check("bid after close rejected", !r.isAccepted() && r.getText().contains("closed"));

        System.out.println("\n=== CONSISTENCY AND LAMPORT CLOCK CHECKS ===");
        List<Long> serverUpdates = server.getUpdateAmounts();
        System.out.println("   server highest-bid updates: " + serverUpdates);
        check("Alice's received broadcasts equal the server's update sequence", alice.getReceivedUpdates().equals(serverUpdates));
        check("Carol's received broadcasts equal the server's update sequence", carol.getReceivedUpdates().equals(serverUpdates));

        List<EventLog> logs = new ArrayList<>();
        logs.add(server.getEventLog());
        for (AuctionClient c : all) logs.add(c.getEventLog());
        boolean monotonic = true, recvRule = true;
        Pattern carried = Pattern.compile("RECV .*\\(carried ts=(\\d+)\\)");
        for (EventLog l : logs) {
            long prev = 0;
            for (EventLog.Entry e : l.snapshot()) {
                if (e.timestamp <= prev) monotonic = false;
                prev = e.timestamp;
                Matcher mm = carried.matcher(e.description);
                if (mm.matches() && e.timestamp <= Long.parseLong(mm.group(1))) recvRule = false;
            }
        }
        check("each process's timestamps strictly increase", monotonic);
        check("every RECV timestamp > carried timestamp (max(C,Tm)+1)", recvRule);

        // ---------- outputs ----------
        List<EventLog.Entry> merged = new ArrayList<>();
        for (EventLog l : logs) merged.addAll(l.snapshot());
        Collections.sort(merged, EventLog.TOTAL_ORDER);
        StringBuilder sb = new StringBuilder("MERGED EVENT LOG OF ALL PROCESSES (sorted by Lamport ts, then process ID)\n");
        sb.append("Equal timestamps on different processes = concurrent events.\n\n");
        for (EventLog.Entry e : merged) sb.append(e).append('\n');
        Files.createDirectories(logDir);
        write(logDir.resolve("merged_event_log.txt"), sb.toString());
        for (AuctionClient c : all) write(logDir.resolve(c.getProcessId() + "_event_log.txt"), c.getEventLog().format(false));

        String rep = server.buildReport();
        System.out.println("\n=== SERVER REPORT: bid history, ordering, causal/concurrent analysis ===");
        System.out.println(rep.substring(rep.indexOf("BID HISTORY")));

        System.out.println("=== Equal-timestamp events on different processes (concurrent) ===");
        Map<Long, Set<String>> byTs = new TreeMap<>();
        for (EventLog.Entry e : merged) {
            Set<String> s = byTs.get(e.timestamp);
            if (s == null) { s = new LinkedHashSet<>(); byTs.put(e.timestamp, s); }
            s.add(e.process);
        }
        int shown = 0;
        for (Map.Entry<Long, Set<String>> en : byTs.entrySet())
            if (en.getValue().size() > 1 && shown++ < 8) System.out.println("   L=" + en.getKey() + " -> " + en.getValue());

        System.out.println("\n=== SUMMARY: " + passed + " passed, " + failed + " failed ===");
        System.out.println("Logs written to " + logDir.toAbsolutePath());
        for (AuctionClient c : all) c.shutdown();
        server.shutdown();
        System.exit(failed == 0 ? 0 : 1);
    }

    private static void write(Path p, String s) throws IOException {
        Files.write(p, s.getBytes(StandardCharsets.UTF_8));
    }
}
