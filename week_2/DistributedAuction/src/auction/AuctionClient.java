package auction;

import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

/**
 * One bidder = one distributed process with its OWN Lamport clock and event log.
 * It is also an RMI server (BidderCallback) so the auction server can broadcast to it.
 *
 *   internal : bid decided
 *   send     : every request to the server (tick; value travels in the message)
 *   receive  : every reply AND every broadcast  (C := max(C, Tm) + 1)
 */
public class AuctionClient extends UnicastRemoteObject implements BidderCallback {
    private static final long serialVersionUID = 1L;

    private final String host;
    private final int port;
    private final String name;
    private final String processId;
    private final boolean showText;

    private final transient LamportClock clock = new LamportClock();
    private final transient EventLog log = new EventLog(true);
    private transient AuctionInterface server;
    private String bidderId;

    // state learned from messages (guarded by 'this')
    private long lastServerTs = 0;
    private long knownStateTs = 0;
    private String knownHighestBidder = null;
    private long knownHighestAmount = 0;
    private boolean closed = false;
    private String closedText = null;
    private final List<Long> receivedUpdates = new ArrayList<>();

    public AuctionClient(String host, int port, String name, boolean showText) throws RemoteException {
        super();
        this.host = host;
        this.port = port;
        this.name = name;
        this.processId = "CLIENT-" + name.trim().replaceAll("\\s+", "_");
        this.showText = showText;
    }

    public String getProcessId() { return processId; }
    public String getName() { return name; }
    public String getBidderId() { return bidderId; }
    public EventLog getEventLog() { return log; }

    // ---------- clock helpers ----------
    private long internal(String what) {
        long t = clock.tick();
        log.add(processId, what, t);
        return t;
    }
    private long send(String what) {
        long t = clock.tick();
        log.add(processId, "SEND " + what, t);
        return t;
    }
    private synchronized void receive(AuctionMessage m, String what) {
        long t = clock.receive(m.getTimestamp());
        log.add(processId, "RECV " + what + " from " + m.getProcessId() + " (carried ts=" + m.getTimestamp() + ")", t);
        if (AuctionServer.SERVER_ID.equals(m.getProcessId())) {
            lastServerTs = Math.max(lastServerTs, m.getTimestamp());
            if (m.getTimestamp() > knownStateTs) {
                knownStateTs = m.getTimestamp();
                knownHighestBidder = m.getHighestBidder();
                knownHighestAmount = m.getHighestAmount();
            }
        }
        notifyAll();
    }
    private void say(String s) {
        if (showText) System.out.println("    <" + name + "> " + s);
    }

    // ---------- broadcast callback (called by the server via RMI) ----------
    @Override
    public void onUpdate(AuctionMessage m) throws RemoteException {
        receive(m, m.getType());
        synchronized (this) {
            if ("BID_UPDATE".equals(m.getType())) {
                receivedUpdates.add(m.getHighestAmount());
            } else if ("AUCTION_CLOSED".equals(m.getType())) {
                closed = true;
                closedText = m.getText();
            }
            notifyAll();
        }
        say("[broadcast] " + m.getText());
    }

    // ---------- operations ----------
    public boolean register() throws Exception {
        Registry registry = LocateRegistry.getRegistry(host, port);
        server = (AuctionInterface) registry.lookup(AuctionServer.SERVICE_NAME);
        AuctionMessage r = server.registerBidder(name, processId, send("REGISTER request"), this);
        receive(r, "REGISTER response");
        say(r.getText());
        if (!r.isAccepted()) return false;
        bidderId = r.getBidderId();
        return true;
    }

    /**
     * Builds a bid: internal event (decision) then send event. The message freezes this
     * process's timestamp and the last server timestamp it has seen at send time.
     */
    public AuctionMessage prepareBid(long amount) {
        internal("Bid decided: " + amount);
        long ts = send("BID " + amount);
        long seen;
        synchronized (this) { seen = lastServerTs; }
        return AuctionMessage.builder(processId, ts, "BID").bidderId(bidderId)
                .bidderName(name).amount(amount).lastServerTs(seen).build();
    }

    /** Delivers a prepared bid to the server and handles the reply (receive event). */
    public AuctionMessage submitPrepared(AuctionMessage m) throws Exception {
        AuctionMessage res = server.submitBid(m);
        receive(res, "BID_RESULT");
        say(res.getText());
        return res;
    }

    /** Places a bid: internal event -> send event -> receive event (reply). */
    public AuctionMessage bid(long amount) throws Exception {
        return submitPrepared(prepareBid(amount));
    }

    public String fetchStatus() throws Exception {
        AuctionMessage r = server.getStatus(processId, send("STATUS request"));
        receive(r, "STATUS response");
        return r.getText();
    }

    public String fetchHistory() throws Exception {
        AuctionMessage r = server.getBidHistory(processId, send("HISTORY request"));
        receive(r, "HISTORY response");
        return r.getText();
    }

    public void leave() throws Exception {
        AuctionMessage r = server.leaveAuction(bidderId, processId, send("LEAVE request"));
        receive(r, "LEAVE response");
        say(r.getText());
    }

    public void shutdown() {
        try { UnicastRemoteObject.unexportObject(this, true); } catch (Exception ignored) { }
    }

    // ---------- waiting helpers (monitor based, no polling) ----------
    /** Waits (bounded number of 100 ms waits; no time is used as an event timestamp). */
    public synchronized boolean awaitHighest(String bidder, long amount, int seconds) throws InterruptedException {
        for (int i = 0; i < seconds * 10; i++) {
            if (bidder.equals(knownHighestBidder) && knownHighestAmount == amount) return true;
            wait(100);
        }
        return bidder.equals(knownHighestBidder) && knownHighestAmount == amount;
    }

    public synchronized boolean awaitClosed(int seconds) throws InterruptedException {
        for (int i = 0; i < seconds * 10 && !closed; i++) wait(100);
        return closed;
    }

    public synchronized boolean isClosed() { return closed; }
    public synchronized String getClosedText() { return closedText; }
    public synchronized List<Long> getReceivedUpdates() { return new ArrayList<>(receivedUpdates); }

    // ---------- interactive main ----------
    public static void main(String[] args) {
        Scanner sc = new Scanner(System.in);
        AuctionClient c = null;
        try {
            String host = args.length > 0 ? args[0] : null;
            if (host == null) {
                System.out.print("Enter Auction Server IP/hostname (localhost if same PC): ");
                host = sc.nextLine().trim();
            }
            int port = args.length > 1 ? Integer.parseInt(args[1]) : AuctionServer.DEFAULT_PORT;
            System.out.print("Enter your name: ");
            String name = sc.nextLine().trim();
            c = new AuctionClient(host, port, name, true);
            if (!c.register()) { c.shutdown(); return; }
            System.out.println("Commands: <amount> = place bid | s = status | h = history | q = quit");
            while (!c.isClosed() && sc.hasNextLine()) {
                String line = sc.nextLine().trim();
                if (line.equalsIgnoreCase("q")) break;
                else if (line.equalsIgnoreCase("s")) System.out.println(c.fetchStatus());
                else if (line.equalsIgnoreCase("h")) System.out.println(c.fetchHistory());
                else if (!line.isEmpty()) {
                    try { c.bid(Long.parseLong(line)); }
                    catch (NumberFormatException e) { System.out.println("Enter a whole number, s, h or q."); }
                }
            }
            if (c.isClosed()) System.out.println("Auction closed. " + c.getClosedText());
            else c.leave();
            System.out.println("\nYour event log (process " + c.getProcessId() + "):");
            System.out.print(c.getEventLog().format(false));
        } catch (Exception e) {
            System.err.println("Client error: " + e);
            e.printStackTrace();
        } finally {
            if (c != null) c.shutdown();
        }
    }
}
