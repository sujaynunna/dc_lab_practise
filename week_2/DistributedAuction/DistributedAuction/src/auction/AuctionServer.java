package auction;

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
import java.util.concurrent.*;

/**
 * Auction server (process "SERVER") with its own Lamport clock.
 *
 * All remote methods are synchronized: simultaneous bids are serialised into one
 * consistent server order, while their LOGICAL relationship (causal / concurrent)
 * is derived from Lamport timestamps plus the "last server timestamp seen" that
 * each bid carries.
 *
 * Timestamped server events: bid reception, bid validation, highest-bid update,
 * every send (reply / broadcast), auction close, winner identification.
 *
 * Deterministic bid order (used for ties and for the final ranking):
 *   1. higher amount wins
 *   2. equal amount: smaller Lamport submit timestamp wins
 *   3. equal timestamp as well: lexicographically smaller client process ID wins
 */
public class AuctionServer extends UnicastRemoteObject implements AuctionInterface {
    private static final long serialVersionUID = 1L;

    public static final String SERVICE_NAME = "DistributedAuction";
    public static final String SERVER_ID = "SERVER";
    public static final int DEFAULT_PORT = 1099;

    private static Registry registryRef;

    static final class Bidder {
        final String id, name, processId;
        final BidderCallback callback;
        final ExecutorService delivery;   // per-bidder FIFO => broadcasts arrive in server order
        boolean active = true;
        Bidder(String id, String name, String processId, BidderCallback cb) {
            this.id = id; this.name = name; this.processId = processId; this.callback = cb;
            this.delivery = Executors.newSingleThreadExecutor(new ThreadFactory() {
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "deliver-" + name);
                    t.setDaemon(true);
                    return t;
                }
            });
        }
    }

    /** One bid as seen by the server (valid or not). */
    static final class BidRecord {
        int seq;
        String bidderName, processId, outcome = "";
        long amount, clientTs, lastSeenServerTs, serverRecvTs, validationTs, updateTs;
        boolean wellFormed;   // passed identity/state/amount checks (ranked in final ordering)
        boolean accepted;     // became the highest bid when processed
        boolean superseded;   // later replaced as highest
    }

    // ---------- state ----------
    private final LamportClock clock = new LamportClock();
    private final EventLog log = new EventLog(true);
    private final String item;
    private final long startingPrice;
    private final Path logDir;
    private final Map<String, Bidder> bidders = new LinkedHashMap<>();
    private final List<BidRecord> bids = new ArrayList<>();
    private final List<Long> updateAmounts = new ArrayList<>();
    private BidRecord highest;
    private boolean closed = false;
    private String winnerText = null;
    private int nextBidder = 1;

    public AuctionServer(String item, long startingPrice, Path logDir) throws RemoteException {
        super();
        this.item = item;
        this.startingPrice = startingPrice;
        this.logDir = logDir;
        internal("Auction opened for '" + item + "', starting price " + startingPrice);
    }

    // ---------- Lamport helpers (called while holding the monitor) ----------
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
    private static String pid(String s) { return s == null ? "UNKNOWN" : s; }

    private AuctionMessage.Builder base(String type, long ts) {
        AuctionMessage.Builder b = AuctionMessage.builder(SERVER_ID, ts, type).item(item).closed(closed);
        if (highest != null) b.highest(highest.bidderName, highest.amount);
        return b;
    }

    private AuctionMessage reply(String to, String type, String status, String text, Bidder who) {
        long t = sendEvent(to, type + " [" + status + "]");
        AuctionMessage.Builder b = base(type, t).status(status).text(text);
        if (who != null) b.bidderId(who.id).bidderName(who.name);
        return b.build();
    }

    /** Broadcast event: one send event (own timestamp) per active bidder. */
    private void broadcast(String type, String text) {
        for (Bidder b : bidders.values()) {
            if (!b.active) continue;
            long t = sendEvent(b.processId, type + " broadcast");
            final AuctionMessage m = base(type, t).text(text).bidderId(b.id).bidderName(b.name).build();
            final Bidder target = b;
            target.delivery.submit(new Runnable() {
                public void run() {
                    try { target.callback.onUpdate(m); }
                    catch (Exception e) { System.err.println("Broadcast to " + target.name + " failed: " + e); }
                }
            });
        }
    }

    // ---------- bid ordering ----------
    /** Negative if bid A is better than bid B under the deterministic order. */
    public static int compareBids(long amountA, long tsA, String pidA,
                                  long amountB, long tsB, String pidB) {
        if (amountA != amountB) return amountA > amountB ? -1 : 1;
        if (tsA != tsB) return tsA < tsB ? -1 : 1;
        return pidA.compareTo(pidB);
    }

    private static int compare(BidRecord a, BidRecord b) {
        return compareBids(a.amount, a.clientTs, a.processId, b.amount, b.clientTs, b.processId);
    }

    /**
     * Y (arrived later) causally depends on X iff Y's bidder had received a server message
     * sent after X was received: Y.lastSeenServerTs > X.serverRecvTs. Same-process bids are
     * causally ordered by program order.
     */
    static boolean causallyOrdered(BidRecord earlier, BidRecord later) {
        return earlier.processId.equals(later.processId)
                || later.lastSeenServerTs > earlier.serverRecvTs;
    }

    // ---------- remote methods ----------
    @Override
    public synchronized AuctionMessage registerBidder(String name, String clientId, long ts,
                                                      BidderCallback cb) throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "REGISTER request");
        String reason = null;
        if (closed) reason = "auction is closed";
        else if (name == null || name.trim().isEmpty()) reason = "name cannot be empty";
        else {
            for (Bidder b : bidders.values()) {
                if (b.name.equalsIgnoreCase(name.trim())) reason = "name already taken";
                if (b.processId.equals(clientId)) reason = "process ID already registered";
            }
            if (reason == null && cb == null) reason = "callback required for broadcasts";
        }
        if (reason != null) {
            internal("Registration of '" + name + "' REJECTED: " + reason);
            return reply(clientId, "REGISTER", AuctionMessage.REJECTED, "Registration rejected: " + reason, null);
        }
        Bidder b = new Bidder("B" + nextBidder++, name.trim(), clientId, cb);
        bidders.put(b.id, b);
        internal("Registered " + b.name + " as " + b.id + " (" + clientId + ")");
        return reply(clientId, "REGISTER", AuctionMessage.ACCEPTED,
                "Registered as " + b.id + ". Item: " + item + ", starting price " + startingPrice
                + (highest == null ? ", no bids yet." : ", current highest " + highest.amount
                + " by " + highest.bidderName + "."), b);
    }

    @Override
    public synchronized AuctionMessage submitBid(AuctionMessage msg) throws RemoteException {
        if (msg == null) {
            internal("Rejected null bid message");
            return reply("UNKNOWN", "BID_RESULT", AuctionMessage.REJECTED, "Invalid message", null);
        }
        String clientId = pid(msg.getProcessId());
        long recv = recvEvent(clientId, msg.getTimestamp(),
                "BID " + msg.getAmount() + " from " + msg.getBidderName());

        Bidder b = bidders.get(msg.getBidderId());
        BidRecord rec = new BidRecord();
        rec.seq = bids.size() + 1;
        rec.bidderName = b != null ? b.name : String.valueOf(msg.getBidderName());
        rec.processId = clientId;
        rec.amount = msg.getAmount();
        rec.clientTs = msg.getTimestamp();
        rec.lastSeenServerTs = msg.getLastServerTs();
        rec.serverRecvTs = recv;

        String reason = null;
        if (b == null) reason = "unknown bidder";
        else if (!b.processId.equals(clientId)) reason = "process ID does not match registered bidder";
        else if (closed) reason = "auction is closed";
        else if (!b.active) reason = "bidder has left";
        else if (rec.amount <= 0) reason = "bid must be positive";
        else if (rec.amount < startingPrice) reason = "bid " + rec.amount + " is below the starting price " + startingPrice;
        if (reason == null) rec.wellFormed = true;

        if (reason == null && highest != null) {
            int c = compare(rec, highest);
            if (c > 0) { // new bid ranks below the current highest
                boolean causal = causallyOrdered(highest, rec);
                if (rec.amount == highest.amount) {
                    reason = "lost tie-break against " + highest.bidderName + " (same amount " + rec.amount
                            + "; L(submit) " + rec.clientTs + " vs " + highest.clientTs + ", ties by process ID)";
                } else if (causal) {
                    reason = "bid too low: not above current highest " + highest.amount + " by "
                            + highest.bidderName + " (bidder had already seen server state after that bid)";
                } else {
                    reason = "outbid by a CONCURRENT bid: " + highest.bidderName + " " + highest.amount
                            + " (no message path between the two bids)";
                }
            }
        }

        if (reason != null) {
            rec.outcome = "REJECTED: " + reason;
            rec.validationTs = internal("BID VALIDATION FAILED (#" + rec.seq + " " + rec.bidderName + " "
                    + rec.amount + "): " + reason);
            bids.add(rec);
            return reply(clientId, "BID_RESULT", AuctionMessage.REJECTED, "Bid rejected: " + reason, b);
        }

        rec.validationTs = internal("BID VALIDATED (#" + rec.seq + " " + rec.bidderName + " " + rec.amount + ")");
        BidRecord previous = highest;
        String how = "new highest bid";
        if (previous != null) {
            previous.superseded = true;
            if (previous.amount == rec.amount) how = "won tie-break against " + previous.bidderName
                    + " (same amount; L(submit) " + rec.clientTs + " vs " + previous.clientTs + ")";
        }
        rec.accepted = true;
        rec.outcome = "ACCEPTED: " + how;
        highest = rec;
        bids.add(rec);
        updateAmounts.add(rec.amount);
        rec.updateTs = internal("HIGHEST BID UPDATED -> " + rec.amount + " by " + rec.bidderName + " (" + how + ")");

        AuctionMessage r = reply(clientId, "BID_RESULT", AuctionMessage.ACCEPTED,
                "Bid accepted: " + how + ".", b);
        broadcast("BID_UPDATE", "New highest bid " + rec.amount + " by " + rec.bidderName);
        return r;
    }

    @Override
    public synchronized AuctionMessage getStatus(String clientId, long ts) throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "STATUS request");
        String t = "Item '" + item + "' | " + (closed ? "CLOSED" : "OPEN") + " | highest: "
                + (highest == null ? "none" : highest.amount + " by " + highest.bidderName)
                + (winnerText != null ? " | " + winnerText : "");
        return reply(clientId, "STATUS", AuctionMessage.ACCEPTED, t, null);
    }

    @Override
    public synchronized AuctionMessage getBidHistory(String clientId, long ts) throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "HISTORY request");
        return reply(clientId, "HISTORY", AuctionMessage.ACCEPTED, historyText(), null);
    }

    @Override
    public synchronized AuctionMessage getEventLog(String clientId, long ts) throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "EVENT_LOG request");
        return reply(clientId, "EVENT_LOG", AuctionMessage.ACCEPTED, log.format(true), null);
    }

    @Override
    public synchronized AuctionMessage leaveAuction(String bidderId, String clientId, long ts)
            throws RemoteException {
        clientId = pid(clientId);
        recvEvent(clientId, ts, "LEAVE request");
        Bidder b = bidders.get(bidderId);
        if (b == null || !b.processId.equals(clientId)) {
            return reply(clientId, "LEAVE", AuctionMessage.REJECTED, "Unknown bidder", null);
        }
        b.active = false;
        internal(b.name + " LEFT the auction (earlier bids remain binding)");
        AuctionMessage r = reply(clientId, "LEAVE", AuctionMessage.ACCEPTED, "Goodbye " + b.name, b);
        b.delivery.shutdown(); // already queued broadcasts are still delivered
        return r;
    }

    // ---------- termination ----------
    /** Admin action: close the auction, identify the winner and broadcast the result. */
    public synchronized boolean closeAuction() {
        if (closed) return false;
        closed = true;
        internal("AUCTION CLOSED");
        if (highest == null) {
            winnerText = "No winner (no valid bids)";
        } else {
            winnerText = "WINNER: " + highest.bidderName + " with " + highest.amount;
        }
        internal("WINNER IDENTIFIED: " + winnerText);
        broadcast("AUCTION_CLOSED", winnerText);
        try { writeReport(); } catch (IOException e) { System.err.println("Could not write report: " + e); }
        return true;
    }

    // ---------- reporting ----------
    private String historyText() {
        StringBuilder sb = new StringBuilder();
        sb.append("BID HISTORY for '").append(item).append("' (starting price ").append(startingPrice).append(")\n");
        sb.append("1) Server arrival order (seq, bidder, amount, L(submit), L(recv), L(validate), L(update), outcome)\n");
        for (BidRecord r : bids) {
            sb.append(String.format("  #%-2d %-7s %5d  L(submit)=%-3d L(recv)=%-3d L(valid)=%-3d L(update)=%-3s %s%s%n",
                    r.seq, r.bidderName, r.amount, r.clientTs, r.serverRecvTs, r.validationTs,
                    r.accepted ? String.valueOf(r.updateTs) : "-", r.outcome,
                    r.superseded ? "  [later superseded]" : ""));
        }
        List<BidRecord> byTs = new ArrayList<>(bids);
        Collections.sort(byTs, new Comparator<BidRecord>() {
            public int compare(BidRecord a, BidRecord b) {
                if (a.clientTs != b.clientTs) return Long.compare(a.clientTs, b.clientTs);
                return a.processId.compareTo(b.processId);
            }
        });
        sb.append("2) Deterministic event order of submissions = (Lamport submit ts, process ID):\n");
        for (BidRecord r : byTs) {
            sb.append(String.format("  L=%-3d %-14s bid %d (#%d)%n", r.clientTs, r.processId, r.amount, r.seq));
        }
        sb.append("3) Causal / concurrent analysis of well-formed bid submissions (pairs in arrival order):\n");
        int pairs = 0;
        for (int i = 0; i < bids.size(); i++) {
            for (int j = i + 1; j < bids.size(); j++) {
                BidRecord x = bids.get(i), y = bids.get(j);
                if (!x.wellFormed || !y.wellFormed) continue; // analyse bids from registered bidders that passed basic checks
                boolean causal = causallyOrdered(x, y);
                sb.append(String.format("  #%d %s %d %s #%d %s %d : %s%n", x.seq, x.bidderName, x.amount,
                        causal ? "->" : "||", y.seq, y.bidderName, y.amount,
                        causal ? (x.processId.equals(y.processId) ? "CAUSAL (same process)"
                                : "CAUSAL (L(last seen server ts)=" + y.lastSeenServerTs + " > L(recv #" + x.seq + ")=" + x.serverRecvTs + ")")
                               : "CONCURRENT (last seen server ts " + y.lastSeenServerTs + " <= recv " + x.serverRecvTs
                                 + (x.clientTs == y.clientTs ? "; EQUAL Lamport timestamps" : "; L(submit) " + x.clientTs + " vs " + y.clientTs
                                 + " does not imply causality")));
                pairs++;
            }
        }
        if (pairs == 0) sb.append("  (fewer than two bids)\n");
        List<BidRecord> ranked = new ArrayList<>();
        for (BidRecord r : bids) if (r.wellFormed) ranked.add(r);
        Collections.sort(ranked, new Comparator<BidRecord>() {
            public int compare(BidRecord a, BidRecord b) { return AuctionServer.compare(a, b); }
        });
        sb.append("4) Final ranking of well-formed bids (amount desc, L(submit) asc, process ID asc):\n");
        int k = 1;
        for (BidRecord r : ranked) {
            sb.append(String.format("  %d. %-7s %5d  L(submit)=%d  (#%d)%n", k++, r.bidderName, r.amount, r.clientTs, r.seq));
        }
        sb.append("Status: ").append(closed ? "CLOSED. " + winnerText : "OPEN").append('\n');
        return sb.toString();
    }

    public synchronized String buildReport() {
        return "==== SERVER EVENT LOG (deterministic order: Lamport ts, process ID) ====\n"
                + log.format(true) + "\n" + historyText();
    }

    private void writeReport() throws IOException {
        if (logDir == null) return;
        Files.createDirectories(logDir);
        Files.write(logDir.resolve("server_event_log.txt"), buildReport().getBytes(StandardCharsets.UTF_8));
    }

    // ---------- accessors for the test harness ----------
    public synchronized List<BidRecord> getBids() { return new ArrayList<>(bids); }
    public synchronized List<Long> getUpdateAmounts() { return new ArrayList<>(updateAmounts); }
    public synchronized String getHighestBidder() { return highest == null ? null : highest.bidderName; }
    public synchronized long getHighestAmount() { return highest == null ? 0 : highest.amount; }
    public synchronized String getWinnerText() { return winnerText; }
    public EventLog getEventLog() { return log; }

    /** Wait until all queued broadcasts have been delivered (test harness / shutdown). */
    public void drain() throws Exception {
        List<Bidder> all;
        synchronized (this) { all = new ArrayList<>(bidders.values()); }
        for (Bidder b : all) {
            if (b.delivery.isShutdown()) continue;
            try { b.delivery.submit(new Runnable() { public void run() { } }).get(10, TimeUnit.SECONDS); }
            catch (RejectedExecutionException ignored) { }
        }
    }

    public static AuctionServer start(int port, String item, long startingPrice, Path logDir) throws RemoteException {
        AuctionServer s = new AuctionServer(item, startingPrice, logDir);
        registryRef = LocateRegistry.createRegistry(port);
        registryRef.rebind(SERVICE_NAME, s);
        return s;
    }

    public void shutdown() {
        try { registryRef.unbind(SERVICE_NAME); } catch (Exception ignored) { }
        try { UnicastRemoteObject.unexportObject(this, true); } catch (Exception ignored) { }
        try { UnicastRemoteObject.unexportObject(registryRef, true); } catch (Exception ignored) { }
        synchronized (this) {
            for (Bidder b : bidders.values()) b.delivery.shutdownNow();
        }
    }

    // ---------- main ----------
    public static void main(String[] args) {
        String item = args.length > 0 ? args[0] : "Antique Vase";
        long start = args.length > 1 ? Long.parseLong(args[1]) : 100;
        int port = args.length > 2 ? Integer.parseInt(args[2]) : DEFAULT_PORT;
        try {
            final AuctionServer server = start(port, item, start, Paths.get("logs"));
            System.out.println("Auction server running on port " + port + " (service '" + SERVICE_NAME + "')");
            System.out.println("Item: " + item + ", starting price " + start);
            System.out.println("Console commands: close | status | history | log | report | quit");
            Scanner in = new Scanner(System.in);
            while (in.hasNextLine()) {
                String cmd = in.nextLine().trim().toLowerCase();
                if (cmd.equals("close")) System.out.println(server.closeAuction() ? "auction closed" : "already closed");
                else if (cmd.equals("status")) System.out.println(server.getHighestBidder() + " " + server.getHighestAmount());
                else if (cmd.equals("history")) System.out.print(server.buildReport().substring(server.buildReport().indexOf("BID HISTORY")));
                else if (cmd.equals("log")) System.out.print(server.getEventLog().format(true));
                else if (cmd.equals("report")) System.out.print(server.buildReport());
                else if (cmd.equals("quit")) { server.shutdown(); System.exit(0); }
            }
        } catch (Exception e) {
            System.err.println("Could not start auction server: " + e);
            e.printStackTrace();
        }
    }
}
