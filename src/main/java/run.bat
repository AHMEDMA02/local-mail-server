@echo off
REM ============================================================
REM  run.bat — compile and launch mail servers
REM ============================================================

SET LIB=..\..\..\lib
SET CP=.;%LIB%\*
SET SRC=org\example

IF "%1"=="compile" GOTO compile
IF "%1"=="auth"    GOTO auth
IF "%1"=="smtp"    GOTO smtp
IF "%1"=="pop3"    GOTO pop3
IF "%1"=="imap"    GOTO imap
IF "%1"=="token"   GOTO token
IF "%1"=="all"     GOTO all

echo Usage: run.bat [compile^|auth^|smtp^|pop3^|imap^|token^|all]
GOTO end

:compile
echo [*] Compiling all classes...
javac -cp "%CP%" %SRC%\auth\*.java
javac -cp "%CP%" %SRC%\*.java
echo [OK] Compilation done.
GOTO end

:auth
echo [*] Starting RMI Auth Server on port 1099...
java -cp "%CP%" org.example.auth.AuthRMIServer
GOTO end

:smtp
echo [*] Starting SMTP Server on port 25...
java -cp "%CP%" org.example.SmtpServer
GOTO end

:pop3
echo [*] Starting POP3 Server on port 110...
java -cp "%CP%" org.example.Pop3Server
GOTO end

:imap
echo [*] Starting IMAP Server on port 143...
java -cp "%CP%" org.example.ImapServer
GOTO end

:token
echo [*] Running GetToken...
java -cp "%CP%" org.example.GetToken
GOTO end

:all
CALL :compile
echo.
echo [*] Now open 4 terminals and run:
echo     run.bat auth
echo     run.bat smtp
echo     run.bat pop3
echo     run.bat imap
GOTO end

:end