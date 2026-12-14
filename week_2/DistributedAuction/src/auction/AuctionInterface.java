package auction;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Remote interface of the auction server. Every method carries the caller's
 * process ID and Lamport timestamp (explicitly or inside an AuctionMessage);
 * every reply is an AuctionMessage stamped with the server's Lamport timestamp.
 */
public interface AuctionInterface extends Remote {

    /** Join the auction; the callback stub is used for bid-update broadcasts. */
    AuctionMessage registerBidder(String bidderName, String clientProcessId,
                                  long clientTimestamp, BidderCallback callback) throws RemoteException;

    /** Submit a bid (message carries amount, submit timestamp and lastServerTs). */
    AuctionMessage submitBid(AuctionMessage bid) throws RemoteException;

    AuctionMessage getStatus(String clientProcessId, long clientTimestamp) throws RemoteException;

    /** Bid history: arrival order, deterministic order, causal/concurrent analysis, ranking. */
    AuctionMessage getBidHistory(String clientProcessId, long clientTimestamp) throws RemoteException;

    /** Server event log in deterministic total order (timestamp, process ID). */
    AuctionMessage getEventLog(String clientProcessId, long clientTimestamp) throws RemoteException;

    AuctionMessage leaveAuction(String bidderId, String clientProcessId,
                                long clientTimestamp) throws RemoteException;
}
