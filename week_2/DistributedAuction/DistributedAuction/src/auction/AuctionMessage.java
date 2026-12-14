package auction;

import java.io.Serializable;

/**
 * Serializable RMI message. Every request, reply and broadcast carries the
 * sender's process ID and Lamport timestamp.
 *
 * lastServerTs = largest server timestamp the sending bidder has seen so far.
 * The server uses it to decide whether one bid could causally depend on
 * another (all inter-bidder communication goes through the server).
 */
public class AuctionMessage implements Serializable {
    private static final long serialVersionUID = 1L;

    public static final String ACCEPTED = "ACCEPTED";
    public static final String REJECTED = "REJECTED";

    private final String processId;
    private final long timestamp;
    private final String type;
    private final String status;
    private final String bidderId;
    private final String bidderName;
    private final long amount;
    private final String item;
    private final long highestAmount;
    private final String highestBidder;
    private final String text;
    private final boolean auctionClosed;
    private final long lastServerTs;

    private AuctionMessage(Builder b) {
        processId = b.processId; timestamp = b.timestamp; type = b.type; status = b.status;
        bidderId = b.bidderId; bidderName = b.bidderName; amount = b.amount; item = b.item;
        highestAmount = b.highestAmount; highestBidder = b.highestBidder; text = b.text;
        auctionClosed = b.auctionClosed; lastServerTs = b.lastServerTs;
    }

    public static Builder builder(String processId, long timestamp, String type) {
        return new Builder(processId, timestamp, type);
    }

    public String getProcessId() { return processId; }
    public long getTimestamp() { return timestamp; }
    public String getType() { return type; }
    public String getStatus() { return status; }
    public boolean isAccepted() { return ACCEPTED.equals(status); }
    public String getBidderId() { return bidderId; }
    public String getBidderName() { return bidderName; }
    public long getAmount() { return amount; }
    public String getItem() { return item; }
    public long getHighestAmount() { return highestAmount; }
    public String getHighestBidder() { return highestBidder; }
    public String getText() { return text; }
    public boolean isAuctionClosed() { return auctionClosed; }
    public long getLastServerTs() { return lastServerTs; }

    public static final class Builder {
        private final String processId, type;
        private final long timestamp;
        private String status = ACCEPTED, bidderId, bidderName, item, highestBidder, text;
        private long amount, highestAmount, lastServerTs;
        private boolean auctionClosed;

        private Builder(String processId, long timestamp, String type) {
            this.processId = processId; this.timestamp = timestamp; this.type = type;
        }
        public Builder status(String v) { status = v; return this; }
        public Builder bidderId(String v) { bidderId = v; return this; }
        public Builder bidderName(String v) { bidderName = v; return this; }
        public Builder amount(long v) { amount = v; return this; }
        public Builder item(String v) { item = v; return this; }
        public Builder highest(String bidder, long amount) { highestBidder = bidder; highestAmount = amount; return this; }
        public Builder text(String v) { text = v; return this; }
        public Builder closed(boolean v) { auctionClosed = v; return this; }
        public Builder lastServerTs(long v) { lastServerTs = v; return this; }
        public AuctionMessage build() { return new AuctionMessage(this); }
    }
}
