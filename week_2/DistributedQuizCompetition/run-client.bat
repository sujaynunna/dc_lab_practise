@echo off
call compile.bat
java -cp out quiz.QuizClient %*
