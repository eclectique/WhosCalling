@echo off
setlocal EnableExtensions
cd /d "%~dp0"

rem Prefer Android Studio's bundled JBR when present; otherwise JAVA_HOME / PATH is used.
if exist "%ProgramFiles%\Android\Android Studio\jbr\bin\java.exe" set "JAVA_HOME=%ProgramFiles%\Android\Android Studio\jbr"

rem Tests, lint, release build, signature/package/version checks, then dist\AntiSpam-Android-vX.Y.Z.apk (never overwritten).
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File tools\build_release.ps1 %*
if errorlevel 1 (
    echo.
    echo BUILD FAILED
    pause
    exit /b 1
)
pause
