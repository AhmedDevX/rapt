@echo off
cd /d "%~dp0"
where pyw >nul 2>nul && (start "" pyw rabt_host.py & goto :eof)
where pythonw >nul 2>nul && (start "" pythonw rabt_host.py & goto :eof)
where py >nul 2>nul && (py rabt_host.py & goto :eof)
where python >nul 2>nul && (python rabt_host.py & goto :eof)
echo Python is not installed. Install it from python.org (tick "Add to PATH"), then run this again.
pause
