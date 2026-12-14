# Problem 1 — Distributed Quiz Competition: Event Ordering and Logical Clocks

All timestamps below are real values from one run of `./run-tests.sh`
(`docs/execution_output.txt`, `docs/sample_logs/`). Exact numbers vary slightly between runs because
RMI threads interleave; the relationships (causal / concurrent) shown are the ones the test asserts.

## 1. Problem description and distributed processes
Participants answer a common 5-question quiz through independent clients; a central server distributes
questions, receives and validates answers and maintains scores.

| Process ID | Role | Local state |
|---|---|---|
| `SERVER` | quiz server | Lamport clock, player table, scores, round submissions, event log |
| `CLIENT-<name>` (one per participant, e.g. `CLIENT-Alice`) | participant | own Lamport clock, own event log, last server timestamp seen |

Processes share no memory and no clock; they interact only through RMI calls whose messages carry the
sender's Lamport timestamp.

## 2. Architecture
```
  CLIENT-Alice            CLIENT-Bob             CLIENT-Carol           CLIENT-Dave
  [clock][log]            [clock][log]           [clock][log]           [clock][log]
       \                       |                      |                     /
        \___ RMI calls: register / getQuestion / submitAnswer / getRoundResults / leave ___/
                                        |   (each request & reply carries sender ts)
                          +---------------------------------+
                          |            SERVER               |
                          |  [Lamport clock] [event log]    |
                          |  players, scores, rounds        |
                          |  validation + round analysis    |
                          +---------------------------------+
                                  RMI registry :1099  ("DistributedQuiz")
```
Round flow: lobby → (auto/admin) start → *question distribution* → clients answer → server validates and
updates scores → round closes when all active players answered → ordered results → next question → final
leaderboard.

## 3. Events and event-ordering table
Clock rules: **internal/send** `C := C+1` (the new value is the message timestamp);
**receive** `C := max(C, Tm)+1`. Values: Alice's answer to Q1 in the sample run.

| # | Process | Event | Type | Rule | L |
|---|---|---|---|---|---|
| 1 | SERVER | QUIZ STARTED (4 players) | internal | C+1 | 26 |
| 2 | SERVER | Question 1 distribution opened | internal (distribution) | C+1 | 27 |
| 3 | SERVER | SEND QUESTION 1 to Alice | send (distribution) | C+1 | 28 |
| 4 | CLIENT-Alice | RECV question from SERVER (carried 28) | receive | max(C,28)+1 | 29 |
| 5 | CLIENT-Alice | Answer selected | internal | C+1 | 30 |
| 6 | CLIENT-Alice | SEND ANSWER Q1 = B (message ts 31) | send (submission) | C+1 | 31 |
| 7 | SERVER | RECV Alice's answer (carried 31) | receive (reception) | max(C,31)+1 | 58 |
| 8 | SERVER | Answer VALIDATED (correct) | internal (validation) | C+1 | 59 |
| 9 | SERVER | SCORE UPDATED Alice → 10 | internal (score update) | C+1 | 60 |
| 10 | SERVER | SEND ANSWER_RESULT to Alice | send | C+1 | 61 |
| 11 | CLIENT-Alice | RECV ANSWER_RESULT (carried 61) | receive | max(C,61)+1 | 62 |

Happened-before chain: 3 → 4 → 5 → 6 → 7 → 8 → 9 → 10 → 11 (so L strictly increases: 28 < 29 < … < 62).
Per-process logs: `docs/sample_logs/CLIENT-*_event_log.txt`, `server_event_log.txt`;
all processes merged and sorted by (L, process ID): `merged_event_log.txt`.

## 4. Lamport clock implementation
`LamportClock.java`: `tick()` = `++time`; `receive(Tm)` = `time = max(time, Tm) + 1`; synchronized.
Every `QuizMessage` carries `processId` and `timestamp`. The client calls `clock.tick()` before each RMI
request and `clock.receive(reply.getTimestamp())` on each reply; the server does the same for each
incoming request/outgoing reply. `QuizTestRunner` verifies on every process that timestamps strictly
increase and that every RECV timestamp exceeds the carried one.

## 5. Java RMI interface (`QuizInterface`)
```java
QuizMessage registerPlayer(String name, String clientProcessId, long clientTs);
QuizMessage getQuestion(String playerId, String clientProcessId, long clientTs);   // blocks until round open
QuizMessage submitAnswer(QuizMessage answer);        // carries answer, question no., ts, lastServerTs
QuizMessage getScore(String playerId, String clientProcessId, long clientTs);
QuizMessage getLeaderboard(String clientProcessId, long clientTs);
QuizMessage getRoundResults(int q, String clientProcessId, long clientTs);  // ordered results + analysis
QuizMessage getEventLog(String clientProcessId, long clientTs);             // server log, ordered
QuizMessage leaveQuiz(String playerId, String clientProcessId, long clientTs);
```
`QuizMessage` fields: sender `processId`, Lamport `timestamp`, `type`, `status`
(ACCEPTED / REJECTED / INVALID_FORMAT), player, question, options, answer, text, score, `lastServerTs`.

## 6. Source code
`src/quiz/*.java` (see README for the file list).

## 7. Test cases (`./run-tests.sh` — 16 checks, all pass)
| Case | Scenario | Expected / observed |
|---|---|---|
| Normal | 4 clients, 5 questions | scores Alice 50, Bob 40, Carol 50, Dave 10 |
| Concurrent | Round 1: a barrier ensures all 4 clients hold Q1 before any answer is sent | 6 of 6 submission pairs CONCURRENT |
| Causal | Round 2: Carol requests Q2 only after Alice's answer was accepted | Alice → Carol CAUSAL |
| Invalid | empty name; late registration; unknown player; spoofed process ID; option `Z`; duplicate answer; wrong question number | all rejected (`Z` is retried and then accepted) |
| Robustness | Dave leaves after Q1 | quiz continues with 3 players |
| Clock rules | all processes | strictly increasing; RECV > carried ts |

## 8. Execution evidence
`docs/execution_output.txt` is the full console output showing timestamps at SERVER and all clients
(each line `[L=n] process | event`). To produce screenshots, run `./run-server.sh 2` and two
`./run-client.sh localhost` terminals (or `./run-tests.sh`) and capture the terminals.

Extract (round 1, from `server_event_log.txt`):
```
ROUND 1 RESULTS - What is the capital of India? (correct: B)
Deterministic order = (Lamport submit timestamp, client process ID):
  #1 Alice  CLIENT-Alice  L(submit)=31 L(server recv)=58 answer=B CORRECT
  #2 Carol  CLIENT-Carol  L(submit)=32 L(server recv)=50 answer=B CORRECT
  #3 Dave   CLIENT-Dave   L(submit)=34 L(server recv)=54 answer=B CORRECT
  #4 Bob    CLIENT-Bob    L(submit)=35 L(server recv)=46 answer=B CORRECT
  Bob || Carol CONCURRENT : ... note L(Carol)=32 < L(Bob)=35 yet NOT causally ordered
  ...
```
Extract (round 2):
```
  #1 Alice L(submit)=77   #2 Bob L(submit)=79   #3 Carol L(submit)=105
  Alice || Bob   CONCURRENT
  Alice -> Carol CAUSAL : Carol's last seen server ts 102 > server recv of Alice 78
  Bob   -> Carol CAUSAL : Carol's last seen server ts 102 > server recv of Bob 82
```

## 9. Causal vs concurrent events
**Causal (happened-before, →)** if (a) same process, earlier first; (b) send → matching receive;
(c) transitivity. If A → B then L(A) < L(B).
Examples: SERVER sends Q1 (L=28) → Alice receives it (L=29) → Alice submits (L=31) → SERVER receives (L=58).
Across clients: Alice's answer reaches the server (L=78) → server later sends Q2 to Carol (carried ts 102) →
Carol submits (L=105), hence *Alice's submission → Carol's submission*.

**Concurrent (∥)** if neither A → B nor B → A. Example (round 1): Alice (L=31), Carol (L=32), Dave (L=34),
Bob (L=35) each already held Q1 and answered without any message path between them, so all pairs are concurrent
even though their timestamps differ. Equal timestamps on different processes (e.g. L=1: the first REGISTER send of
all four clients) are always concurrent.

**Key point:** Lamport clocks guarantee A → B ⇒ L(A) < L(B), but **not** the converse: L(Carol)=32 < L(Bob)=35 yet
the two are concurrent (Bob's answer was even received by the server first, at 46 vs 50). Lamport timestamps alone
cannot detect concurrency, so the server additionally uses the `lastServerTs` carried by each answer
(`Y.lastServerTs > X.serverRecvTs` ⇔ X → Y through the server).

**Deterministic ordering for display:** (Lamport submit timestamp, client process ID). It is a total order that
extends causality; it does not claim that concurrent events have a real-time order.
