# Instala HC Control como SERVICIO de Windows (SYSTEM). Hay que correrlo con un administrador: se auto-eleva (UAC).
# Se puede volver a correr para actualizar (reemplaza lo instalado y reinicia el servicio).
#
# Seguridad: un servicio SYSTEM que ejecutara archivos modificables por el usuario seria una escalada de privilegios. Por eso
# el codigo se COPIA a C:\Program Files\HC Control (solo administradores escriben ahi) y el servicio corre desde ahi, con el
# node.exe de C:\Program Files\nodejs. La carpeta de datos C:\ProgramData\HCControl (config.json con la llave, log) solo es
# accesible para SYSTEM y Administradores.
param(
  [string]$AppDataOrigen,   # uso interno: %APPDATA% del usuario que lanzo el instalador (para migrar su config)
  [string]$InicioOrigen,    # uso interno: carpeta Inicio de ese usuario (para quitar el arranque viejo)
  [switch]$SinPausa
)
$ErrorActionPreference = 'Stop'
$origen = $PSScriptRoot
$destino = Join-Path $env:ProgramFiles 'HC Control'
$datos = Join-Path $env:ProgramData 'HCControl'
$node = Join-Path $env:ProgramFiles 'nodejs\node.exe'
$npmCmd = Join-Path $env:ProgramFiles 'nodejs\npm.cmd'
$servicio = 'HCControl'
$sidSystem = '*S-1-5-18'; $sidAdmins = '*S-1-5-32-544'; $sidUsers = '*S-1-5-32-545'

function Es-Admin {
  ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}
# Devuelve las entradas de la ACL que dejan escribir a usuarios normales (Users, Everyone, Authenticated Users), por SID (sirve en cualquier idioma).
function Sid-De($id) { try { $id.Translate([Security.Principal.SecurityIdentifier]).Value } catch { $null } }
function Escritura-Insegura($ruta) {
  $mask = [Security.AccessControl.FileSystemRights]'WriteData, AppendData, Delete, DeleteSubdirectoriesAndFiles, WriteAttributes, WriteExtendedAttributes, ChangePermissions, TakeOwnership'
  (Get-Acl $ruta).Access | Where-Object {
    $_.AccessControlType -eq 'Allow' -and
    (@('S-1-5-32-545', 'S-1-1-0', 'S-1-5-11') -contains (Sid-De $_.IdentityReference)) -and
    (($_.FileSystemRights -band $mask) -ne 0)
  }
}
function Pausa { if (-not $SinPausa) { Read-Host 'Pulsa Enter para cerrar' | Out-Null } }
function Paso($t) { Write-Host "`n>> $t" -ForegroundColor Cyan }

# --- Auto-elevacion: todo el instalador corre como administrador ---
if (-not (Es-Admin)) {
  Write-Host 'Se necesita permiso de administrador (UAC) para instalar el servicio...'
  $a = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', ('"' + $PSCommandPath + '"'),
         '-AppDataOrigen', ('"' + $env:APPDATA + '"'), '-InicioOrigen', ('"' + [Environment]::GetFolderPath('Startup') + '"'))
  if ($SinPausa) { $a += '-SinPausa' }
  try { $p = Start-Process powershell.exe -ArgumentList $a -Verb RunAs -Wait -PassThru } catch { Write-Warning 'Se cancelo el permiso de administrador.'; exit 1 }
  exit $p.ExitCode
}
if (-not $AppDataOrigen) { $AppDataOrigen = $env:APPDATA }
if (-not $InicioOrigen) { $InicioOrigen = [Environment]::GetFolderPath('Startup') }

try {
  Write-Host '=== Instalando HC Control (servicio de Windows) ===' -ForegroundColor Cyan

  # 1) Node: debe estar en Program Files (protegido). Si estuviera en una carpeta del usuario, un servicio SYSTEM no debe usarlo.
  if (-not (Test-Path $node)) { throw "No encuentro Node.js en $node. Instalalo para todos los usuarios desde https://nodejs.org (instala en Program Files) y vuelve a correr." }
  $nodeInseguro = Escritura-Insegura (Split-Path $node)
  if ($nodeInseguro) { throw "La carpeta de Node.js ($(Split-Path $node)) permite escribir a usuarios normales: un servicio SYSTEM no debe ejecutar ese node.exe. Reinstala Node.js para todos los usuarios o corrige los permisos." }
  Write-Host "Node: $node"

  # 2) Compilar los ejecutables (csc de .NET Framework; no hace falta SDK)
  Paso 'Compilando ejecutables'
  $bin = Join-Path $origen 'bin'
  & (Join-Path $origen 'compilar.ps1') -Salida $bin

  # 3) Detener lo viejo: servicio previo (si es una reinstalacion) y agente de usuario del esquema anterior
  Paso 'Deteniendo el agente anterior'
  $svc = Get-Service -Name $servicio -ErrorAction SilentlyContinue
  if ($svc -and $svc.Status -ne 'Stopped') {
    Stop-Service -Name $servicio -Force -ErrorAction SilentlyContinue
    try { $svc.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(30)) } catch { Write-Warning 'El servicio tardo en detenerse.' }
  }
  # agente de usuario viejo: node corriendo agente.js de la carpeta de origen y sus helpers (PowerShell o exes nativos)
  Get-CimInstance Win32_Process -Filter "Name='node.exe' OR Name='powershell.exe' OR Name='hc-control.exe' OR Name='hc-captura.exe'" |
    Where-Object {
      ($_.CommandLine -and ($_.CommandLine -like "*$origen\agente.js*" -or $_.CommandLine -like "*$origen\helper\control.ps1*" -or $_.CommandLine -like "*$origen\helper\captura.ps1*")) -or
      ($_.ExecutablePath -and $_.ExecutablePath -like "$origen\bin\*")
    } |
    ForEach-Object { Write-Host "Cerrando proceso viejo PID $($_.ProcessId) ($($_.Name))"; Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
  # arranque viejo: acceso directo en Inicio y HCControl.vbs
  foreach ($ini in @($InicioOrigen, [Environment]::GetFolderPath('Startup')) | Select-Object -Unique) {
    $lnk = Join-Path $ini 'HC Control.lnk'
    if (Test-Path $lnk) { Remove-Item $lnk -Force; Write-Host "Quitado el acceso directo de Inicio: $lnk" }
  }
  $vbs = Join-Path $origen 'HCControl.vbs'
  if (Test-Path $vbs) { Remove-Item $vbs -Force; Write-Host 'Quitado HCControl.vbs' }
  Start-Sleep -Milliseconds 500

  # 4) Copiar el codigo a Program Files (solo administradores escriben ahi)
  Paso "Copiando a $destino"
  New-Item -ItemType Directory -Force $destino | Out-Null
  foreach ($sub in 'lib', 'bin') { $r = Join-Path $destino $sub; if (Test-Path $r) { Remove-Item $r -Recurse -Force } }
  foreach ($f in 'agente.js', 'cripto.js', 'emparejar.js', 'package.json', 'package-lock.json', 'EMPAREJAR-CELULAR.bat') {
    Copy-Item (Join-Path $origen $f) (Join-Path $destino $f) -Force
  }
  Copy-Item (Join-Path $origen 'lib') (Join-Path $destino 'lib') -Recurse -Force
  New-Item -ItemType Directory -Force (Join-Path $destino 'bin') | Out-Null
  foreach ($e in 'hc-control.exe', 'hc-captura.exe', 'hc-lanzar.exe', 'HCControlServicio.exe') {
    Copy-Item (Join-Path $bin $e) (Join-Path $destino "bin\$e") -Force
  }
  # Comprobacion: ningun usuario normal debe poder escribir en lo instalado (si Program Files tuviera una ACL rara, se aborta).
  if (Escritura-Insegura $destino) {
    Write-Warning "La carpeta $destino permite escribir a usuarios normales; se ajustan los permisos."
    & icacls.exe $destino /inheritance:r /grant:r "${sidSystem}:(OI)(CI)F" "${sidAdmins}:(OI)(CI)F" "${sidUsers}:(OI)(CI)RX" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'No se pudieron ajustar los permisos de la carpeta de instalacion.' }
  }

  # 5) Dependencias, instaladas DENTRO de Program Files desde package-lock.json (no se copia node_modules del usuario)
  Paso 'Instalando dependencias (npm ci)'
  Push-Location $destino
  try {
    $env:PATH = (Split-Path $node) + ';' + $env:PATH
    & $npmCmd ci --omit=dev --ignore-scripts --no-audit --no-fund
    if ($LASTEXITCODE -ne 0) {
      Write-Warning 'npm ci fallo (?sin internet?). Se copian las dependencias ya instaladas de la carpeta de origen.'
      if (Test-Path (Join-Path $destino 'node_modules')) { Remove-Item (Join-Path $destino 'node_modules') -Recurse -Force }
      if (-not (Test-Path (Join-Path $origen 'node_modules'))) { throw 'No hay node_modules en el origen. Conectate a internet y vuelve a correr el instalador.' }
      Copy-Item (Join-Path $origen 'node_modules') (Join-Path $destino 'node_modules') -Recurse -Force
    }
  } finally { Pop-Location }

  # 6) Carpeta de datos: solo SYSTEM y Administradores (sin herencia)
  Paso "Preparando $datos"
  New-Item -ItemType Directory -Force $datos | Out-Null
  & icacls.exe $datos /inheritance:r /grant:r "${sidSystem}:(OI)(CI)F" "${sidAdmins}:(OI)(CI)F" | Out-Null
  if ($LASTEXITCODE -ne 0) { throw 'No se pudieron fijar los permisos de la carpeta de datos.' }

  # 7) Migrar la configuracion del esquema anterior (id + llave + acciones): el celular no tiene que emparejar otra vez
  $cfgNuevo = Join-Path $datos 'config.json'
  $cfgViejo = Join-Path $AppDataOrigen 'HCControl\config.json'
  if (Test-Path $cfgViejo) {
    if (-not (Test-Path $cfgNuevo)) {
      Copy-Item $cfgViejo $cfgNuevo
      & icacls.exe $cfgNuevo /inheritance:r /grant:r "${sidSystem}:F" "${sidAdmins}:F" | Out-Null
      if ($LASTEXITCODE -ne 0) { Remove-Item $cfgNuevo -Force; throw 'No se pudieron fijar los permisos del config migrado.' }
      Write-Host 'Configuracion migrada (id, llave y acciones): el celular sigue emparejado.'
    } else {
      Write-Host 'Ya habia una configuracion nueva en ProgramData: se conserva y se descarta la vieja.'
    }
    # la llave ya no debe quedar en una carpeta que lee cualquier programa del usuario
    Remove-Item $cfgViejo -Force
    Remove-Item ($cfgViejo + '.tmp') -Force -ErrorAction SilentlyContinue
    Write-Host "Borrado el config viejo: $cfgViejo"
  }

  # 8) Crear o actualizar el servicio (LocalSystem, inicio automatico, reiniciar si falla)
  Paso 'Configurando el servicio'
  $exeSvc = Join-Path $destino 'bin\HCControlServicio.exe'
  $binPath = '"' + $exeSvc + '" "' + $node + '"'
  if (Get-Service -Name $servicio -ErrorAction SilentlyContinue) {
    # sc.exe config con comillas embebidas en binPath es fragil: se borra y se crea de nuevo
    & sc.exe delete $servicio | Out-Null
    for ($i = 0; $i -lt 20 -and (Get-Service -Name $servicio -ErrorAction SilentlyContinue); $i++) { Start-Sleep -Milliseconds 500 }
  }
  New-Service -Name $servicio -BinaryPathName $binPath -DisplayName 'HC Control' -StartupType Automatic `
    -Description 'Agente de HC Control: deja controlar este PC (incluida la pantalla de bloqueo y los avisos de UAC) desde el celular emparejado.' | Out-Null
  & sc.exe failure $servicio reset= 86400 actions= restart/5000/restart/5000/restart/30000 | Out-Null
  & sc.exe failureflag $servicio 1 | Out-Null

  # 9) Firewall: las reglas existentes se dejan como estan; solo se crean si faltan (perfil privado)
  $puerto = 8765
  try { if (Test-Path $cfgNuevo) { $p = (Get-Content $cfgNuevo -Raw | ConvertFrom-Json).puerto; if ($p) { $puerto = [int]$p } } } catch {}
  foreach ($r in @(@('HC Control (TCP)', 'TCP', $puerto), @('HC Control (UDP)', 'UDP', 8766))) {
    if (-not (Get-NetFirewallRule -DisplayName $r[0] -ErrorAction SilentlyContinue)) {
      New-NetFirewallRule -DisplayName $r[0] -Direction Inbound -Action Allow -Protocol $r[1] -LocalPort $r[2] -Profile Private | Out-Null
      Write-Host "Regla de firewall creada: $($r[0]) (solo perfil privado)"
    }
  }

  # 10) Arrancar y comprobar
  Paso 'Arrancando el servicio'
  Start-Service -Name $servicio
  $listo = $false
  for ($i = 0; $i -lt 40 -and -not $listo; $i++) {
    Start-Sleep -Milliseconds 500
    try { $c = New-Object Net.Sockets.TcpClient; $c.Connect('127.0.0.1', $puerto); $c.Close(); $listo = $true } catch {}
  }
  if (-not $listo) {
    Write-Warning "El agente no responde en el puerto $puerto. Revisa $datos\servicio.log y $datos\agente.log"
    Pausa; exit 1
  }
  Write-Host "`nListo: el servicio HC Control esta corriendo (puerto $puerto)." -ForegroundColor Green
  Write-Host 'El celular ya emparejado se reconecta solo. Para emparejar otro: EMPAREJAR-CELULAR.bat'
  Write-Host "Log: $datos\agente.log"
  Pausa
} catch {
  Write-Host "`nERROR: $($_.Exception.Message)" -ForegroundColor Red
  Pausa
  exit 1
}
