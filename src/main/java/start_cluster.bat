@echo off
REM ══════════════════════════════════════════════════════════════════════
REM  start_cluster.bat
REM  Launches: RMI AuthService + 3x RestApiServer (8080/8081/8082) + NGINX
REM
REM  !! EDIT THE TWO PATHS BELOW TO MATCH YOUR MACHINE !!
REM ══════════════════════════════════════════════════════════════════════

SET SRC=C:\Users\ahmed\Desktop\TPs\Systèmes Distribués\TP\Partie01-02_Implementation_SMTP_POP3\Partie01-02\src\main\java
SET LIB=C:\Users\ahmed\Desktop\TPs\Systèmes Distribués\TP\Partie01-02_Implementation_SMTP_POP3\Partie01-02\libs\*
SET NGINX_DIR=C:\nginx

REM ── 0. RMI Auth service (if not already running) ──────────────────────
echo [CLUSTER] Starting RMI AuthService...
start "RMI-Auth" cmd /k "cd /d %SRC% && java -cp ".;%LIB%" org.example.auth.AuthRMIServer"
timeout /t 3 /nobreak >nul

REM ── 1. Three RestApiServer instances ──────────────────────────────────
echo [CLUSTER] Starting RestApiServer on port 8080...
start "API-8080" cmd /k "cd /d %SRC% && java -cp ".;%LIB%" org.example.RestApiServer 8080"
timeout /t 2 /nobreak >nul

echo [CLUSTER] Starting RestApiServer on port 8081...
start "API-8081" cmd /k "cd /d %SRC% && java -cp ".;%LIB%" org.example.RestApiServer 8081"
timeout /t 2 /nobreak >nul

echo [CLUSTER] Starting RestApiServer on port 8082...
start "API-8082" cmd /k "cd /d %SRC% && java -cp ".;%LIB%" org.example.RestApiServer 8082"
timeout /t 3 /nobreak >nul

REM ── 2. NGINX load balancer ─────────────────────────────────────────────
echo [CLUSTER] Starting NGINX on port 8000...
cd /d %NGINX_DIR%
start "NGINX" nginx.exe

echo.
echo ══════════════════════════════════════════════════════
echo   CLUSTER IS UP
echo.
echo   Web UI  →  http://localhost:8000          (load balanced)
echo   Direct  →  http://localhost:8080  (backend 1)
echo             http://localhost:8081  (backend 2)
echo             http://localhost:8082  (backend 3)
echo.
echo   NGINX access log:  %NGINX_DIR%\logs\access.log
echo   NGINX error  log:  %NGINX_DIR%\logs\error.log
echo ══════════════════════════════════════════════════════
pause