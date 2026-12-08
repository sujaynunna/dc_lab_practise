import java.io.*;
import java.net.*;
import java.rmi.Remote;
import java.rmi.registry.LocateRegistry;
import java.util.*;
import java.util.concurrent.*;

// Shared helpers: start servers as separate JVMs, look them up over RMI,
// fire simultaneous requests, and record results.
public class TestKit {
    static int passed = 0, failed = 0;
    private static final List<Process> running = new ArrayList<>();

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(TestKit::stopAll));
    }

    // Starts "java <mainClass> args..." with the same class path as the tests.
    static Process start(String mainClass, String... args) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(mainClass);
        cmd.addAll(Arrays.asList(args));
        File log = File.createTempFile("rmi-" + mainClass, ".log");
        log.deleteOnExit();
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log).start();
        running.add(p);
        return p;
    }

    // Starts a fresh server on port 1099 and returns its remote stub.
    @SuppressWarnings("unchecked")
    static <T extends Remote> T server(String mainClass, String name, String... args) throws Exception {
        stopAll();
        requirePortFree();
        Process p = start(mainClass, args);
        for (int i = 0; i < 100 && p.isAlive(); i++) {
            try {
                return (T) LocateRegistry.getRegistry("localhost", 1099).lookup(name);
            } catch (Exception notReadyYet) {
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException("Server " + mainClass + " did not start");
    }

    private static void requirePortFree() throws Exception {
        for (int i = 0; i < 50; i++) {
            try (Socket s = new Socket("localhost", 1099)) {
                Thread.sleep(100);
            } catch (IOException free) {
                return;
            }
        }
        throw new IllegalStateException("Port 1099 is in use. Close any running game server first.");
    }

    static void stopAll() {
        for (Process p : running) {
            p.destroyForcibly();
            try { p.waitFor(); } catch (InterruptedException ignored) { }
        }
        running.clear();
    }

    // Releases all calls at the same instant, each on its own thread.
    static <T> List<T> together(List<Callable<T>> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size());
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        for (Callable<T> c : calls)
            futures.add(pool.submit(() -> { gate.await(); return c.call(); }));
        gate.countDown();
        List<T> out = new ArrayList<>();
        for (Future<T> f : futures) out.add(f.get(30, TimeUnit.SECONDS));
        pool.shutdown();
        return out;
    }

    static long count(List<String> replies, String prefix) {
        return replies.stream().filter(r -> r.startsWith(prefix)).count();
    }

    static void check(String id, String type, String what, boolean ok, Object observed) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "PASS" : "FAIL") + " | " + id + " | " + type + " | " + what
                + " | " + String.valueOf(observed).replace('\n', ' '));
    }
}
