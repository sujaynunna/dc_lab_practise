#!/bin/sh
set -e
mkdir -p out
javac --release 8 -Xlint:-options -d out src/auction/*.java
echo 'Compilation successful.'
