import java.rmi.RemoteException;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class TreasureHuntServer {

    public static class Hunt
            extends UnicastRemoteObject
            implements TreasureHuntService {

        private enum State { IN_PROGRESS, FINISHED }

        // Grid symbols: '.' empty, '#' obstacle, 'T' treasure, 'X' trap, 'S' supply
        private static final int TRAP_DAMAGE = 5;
        private static final int SUPPLY_BOOST = 8;

        private static class Explorer {
            final int id;
            final String name;
            final int[][] known;     // 0 unknown, 1 seen, 2 seen incl. hidden traps
            int row, col;
            int energy;
            int treasures = 0;
            boolean active = true;
            String status = "ACTIVE";
            long lastSeen = System.currentTimeMillis();
            int readIdx = 0;

            Explorer(int id, String name, int size, int energy) {
                this.id = id;
                this.name = name;
                this.energy = energy;
                this.known = new int[size][size];
            }
        }

        private final int size;
        private final int maxEnergy;
        private final long timeoutMillis;
        private final char[][] grid;
        private final int[][] occupant;           // 0 = free, otherwise explorer id
        private final int[][] shared;             // knowledge shared by all explorers
        private final List<int[]> reachable = new ArrayList<>();  // BFS order from (0,0)
        private final Map<Integer, Explorer> explorers = new LinkedHashMap<>();
        private final List<String> log = new ArrayList<>();

        private int totalTreasures = 0;
        private int collected = 0;
        private int nextId = 0;
        private String endReason = "";
        private State state = State.IN_PROGRESS;

        public Hunt(int size, int treasures, int maxEnergy, int timeoutSeconds, long seed)
                throws RemoteException {
            super();
            this.size = size;
            this.maxEnergy = maxEnergy;
            this.timeoutMillis = timeoutSeconds * 1000L;
            this.grid = new char[size][size];
            this.occupant = new int[size][size];
            this.shared = new int[size][size];

            Random rnd = (seed >= 0) ? new Random(seed) : new Random();
            for (int r = 0; r < size; r++)
                for (int c = 0; c < size; c++)
                    grid[r][c] = '.';

            // obstacles (~12% of the grid); the start corner stays free
            int obstacles = size * size * 12 / 100;
            for (int k = 0; k < obstacles; k++) {
                int r = rnd.nextInt(size), c = rnd.nextInt(size);
                if (r == 0 && c == 0) continue;
                grid[r][c] = '#';
            }

            // find the cells reachable from (0,0) so nothing is placed in a closed-off area
            boolean[][] seen = new boolean[size][size];
            ArrayDeque<int[]> queue = new ArrayDeque<>();
            queue.add(new int[]{0, 0});
            seen[0][0] = true;
            int[] dr = {-1, 1, 0, 0};
            int[] dc = {0, 0, 1, -1};
            while (!queue.isEmpty()) {
                int[] cur = queue.poll();
                reachable.add(cur);
                for (int d = 0; d < 4; d++) {
                    int nr = cur[0] + dr[d], nc = cur[1] + dc[d];
                    if (nr < 0 || nc < 0 || nr >= size || nc >= size) continue;
                    if (seen[nr][nc] || grid[nr][nc] == '#') continue;
                    seen[nr][nc] = true;
                    queue.add(new int[]{nr, nc});
                }
            }

            List<int[]> candidates = new ArrayList<>(reachable);
            candidates.remove(0);                       // keep the start cell free
            Collections.shuffle(candidates, rnd);
            int idx = 0;
            int wantTreasures = Math.min(treasures, candidates.size());
            for (int i = 0; i < wantTreasures && idx < candidates.size(); i++) {
                int[] cell = candidates.get(idx++);
                grid[cell[0]][cell[1]] = 'T';
                totalTreasures++;
            }
            for (int i = 0; i < Math.max(1, size / 2) && idx < candidates.size(); i++) {
                int[] cell = candidates.get(idx++);
                grid[cell[0]][cell[1]] = 'X';
            }
            for (int i = 0; i < Math.max(1, size / 3) && idx < candidates.size(); i++) {
                int[] cell = candidates.get(idx++);
                grid[cell[0]][cell[1]] = 'S';
            }

            // Background thread that removes explorers whose client disappeared.
            ScheduledExecutorService reaper = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r);
                t.setDaemon(true);
                return t;
            });
            reaper.scheduleAtFixedRate(this::reapDisconnected, 1, 1, TimeUnit.SECONDS);
        }

        // ---------------- joining / leaving ----------------

        @Override
        public synchronized int join(String name) throws RemoteException {
            if (state == State.FINISHED) {
                System.out.println("Join rejected (mission over): " + name);
                return 0;
            }
            int[] spawn = null;
            for (int[] cell : reachable) {
                if (grid[cell[0]][cell[1]] == '.' && occupant[cell[0]][cell[1]] == 0) {
                    spawn = cell;
                    break;
                }
            }
            if (spawn == null) return 0;

            int id = ++nextId;
            Explorer e = new Explorer(id, name, size, maxEnergy);
            e.row = spawn[0];
            e.col = spawn[1];
            e.readIdx = log.size();
            occupant[e.row][e.col] = id;
            reveal(e, 1, false);
            explorers.put(id, e);
            broadcast(name + " (explorer " + id + ") joined at (" + e.row + "," + e.col + ")");
            return id;
        }

        @Override
        public synchronized void leave(int id) throws RemoteException {
            Explorer e = explorers.get(id);
            if (e != null && e.active) eliminate(e, "LEFT");
        }

        @Override
        public synchronized boolean heartbeat(int id) throws RemoteException {
            Explorer e = explorers.get(id);
            if (e == null || !e.active) return false;
            e.lastSeen = System.currentTimeMillis();
            return true;
        }

        // Called every second by the reaper thread.
        private synchronized void reapDisconnected() {
            if (state == State.FINISHED) return;
            long now = System.currentTimeMillis();
            for (Explorer e : explorers.values()) {
                if (e.active && now - e.lastSeen > timeoutMillis)
                    eliminate(e, "DISCONNECTED");
            }
        }

        // ---------------- actions ----------------

        @Override
        public synchronized String move(int id, String direction) throws RemoteException {
            String err = validate(id);
            if (err != null) return err;
            Explorer e = explorers.get(id);

            int dr = 0, dc = 0;
            switch (direction == null ? "" : direction.toUpperCase()) {
                case "N": dr = -1; break;
                case "S": dr = 1; break;
                case "E": dc = 1; break;
                case "W": dc = -1; break;
                default: return reject("Direction must be N, S, E or W.");
            }
            int nr = e.row + dr, nc = e.col + dc;
            if (nr < 0 || nc < 0 || nr >= size || nc >= size)
                return reject("Cannot move outside the grid.");
            if (grid[nr][nc] == '#')
                return reject("An obstacle blocks the way.");
            if (occupant[nr][nc] != 0)
                return reject("Cell (" + nr + "," + nc + ") is occupied by "
                        + explorers.get(occupant[nr][nc]).name + ".");

            // validation and update happen in one synchronized step, so two explorers
            // can never end up in the same cell
            occupant[e.row][e.col] = 0;
            e.row = nr;
            e.col = nc;
            occupant[nr][nc] = id;
            e.energy--;
            reveal(e, 1, false);

            StringBuilder msg = new StringBuilder("OK: moved to (" + nr + "," + nc + ").");
            char cell = grid[nr][nc];
            if (cell == 'X') {
                e.energy -= TRAP_DAMAGE;
                e.known[nr][nc] = 2;
                shared[nr][nc] = 2;
                msg.append(" TRAP! You lose ").append(TRAP_DAMAGE).append(" energy.");
                broadcast(e.name + " triggered a trap at (" + nr + "," + nc + ") - avoid it!");
            } else if (cell == 'T') {
                msg.append(" Treasure found here! Use 'c' to collect it.");
                broadcast(e.name + " found a treasure at (" + nr + "," + nc + ")");
            } else if (cell == 'S') {
                grid[nr][nc] = '.';
                e.energy = Math.min(maxEnergy, e.energy + SUPPLY_BOOST);
                msg.append(" Supply cache! Energy restored.");
                broadcast(e.name + " used the supply cache at (" + nr + "," + nc + ")");
            }

            if (e.energy <= 0) {
                msg.append(" You ran out of energy and are out of the mission.");
                eliminate(e, "EXHAUSTED");
                if (activeCount() == 0) finish("All explorers ran out of energy. Mission failed.");
            }
            return msg.toString();
        }

        @Override
        public synchronized String collect(int id) throws RemoteException {
            String err = validate(id);
            if (err != null) return err;
            Explorer e = explorers.get(id);
            if (grid[e.row][e.col] != 'T')
                return reject("There is no treasure in this cell.");

            grid[e.row][e.col] = '.';
            e.treasures++;
            collected++;
            broadcast(e.name + " collected a treasure at (" + e.row + "," + e.col + "). Team: "
                    + collected + "/" + totalTreasures);
            if (collected >= totalTreasures) {
                finish("All treasures recovered. Mission complete!");
                return "MISSION COMPLETE: you collected the last treasure!";
            }
            return "OK: treasure collected. Team progress " + collected + "/" + totalTreasures + ".";
        }

        @Override
        public synchronized String scan(int id) throws RemoteException {
            String err = validate(id);
            if (err != null) return err;
            Explorer e = explorers.get(id);
            if (e.energy <= 1)
                return reject("Not enough energy to scan (a scan costs 1 energy).");

            e.energy--;
            reveal(e, 2, true);
            int t = 0, x = 0, s = 0;
            for (int r = Math.max(0, e.row - 2); r <= Math.min(size - 1, e.row + 2); r++) {
                for (int c = Math.max(0, e.col - 2); c <= Math.min(size - 1, e.col + 2); c++) {
                    if (grid[r][c] == 'T') t++;
                    else if (grid[r][c] == 'X') x++;
                    else if (grid[r][c] == 'S') s++;
                }
            }
            return "OK: scan found " + t + " treasure(s), " + x + " trap(s), "
                    + s + " supply cache(s) within 2 cells.";
        }

        @Override
        public synchronized String share(int id) throws RemoteException {
            String err = validate(id);
            if (err != null) return err;
            Explorer e = explorers.get(id);
            int added = 0;
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    if (e.known[r][c] > shared[r][c]) {
                        shared[r][c] = e.known[r][c];
                        added++;
                    }
                }
            }
            broadcast(e.name + " shared discoveries (" + added + " new cells)");
            return "OK: shared " + added + " new cell(s) with the team.";
        }

        @Override
        public synchronized String say(int id, String text) throws RemoteException {
            String err = validate(id);
            if (err != null) return err;
            if (text == null || text.trim().isEmpty())
                return reject("Message is empty.");
            String t = text.trim();
            if (t.length() > 120) t = t.substring(0, 120);
            broadcast(explorers.get(id).name + " says: " + t);
            return "OK: message sent.";
        }

        // ---------------- information ----------------

        @Override
        public synchronized String getMap(int id) throws RemoteException {
            Explorer e = explorers.get(id);
            if (e == null) return "ERROR: Unknown explorer.";
            touch(e);
            boolean revealAll = (state == State.FINISHED);

            StringBuilder sb = new StringBuilder("    ");
            for (int c = 0; c < size; c++) sb.append(c % 10).append(' ');
            sb.append('\n');
            for (int r = 0; r < size; r++) {
                sb.append(String.format("%2d  ", r));
                for (int c = 0; c < size; c++) {
                    sb.append(symbolAt(e, r, c, revealAll)).append(' ');
                }
                sb.append('\n');
            }
            sb.append("@ you, 1-9 other explorers, # obstacle, T treasure, X trap, S supply, ? unknown");
            if (revealAll) sb.append("  (final map - everything revealed)");
            return sb.toString();
        }

        @Override
        public synchronized String getStatus(int id) throws RemoteException {
            Explorer e = explorers.get(id);
            if (e == null) return "ERROR: Unknown explorer.";
            touch(e);
            return e.name + " | position (" + e.row + "," + e.col + ") | energy "
                    + Math.max(0, e.energy) + "/" + maxEnergy
                    + " | treasures carried " + e.treasures
                    + " | team " + collected + "/" + totalTreasures
                    + " | active explorers " + activeCount()
                    + " | status " + e.status;
        }

        @Override
        public synchronized String getMessages(int id) throws RemoteException {
            Explorer e = explorers.get(id);
            if (e == null) return "ERROR: Unknown explorer.";
            touch(e);
            if (e.readIdx >= log.size()) return "(no new messages)";
            StringBuilder sb = new StringBuilder();
            for (int i = e.readIdx; i < log.size(); i++)
                sb.append("  * ").append(log.get(i)).append('\n');
            e.readIdx = log.size();
            return sb.toString().trim();
        }

        @Override
        public synchronized String getGameState() throws RemoteException {
            return state.name();
        }

        @Override
        public synchronized String getSummary() throws RemoteException {
            if (state != State.FINISHED) return "";
            StringBuilder sb = new StringBuilder(endReason);
            sb.append("\nTreasures recovered: ").append(collected).append("/").append(totalTreasures);
            sb.append("\nScoreboard:");
            for (Explorer e : explorers.values())
                sb.append("\n  ").append(e.name).append(" - ").append(e.treasures)
                        .append(" treasure(s), ").append(e.status);
            return sb.toString();
        }

        // ---------------- helpers (always called with the lock held) ----------------

        // Common checks for every state-changing action. Returns an error text or null.
        private String validate(int id) {
            Explorer e = explorers.get(id);
            if (e == null) return reject("Unknown explorer.");
            if (!e.active) return reject("You are no longer in the mission (" + e.status + ").");
            if (state == State.FINISHED) return reject("The mission is already over.");
            touch(e);
            return null;
        }

        private void touch(Explorer e) {
            if (e.active) e.lastSeen = System.currentTimeMillis();
        }

        private void reveal(Explorer e, int radius, boolean detectTraps) {
            int level = detectTraps ? 2 : 1;
            for (int r = Math.max(0, e.row - radius); r <= Math.min(size - 1, e.row + radius); r++)
                for (int c = Math.max(0, e.col - radius); c <= Math.min(size - 1, e.col + radius); c++)
                    if (e.known[r][c] < level) e.known[r][c] = level;
        }

        private char symbolAt(Explorer viewer, int r, int c, boolean revealAll) {
            if (occupant[r][c] == viewer.id) return '@';
            int level = Math.max(viewer.known[r][c], shared[r][c]);
            if (!revealAll && level == 0) return '?';
            if (occupant[r][c] != 0)
                return Character.toUpperCase(Character.forDigit(occupant[r][c] % 36, 36));
            char ch = grid[r][c];
            if (ch == 'X' && !revealAll && level < 2) ch = '.';   // hidden until scanned/triggered
            return ch;
        }

        private void eliminate(Explorer e, String status) {
            e.active = false;
            e.status = status;
            occupant[e.row][e.col] = 0;      // frees the cell for other explorers
            broadcast(e.name + " is out of the mission (" + status + ")");
        }

        private int activeCount() {
            int n = 0;
            for (Explorer e : explorers.values()) if (e.active) n++;
            return n;
        }

        private void finish(String reason) {
            state = State.FINISHED;
            endReason = reason;
            broadcast("MISSION OVER: " + reason);
            System.out.println("State -> FINISHED");
        }

        private void broadcast(String text) {
            log.add(text);
            System.out.println("[event] " + text);
        }

        private String reject(String reason) {
            System.out.println("Rejected: " + reason);
            return "ERROR: " + reason;
        }
    }

    // Usage: java TreasureHuntServer [gridSize] [treasures] [energy] [timeoutSeconds] [seed]
    // Example: java TreasureHuntServer 8 3 20 10
    public static void main(String[] args) {
        try {
            int size = (args.length > 0) ? Integer.parseInt(args[0]) : 8;
            int treasures = (args.length > 1) ? Integer.parseInt(args[1]) : 3;
            int energy = (args.length > 2) ? Integer.parseInt(args[2]) : 20;
            int timeout = (args.length > 3) ? Integer.parseInt(args[3]) : 10;
            long seed = (args.length > 4) ? Long.parseLong(args[4]) : -1L;

            if (size < 4 || size > 20)
                throw new IllegalArgumentException("gridSize must be between 4 and 20");
            if (treasures < 1)
                throw new IllegalArgumentException("treasures must be at least 1");

            Hunt service = new Hunt(size, treasures, energy, timeout, seed);

            // Start the registry on port 1099.
            Registry registry = LocateRegistry.createRegistry(1099);

            // Publish the remote object under this name.
            registry.rebind("TreasureHuntService", service);

            System.out.println("Treasure hunt server is ready. Grid " + size + "x" + size
                    + ", treasures=" + treasures + ", energy=" + energy
                    + ", disconnect timeout=" + timeout + "s");
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
