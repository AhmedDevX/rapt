@echo off
REM Optional: make a single Rabt.exe (needs internet once). Result: dist\Rabt.exe
cd /d "%~dp0"
py -m pip install pyinstaller
py -m PyInstaller --onefile --noconsole --name Rabt --add-data "ui;ui" rabt_host.py
echo Done. Your file is dist\Rabt.exe
pause
