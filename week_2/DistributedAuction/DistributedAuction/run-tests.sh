#!/bin/sh
# Automated demo: real RMI server + 4 real RMI bidders; normal, causal, concurrent, tie-break, invalid cases.
set -e
cd "$(dirname "$0")"
./compile.sh
java -cp out auction.AuctionTestRunner
