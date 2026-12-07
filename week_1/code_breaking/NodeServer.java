package code_breaking;

import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

public class NodeServer {

    public static class Node
            extends UnicastRemoteObject
            implements NodeService {

        private final int nodeId;
        private final long delayMillis;   // artificial delay, used to test timeouts
        private int[] positions = new int[0];
        private int[] digits = new int[0];

        public Node(int nodeId, long delayMillis) throws RemoteException {
            super();
            this.nodeId = nodeId;
            this.delayMillis = delayMillis;
        }

        @Override
        public synchronized void assignPortion(int[] positions, int[] digits)
                throws RemoteException {
            this.positions = positions.clone();
            this.digits = digits.clone();
            System.out.print("Node " + nodeId + " received portion: positions");
            for (int p : positions) System.out.print(" " + p);
            System.out.println();
        }

        @Override
        public PartialResult evaluate(int[] guess) throws RemoteException {
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            int[] pos;
            int[] dig;
            synchronized (this) {
                pos = positions;
                dig = digits;
            }

            PartialResult result = new PartialResult();
            for (int i = 0; i < pos.length; i++) {
                int g = guess[pos[i]];
                int s = dig[i];
                if (g == s) {
                    result.exact++;
                } else {
                    result.secretUnmatched[s]++;
                    result.guessUnmatched[g]++;
                }
            }
            System.out.println("Node " + nodeId + " evaluated a guess: exact=" + result.exact);
            return result;
        }
    }

    // Usage: java code_breaking.NodeServer <nodeId> [host] [delaySeconds]
    // Example: java code_breaking.NodeServer 1
    public static void main(String[] args) {
        try {
            if (args.length < 1) {
                System.out.println("Usage: java code_breaking.NodeServer <nodeId> [host] [delaySeconds]");
                return;
            }
            int nodeId = Integer.parseInt(args[0]);
            String host = (args.length > 1) ? args[1] : "localhost";
            long delay = (args.length > 2) ? Long.parseLong(args[2]) * 1000L : 0L;

            Registry registry = LocateRegistry.getRegistry(host, 1099);
            MastermindService service =
                    (MastermindService) registry.lookup("MastermindService");

            Node node = new Node(nodeId, delay);
            service.registerNode(nodeId, node);

            System.out.println("Node " + nodeId + " is ready.");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
