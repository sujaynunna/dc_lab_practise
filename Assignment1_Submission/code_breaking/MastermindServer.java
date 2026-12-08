package code_breaking;

import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class MastermindServer {

    public static class Mastermind
            extends UnicastRemoteObject
            implements MastermindService {

        // States of the game (state machine)
        private enum State {
            WAITING_FOR_NODES, IN_PROGRESS, FINISHED
        }

        private static final int CODE_LENGTH = 4;

        private final int nodeCount;
        private final int maxAttempts;
        private final long nodeTimeoutMillis;
        private final int[] secret = new int[CODE_LENGTH];
        private final NodeService[] nodes;   // index 1..nodeCount
        private final boolean[] ready;       // node has received its portion
        private final List<String> playerNames = new ArrayList<>();
        private final List<String> history = new ArrayList<>();
        private final ExecutorService pool;

        private int attempts = 0;
        private String winnerName = "";
        private State state = State.WAITING_FOR_NODES;

        public Mastermind(int nodeCount, int maxAttempts, int nodeTimeoutSeconds,
                          String fixedSecret) throws RemoteException {
            super();
            this.nodeCount = nodeCount;
            this.maxAttempts = maxAttempts;
            this.nodeTimeoutMillis = nodeTimeoutSeconds * 1000L;
            this.nodes = new NodeService[nodeCount + 1];
            this.ready = new boolean[nodeCount + 1];
            this.pool = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                return t;
            });

            Random rnd = new Random();
            for (int i = 0; i < CODE_LENGTH; i++) {
                secret[i] = (fixedSecret != null)
                        ? fixedSecret.charAt(i) - '0'
                        : rnd.nextInt(10);
            }
        }

        // ---------------- players ----------------

        @Override
        public synchronized int register(String name) throws RemoteException {
            if (state == State.FINISHED) {
                System.out.println("Registration rejected (game over): " + name);
                return 0;
            }
            playerNames.add(name);
            int id = playerNames.size();
            System.out.println("Player " + id + " registered: " + name);
            return id;
        }

        @Override
        public String submitGuess(int player, String guess) throws RemoteException {
            System.out.println("Guess request: player=" + player + " guess=" + guess);

            // ---- Step 1: validate (short synchronized section) ----
            NodeService[] snapshot;
            String playerName;
            synchronized (this) {
                if (player < 1 || player > playerNames.size())
                    return reject("Unknown player.");
                if (state == State.WAITING_FOR_NODES)
                    return reject("Computational nodes are not all connected yet.");
                if (state == State.FINISHED)
                    return reject("The game is already over.");
                if (guess == null || !guess.matches("\\d{" + CODE_LENGTH + "}"))
                    return reject("A guess must be exactly " + CODE_LENGTH + " digits.");
                for (int n = 1; n <= nodeCount; n++)
                    if (!ready[n] || nodes[n] == null)
                        return reject("Node " + n + " is not available.");
                snapshot = nodes.clone();
                playerName = playerNames.get(player - 1);
            }

            // ---- Step 2: distribute the evaluation to all nodes in parallel ----
            final int[] g = new int[CODE_LENGTH];
            for (int i = 0; i < CODE_LENGTH; i++) g[i] = guess.charAt(i) - '0';

            List<Future<PartialResult>> futures = new ArrayList<>();
            for (int n = 1; n <= nodeCount; n++) {
                final NodeService node = snapshot[n];
                futures.add(pool.submit(() -> node.evaluate(g)));
            }

            long end = System.currentTimeMillis() + nodeTimeoutMillis;
            List<PartialResult> results = new ArrayList<>();
            List<Integer> failed = new ArrayList<>();
            for (int i = 0; i < futures.size(); i++) {
                long wait = Math.max(1, end - System.currentTimeMillis());
                try {
                    results.add(futures.get(i).get(wait, TimeUnit.MILLISECONDS));
                } catch (Exception e) {
                    failed.add(i + 1);
                    futures.get(i).cancel(true);
                }
            }

            if (!failed.isEmpty()) {
                System.out.println("Incomplete evaluation. Failed nodes: " + failed);
                return reject("Incomplete evaluation - node(s) " + failed
                        + " did not respond. The guess was not counted; try again.");
            }

            // ---- Step 3: aggregate the partial results ----
            int exact = 0;
            int[] secretUnmatched = new int[10];
            int[] guessUnmatched = new int[10];
            for (PartialResult r : results) {
                exact += r.exact;
                for (int d = 0; d < 10; d++) {
                    secretUnmatched[d] += r.secretUnmatched[d];
                    guessUnmatched[d] += r.guessUnmatched[d];
                }
            }
            int misplaced = 0;
            for (int d = 0; d < 10; d++)
                misplaced += Math.min(secretUnmatched[d], guessUnmatched[d]);

            // ---- Step 4: record the result (atomic) ----
            synchronized (this) {
                if (state != State.IN_PROGRESS)
                    return reject("The game ended while your guess was being evaluated.");

                attempts++;
                history.add("#" + attempts + "  " + playerName + "  " + guess
                        + "  ->  " + exact + " in place, " + misplaced + " misplaced");
                System.out.println("Guess #" + attempts + " " + guess
                        + " -> exact=" + exact + ", misplaced=" + misplaced);

                if (exact == CODE_LENGTH) {
                    winnerName = playerName;
                    state = State.FINISHED;
                    System.out.println("Code cracked by " + playerName + ". State -> FINISHED");
                    return "WIN: " + guess + " is the secret code!";
                }
                String feedback = "OK: " + exact + " correct position(s), "
                        + misplaced + " correct digit(s) in the wrong position.";
                if (attempts >= maxAttempts) {
                    state = State.FINISHED;
                    System.out.println("Attempts exhausted. State -> FINISHED");
                    feedback += " No attempts left - game over.";
                }
                return feedback;
            }
        }

        @Override
        public synchronized String getHistory() throws RemoteException {
            if (history.isEmpty()) return "(no guesses yet)";
            return String.join("\n", history);
        }

        @Override
        public synchronized int getAttemptsLeft() throws RemoteException {
            return maxAttempts - attempts;
        }

        @Override
        public synchronized String getGameState() throws RemoteException {
            return state.name();
        }

        @Override
        public synchronized String getSummary() throws RemoteException {
            if (state != State.FINISHED) return "";
            String code = "" + secret[0] + secret[1] + secret[2] + secret[3];
            if (!winnerName.isEmpty())
                return "Winner: " + winnerName + ". Secret code: " + code
                        + ". Attempts used: " + attempts + ".";
            return "Nobody cracked the code. Secret code was: " + code + ".";
        }

        // ---------------- nodes ----------------

        @Override
        public void registerNode(int nodeId, NodeService node) throws RemoteException {
            if (nodeId < 1 || nodeId > nodeCount)
                throw new RemoteException("Invalid node id " + nodeId
                        + " (expected 1.." + nodeCount + ")");

            synchronized (this) {
                nodes[nodeId] = node;
                ready[nodeId] = false;
            }

            // Node p handles positions p-1, p-1+nodeCount, ... (round-robin)
            List<Integer> pos = new ArrayList<>();
            for (int p = 0; p < CODE_LENGTH; p++)
                if (p % nodeCount == nodeId - 1) pos.add(p);
            int[] positions = new int[pos.size()];
            int[] digits = new int[pos.size()];
            for (int i = 0; i < positions.length; i++) {
                positions[i] = pos.get(i);
                digits[i] = secret[positions[i]];
            }

            // Remote call made outside the lock so a slow node cannot block the game
            try {
                node.assignPortion(positions, digits);
            } catch (RemoteException e) {
                synchronized (this) { nodes[nodeId] = null; }
                throw e;
            }

            synchronized (this) {
                ready[nodeId] = true;
                System.out.println("Node " + nodeId + " registered (positions " + pos + ")");
                if (state == State.WAITING_FOR_NODES && allReady()) {
                    state = State.IN_PROGRESS;
                    System.out.println("All nodes ready. State -> IN_PROGRESS");
                }
            }
        }

        // ---------------- helpers ----------------

        private boolean allReady() {
            for (int n = 1; n <= nodeCount; n++)
                if (!ready[n]) return false;
            return true;
        }

        private String reject(String reason) {
            System.out.println("Rejected: " + reason);
            return "ERROR: " + reason;
        }
    }

    // Usage: java code_breaking.MastermindServer [nodes] [maxAttempts] [nodeTimeoutSeconds] [secret]
    // Example: java code_breaking.MastermindServer 2 10 5
    public static void main(String[] args) {
        try {
            int nodes = (args.length > 0) ? Integer.parseInt(args[0]) : 2;
            int maxAttempts = (args.length > 1) ? Integer.parseInt(args[1]) : 10;
            int timeout = (args.length > 2) ? Integer.parseInt(args[2]) : 5;
            String secret = (args.length > 3) ? args[3] : null;

            if (nodes < 1 || nodes > 4)
                throw new IllegalArgumentException("nodes must be between 1 and 4");
            if (maxAttempts < 1 || timeout < 1)
                throw new IllegalArgumentException("maxAttempts and nodeTimeoutSeconds must be at least 1");
            if (secret != null && !secret.matches("\\d{4}"))
                throw new IllegalArgumentException("secret must be exactly 4 digits");

            Mastermind service = new Mastermind(nodes, maxAttempts, timeout, secret);

            // Start the registry on port 1099.
            Registry registry = LocateRegistry.createRegistry(1099);

            // Publish the remote object under this name.
            registry.rebind("MastermindService", service);

            System.out.println("Mastermind server is ready. Waiting for " + nodes
                    + " node(s). Max attempts=" + maxAttempts
                    + ", node timeout=" + timeout + "s");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
