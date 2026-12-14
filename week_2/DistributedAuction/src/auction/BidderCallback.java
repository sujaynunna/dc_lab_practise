package auction;

import java.rmi.Remote;
import java.rmi.RemoteException;

/** Remote callback exported by every bidder; the server uses it to broadcast updates. */
public interface BidderCallback extends Remote {
    /** BID_UPDATE or AUCTION_CLOSED broadcast, stamped with the server's Lamport timestamp. */
    void onUpdate(AuctionMessage message) throws RemoteException;
}
