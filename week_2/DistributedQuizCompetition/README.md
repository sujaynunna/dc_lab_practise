# Distributed Quiz Competition — Java RMI + Lamport Logical Clocks (Problem 1)

A central **QuizServer** and several independent **QuizClient** processes communicate only
through Java RMI. Every process (server and each client) owns a private Lamport clock and a
private event log. No physical time (`System.currentTimeMillis()` etc.) is used for ordering.

Full assignment write-up (items 1–9): **`docs/REPORT.md`**.

## Requirements
JDK 8 or later. No external libraries.

## Build and run
```bash
./compile.sh                 # (Windows: compile.bat)
./run-tests.sh               # automated demo: real RMI server + 4 clients + all test cases
```
Interactive play (one terminal per process):
```bash
./run-server.sh 3            # auto-start when 3 players registered  (or ./run-server.sh, then type: start)
./run-client.sh localhost    # run once per participant, then type your name and A/B/C/D answers
```
Server console commands: `start`, `next` (force-close the current round), `status`, `log`, `report`, `quit`.
For clients on other machines start the server with
`java -Djava.rmi.server.hostname=<server LAN IP> -cp out quiz.QuizServer 3` and open TCP port 1099 (and the RMI object port).

Output files (`logs/`): `server_event_log.txt` (server log + per-round ordered results + leaderboard),
and, from `run-tests.sh`, one log per client and `merged_event_log.txt`
(all processes sorted by `(Lamport ts, process ID)`).

## Files
| File | Purpose |
|---|---|
| `LamportClock.java` | `tick()` (internal/send: C=C+1), `receive(Tm)` (C=max(C,Tm)+1) |
| `EventLog.java` | event log (process ID, description, timestamp) + deterministic total order |
| `QuizMessage.java` | serializable RMI message: sender ID, Lamport ts, status, payload, `lastServerTs` |
| `QuizInterface.java` | remote interface (register, getQuestion, submitAnswer, score, leaderboard, round results, event log, leave) |
| `QuizServer.java` | quiz state, validation, scoring, ordering and causal/concurrent analysis |
| `QuizClient.java` | participant process (own clock + log); interactive or scripted behaviour |
| `QuizTestRunner.java` | automated end-to-end test of normal / concurrent / causal / invalid cases |

## What was corrected compared with the first version
1. **Concurrency is now actually identified.** The old README claimed "equal timestamps ⇒ concurrent",
   which misses most concurrent pairs. Each answer now carries `lastServerTs` (largest server timestamp the
   client has seen). Since all communication goes through the server, answer X → answer Y exactly when
   `Y.lastServerTs > X.serverReceiveTs`; otherwise they are concurrent. Only Lamport timestamps are used.
2. **Deterministic result ordering** per round: sorted by (Lamport submit timestamp, client process ID),
   shown with the causal/concurrent relation of every pair (`getRoundResults`).
3. **Server log fixed:** receive events are logged at the SERVER (previously logged under the sender's ID);
   question distribution is now an explicit event (round opened + each question sent).
4. **Client-side event logs** added (internal, send, receive events per client).
5. **No polling:** `getQuestion` blocks on the server instead of a 1-second poll loop that flooded clocks/logs.
6. **Lobby / start barrier, `leaveQuiz`, admin `next`:** late joiners, quitters or crashed players can no longer
   deadlock the quiz.
7. **Stronger validation:** invalid option (not A–D) is rejected and retried instead of scored wrong;
   duplicate answers, wrong question number, unknown player, spoofed process ID, empty/duplicate name and late
   registration are rejected. Each validation is a timestamped event.
8. **Automated tests, merged log, report** added.
9. Portability: compiled with `--release 8`; stale `out/` removed.
