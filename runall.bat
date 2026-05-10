@echo off
setlocal

cd /d "%~dp0"

if /I "%~1"=="-c" goto compile
if /I "%~1"=="--compile" goto compile
if /I "%~1"=="-h" goto help
if /I "%~1"=="--help" goto help

if not exist "target\classes\org\example\MailSuiteLauncher.class" (
  call "%~f0" -c
  if errorlevel 1 exit /b 1
)

if not defined MAIL_HOST set "MAIL_HOST=127.0.0.1"
if not defined MAIL_SMTP_PORT set "MAIL_SMTP_PORT=2525"
if not defined MAIL_POP3_PORT set "MAIL_POP3_PORT=8110"
if not defined MAIL_IMAP_PORT set "MAIL_IMAP_PORT=8143"
if not defined MAIL_API_PORT set "MAIL_API_PORT=8080"
if not defined MAIL_AUTH_PORT set "MAIL_AUTH_PORT=1099"

set "CP=target\classes;lib\mysql-connector-j-8.0.33.jar"

echo [runall] Starting full mail lab stack...
echo [runall] Host : %MAIL_HOST%
echo [runall] SMTP : %MAIL_SMTP_PORT%
echo [runall] POP3 : %MAIL_POP3_PORT%
echo [runall] IMAP : %MAIL_IMAP_PORT%
echo [runall] API  : %MAIL_API_PORT%
echo [runall] AUTH : %MAIL_AUTH_PORT%
echo.
echo [runall] Close the Java window or press Ctrl+C there to stop everything.
start "MailLab Stack" cmd /k "cd /d %CD% && set MAIL_HOST=%MAIL_HOST% && set MAIL_SMTP_PORT=%MAIL_SMTP_PORT% && set MAIL_POP3_PORT=%MAIL_POP3_PORT% && set MAIL_IMAP_PORT=%MAIL_IMAP_PORT% && set MAIL_API_PORT=%MAIL_API_PORT% && set MAIL_AUTH_PORT=%MAIL_AUTH_PORT% && java -cp ""%CP%"" org.example.MailSuiteLauncher"

timeout /t 3 /nobreak >nul
start "" "http://%MAIL_HOST%:%MAIL_API_PORT%/"
exit /b 0

:compile
echo [runall] Compiling project with Maven...
mvn -q -DskipTests compile
if errorlevel 1 (
  echo [runall] Compilation failed.
  exit /b 1
)
echo [runall] Compilation finished.
exit /b 0

:help
echo Usage:
echo   runall.bat -c      Compile the project
echo   runall.bat         Start SMTP, POP3, IMAP, Auth RMI, and the web interface
exit /b 0
