#!/bin/sh
# Usage: ./run-server.sh [minPlayersToAutoStart] [port]
# With no argument, type "start" in this console when all players have joined.
set -e
cd "$(dirname "$0")"
./compile.sh
java -cp out quiz.QuizServer "$@"
