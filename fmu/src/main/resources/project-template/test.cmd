@echo off
setlocal
if not "%~2"=="" exit /b 2
for %%I in ("%~dp0.") do for %%J in ("%%~fI") do set "PROJECT_NAME=%%~nxJ"
if "%~1"=="" (
    call "%~dp0pack.cmd"
) else (
    call "%~dp0pack.cmd" "%~1"
)
if errorlevel 1 exit /b %errorlevel%
set "VENV=%~dp0dist\.fmpy-venv"
if not exist "%VENV%\Scripts\python.exe" (
    py -3 -m venv "%VENV%"
    if errorlevel 1 exit /b 1
)
"%VENV%\Scripts\python.exe" -m pip install "fmpy[complete]"
if errorlevel 1 exit /b %errorlevel%
"%VENV%\Scripts\python.exe" -m fmpy simulate "%~dp0dist\%PROJECT_NAME%.fmu" --stop-time 8 --show-plot
exit /b %errorlevel%
