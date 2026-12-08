import static java.util.Arrays.asList;
import java.util.*;
import java.util.concurrent.TimeUnit;

public class TreasureHuntTests extends TestKit {
    // Arguments: size, treasures, energy, disconnect timeout (s), seed.
    // Seed 4 on a 5x5 grid places three explorers at (0,0), (1,0), (0,1) with (1,1) open.
    private static TreasureHuntService fresh(String energy, String timeout) throws Exception {
        return server("TreasureHuntServer", "TreasureHuntService", "5", "3", energy, timeout, "4");
    }

    private static final String[] DIRS = {"N", "E", "S", "W"};
    private static final int[][] STEP = {{-1,0},{0,1},{1,0},{0,-1}};

    // Depth-first walk of the whole grid, collecting every treasure found.
    private static void explore(TreasureHuntService s, int id, int r, int c, Set<String> seen) throws Exception {
        seen.add(r + "," + c);
        s.collect(id);
        for (int d = 0; d < 4 && !s.getGameState().equals("FINISHED"); d++) {
            int nr = r + STEP[d][0], nc = c + STEP[d][1];
            if (seen.contains(nr + "," + nc)) continue;
            if (!s.move(id, DIRS[d]).startsWith("OK")) continue;
            explore(s, id, nr, nc, seen);
            if (!s.getGameState().equals("FINISHED")) s.move(id, DIRS[(d + 2) % 4]);
        }
    }

    static void run() throws Exception {
        TreasureHuntService s = fresh("500", "60");
        int a = s.join("Asha");
        check("TH-01", "Normal", "Explorer joins the mission", a == 1 && s.getStatus(a).contains("(0,0)"), s.getStatus(a));
        String r = s.move(a, "N");
        check("TH-02", "Invalid", "Move off the grid", r.equals("ERROR: Cannot move outside the grid."), r);
        r = s.move(a, "UP");
        check("TH-03", "Invalid", "Unknown direction", r.startsWith("ERROR: Direction must be"), r);
        r = s.collect(a);
        check("TH-04", "Invalid", "Collect where there is no treasure", r.startsWith("ERROR: There is no treasure"), r);
        r = s.move(99, "S");
        check("TH-05", "Invalid", "Unknown explorer", r.equals("ERROR: Unknown explorer."), r);
        r = s.scan(a);
        check("TH-06", "Normal", "Scan reveals nearby cells for 1 energy",
                r.startsWith("OK: scan found") && s.getStatus(a).contains("energy 499/500"), r);
        int b = s.join("Ravi");
        r = s.move(a, "S");
        check("TH-07", "Invalid", "Move into a cell held by another explorer", r.contains("is occupied by Ravi"), r);
        s.getMessages(b);
        r = s.share(a);
        String news = s.getMessages(b);
        check("TH-08", "Normal", "Shared map is announced to others",
                r.startsWith("OK: shared") && news.contains("shared discoveries"), news);
        s.say(a, "going east");
        news = s.getMessages(b);
        check("TH-09", "Normal", "Text message reaches another explorer", news.contains("Asha says: going east"), news);
        s.leave(b);
        explore(s, a, 0, 0, new HashSet<>());
        check("TH-10", "Normal", "All treasures collected ends the mission",
                s.getGameState().equals("FINISHED") && s.getSummary().contains("3/3"), s.getSummary());
        r = s.move(a, "S");
        check("TH-11", "Invalid", "Move after the mission ends", r.equals("ERROR: The mission is already over."), r);

        s = fresh("1", "60");
        a = s.join("Solo");
        r = s.move(a, "E");
        check("TH-12", "Resource", "Last unit of energy spent",
                r.contains("ran out of energy") && s.getGameState().equals("FINISHED"), r);

        final TreasureHuntService c = fresh("500", "60");
        c.join("A");
        final int y = c.join("B"), z = c.join("C");
        int rounds = 100, correct = 0;
        for (int i = 0; i < rounds; i++) {
            // B (at 1,0) and C (at 0,1) both want (1,1) at the same instant.
            List<String> out = together(asList(() -> c.move(y, "E"), () -> c.move(z, "S")));
            boolean yWon = out.get(0).startsWith("OK"), zWon = out.get(1).startsWith("OK");
            if (yWon ^ zWon) correct++;
            if (yWon) c.move(y, "W");
            if (zWon) c.move(z, "N");
        }
        check("TH-13", "Concurrent", "Two explorers move into one cell, " + rounds + " rounds",
                correct == rounds, correct + "/" + rounds + " rounds had exactly one winner");

        s = fresh("500", "3");
        a = s.join("Stays");
        b = s.join("Vanishes");
        for (int i = 0; i < 12; i++) { s.heartbeat(a); TimeUnit.MILLISECONDS.sleep(500); }
        check("TH-14", "Disconnect", "Explorer with no heartbeat is removed",
                !s.heartbeat(b) && s.getStatus(b).contains("DISCONNECTED"), s.getStatus(b));
        r = s.move(a, "S");
        check("TH-15", "Disconnect", "The freed cell can be entered", r.startsWith("OK: moved to (1,0)"), r);
        r = s.move(b, "E");
        check("TH-16", "Invalid", "Disconnected explorer tries to act", r.contains("no longer in the mission"), r);
    }
}
