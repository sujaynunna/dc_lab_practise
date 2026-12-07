package nim_game;

import java.rmi.Remote;
import java.rmi.RemoteException;

public interface NimService extends Remote {

    // Registers a player. Returns the player id (1..N), or 0 if the game is full / already started.
    int register(String name) throws RemoteException;

    // Removes 'count' objects from pile 'pile' (pile is 0-based). Returns "OK: ..." or "ERROR: ...".
    String makeMove(int player, int pile, int count) throws RemoteException;

    // Returns the piles as printable text.
    String getBoard() throws RemoteException;

    // Returns one of: WAITING_FOR_PLAYERS, IN_PROGRESS, FINISHED
    String getGameState() throws RemoteException;

    // Returns the id of the player whose turn it is (0 if the game is not in progress).
    int getCurrentPlayer() throws RemoteException;

    // Returns the id of the winner (0 if there is none yet).
    int getWinner() throws RemoteException;

    // Returns false if the player was eliminated (e.g. failed to respond in time).
    boolean isActive(int player) throws RemoteException;

    // Returns the name of the given player, or "" if not registered.
    String getPlayerName(int player) throws RemoteException;
}
