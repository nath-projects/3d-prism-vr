@echo off
title PrismVR Studio PC - Lancement
cd /d "%~dp0"

where python >nul 2>&1
if %errorlevel% neq 0 (
    echo [PrismVR] Python n'est pas installe sur ce PC.
    echo Telechargez Python 3 sur https://www.python.org/downloads/ (cochez "Add Python to PATH").
    pause
    exit /b 1
)

python -c "import mss, PIL" >nul 2>&1
if %errorlevel% neq 0 (
    echo [PrismVR] Installation des modules essentiels (mss + pillow)...
    python -m pip install --upgrade mss pillow
    echo [PrismVR] Installation optionnelle de l'acceleration GPU (numpy / simplejpeg / dxcam)...
    python -m pip install numpy >nul 2>&1
    python -m pip install simplejpeg >nul 2>&1
    python -m pip install dxcam >nul 2>&1
)

start "" pythonw "%~dp0PrismVR_PC_App.py"
if %errorlevel% neq 0 (
    python "%~dp0PrismVR_PC_App.py"
)
