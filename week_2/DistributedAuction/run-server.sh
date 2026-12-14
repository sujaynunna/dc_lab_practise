#!/bin/sh
# Usage: ./run-server.sh ["Item name"] [startingPrice] [port]
# Type "close" in this console to end the auction and announce the winner.
set -e
cd "$(dirname "$0")"
./compile.sh
java -cp out auction.AuctionServer "$@"
