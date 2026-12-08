// Runs every test case. Port 1099 must be free.
public class RunAllTests {
    public static void main(String[] args) throws Exception {
        try {
            System.out.println("Result | ID | Type | Test case | Observed");
            TicTacToeTests.run();
            NimTests.run();
            MastermindTests.run();
            TreasureHuntTests.run();
        } finally {
            TestKit.stopAll();
        }
        System.out.println("\nPassed: " + TestKit.passed + "  Failed: " + TestKit.failed);
        System.exit(TestKit.failed == 0 ? 0 : 1);
    }
}
