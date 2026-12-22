@echo off
setlocal
cd /d "%~dp0.."

where py >nul 2>nul
if not errorlevel 1 goto use_py
where python >nul 2>nul
if not errorlevel 1 goto use_python

echo ERROR: Python 3.10+ is required. Install Python and try again.
set "RC=1"
goto finish

:use_py
py -3 "%~dp0setup_firebase.py" %*
set "RC=%errorlevel%"
goto finish

:use_python
python "%~dp0setup_firebase.py" %*
set "RC=%errorlevel%"
goto finish

:finish
if "%~1"=="" pause
exit /b %RC%
