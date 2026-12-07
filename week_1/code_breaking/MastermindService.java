package code_breaking;

import java.rmi.Remote;
import java.rmi.RemoteException;

// Implemented by the aggregation server. Used by players (clients)
// and by computational nodes (to register themselves).
public interface MastermindService extends Remote {

    // ---- used by players ----

    // Registers a player. Returns the player id (1, 2, ...) or 0 if the game is over.
    int register(String name) throws RemoteException;

    // Submits a 4-digit guess such as "1234". Returns "OK: ...", "WIN: ..." or "ERROR: ...".
    String submitGuess(int player, String guess) throws RemoteException;

    // All guesses made so far (by all players) with their feedback.
    String getHistory() throws RemoteException;

    int getAttemptsLeft() throws RemoteException;

    // Returns one of: WAITING_FOR_NODES, IN_PROGRESS, FINISHED
    String getGameState() throws RemoteException;

    // Final result (winner and secret code). Empty string until the game is FINISHED.
    String getSummary() throws RemoteException;

    // ---- used by computational nodes ----

    // A node announces itself; the server then sends it its portion of the secret.
    void registerNode(int nodeId, NodeService node) throws RemoteException;
}
