@echo off
chcp 65001 >nul
cd /d "%~dp0"
python "%~dp0.github\scripts\local_run.py" %*
