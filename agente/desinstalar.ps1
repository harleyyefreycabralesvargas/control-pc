# Desinstala HC Control: detiene y elimina el servicio, borra C:\Program Files\HC Control y quita las reglas de firewall.
# Necesita administrador: se auto-eleva (UAC). NO borra C:\ProgramData\HCControl (config.json con la llave y el log)
# salvo que se pida con -BorrarConfig; asi, al volver a instalar, el celular sigue emparejado.
param(
  [switch]$BorrarConfig,
  [switch]$SinPausa
)
$ErrorActionPreference = 'Stop'
$destino = Join-Path $env:ProgramFiles 'HC Control'
$datos = Join-Path $env:ProgramData 'HCControl'
$servicio = 'HCControl'

function Es-Admin {
  ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}
function Pausa { if (-not $SinPausa) { Read-Host 'Pulsa Enter para cerrar' | Out-Null } }

if (-not (Es-Admin)) {
  Write-Host 'Se necesita permiso de administrador (UAC) para desinstalar el servicio...'
  $a = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', ('"' + $PSCommandPath + '"'))
  if ($BorrarConfig) { $a += '-BorrarConfig' }
  if ($SinPausa) { $a += '-SinPausa' }
  try { $p = Start-Process powershell.exe -ArgumentList $a -Verb RunAs -Wait -PassThru } catch { Write-Warning 'Se cancelo el permiso de administrador.'; exit 1 }
  exit $p.ExitCode
}

try {
  Write-Host '=== Desinstalando HC Control ===' -ForegroundColor Cyan

  # 1) Detener y eliminar el servicio
  $svc = Get-Service -Name $servicio -ErrorAction SilentlyContinue
  if ($svc) {
    if ($svc.Status -ne 'Stopped') {
      Stop-Service -Name $servicio -Force -ErrorAction SilentlyContinue
      try { $svc.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30)) } catch { Write-Warning 'El servicio tardo en detenerse.' }
    }
    & sc.exe delete $servicio | Out-Null
    Write-Host 'Servicio eliminado.'
  } else { Write-Host 'El servicio no estaba instalado.' }

  # 2) Procesos que hayan quedado (helpers nativos)
  Get-CimInstance Win32_Process -Filter "Name='hc-control.exe' OR Name='hc-captura.exe' OR Name='hc-lanzar.exe' OR Name='HCControlServicio.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.ExecutablePath -and $_.ExecutablePath -like "$destino\*" } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
  Get-CimInstance Win32_Process -Filter "Name='node.exe'" -ErrorAction SilentlyContinue |
    Where-Object { $_.CommandLine -and $_.CommandLine -like "*$destino\agente.js*" } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
  Start-Sleep -Milliseconds 500

  # 3) Archivos instalados (la ruta se comprueba para no borrar nada distinto)
  if ((Split-Path $destino -Leaf) -eq 'HC Control' -and (Test-Path $destino)) {
    Remove-Item $destino -Recurse -Force
    Write-Host "Borrado: $destino"
  }

  # 4) Firewall
  foreach ($n in 'HC Control (TCP)', 'HC Control (UDP)') {
    Get-NetFirewallRule -DisplayName $n -ErrorAction SilentlyContinue | Remove-NetFirewallRule
  }
  Write-Host 'Reglas de firewall quitadas.'

  # 5) Configuracion (solo si se pide)
  if ($BorrarConfig) {
    if ((Split-Path $datos -Leaf) -eq 'HCControl' -and (Test-Path $datos)) { Remove-Item $datos -Recurse -Force; Write-Host "Borrada la configuracion y los logs: $datos" }
  } else {
    Write-Host "Se conserva la configuracion en $datos (config.json con la llave). Usa -BorrarConfig para borrarla."
  }
  Write-Host 'Listo.' -ForegroundColor Green
  Pausa
} catch {
  Write-Host "`nERROR: $($_.Exception.Message)" -ForegroundColor Red
  Pausa
  exit 1
}
