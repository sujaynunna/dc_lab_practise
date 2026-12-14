#!/bin/sh
# Automated demo: real RMI server + 4 real RMI clients, concurrent/causal/invalid cases.
# Output -> console and ./logs/
set -e
cd "$(dirname "$0")"
./compile.sh
java -cp out quiz.QuizTestRunner
