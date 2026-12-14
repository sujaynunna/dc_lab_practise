@echo off
if not exist out mkdir out
javac --release 8 -Xlint:-options -d out src\auction\*.java
