import java.rmi.Remote;
import java.rmi.RemoteException;

// Remote interface implemented by the treasure-hunt server.
// Explorers (clients) call these methods; the server owns the authoritative grid.
public interface TreasureHuntService extends Remote {

    // Joins the mission. Returns the explorer id (1, 2, ...) or 0 if the mission is over / no free cell.
    int join(String name) throws RemoteException;

    // Moves one cell. direction is N, S, E or W. Returns "OK: ...", "MISSION COMPLETE..." or "ERROR: ...".
    String move(int explorer, String direction) throws RemoteException;

    // Picks up the treasure in the explorer's current cell.
    String collect(int explorer) throws RemoteException;

    // Costs 1 energy. Reveals everything within 2 cells, including hidden traps.
    String scan(int explorer) throws RemoteException;

    // Shares everything this explorer has discovered with all other explorers.
    String share(int explorer) throws RemoteException;

    // Sends a text message to all explorers.
    String say(int explorer, String text) throws RemoteException;

    // The map as this explorer knows it (own discoveries + shared ones).
    String getMap(int explorer) throws RemoteException;

    // Position, energy, treasures carried, team progress.
    String getStatus(int explorer) throws RemoteException;

    // New messages / discoveries since the last call.
    String getMessages(int explorer) throws RemoteException;

    // Keeps the explorer "alive". Returns false if the explorer is no longer in the mission.
    boolean heartbeat(int explorer) throws RemoteException;

    // Leaves the mission voluntarily.
    void leave(int explorer) throws RemoteException;

    // IN_PROGRESS or FINISHED
    String getGameState() throws RemoteException;

    // Final result. Empty string until the mission is FINISHED.
    String getSummary() throws RemoteException;
}
