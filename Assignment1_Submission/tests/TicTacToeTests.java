import static java.util.Arrays.asList;
import java.util.*;
import java.util.concurrent.Callable;
import tic_tac_toe.TicTacToeService;

public class TicTacToeTests extends TestKit {
    private static TicTacToeService fresh() throws Exception {
        return server("tic_tac_toe.TicTacToeServer", "TicTacToeService");
    }

    static void run() throws Exception {
        TicTacToeService s = fresh();
        int x = s.register("Asha");
        String r = s.makeMove(x, 0, 0);
        check("TTT-01", "Invalid", "Move before the second player joins",
                r.equals("ERROR: Waiting for the second player."), r);
        int o = s.register("Ravi");
        check("TTT-02", "Normal", "Two players register and X starts",
                x == 1 && o == 2 && s.getGameState().equals("X_TURN"), s.getGameState());
        int third = s.register("Meena");
        check("TTT-03", "Invalid", "Third player registers", third == 0, "returned " + third);
        r = s.makeMove(o, 0, 0);
        check("TTT-04", "Invalid", "O moves out of turn", r.equals("ERROR: Not your turn."), r);
        r = s.makeMove(7, 0, 0);
        check("TTT-05", "Invalid", "Unknown player id", r.equals("ERROR: Unknown player."), r);
        r = s.makeMove(x, 3, 0);
        check("TTT-06", "Invalid", "Position outside the board", r.equals("ERROR: Position out of range."), r);
        s.makeMove(x, 0, 0);
        r = s.makeMove(o, 0, 0);
        check("TTT-07", "Invalid", "Cell already occupied", r.equals("ERROR: Cell already occupied."), r);
        s.makeMove(o, 1, 0); s.makeMove(x, 0, 1); s.makeMove(o, 1, 1); s.makeMove(x, 0, 2);
        check("TTT-08", "Normal", "X completes a row", s.getGameState().equals("X_WON"), s.getGameState());
        r = s.makeMove(o, 2, 2);
        check("TTT-09", "Invalid", "Move after the game ends",
                r.equals("ERROR: The game is already over."), r);

        s = fresh();
        s.register("A"); s.register("B");
        int[][] draw = {{0,0},{0,1},{0,2},{1,1},{1,0},{1,2},{2,1},{2,0},{2,2}};
        for (int i = 0; i < draw.length; i++) s.makeMove(i % 2 + 1, draw[i][0], draw[i][1]);
        check("TTT-10", "Normal", "Full board with no line", s.getGameState().equals("DRAW"), s.getGameState());

        final TicTacToeService reg = fresh();
        List<Callable<Integer>> joins = new ArrayList<>();
        for (int i = 0; i < 10; i++) { String n = "P" + i; joins.add(() -> reg.register(n)); }
        List<Integer> ids = together(joins);
        Collections.sort(ids);
        check("TTT-11", "Concurrent", "10 clients register at once",
                ids.equals(asList(0,0,0,0,0,0,0,0,1,2)), ids);

        List<Callable<String>> moves = new ArrayList<>();
        for (int i = 0; i < 9; i++) { int c = i; moves.add(() -> reg.makeMove(1, c / 3, c % 3)); }
        List<String> replies = together(moves);
        long marks = reg.getBoard().chars().filter(ch -> ch == 'X').count();
        check("TTT-12", "Concurrent", "X sends 9 moves at once",
                count(replies, "OK") == 1 && marks == 1, count(replies, "OK") + " accepted, " + marks + " X on board");

        final TicTacToeService duel = fresh();
        duel.register("A"); duel.register("B");
        duel.makeMove(1, 0, 0);                       // now it is O's turn
        replies = together(asList(() -> duel.makeMove(1, 2, 2), () -> duel.makeMove(2, 2, 2)));
        check("TTT-13", "Concurrent", "Both players claim one free cell at once (O's turn)",
                replies.get(0).startsWith("ERROR") && replies.get(1).startsWith("OK")
                        && duel.getGameState().equals("X_TURN"), replies);
    }
}
