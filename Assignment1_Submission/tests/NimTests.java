import static java.util.Arrays.asList;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import nim_game.NimService;

public class NimTests extends TestKit {
    private static NimService fresh(String... args) throws Exception {
        return server("nim_game.NimServer", "NimService", args);
    }

    static void run() throws Exception {
        NimService s = fresh("3", "30", "3,4,5");
        int a = s.register("A");
        String r = s.makeMove(a, 0, 1);
        check("NIM-01", "Invalid", "Move before all players join", r.equals("ERROR: Waiting for more players."), r);
        s.register("B"); s.register("C");
        check("NIM-02", "Normal", "Three players register and player 1 starts",
                s.getGameState().equals("IN_PROGRESS") && s.getCurrentPlayer() == 1,
                s.getGameState() + ", turn " + s.getCurrentPlayer());
        int late = s.register("D");
        check("NIM-03", "Invalid", "Registration after the game starts", late == 0, "returned " + late);
        r = s.makeMove(2, 0, 1);
        check("NIM-04", "Invalid", "Move out of turn", r.equals("ERROR: Not your turn."), r);
        r = s.makeMove(1, 5, 1);
        check("NIM-05", "Invalid", "Pile does not exist", r.equals("ERROR: No such pile."), r);
        r = s.makeMove(1, 0, 0);
        check("NIM-06", "Invalid", "Remove zero objects", r.startsWith("ERROR: You must remove"), r);
        r = s.makeMove(1, 0, 4);
        check("NIM-07", "Invalid", "Remove more than the pile holds", r.startsWith("ERROR: Pile 1 only has 3"), r);
        s.makeMove(1, 0, 3); s.makeMove(2, 1, 4); s.makeMove(3, 2, 5);
        check("NIM-08", "Normal", "Player who takes the last object wins",
                s.getGameState().equals("FINISHED") && s.getWinner() == 3,
                s.getGameState() + ", winner " + s.getWinner());
        r = s.makeMove(1, 0, 1);
        check("NIM-09", "Invalid", "Move after the game ends", r.equals("ERROR: The game is already over."), r);

        s = fresh("3", "2", "3,4,5");
        s.register("A"); s.register("B"); s.register("C");
        TimeUnit.MILLISECONDS.sleep(2700);
        check("NIM-10", "Timeout", "Player 1 stays silent past the limit",
                !s.isActive(1) && s.getCurrentPlayer() == 2, "active(1)=" + s.isActive(1) + ", turn " + s.getCurrentPlayer());
        r = s.makeMove(1, 0, 1);
        check("NIM-11", "Invalid", "Eliminated player tries to move", r.startsWith("ERROR: You were eliminated"), r);
        TimeUnit.MILLISECONDS.sleep(2700);
        check("NIM-12", "Timeout", "Second silent player leaves one winner",
                s.getGameState().equals("FINISHED") && s.getWinner() == 3,
                s.getGameState() + ", winner " + s.getWinner());

        final NimService reg = fresh("2", "30", "5,5");
        List<Callable<Integer>> joins = new ArrayList<>();
        for (int i = 0; i < 10; i++) { String n = "P" + i; joins.add(() -> reg.register(n)); }
        List<Integer> ids = together(joins);
        Collections.sort(ids);
        check("NIM-13", "Concurrent", "10 clients register for 2 places",
                ids.equals(asList(0,0,0,0,0,0,0,0,1,2)), ids);
        List<Callable<String>> moves = new ArrayList<>();
        for (int i = 0; i < 8; i++) moves.add(() -> reg.makeMove(1, 0, 2));
        List<String> replies = together(moves);
        check("NIM-14", "Concurrent", "Player 1 sends the same move 8 times at once",
                count(replies, "OK") == 1 && reg.getBoard().contains("(3)"),
                count(replies, "OK") + " accepted; " + reg.getBoard());

        Process bad = start("nim_game.NimServer", "1", "2", "3");
        boolean exited = bad.waitFor(5, TimeUnit.SECONDS);
        check("NIM-15", "Invalid", "Server started with only 1 player", exited, exited ? "refused to start" : "kept running");
    }
}
