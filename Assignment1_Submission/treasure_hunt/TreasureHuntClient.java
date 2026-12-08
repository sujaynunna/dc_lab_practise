import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.util.Scanner;

public class TreasureHuntClient {

    private static volatile boolean inMission = true;

    public static void main(String[] args) {
        try {
            String host = (args.length > 0) ? args[0] : "localhost";
            Registry registry = LocateRegistry.getRegistry(host, 1099);
            final TreasureHuntService service =
                    (TreasureHuntService) registry.lookup("TreasureHuntService");

            Scanner sc = new Scanner(System.in);
            System.out.print("Enter your name: ");
            String name = sc.nextLine().trim();

            final int me = service.join(name);
            if (me == 0) {
                System.out.println("The mission is over or the grid is full.");
                return;
            }
            System.out.println("You are Explorer " + me
                    + ". Find all the treasures together before your energy runs out!");

            // Heartbeat thread: tells the server this client is still alive.
            // If this process is killed, the heartbeat stops and the server removes the explorer.
            Thread heartbeat = new Thread(() -> {
                while (inMission) {
                    try {
                        if (!service.heartbeat(me)) {
                            inMission = false;
                            break;
                        }
                        Thread.sleep(2000);
                    } catch (Exception e) {
                        System.out.println("\nLost connection to the server.");
                        inMission = false;
                        break;
                    }
                }
            });
            heartbeat.setDaemon(true);
            heartbeat.start();

            while (true) {
                boolean over = service.getGameState().equals("FINISHED");

                String messages = service.getMessages(me);
                if (!messages.equals("(no new messages)"))
                    System.out.println("\nNews:\n" + messages);

                if (over || !inMission) {
                    System.out.println("\n" + service.getMap(me));
                    if (over) {
                        System.out.println("\nMission over.\n" + service.getSummary());
                    } else {
                        System.out.println("\nYou are no longer part of the mission.");
                    }
                    break;
                }

                System.out.println("\n" + service.getMap(me));
                System.out.println(service.getStatus(me));
                System.out.print("Command (w/a/s/d move, c collect, k scan, h share map, "
                        + "t <text> say, q quit): ");
                String line = sc.nextLine().trim();
                if (line.isEmpty()) continue;

                String[] parts = line.split("\\s+", 2);
                String cmd = parts[0].toLowerCase();
                switch (cmd) {
                    case "w": System.out.println(service.move(me, "N")); break;
                    case "s": System.out.println(service.move(me, "S")); break;
                    case "d": System.out.println(service.move(me, "E")); break;
                    case "a": System.out.println(service.move(me, "W")); break;
                    case "c": System.out.println(service.collect(me)); break;
                    case "k": System.out.println(service.scan(me)); break;
                    case "h": System.out.println(service.share(me)); break;
                    case "t":
                        System.out.println(parts.length > 1
                                ? service.say(me, parts[1]) : "Usage: t <message>");
                        break;
                    case "q":
                        service.leave(me);
                        inMission = false;
                        System.out.println("Bye.");
                        return;
                    default:
                        System.out.println("Unknown command.");
                }
            }
            inMission = false;
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
