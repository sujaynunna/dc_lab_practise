package code_breaking;

import java.io.Serializable;

// Result of one node's evaluation. These values can simply be added up
// across nodes by the aggregator.
public class PartialResult implements Serializable {
    private static final long serialVersionUID = 1L;

    // Number of this node's positions where guess digit == secret digit
    public int exact = 0;

    // For this node's positions that did NOT match exactly:
    // how many times each digit (0-9) appears in the secret / in the guess
    public int[] secretUnmatched = new int[10];
    public int[] guessUnmatched = new int[10];
}
