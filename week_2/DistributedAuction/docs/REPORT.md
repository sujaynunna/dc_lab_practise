# Problem 2 — Distributed Online Auction: Concurrent Bidding with Lamport Clocks

All timestamps are real values from one run of `./run-tests.sh` (`docs/execution_output.txt`, `docs/sample_logs/`).
RMI threads interleave differently on each run, so exact numbers (and which of two simultaneous bids arrives first)
vary; the tests assert only properties that always hold.

## 1. Problem description and distributed processes
Several bidders compete for one item ("Vintage Laptop", starting price 100) through independent clients. The server keeps
the highest bid, validates bids, broadcasts updates to all bidders, keeps the auction history, and on termination announces the winner.

| Process ID | Role | Local state |
|---|---|---|
| `SERVER` | auction server (+ RMI registry) | Lamport clock, bidder table, bid history, highest bid, event log |
| `CLIENT-<name>` (Alice, Bob, Carol, Dave) | bidder; also an RMI callback server | own Lamport clock, own event log, last server ts seen |

No shared memory/clock: processes interact only through RMI messages carrying the sender's Lamport timestamp.

## 2. Architecture
```
 CLIENT-Alice      CLIENT-Bob       CLIENT-Carol      CLIENT-Dave
 [clock][log]      [clock][log]     [clock][log]      [clock][log]
 [BidderCallback]  [BidderCallback] [BidderCallback]  [BidderCallback]
     |  ^              |  ^             |  ^              |  ^
     |  | broadcasts   |  |             |  |              |  |     v  RMI requests (register, submitBid, ...)
     v  |  (callbacks) v  |             v  |              v  |     ^  RMI broadcasts (BID_UPDATE, AUCTION_CLOSED)
   +--------------------------------------------------------------+
   |                        SERVER  (registry :1099 "DistributedAuction")
   |  [Lamport clock] [event log] [bid history] [highest bid]
   |  validate -> update highest -> reply -> broadcast (one send event per bidder, FIFO per bidder)
   +--------------------------------------------------------------+
```

## 3. Events and event-ordering table
Rules: **internal/send** `C := C+1` (new value = message timestamp); **receive** `C := max(C, Tm)+1`.
Alice's first bid (120) in the sample run:

| # | Process | Event | Type | Rule | L |
|---|---|---|---|---|---|
| 1 | CLIENT-Alice | Bid decided: 120 | internal | C+1 | 9 |
| 2 | CLIENT-Alice | SEND BID 120 (message ts 10) | send – bid submission | C+1 | 10 |
| 3 | SERVER | RECV BID 120 (carried 10) | receive – bid reception | max(C,10)+1 | 20 |
| 4 | SERVER | BID VALIDATED | internal – validation | C+1 | 21 |
| 5 | SERVER | HIGHEST BID UPDATED -> 120 | internal – highest-bid update | C+1 | 22 |
| 6 | SERVER | SEND BID_RESULT to Alice | send | C+1 | 23 |
| 7 | SERVER | SEND BID_UPDATE broadcast to Alice / Bob / Carol / Dave | send (broadcast) | C+1 each | 24 / 25 / 26 / 27 |
| 8 | CLIENT-Alice | RECV BID_UPDATE (carried 24) | receive | max(C,24)+1 | 25 |
| 9 | CLIENT-Alice | RECV BID_RESULT (carried 23) | receive | max(C,23)+1 | 26 |
| 10 | CLIENT-Bob | RECV BID_UPDATE (carried 25) | receive | max(C,25)+1 | 26 |
| 11 | CLIENT-Carol | RECV BID_UPDATE (carried 26) | receive | max(C,26)+1 | 27 |
| 12 | CLIENT-Dave | RECV BID_UPDATE (carried 27) | receive | max(C,27)+1 | 28 |

Chain 1 → 2 → 3 → 4 → 5 → 7 → 10 → (Bob decides 150, L=27) → Bob SEND BID 150 (L=28) → SERVER RECV (L=29) is a causal chain.
Note rows 8 and 9: Alice receives the broadcast (ts 24) *before* the reply (ts 23) — different delivery paths — yet
her clock stays correct because of `max`. Per-process logs: `docs/sample_logs/CLIENT-*_event_log.txt`, `server_event_log.txt`;
all processes merged and sorted by (L, process ID): `merged_event_log.txt`.

## 4. Lamport clock implementation
`LamportClock.java`: `tick()` = `++time` (internal and send events); `receive(Tm)` = `time = max(time, Tm) + 1`; synchronized.
Every `AuctionMessage` carries `processId` and `timestamp`. Bidders tick before each request (and for the "bid decided" internal event)
and call `receive()` on every reply **and** every broadcast; the server does the same for every request, reply and broadcast.
`AuctionTestRunner` verifies on every process that timestamps strictly increase and that each RECV timestamp exceeds the carried one.
`System.currentTimeMillis()` is not used anywhere; the only waiting in the code is bounded `wait(100)` loops in test helpers.

## 5. Java RMI interface design
```java
interface AuctionInterface extends Remote {                  // server
    AuctionMessage registerBidder(String name, String clientProcessId, long clientTs, BidderCallback cb);
    AuctionMessage submitBid(AuctionMessage bid);            // amount, submit ts, lastServerTs
    AuctionMessage getStatus(String clientProcessId, long clientTs);
    AuctionMessage getBidHistory(String clientProcessId, long clientTs);  // ordered history + analysis
    AuctionMessage getEventLog(String clientProcessId, long clientTs);    // server log, ordered
    AuctionMessage leaveAuction(String bidderId, String clientProcessId, long clientTs);
}
interface BidderCallback extends Remote {                    // exported by each bidder
    void onUpdate(AuctionMessage m);                         // BID_UPDATE / AUCTION_CLOSED broadcast
}
```
`AuctionMessage`: sender `processId`, Lamport `timestamp`, `type`, `status` (ACCEPTED/REJECTED), bidder, amount,
current highest (bidder, amount), text, `auctionClosed`, `lastServerTs`. Auction termination is an admin action on the server (`close`).

## 6. Source code
`src/auction/*.java` (file list in README).

## 7. Test cases (`./run-tests.sh` — 37 checks, all pass, repeated 12 times without failure)
| Case | Scenario | Observed |
|---|---|---|
| Normal | Alice 120, Bob 150 accepted; broadcast received by all 4 bidders | highest updates broadcast in server order |
| Causal | Bob bids after receiving Alice's update | Alice(120) → Bob(150) CAUSAL |
| Concurrent | Carol 200 ‖ Dave 180 sent without seeing each other (messages built before either is delivered) | CONCURRENT; Carol 200 is highest whichever arrives first. In this run Carol arrived first and Dave's bid was rejected as *"outbid by a CONCURRENT bid"*; in other runs Dave arrives first, is accepted, and is superseded |
| Tie-break | Alice 250 ‖ Bob 250 (same amount, concurrent) | L(submit) Alice 46 < Bob 47 → Alice wins; Bob rejected *"lost tie-break"*. If Bob had arrived first he would be accepted then replaced by Alice, giving the same final result. Equal-timestamp case: smaller process ID wins (unit-checked both argument orders) |
| Invalid | empty name; duplicate name; unknown bidder; spoofed process ID; negative bid; below starting price; below current highest (after seeing it); bid after close | all rejected with a validation event and reason |
| Leave / broadcast | Dave leaves; Bob bids 300 | Dave gets no further broadcasts; leaving does not block the auction |
| Termination | `closeAuction()` | AUCTION CLOSED + WINNER IDENTIFIED events; Alice/Bob/Carol receive winner broadcast; later bid rejected |
| Consistency | Alice's and Carol's received update sequences | equal the server's update sequence `[120,150,200,250,300]` |
| Clock rules | all 5 processes | strictly increasing; RECV > carried ts |

## 8. Execution evidence
`docs/execution_output.txt` is the full console output; every line is `[L=n] process | event`, so timestamps at the
server and at every bidder are visible side by side. To produce screenshots, start `./run-server.sh "Lamp" 10` and two or more
`./run-client.sh localhost` terminals, place bids, type `close` on the server, and capture the terminals (or capture `./run-tests.sh`).

Extract of the merged log (tie phase), sorted by (L, process):
```
[L= 44] SERVER         | SEND BID_UPDATE broadcast to CLIENT-Bob
[L= 45] CLIENT-Alice   | Bid decided: 250
[L= 46] CLIENT-Alice   | SEND BID 250
[L= 46] CLIENT-Bob     | Bid decided: 250        <- same L=46 on different processes: concurrent
[L= 47] CLIENT-Bob     | SEND BID 250
[L= 50] SERVER         | RECV BID 250 from Alice (carried ts=46)
[L= 52] SERVER         | HIGHEST BID UPDATED -> 250 by Alice
[L= 58] SERVER         | RECV BID 250 from Bob (carried ts=47)
[L= 59] SERVER         | BID VALIDATION FAILED (#6 Bob 250): lost tie-break against Alice (L(submit) 47 vs 46 ...)
```
Final server history (`server_event_log.txt`), excerpt:
```
#3 Carol 200 L(submit)=38 L(recv)=39 L(valid)=40 L(update)=41  ACCEPTED
#4 Dave  180 L(submit)=39 L(recv)=47 L(valid)=48                REJECTED: outbid by a CONCURRENT bid: Carol 200
#5 Alice 250 L(submit)=46 L(recv)=50 L(valid)=51 L(update)=52  ACCEPTED
#6 Bob   250 L(submit)=47 L(recv)=58 L(valid)=59                REJECTED: lost tie-break against Alice
#12 Bob  300 L(submit)=70 L(recv)=82 L(valid)=83 L(update)=84  ACCEPTED        Status: CLOSED. WINNER: Bob with 300
Ranking: 1. Bob 300  2. Alice 250 (L=46)  3. Bob 250 (L=47)  4. Dave 240 ...
```

## 9. Causal vs concurrent events
**Causal (→):** same process in program order; a send and its matching receive; transitive closure. A → B ⇒ L(A) < L(B).
* Alice SEND BID 120 (L=10) → SERVER RECV (L=20) → HIGHEST BID UPDATED (L=22) → broadcast to Bob (L=25) → Bob receives (L=26)
  → Bob decides/sends 150 (L=27/28). Hence *Alice's bid 120 → Bob's bid 150* (server: `Bob.lastServerTs 25 > Alice.recv 20`).
* Same process: Alice's bid 120 → Alice's bid 250.

**Concurrent (‖):** neither A → B nor B → A.
* Carol 200 (L=38) ‖ Dave 180 (L=39): both bidders had last seen server ts ≤ 36 when they sent, before either bid was received (39 / 47).
* Alice 250 (L=46) ‖ Bob 250 (L=47), also Alice "SEND BID 250" and Bob "Bid decided: 250" both have **L=46** on different processes.

**Why Lamport values alone are not enough:** A → B ⇒ L(A) < L(B), but not the converse. Carol(200) has L=38 < Dave(180) L=39, yet
they are concurrent. For that reason each bid carries `lastServerTs`; the server classifies a pair as causal iff
`later.lastServerTs > earlier.serverReceiveTs` (everything flows through the server), otherwise concurrent.

**Consequences for the auction:** causal bids are ordered by the protocol itself (a bidder who saw the update and bids
the same amount necessarily has a larger timestamp and loses the tie). Concurrent bids need an extra deterministic rule:
(1) higher amount, (2) smaller Lamport submit timestamp, (3) smaller process ID. The outcome is then independent of the
arrival order at the server, and the history shows both the arrival order and this deterministic order.
