package code_breaking;

import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.Scanner;

public class MastermindClient {

    public static void main(String[] args) {
        try {
            String host = (args.length > 0) ? args[0] : "localhost";
            Registry registry = LocateRegistry.getRegistry(host, 1099);
            MastermindService service =
                    (MastermindService) registry.lookup("MastermindService");

            Scanner sc = new Scanner(System.in);
            System.out.print("Enter your name: ");
            String name = sc.nextLine().trim();

            int me = service.register(name);
            if (me == 0) {
                System.out.println("The game is already over.");
                return;
            }
            System.out.println("You are Player " + me
                    + ". Work together with the other players to crack the 4-digit code!");

            boolean waitingShown = false;
            while (true) {
                String state = service.getGameState();

                if (state.equals("WAITING_FOR_NODES")) {
                    if (!waitingShown) {
                        System.out.println("Waiting for computational nodes to connect...");
                        waitingShown = true;
                    }
                    Thread.sleep(1000);
                    continue;
                }

                if (state.equals("FINISHED")) {
                    System.out.println("\nAll guesses so far:\n" + service.getHistory());
                    System.out.println("\nGame over. " + service.getSummary());
                    break;
                }

                System.out.println("\nAll guesses so far:\n" + service.getHistory());
                System.out.println("Attempts left: " + service.getAttemptsLeft());
                System.out.print("Enter a 4-digit guess (or q to quit): ");
                String line = sc.nextLine().trim();

                if (line.equalsIgnoreCase("q")) {
                    System.out.println("Bye.");
                    break;
                }
                System.out.println(service.submitGuess(me, line));
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
