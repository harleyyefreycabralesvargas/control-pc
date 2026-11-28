# Compila los ejecutables de HC Control con el csc de .NET Framework 4.x (no hace falta el SDK de .NET).
#   hc-control.exe        helper de mouse/teclado/volumen/portapapeles/energia (corre en la sesion del usuario)
#   hc-captura.exe        helper de captura de pantalla
#   hc-lanzar.exe         lanza los helpers en la sesion de consola con token SYSTEM / ejecuta cosas como el usuario
#   HCControlServicio.exe el servicio de Windows que supervisa al agente
# Uso: powershell -ExecutionPolicy Bypass -File compilar.ps1 [-Salida <carpeta>]   (por defecto agente\bin)
param([string]$Salida)
$ErrorActionPreference = 'Stop'
$dir = $PSScriptRoot
if (-not $Salida) { $Salida = Join-Path $dir 'bin' }
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path $csc)) { throw "No encuentro csc.exe de .NET Framework en $csc" }
New-Item -ItemType Directory -Force $Salida | Out-Null
$h = Join-Path $dir 'helper'
$comun = Join-Path $h 'hc-comun.cs'

function Compilar([string]$nombre, [string[]]$fuentes, [string[]]$refs, [string[]]$extra = @()) {
  $out = Join-Path $Salida $nombre
  $args2 = @('/nologo', '/target:exe', '/optimize+', '/debug-', '/platform:x64', '/codepage:65001', "/out:$out") + $extra + ($refs | ForEach-Object { "/reference:$_" }) + $fuentes
  & $csc @args2
  if ($LASTEXITCODE -ne 0) { throw "Fallo la compilacion de $nombre (codigo $LASTEXITCODE)" }
  Write-Host "OK  $nombre"
}

Compilar 'hc-control.exe' @((Join-Path $h 'hc-control.cs'), $comun) @('System.dll', 'System.Core.dll', 'System.Web.Extensions.dll', 'System.Windows.Forms.dll', 'System.Management.dll', 'System.Drawing.dll')
Compilar 'hc-captura.exe' @((Join-Path $h 'hc-captura.cs'), $comun) @('System.dll', 'System.Core.dll', 'System.Web.Extensions.dll', 'System.Drawing.dll') @('/unsafe+')
Compilar 'hc-lanzar.exe' @((Join-Path $h 'hc-lanzar.cs'), $comun) @('System.dll', 'System.Core.dll')
Compilar 'HCControlServicio.exe' @((Join-Path $h 'servicio.cs')) @('System.dll', 'System.Core.dll', 'System.ServiceProcess.dll')
