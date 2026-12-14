#!/bin/sh
# Usage: ./run-client.sh [serverHost] [port]
set -e
cd "$(dirname "$0")"
./compile.sh
java -cp out auction.AuctionClient "$@"
