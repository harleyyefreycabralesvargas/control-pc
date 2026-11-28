@echo off
rem Instala HC Control como servicio de Windows (pide permiso de administrador: UAC). Se puede volver a correr para actualizar.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0instalar.ps1"
echo.
pause
