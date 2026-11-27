@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo.
echo Test items, e.g. 72,124,127 or 80-92  (empty = run all)
set /p ONLY=Items: 
python "%~dp0.github\scripts\local_run.py" %ONLY%
