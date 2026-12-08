import java.util.*;
import java.util.concurrent.Callable;
import code_breaking.MastermindService;

public class MastermindTests extends TestKit {
    private static MastermindService fresh(String... args) throws Exception {
        return server("code_breaking.MastermindServer", "MastermindService", args);
    }

    private static Process node(MastermindService s, int id, String delaySeconds) throws Exception {
        return start("code_breaking.NodeServer", String.valueOf(id), "localhost", delaySeconds);
    }

    private static void awaitState(MastermindService s, String wanted) throws Exception {
        for (int i = 0; i < 100 && !s.getGameState().equals(wanted); i++) Thread.sleep(100);
    }

    // Retries until a restarted node has registered and received its portion.
    private static String guessWhenReady(MastermindService s, int p, String guess) throws Exception {
        String r = s.submitGuess(p, guess);
        for (int i = 0; i < 50 && r.startsWith("ERROR"); i++) {
            Thread.sleep(200);
            r = s.submitGuess(p, guess);
        }
        return r;
    }

    static void run() throws Exception {
        MastermindService s = fresh("2", "10", "3", "1123");
        int p = s.register("Asha");
        String r = s.submitGuess(p, "1234");
        check("MM-01", "Invalid", "Guess before the nodes connect", r.startsWith("ERROR: Computational nodes"), r);
        node(s, 1, "0"); node(s, 2, "0");
        awaitState(s, "IN_PROGRESS");
        check("MM-02", "Normal", "Both nodes register", s.getGameState().equals("IN_PROGRESS"), s.getGameState());
        r = s.submitGuess(p, "12a4");
        check("MM-03", "Invalid", "Non-digit guess", r.startsWith("ERROR: A guess must be"), r);
        r = s.submitGuess(p, "12345");
        check("MM-04", "Invalid", "Wrong length", r.startsWith("ERROR: A guess must be"), r);
        r = s.submitGuess(99, "1234");
        check("MM-05", "Invalid", "Unknown player", r.equals("ERROR: Unknown player."), r);
        r = s.submitGuess(p, "3211");
        check("MM-06", "Normal", "Aggregation with repeated digits (secret 1123, guess 3211)",
                r.startsWith("OK: 0 correct position(s), 4 correct"), r);
        r = s.submitGuess(p, "1111");
        check("MM-07", "Normal", "Repeated digit is not counted twice (guess 1111)",
                r.startsWith("OK: 2 correct position(s), 0 correct"), r);
        r = s.submitGuess(p, "1123");
        check("MM-08", "Normal", "Correct code ends the game",
                r.startsWith("WIN") && s.getGameState().equals("FINISHED"), r);
        r = s.submitGuess(p, "0000");
        check("MM-09", "Invalid", "Guess after the game ends", r.equals("ERROR: The game is already over."), r);

        s = fresh("4", "2", "3", "9876");
        p = s.register("A");
        for (int i = 1; i <= 4; i++) node(s, i, "0");
        awaitState(s, "IN_PROGRESS");
        s.submitGuess(p, "0000");
        r = s.submitGuess(p, "1111");
        check("MM-10", "Normal", "Last attempt used (4 nodes)",
                s.getGameState().equals("FINISHED") && s.getSummary().contains("9876"), s.getSummary());

        s = fresh("2", "10", "2", "5555");
        p = s.register("A");
        node(s, 1, "0");
        Process slow = node(s, 2, "6");
        awaitState(s, "IN_PROGRESS");
        r = s.submitGuess(p, "5555");
        check("MM-11", "Node failure", "Node 2 is slower than the 2 s limit",
                r.startsWith("ERROR: Incomplete evaluation - node(s) [2]") && s.getAttemptsLeft() == 10,
                r + " attempts left " + s.getAttemptsLeft());
        slow.destroyForcibly().waitFor();
        r = s.submitGuess(p, "5555");
        check("MM-12", "Node failure", "Node 2 process is killed",
                r.startsWith("ERROR: Incomplete evaluation") && s.getAttemptsLeft() == 10, r);
        node(s, 2, "0");
        r = guessWhenReady(s, p, "5555");
        check("MM-13", "Node failure", "Replacement node 2 registers and play resumes", r.startsWith("WIN"), r);

        final MastermindService c = fresh("2", "5", "3", "1234");
        final int[] team = {c.register("A"), c.register("B"), c.register("C"), c.register("D")};
        node(c, 1, "0"); node(c, 2, "0");
        awaitState(c, "IN_PROGRESS");
        List<Callable<String>> guesses = new ArrayList<>();
        for (int i = 0; i < 20; i++) { int who = team[i % 4]; guesses.add(() -> c.submitGuess(who, "0000")); }
        List<String> replies = together(guesses);
        long recorded = c.getHistory().split("\n").length;
        check("MM-14", "Concurrent", "4 players send 20 guesses at once with only 5 attempts",
                count(replies, "OK") == 5 && recorded == 5 && c.getAttemptsLeft() == 0,
                count(replies, "OK") + " counted, " + recorded + " in history, " + c.getAttemptsLeft() + " left");
    }
}
