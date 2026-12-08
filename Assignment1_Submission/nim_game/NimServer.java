package nim_game;

import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

public class NimServer {

    public static class Nim
            extends UnicastRemoteObject
            implements NimService {

        // States of the game (state machine)
        private enum State {
            WAITING_FOR_PLAYERS, IN_PROGRESS, FINISHED
        }

        private final int requiredPlayers;
        private final long timeoutMillis;
        private final int[] piles;
        private final String[] names;     // index 1..N used
        private final boolean[] active;   // false once a player is eliminated
        private int playerCount = 0;
        private int current = 0;          // player whose turn it is
        private int winner = 0;
        private long deadline = 0;        // time by which the current player must move
        private State state = State.WAITING_FOR_PLAYERS;

        public Nim(int requiredPlayers, int timeoutSeconds, int[] initialPiles)
                throws RemoteException {
            super();
            this.requiredPlayers = requiredPlayers;
            this.timeoutMillis = timeoutSeconds * 1000L;
            this.piles = initialPiles.clone();
            this.names = new String[requiredPlayers + 1];
            this.active = new boolean[requiredPlayers + 1];
        }

        // All state-changing methods are synchronized, so validation and update
        // are one atomic action, including the timeout check below.
        @Override
        public synchronized int register(String name) throws RemoteException {
            if (state != State.WAITING_FOR_PLAYERS || playerCount >= requiredPlayers) {
                System.out.println("Registration rejected: " + name);
                return 0;
            }
            playerCount++;
            names[playerCount] = name;
            active[playerCount] = true;
            System.out.println("Player " + playerCount + " registered: " + name);
            if (playerCount == requiredPlayers) {
                state = State.IN_PROGRESS;
                current = 1;
                resetDeadline();
                System.out.println("All players present. State -> IN_PROGRESS. Turn: player 1");
            }
            return playerCount;
        }

        @Override
        public synchronized String makeMove(int player, int pile, int count)
                throws RemoteException {
            System.out.println("Move request: player=" + player
                    + " pile=" + pile + " count=" + count);

            // Apply an expired deadline first, so a late move is never accepted
            // in the gap before the timer thread's next check.
            checkTimeout();

            if (player < 1 || player > requiredPlayers || names[player] == null)
                return reject("Unknown player.");
            if (state == State.WAITING_FOR_PLAYERS)
                return reject("Waiting for more players.");
            if (state == State.FINISHED)
                return reject("The game is already over.");
            if (!active[player])
                return reject("You were eliminated (did not respond in time).");
            if (player != current)
                return reject("Not your turn.");
            if (pile < 0 || pile >= piles.length)
                return reject("No such pile.");
            if (count < 1)
                return reject("You must remove at least one object.");
            if (count > piles[pile])
                return reject("Pile " + (pile + 1) + " only has " + piles[pile] + " objects.");

            // Valid move: update the pile
            piles[pile] -= count;

            if (totalObjects() == 0) {
                winner = player;           // removed the last object
                state = State.FINISHED;
                System.out.println("Player " + player + " removed the last object. State -> FINISHED");
            } else {
                advanceTurn();
            }
            return "OK: move accepted.";
        }

        // Called periodically by the server's timer thread.
        public synchronized void checkTimeout() {
            if (state != State.IN_PROGRESS) return;
            if (System.currentTimeMillis() < deadline) return;

            System.out.println("Player " + current + " timed out and is eliminated.");
            active[current] = false;

            if (activeCount() == 1) {
                for (int i = 1; i <= requiredPlayers; i++)
                    if (active[i]) winner = i;
                state = State.FINISHED;
                System.out.println("Only player " + winner + " remains. State -> FINISHED");
            } else {
                advanceTurn();
            }
        }

        @Override
        public synchronized String getBoard() throws RemoteException {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < piles.length; i++) {
                sb.append("Pile ").append(i + 1).append(": ");
                for (int j = 0; j < piles[i]; j++) sb.append("* ");
                sb.append("(").append(piles[i]).append(")\n");
            }
            return sb.toString();
        }

        @Override
        public synchronized String getGameState() throws RemoteException {
            return state.name();
        }

        @Override
        public synchronized int getCurrentPlayer() throws RemoteException {
            return (state == State.IN_PROGRESS) ? current : 0;
        }

        @Override
        public synchronized int getWinner() throws RemoteException {
            return winner;
        }

        @Override
        public synchronized boolean isActive(int player) throws RemoteException {
            return player >= 1 && player <= requiredPlayers && active[player];
        }

        @Override
        public synchronized String getPlayerName(int player) throws RemoteException {
            if (player < 1 || player > requiredPlayers || names[player] == null) return "";
            return names[player];
        }

        // ---------- helpers ----------
        private String reject(String reason) {
            System.out.println("Rejected: " + reason);
            return "ERROR: " + reason;
        }

        private int totalObjects() {
            int sum = 0;
            for (int p : piles) sum += p;
            return sum;
        }

        private int activeCount() {
            int c = 0;
            for (int i = 1; i <= requiredPlayers; i++) if (active[i]) c++;
            return c;
        }

        private void advanceTurn() {
            do {
                current = current % requiredPlayers + 1;
            } while (!active[current]);
            resetDeadline();
            System.out.println("Next turn: player " + current);
        }

        private void resetDeadline() {
            deadline = System.currentTimeMillis() + timeoutMillis;
        }
    }

    // Usage: java nim_game.NimServer [players] [timeoutSeconds] [piles]
    // Example: java nim_game.NimServer 3 30 3,4,5
    public static void main(String[] args) {
        try {
            int players = (args.length > 0) ? Integer.parseInt(args[0]) : 2;
            int timeout = (args.length > 1) ? Integer.parseInt(args[1]) : 30;
            String pileText = (args.length > 2) ? args[2] : "3,4,5";

            String[] parts = pileText.split(",");
            int[] piles = new int[parts.length];
            for (int i = 0; i < parts.length; i++)
                piles[i] = Integer.parseInt(parts[i].trim());

            // A game needs an opponent, a positive time limit and non-empty piles.
            if (players < 2)
                throw new IllegalArgumentException("players must be at least 2");
            if (timeout < 1)
                throw new IllegalArgumentException("timeoutSeconds must be at least 1");
            for (int p : piles)
                if (p < 1)
                    throw new IllegalArgumentException("every pile needs at least 1 object");

            final Nim service = new Nim(players, timeout, piles);

            // Start the registry on port 1099.
            Registry registry = LocateRegistry.createRegistry(1099);

            // Publish the remote object under this name.
            registry.rebind("NimService", service);

            // Background thread that eliminates players who do not respond in time.
            Thread timer = new Thread(() -> {
                while (true) {
                    service.checkTimeout();
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
            timer.setDaemon(true);
            timer.start();

            System.out.println("Nim server is ready. Players=" + players
                    + ", timeout=" + timeout + "s, piles=" + pileText);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
