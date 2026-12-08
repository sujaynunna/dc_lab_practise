package tic_tac_toe;
import java.rmi.Remote;
import java.rmi.RemoteException;

public interface TicTacToeService extends Remote {

    // Registers a player. Returns 1 (X), 2 (O), or 0 if the game is already full.
    int register(String name) throws RemoteException;

    // Attempts a move (row and col are 0-2). Returns "OK: ..." or "ERROR: ...".
    String makeMove(int player, int row, int col) throws RemoteException;

    // Returns the board as printable text.
    String getBoard() throws RemoteException;

    // Returns one of: WAITING_FOR_PLAYERS, X_TURN, O_TURN, X_WON, O_WON, DRAW
    String getGameState() throws RemoteException;

    // Returns the name of the player with the given id (1 or 2), or "" if not registered.
    String getPlayerName(int player) throws RemoteException;
}
