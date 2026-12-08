package nim_game;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.Scanner;

public class NimClient {

    public static void main(String[] args) {
        try {
            String host = (args.length > 0) ? args[0] : "localhost";
            Registry registry = LocateRegistry.getRegistry(host, 1099);
            NimService service = (NimService) registry.lookup("NimService");

            Scanner sc = new Scanner(System.in);
            System.out.print("Enter your name: ");
            String name = sc.nextLine().trim();

            int me = service.register(name);
            if (me == 0) {
                System.out.println("Game is full or already started.");
                return;
            }
            System.out.println("You are Player " + me);

            String lastShown = "";
            while (true) {
                String state = service.getGameState();

                if (state.equals("WAITING_FOR_PLAYERS")) {
                    if (!lastShown.equals(state)) {
                        System.out.println("Waiting for other players to join...");
                        lastShown = state;
                    }
                    Thread.sleep(1000);
                    continue;
                }

                if (state.equals("FINISHED")) {
                    System.out.println("\n" + service.getBoard());
                    int winner = service.getWinner();
                    String msg = (winner == me) ? "You win!" : "You lose.";
                    System.out.println("Game over. Winner: Player " + winner
                            + " (" + service.getPlayerName(winner) + "). " + msg);
                    break;
                }

                if (!service.isActive(me)) {
                    System.out.println("You were eliminated for not responding in time.");
                    break;
                }

                int current = service.getCurrentPlayer();

                if (current == me) {
                    System.out.println("\n" + service.getBoard());
                    System.out.print("Your move - enter pile number and objects to remove, e.g. 2 3: ");
                    String line = sc.nextLine().trim();
                    String[] parts = line.split("\\s+");
                    if (parts.length != 2) {
                        System.out.println("Please enter exactly two numbers.");
                        continue;
                    }
                    try {
                        int pile = Integer.parseInt(parts[0]) - 1;
                        int count = Integer.parseInt(parts[1]);
                        System.out.println(service.makeMove(me, pile, count));
                    } catch (NumberFormatException e) {
                        System.out.println("Invalid input. Use numbers like: 2 3");
                    }
                    lastShown = "";
                } else {
                    String key = current + service.getBoard();
                    if (!lastShown.equals(key)) {
                        System.out.println("\n" + service.getBoard());
                        System.out.println("Waiting for Player " + current + " ("
                                + service.getPlayerName(current) + ")...");
                        lastShown = key;
                    }
                    Thread.sleep(500);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
