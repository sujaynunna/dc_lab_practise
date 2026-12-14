package auction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Per-process event log: (process ID, event description, Lamport timestamp).
 * The log can be printed in insertion order (local order) or in the
 * deterministic total order (timestamp, then process ID, then local sequence).
 */
public final class EventLog {

    public static final class Entry {
        public final String process;
        public final String description;
        public final long timestamp;
        public final int seq;

        Entry(String process, String description, long timestamp, int seq) {
            this.process = process;
            this.description = description;
            this.timestamp = timestamp;
            this.seq = seq;
        }

        @Override
        public String toString() {
            return String.format("[L=%3d] %-14s | %s", timestamp, process, description);
        }
    }

    /** Deterministic total order used for display: (L, processId, seq). */
    public static final Comparator<Entry> TOTAL_ORDER =
            Comparator.<Entry>comparingLong(e -> e.timestamp)
                      .thenComparing(e -> e.process)
                      .thenComparingInt(e -> e.seq);

    private final List<Entry> entries = new ArrayList<>();
    private final boolean echo;

    public EventLog(boolean echoToConsole) {
        this.echo = echoToConsole;
    }

    public synchronized void add(String process, String description, long timestamp) {
        Entry e = new Entry(process, description, timestamp, entries.size());
        entries.add(e);
        if (echo) System.out.println(e);
    }

    /** Snapshot in local (insertion) order. */
    public synchronized List<Entry> snapshot() {
        return new ArrayList<>(entries);
    }

    /** Snapshot in deterministic total order. */
    public synchronized List<Entry> sorted() {
        List<Entry> copy = new ArrayList<>(entries);
        copy.sort(TOTAL_ORDER);
        return copy;
    }

    public synchronized String format(boolean totalOrder) {
        StringBuilder sb = new StringBuilder();
        for (Entry e : totalOrder ? sorted() : snapshot()) sb.append(e).append('\n');
        return sb.toString();
    }
}
