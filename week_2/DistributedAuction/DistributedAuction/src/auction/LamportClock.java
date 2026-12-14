package auction;

/**
 * A process-local Lamport logical clock.
 *
 * Rules implemented:
 *  IR1 (internal event / send event): C := C + 1          -> {@link #tick()}
 *  IR2 (receive event):               C := max(C, Tm) + 1 -> {@link #receive(long)}
 *
 * Methods are synchronized because RMI may call server methods from several threads.
 * No physical time is used anywhere in this class.
 */
public final class LamportClock {
    private long time = 0;

    /** Internal event, or the tick that stamps an outgoing message. */
    public synchronized long tick() {
        return ++time;
    }

    /** Message reception: C := max(C, receivedTimestamp) + 1. */
    public synchronized long receive(long receivedTimestamp) {
        time = Math.max(time, receivedTimestamp) + 1;
        return time;
    }

    public synchronized long getTime() {
        return time;
    }
}
