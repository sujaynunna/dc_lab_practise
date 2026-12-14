package quiz;

import java.io.Serializable;

/**
 * Serializable RMI message. Every request/response carries the sender's
 * process ID and Lamport timestamp.
 *
 * lastServerTs is the largest server timestamp the sending client has seen so
 * far. The server uses it to decide whether one answer submission could have
 * causally depended on another one (see QuizServer, round analysis).
 */
public class QuizMessage implements Serializable {
    private static final long serialVersionUID = 2L;

    public static final String ACCEPTED = "ACCEPTED";
    public static final String REJECTED = "REJECTED";
    /** Answer was not one of A-D; the client may retry. */
    public static final String INVALID_FORMAT = "INVALID_FORMAT";

    private final String processId;
    private final long timestamp;
    private final String type;
    private final String status;
    private final String playerId;
    private final String playerName;
    private final int questionNumber;
    private final String question;
    private final String[] options;
    private final String answer;
    private final String message;
    private final int score;
    private final boolean correct;
    private final boolean quizFinished;
    private final long lastServerTs;

    private QuizMessage(Builder b) {
        this.processId = b.processId;
        this.timestamp = b.timestamp;
        this.type = b.type;
        this.status = b.status;
        this.playerId = b.playerId;
        this.playerName = b.playerName;
        this.questionNumber = b.questionNumber;
        this.question = b.question;
        this.options = b.options == null ? null : b.options.clone();
        this.answer = b.answer;
        this.message = b.message;
        this.score = b.score;
        this.correct = b.correct;
        this.quizFinished = b.quizFinished;
        this.lastServerTs = b.lastServerTs;
    }

    public static Builder builder(String processId, long timestamp, String type) {
        return new Builder(processId, timestamp, type);
    }

    public String getProcessId() { return processId; }
    public long getTimestamp() { return timestamp; }
    public String getType() { return type; }
    public String getStatus() { return status; }
    public boolean isAccepted() { return ACCEPTED.equals(status); }
    public String getPlayerId() { return playerId; }
    public String getPlayerName() { return playerName; }
    public int getQuestionNumber() { return questionNumber; }
    public String getQuestion() { return question; }
    public String[] getOptions() { return options == null ? null : options.clone(); }
    public String getAnswer() { return answer; }
    public String getMessage() { return message; }
    public int getScore() { return score; }
    public boolean isCorrect() { return correct; }
    public boolean isQuizFinished() { return quizFinished; }
    public long getLastServerTs() { return lastServerTs; }

    public static final class Builder {
        private final String processId;
        private final long timestamp;
        private final String type;
        private String status = ACCEPTED;
        private String playerId, playerName, question, answer, message;
        private String[] options;
        private int questionNumber, score;
        private boolean correct, quizFinished;
        private long lastServerTs;

        private Builder(String processId, long timestamp, String type) {
            this.processId = processId;
            this.timestamp = timestamp;
            this.type = type;
        }
        public Builder status(String v) { status = v; return this; }
        public Builder playerId(String v) { playerId = v; return this; }
        public Builder playerName(String v) { playerName = v; return this; }
        public Builder questionNumber(int v) { questionNumber = v; return this; }
        public Builder question(String v) { question = v; return this; }
        public Builder options(String[] v) { options = v; return this; }
        public Builder answer(String v) { answer = v; return this; }
        public Builder text(String v) { message = v; return this; }
        public Builder score(int v) { score = v; return this; }
        public Builder correct(boolean v) { correct = v; return this; }
        public Builder finished(boolean v) { quizFinished = v; return this; }
        public Builder lastServerTs(long v) { lastServerTs = v; return this; }
        public QuizMessage build() { return new QuizMessage(this); }
    }
}
