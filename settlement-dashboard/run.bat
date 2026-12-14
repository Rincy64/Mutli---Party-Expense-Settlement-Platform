@echo off
cd /d "%~dp0"
where java >nul 2>nul || (echo Java not found. Install JDK 17 or newer, then run this again. & pause & exit /b 1)
start "" /b cmd /c "timeout /t 4 >nul & start http://localhost:8080"
java Server.java
pause
