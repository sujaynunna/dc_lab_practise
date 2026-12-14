# Distributed Online Auction — Java RMI + Lamport Logical Clocks (Problem 2)

A central **AuctionServer** and several independent **AuctionClient** (bidder) processes communicate only
through Java RMI. The server also **broadcasts** every highest-bid update and the final result to all
connected bidders through RMI callbacks (`BidderCallback`). Every process (server and each bidder) owns a
private Lamport clock and a private event log. No physical time is used for event ordering or timestamps.

Full assignment write-up (items 1–9): **`docs/REPORT.md`**.

## Requirements
JDK 8 or later. No external libraries.

## Build and run
```bash
./compile.sh                       # (Windows: compile.bat)
./run-tests.sh                     # automated demo: real RMI server + 4 bidders + all test cases (37 checks)
```
Interactive auction (one terminal per process):
```bash
./run-server.sh "Vintage Laptop" 100      # item name, starting price [, port]
./run-client.sh localhost                 # once per bidder: enter name, then type bid amounts
```
Bidder commands: `<amount>` place bid, `s` status, `h` bid history + causal/concurrent analysis, `q` leave.
Server console commands: `close` (end auction, identify and broadcast the winner), `status`, `history`, `log`, `report`, `quit`.
After `close`, bidders see the winner at once and press Enter to exit.

Clients on other machines: the bidder exports a callback object, so each bidder machine must be reachable from the server.
Start the server with `java -Djava.rmi.server.hostname=<server IP> -cp out auction.AuctionServer ...` and each client with
`java -Djava.rmi.server.hostname=<client IP> -cp out auction.AuctionClient <server IP>`; allow the RMI ports in firewalls.

Output (`logs/`): `server_event_log.txt` (written at close: event log + bid history + analysis);
from `run-tests.sh` also one log per bidder and `merged_event_log.txt` (all processes sorted by `(Lamport ts, process ID)`).

## Files
| File | Purpose |
|---|---|
| `LamportClock.java` | `tick()` (internal/send: C=C+1), `receive(Tm)` (C=max(C,Tm)+1) |
| `EventLog.java` | event log (process ID, description, timestamp) + deterministic total order |
| `AuctionMessage.java` | serializable RMI message: sender ID, Lamport ts, status, payload, `lastServerTs` |
| `AuctionInterface.java` | remote interface of the server (register, submitBid, status, history, event log, leave) |
| `BidderCallback.java` | remote callback implemented by bidders (server -> bidder broadcasts) |
| `AuctionServer.java` | validation, highest bid, tie-breaking, broadcasts, termination, history analysis |
| `AuctionClient.java` | bidder process (own clock + log); interactive or driven by tests |
| `AuctionTestRunner.java` | automated end-to-end test of normal / causal / concurrent / tie / invalid cases |

## Key design points
* **Timestamped events:** bid decision (internal) and submission (send) at the bidder; bid reception, validation,
  highest-bid update, every reply and every broadcast send at the server; every reply/broadcast reception at the bidder.
* **Simultaneous bids:** server methods are synchronized, so bids are processed one at a time in a consistent order;
  the history records arrival order, deterministic (Lamport) order and the causal/concurrent relation of each pair.
* **Concurrency detection:** each bid carries `lastServerTs`. All inter-bidder communication goes through the server, so bid X
  causally precedes bid Y iff `Y.lastServerTs > X.serverReceiveTs` (or same process); otherwise they are concurrent.
  Lamport values alone cannot prove concurrency (L(X)<L(Y) does not imply X→Y).
* **Deterministic tie-break (equal amounts / concurrent bids):** higher amount wins; equal amount → smaller Lamport submit
  timestamp wins; equal timestamp → lexicographically smaller process ID wins. The final highest bid is therefore the same
  whatever order concurrent bids happen to reach the server (a later-arriving tie bid with a smaller timestamp replaces the earlier one).
* **Invalid bids rejected** (each a timestamped event): unknown bidder, spoofed process ID, auction closed, bidder left,
  non-positive amount, below starting price, not above current highest (reported as "too low" if the bidder had already seen it,
  or "outbid by a CONCURRENT bid" if not), lost tie-break.
* **Termination:** `closeAuction()` timestamps *AUCTION CLOSED* and *WINNER IDENTIFIED*, broadcasts the winner, rejects later bids.
