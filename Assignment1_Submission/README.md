# Assignment 1: Java RMI and State Machine Modelling

| Item to submit | Where it is |
|---|---|
| State transition diagrams | `diagrams/` and the report |
| Architecture diagram | `diagrams/0_architecture.png` and the report |
| RMI interface design | report, and the `*Service.java` files |
| Source code | `tic_tac_toe/`, `nim_game/`, `code_breaking/`, `treasure_hunt/` |
| Test cases | `tests/`, output in `test_results.txt`, tables in the report |

## Compile (run from this folder)

    javac -d out tic_tac_toe/*.java nim_game/*.java code_breaking/*.java treasure_hunt/*.java tests/*.java

## Run all tests (port 1099 must be free)

    java -cp out RunAllTests

## Play
Run one game server at a time. Open each command in its own terminal.

| Game | Server | Clients |
|---|---|---|
| Tic-Tac-Toe | `java -cp out tic_tac_toe.TicTacToeServer` | `java -cp out tic_tac_toe.TicTacToeClient` (x2) |
| Nim | `java -cp out nim_game.NimServer 3 30 3,4,5` | `java -cp out nim_game.NimClient` (x3) |
| Mastermind | `java -cp out code_breaking.MastermindServer 2 10 5` | `java -cp out code_breaking.NodeServer 1`, `java -cp out code_breaking.NodeServer 2`, then `java -cp out code_breaking.MastermindClient` |
| Treasure Hunt | `java -cp out TreasureHuntServer 8 3 20 10` | `java -cp out TreasureHuntClient` (any number) |

Server arguments: Nim = players, turn time limit (s), piles.
Mastermind = nodes (1-4), attempts, node time limit (s), optional secret.
Treasure Hunt = grid size, treasures, energy, disconnect time limit (s), optional seed.

## Across several machines
Start the server (and each Mastermind node) with `-Djava.rmi.server.hostname=<that machine's IP>`.
Pass the server's IP to clients as the first argument, and to a node as the second
(`NodeServer 1 <server-ip>`). Allow Java through the firewall.
