package tic_tac_toe;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.Scanner;

public class TicTacToeClient {

    public static void main(String[] args) {
        try {
            String host = (args.length > 0) ? args[0] : "localhost";
            Registry registry = LocateRegistry.getRegistry(host, 1099);
            TicTacToeService service =
                    (TicTacToeService) registry.lookup("TicTacToeService");

            Scanner sc = new Scanner(System.in);
            System.out.print("Enter your name: ");
            String name = sc.nextLine().trim();

            int me = service.register(name);
            if (me == 0) {
                System.out.println("Game is full. Try again later.");
                return;
            }
            String mySymbol = (me == 1) ? "X" : "O";
            System.out.println("You are Player " + me + " (" + mySymbol + ")");

            String lastShown = "";
            while (true) {
                String state = service.getGameState();

                if (state.equals("WAITING_FOR_PLAYERS")) {
                    if (!lastShown.equals(state)) {
                        System.out.println("Waiting for the other player to join...");
                        lastShown = state;
                    }
                    Thread.sleep(1000);
                    continue;
                }

                if (state.equals("X_WON") || state.equals("O_WON") || state.equals("DRAW")) {
                    System.out.println("\n" + service.getBoard());
                    if (state.equals("DRAW")) {
                        System.out.println("Game over: it's a draw.");
                    } else {
                        int winner = state.equals("X_WON") ? 1 : 2;
                        String msg = (winner == me) ? "You win!" : "You lose.";
                        System.out.println("Game over: " + service.getPlayerName(winner)
                                + " (" + (winner == 1 ? "X" : "O") + ") won. " + msg);
                    }
                    break;
                }

                boolean myTurn = (state.equals("X_TURN") && me == 1)
                        || (state.equals("O_TURN") && me == 2);

                if (myTurn) {
                    System.out.println("\n" + service.getBoard());
                    System.out.print("Your move - enter row and column (1-3), e.g. 2 3: ");
                    String line = sc.nextLine().trim();
                    String[] parts = line.split("\\s+");
                    if (parts.length != 2) {
                        System.out.println("Please enter exactly two numbers.");
                        continue;
                    }
                    try {
                        int row = Integer.parseInt(parts[0]) - 1;
                        int col = Integer.parseInt(parts[1]) - 1;
                        String result = service.makeMove(me, row, col);
                        System.out.println(result);
                    } catch (NumberFormatException e) {
                        System.out.println("Invalid input. Use numbers like: 2 3");
                    }
                    lastShown = "";
                } else {
                    if (!lastShown.equals(state)) {
                        System.out.println("\n" + service.getBoard());
                        System.out.println("Waiting for opponent's move...");
                        lastShown = state;
                    }
                    Thread.sleep(500);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
