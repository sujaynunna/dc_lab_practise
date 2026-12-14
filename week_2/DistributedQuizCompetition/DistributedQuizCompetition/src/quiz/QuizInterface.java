package quiz;

import java.rmi.Remote;
import java.rmi.RemoteException;

/**
 * Remote interface of the quiz server. Every method carries the caller's
 * process ID and Lamport timestamp (explicitly, or inside a QuizMessage), and
 * every reply is a QuizMessage stamped with the server's Lamport timestamp.
 */
public interface QuizInterface extends Remote {

    /** Join the quiz lobby. Rejected if name is empty/duplicate or the quiz already started. */
    QuizMessage registerPlayer(String playerName, String clientProcessId,
                               long clientTimestamp) throws RemoteException;

    /**
     * Receive the current question. Blocks (without polling) until the quiz has
     * started and the player's previous round is closed. Returns a "finished"
     * message after the last round.
     */
    QuizMessage getQuestion(String playerId, String clientProcessId,
                            long clientTimestamp) throws RemoteException;

    /** Submit an answer (message carries answer, question number, timestamp, lastServerTs). */
    QuizMessage submitAnswer(QuizMessage answerMessage) throws RemoteException;

    QuizMessage getScore(String playerId, String clientProcessId,
                         long clientTimestamp) throws RemoteException;

    QuizMessage getLeaderboard(String clientProcessId,
                               long clientTimestamp) throws RemoteException;

    /** Deterministically ordered results + causal/concurrent analysis of a closed round. */
    QuizMessage getRoundResults(int questionNumber, String clientProcessId,
                                long clientTimestamp) throws RemoteException;

    /** Server event log in deterministic total order (timestamp, process ID). */
    QuizMessage getEventLog(String clientProcessId, long clientTimestamp) throws RemoteException;

    /** Leave the quiz so the remaining players are not blocked. */
    QuizMessage leaveQuiz(String playerId, String clientProcessId,
                          long clientTimestamp) throws RemoteException;
}
