package code_breaking;

import java.rmi.Remote;
import java.rmi.RemoteException;

// Implemented by each computational node. A node only knows its own
// portion of the secret code (some positions and the digits at them).
public interface NodeService extends Remote {

    // Called by the aggregation server: which positions this node owns and the secret digits there.
    void assignPortion(int[] positions, int[] digits) throws RemoteException;

    // Evaluates the node's portion of the secret against the full 4-digit guess.
    PartialResult evaluate(int[] guess) throws RemoteException;
}
