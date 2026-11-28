@echo off
rem Empareja un celular: pide permiso de administrador (UAC) y dibuja el QR en esta ventana.
rem   EMPAREJAR-CELULAR.bat           muestra el QR actual
rem   EMPAREJAR-CELULAR.bat --enlace  ademas imprime el enlace hccontrol:// (para pegarlo a mano en la app)
rem   EMPAREJAR-CELULAR.bat --nuevo   genera una llave nueva (el celular anterior deja de funcionar)
rem Ejecuta la copia INSTALADA en Program Files (solo un administrador puede modificarla), nunca el codigo de esta carpeta.
setlocal
chcp 65001 >nul
if /i "%~1"=="/e" goto :admin
fltmc >nul 2>&1 && goto :admin
powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -ArgumentList '/e %*' -Verb RunAs"
exit /b
:admin
set "ARG="
set "ARG2="
if /i "%~1"=="--nuevo" set "ARG=--nuevo"
if /i "%~2"=="--nuevo" set "ARG=--nuevo"
if /i "%~1"=="--enlace" set "ARG2=--enlace"
if /i "%~2"=="--enlace" set "ARG2=--enlace"
if /i "%~3"=="--enlace" set "ARG2=--enlace"
if /i "%~3"=="--nuevo" set "ARG=--nuevo"
set "RAIZ=%ProgramFiles%\HC Control"
set "NODE=%ProgramFiles%\nodejs\node.exe"
title HC Control - Emparejar celular
if not exist "%RAIZ%\emparejar.js" (
  echo HC Control no esta instalado. Ejecuta primero INSTALAR-HC-CONTROL.bat
  goto :fin
)
if not exist "%NODE%" (
  echo No encuentro Node.js en "%NODE%".
  goto :fin
)
"%NODE%" "%RAIZ%\emparejar.js" %ARG% %ARG2%
:fin
echo.
echo Pulsa una tecla para cerrar esta ventana...
pause >nul
