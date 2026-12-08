package tic_tac_toe;
import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

public class TicTacToeServer {

    public static class TicTacToe
            extends UnicastRemoteObject
            implements TicTacToeService {

        // States of the game (state machine)
        private enum State {
            WAITING_FOR_PLAYERS, X_TURN, O_TURN, X_WON, O_WON, DRAW
        }

        private final char[][] board = new char[3][3];
        private final String[] names = new String[3]; // index 1 and 2 used
        private int playerCount = 0;
        private State state = State.WAITING_FOR_PLAYERS;

        public TicTacToe() throws RemoteException {
            super();
            for (int i = 0; i < 3; i++)
                for (int j = 0; j < 3; j++)
                    board[i][j] = ' ';
        }

        // Every state-changing method is synchronized, so validation and update
        // happen as one atomic action even with simultaneous client requests.
        @Override
        public synchronized int register(String name) throws RemoteException {
            if (playerCount >= 2) {
                System.out.println("Registration rejected (game full): " + name);
                return 0;
            }
            playerCount++;
            names[playerCount] = name;
            System.out.println("Player " + playerCount + " registered: " + name
                    + " (" + symbol(playerCount) + ")");
            if (playerCount == 2) {
                state = State.X_TURN;
                System.out.println("Both players present. State -> X_TURN");
            }
            return playerCount;
        }

        @Override
        public synchronized String makeMove(int player, int row, int col)
                throws RemoteException {
            System.out.println("Move request: player=" + player
                    + " row=" + row + " col=" + col);

            if (player < 1 || player > 2)
                return reject("Unknown player.");
            if (state == State.WAITING_FOR_PLAYERS)
                return reject("Waiting for the second player.");
            if (state == State.X_WON || state == State.O_WON || state == State.DRAW)
                return reject("The game is already over.");
            if ((state == State.X_TURN && player != 1)
                    || (state == State.O_TURN && player != 2))
                return reject("Not your turn.");
            if (row < 0 || row > 2 || col < 0 || col > 2)
                return reject("Position out of range.");
            if (board[row][col] != ' ')
                return reject("Cell already occupied.");

            // Valid move: update the board
            board[row][col] = symbol(player);

            // Determine next state
            if (hasWon(symbol(player))) {
                state = (player == 1) ? State.X_WON : State.O_WON;
            } else if (isFull()) {
                state = State.DRAW;
            } else {
                state = (player == 1) ? State.O_TURN : State.X_TURN;
            }
            System.out.println("Move accepted. State -> " + state);
            return "OK: move accepted.";
        }

        @Override
        public synchronized String getBoard() throws RemoteException {
            StringBuilder sb = new StringBuilder();
            sb.append("     1   2   3\n");
            for (int i = 0; i < 3; i++) {
                sb.append("  ").append(i + 1).append("  ");
                for (int j = 0; j < 3; j++) {
                    sb.append(board[i][j]);
                    if (j < 2) sb.append(" | ");
                }
                sb.append("\n");
                if (i < 2) sb.append("    ---+---+---\n");
            }
            return sb.toString();
        }

        @Override
        public synchronized String getGameState() throws RemoteException {
            return state.name();
        }

        @Override
        public synchronized String getPlayerName(int player) throws RemoteException {
            if (player < 1 || player > 2 || names[player] == null) return "";
            return names[player];
        }

        // ---------- helpers ----------
        private String reject(String reason) {
            System.out.println("Rejected: " + reason);
            return "ERROR: " + reason;
        }

        private char symbol(int player) {
            return (player == 1) ? 'X' : 'O';
        }

        private boolean isFull() {
            for (int i = 0; i < 3; i++)
                for (int j = 0; j < 3; j++)
                    if (board[i][j] == ' ') return false;
            return true;
        }

        private boolean hasWon(char c) {
            for (int i = 0; i < 3; i++) {
                if (board[i][0] == c && board[i][1] == c && board[i][2] == c) return true;
                if (board[0][i] == c && board[1][i] == c && board[2][i] == c) return true;
            }
            if (board[0][0] == c && board[1][1] == c && board[2][2] == c) return true;
            if (board[0][2] == c && board[1][1] == c && board[2][0] == c) return true;
            return false;
        }
    }

    public static void main(String[] args) {
        try {
            TicTacToe service = new TicTacToe();

            // Start the registry on port 1099.
            Registry registry = LocateRegistry.createRegistry(1099);

            // Publish the remote object under this name.
            registry.rebind("TicTacToeService", service);

            System.out.println("Tic-Tac-Toe server is ready.");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
