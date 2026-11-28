# HC Control — protocolo agente (PC) ↔ app (POCO)

Contrato entre `agente/` (Node, Windows) y `android/` (com.arley.control). Si cambias algo aquí, cambia los dos lados.

## Emparejamiento (QR)

El agente guarda su configuración en `C:\ProgramData\HCControl\config.json` (id, nombre, llave de 32 bytes, puerto, acciones),
legible solo por SYSTEM y Administradores. `EMPAREJAR-CELULAR.bat` (pide permiso de administrador) ejecuta `emparejar.js`,
que dibuja en la consola un QR con (ya no hay página web ni `/qr.png`):

```
hccontrol://emparejar?d=<base64url(JSON)>
JSON = {"v":1,"id":"<id del PC, 12 hex>","n":"MI-PC","k":"<llave base64>","p":8765,"ips":["192.168.1.2", ...]}
```

`EMPAREJAR-CELULAR.bat --nuevo` genera otra llave: el celular anterior deja de funcionar (el servicio vigila el config y corta su
sesión con 4002). `--enlace` imprime además el enlace `hccontrol://…` (para pegarlo a mano en la app).

## Descubrimiento (UDP 8766)

La IP del PC cambia (DHCP, hotspot, Tailscale). El celular manda por broadcast `HCC?<id>`; el agente con ese id
responde `HCC!<id>:<puerto>` y el celular toma la IP del origen del paquete. Sin el id no responde nada.

## Conexión (WebSocket `ws://<ip>:<puerto>/ws`)

1. El agente manda en claro: `{"hola":1,"id":"<id>","sn":"<16 bytes base64>"}` (sn = nonce de sesión).
2. A partir de ahí TODO va cifrado, en ambos sentidos, como texto: `base64( iv[12] | cifrado | tag[16] )`,
   AES-256-GCM con la llave del QR y AAD = `sn(16 bytes) | dirección(1 byte)` (1 = celular→PC, 2 = PC→celular).
3. Cada mensaje en claro es JSON con `"s"`: número de secuencia de ese sentido, empieza en 1 y siempre sube.
   Un mensaje repetido, viejo, de otra sesión o con otra llave se rechaza y se cierra la conexión.
4. El primer mensaje del celular debe ser `{"s":1,"c":"auth","cn":"<16 bytes aleatorios base64>","disp":"POCO"}`.
   El agente responde `{"e":"bienvenido","cn":"<el mismo cn>",...}`; el celular cierra si `cn` no coincide
   (así un PC falso no puede repetir respuestas de otra sesión). Sin autenticarse en 5 s, el agente cierra.
   Cualquier mensaje que no descifre → el agente cierra la conexión sin responder.
5. Un solo celular conectado a la vez: si llega otro autenticado, el anterior se cierra.
6. Keepalive: el celular manda `{"c":"ping"}` cada 10 s; sin nada en 30 s, el agente cierra.

## Límites del agente

- `ws` con `maxPayload` = 1 MB. Archivos: máx. 2 GB, solo uno a la vez; el nombre se limpia
  (sin rutas, sin `..`, sin caracteres inválidos de Windows) y si existe se agrega " (2)", " (3)"…
- El agente no sirve ninguna página: cualquier petición HTTP normal recibe 404 (antes `/emparejar` y `/qr.png` dejaban a
  cualquier proceso local leer la llave). `/ws` no sirve nada sin autenticarse.
- Nunca se ejecuta texto que venga del celular como comando de shell: solo lo de esta tabla y las
  acciones definidas a mano en `config.json` (`acciones: [{id, nombre, cmd, args[]}]`, con `execFile`, sin shell).

## Comandos (celular → PC): `{"s":n,"c":"<comando>","r":<id opcional>, ...}`

Si trae `"r"`, el agente responde `{"s":m,"r":<id>,"ok":true|false,"d":{...},"error":"..."}`.

| c | campos | qué hace |
|---|---|---|
| auth | | primer mensaje |
| energia | a: apagar, reiniciar, suspender, hibernar, bloquear, cerrar_sesion, pantalla_off, cancelar; seg (demora para apagar/reiniciar) | |
| m | x, y (relativos, px) | mover el mouse (sin respuesta) |
| boton | b: izq/der/medio; a: click/doble/abajo/arriba | |
| rueda | y (+ arriba), x | delta crudo de Windows: 120 = una muesca (se aceptan valores intermedios para scroll suave), límite ±12000 |
| texto | t | escribe texto (unicode) |
| ping | | keepalive (sin respuesta) |
| tecla | k (nombre), mods: [ctrl, alt, shift, win] | nombres: a-z, 0-9, f1-f12, enter, esc, tab, backspace, suprimir, espacio, arriba, abajo, izquierda, derecha, inicio, fin, repag, avpag, imprpant, menu, win, insertar |
| media | k: play, siguiente, anterior, stop | teclas multimedia |
| volumen | n (0-100) o delta (±) o mute: true (alterna) / false (quita mute); sin campos = solo lee. Responde d {volumen, mute} | |
| brillo | n (0-100) | |
| clip_get | | `d.t` = texto del portapapeles del PC |
| clip_set | t | pone texto en el portapapeles del PC |
| abrir | url (http/https) | lo abre en el navegador del PC |
| archivo_ini | id, nombre, tam | empieza a recibir un archivo |
| archivo_parte | id, i (n.º de parte, empieza en 0, consecutivas), b (base64, ≤ 256 KB) | |
| archivo_fin | id | lo guarda en `Descargas\HC Control` del usuario con sesión iniciada (dueño = ese usuario) y responde `d.ruta` (archivo_ini responde `d.nombre`, el nombre final limpio) |
| acciones | | `d.lista` = [{id, nombre}] de las acciones del config |
| accion | id | ejecuta esa acción del config |

## Eventos (PC → celular): `{"s":n,"e":"<evento>", ...}`

| e | campos |
|---|---|
| bienvenido | cn, nombre, version, pantalla {ancho, alto}, ips (las IPv4 actuales del PC, incluida la de Tailscale 100.x: el celular las agrega a las guardadas) |
| clip | t — el portapapeles del PC cambió (texto, ≤ 100 KB); el celular lo ofrece, no lo copia solo |
| estado | por defecto cada 2 s: cpu (%), ram {usada, total} (MB), disco {libre, total} (GB), bateria {n, cargando} o null, volumen, mute, brillo (o null), ventana {titulo, app}, activo (s), escritorio. Con `estado_cfg` (v1.4) puede ser solo `{escritorio}` cada 5 s o no mandarse |

## Cierres del WebSocket (código)

- 4001: se conectó otro celular (este queda desplazado; no reintentar en bucle, avisar).
- 4002: el PC generó una llave nueva → "Este celular ya no está emparejado. Escanea el QR otra vez."
- Energía: el `ok` llega ~250 ms antes de ejecutar (luego el PC se apaga/duerme y la conexión se corta: es normal).

## Ver la pantalla (v1.1)

Comandos (celular → PC):

| c | campos | qué hace |
|---|---|---|
| pantalla_ini | ancho (máx. px del cuadro, 480-1920, por defecto 1280), calidad (JPEG 20-90, por defecto 60), fps (1-20, por defecto 10) | empieza a mandar cuadros; responde d {ancho, alto} = tamaño real del escritorio (monitor principal) |
| pantalla_cfg | mismos campos | cambia calidad/tamaño/fps sin cortar |
| pantalla_ack | n | el celular ya mostró el cuadro n (control de flujo) |
| pantalla_fin | | deja de mandar cuadros (también al desconectarse) |
| m_abs | x, y (0..1, fracción del monitor principal) | pone el cursor ahí (sin respuesta, se acumula: solo cuenta la última posición) |

Evento (PC → celular): `{"e":"cuadro","n":<n.º>,"w":<px>,"h":<px>,"b":"<JPEG base64>"}`

- El cursor va dibujado dentro del cuadro.
- Control de flujo: el agente nunca tiene más de 2 cuadros sin `pantalla_ack`; si el celular va lento, el agente
  espera (y manda el cuadro más reciente, no los viejos). Así no se acumula retraso.
- Si la imagen no cambió desde el último cuadro, el agente no lo manda (ahorra datos); manda uno de todas formas cada ~2 s
  (cada ~10 s si la pantalla lleva más de 10 s quieta; ver "Ahorro de energía v1.4").
- Un cuadro debe caber en `maxPayload` (1 MB): si el JPEG cifrado no cabe, el agente baja la calidad de ese cuadro.
- Pantalla bloqueada / UAC (escritorio seguro): la captura falla → el agente manda `{"e":"pantalla_error","t":"..."}`
  una vez y sigue intentando cada 1 s.
- La captura corre en un proceso helper APARTE del de mouse/teclado, para no meter latencia al control.
- `pantalla_ack` con `"r"` responde `{ok:true}` enseguida (no espera la cola de comandos): la app lo usa cada ~1 s como sonda de
  latencia; la respuesta viaja detrás de los cuadros ya encolados, así que mide también el atasco de la red. El ack es acumulativo
  (un `n` mayor cubre los anteriores) y un `n` mayor que el último cuadro enviado se recorta a ese último.
- `m_abs` entra en la misma cola ordenada que `boton`, para que "mover + clic" y "arrastrar" lleguen en orden.
- Cuadros de respaldo: la captura (`bin/hc-captura.exe`) usa DPI-aware (per-monitor v2); el tamaño `{ancho, alto}` de `pantalla_ini`
  son píxeles reales del monitor principal. El JPEG del cuadro nunca pasa de ~500 KB (baja la calidad de ese cuadro hasta que quepa).

## Control total: pantalla de bloqueo y avisos de administrador (v1.2)

El agente corre como servicio de Windows (SYSTEM), así que ve y controla también el escritorio seguro
(pantalla de bloqueo / inicio de sesión y avisos de UAC) y las ventanas de administrador.

- `estado` agrega `escritorio`: `"normal"` | `"bloqueo"` (pantalla de bloqueo o de inicio de sesión) |
  `"seguro"` (aviso de UAC u otro escritorio seguro) | `"sin_sesion"` (nadie ha iniciado sesión).
- Nuevo comando `desbloquear` {pin}: despierta la pantalla de bloqueo (espacio), espera a que aparezca el campo
  y escribe el PIN/contraseña + Enter. Responde ok cuando lo escribió (no garantiza que fuera correcto: el celular
  mira `escritorio` en los siguientes `estado`). El PIN NUNCA se registra en el log ni se guarda en ningún lado
  (ni en el PC ni en el celular).
- `pantalla_error` ya no sale en bloqueo/UAC; solo si la captura falla de verdad (el texto ya no habla de bloqueo).
- La clave: texto de 1 a 128 caracteres sin caracteres de control. Solo se acepta con `escritorio` = `bloqueo` o `sin_sesion`
  (si no: error "El PC no está bloqueado"). Las cifras 0-9 se teclean como teclas reales y el resto como texto unicode.
  Ctrl+Alt+Supr no se puede inyectar: si el inicio de sesión lo exigiera, haría falta `SendSAS` + la política `SoftwareSASGeneration`
  (NO está activado).
- `energia`: `bloquear` (LockWorkStation con el token del usuario) y `cerrar_sesion` (WTSLogoffSession) actúan sobre la sesión del
  usuario; sin sesión iniciada `cerrar_sesion`, `abrir` y `accion` responden "Primero inicia sesión en el PC".
- `abrir` y las acciones del config se ejecutan como el usuario que inició sesión (nunca como SYSTEM);
  sin sesión iniciada responden error "Primero inicia sesión en el PC".
- Emparejar ya no es una página web: `EMPAREJAR-CELULAR.bat` pide permiso de administrador y muestra el QR en
  esa ventana (así ningún programa sin permisos puede leer la llave). La llave vive en
  `C:\ProgramData\HCControl\config.json`, legible solo por SYSTEM y Administradores.

## Historial del portapapeles (v1.3)

El agente guarda en MEMORIA (nunca en disco) los últimos 50 textos copiados en el PC (≤ 100 KB cada uno), aunque el
celular no esté conectado. Respeta a los gestores de contraseñas: no guarda lo que venga marcado con los formatos
`ExcludeClipboardContentFromMonitorProcessing` o `CanIncludeInClipboardHistory` = 0, ni nada mientras el escritorio
no sea "normal". Repetidos: se sube al principio en vez de duplicar. Se pierde al reiniciar el PC/servicio.

| c | campos | qué hace |
|---|---|---|
| clip_historial | | d.lista = [{id, t (≤ 300 caracteres de vista previa), largo, ts (ms)}], más reciente primero; d.ahora = hora del PC (ms), para calcular "hace 5 min" sin depender del reloj del celular |
| clip_item | id | d.t = texto completo de ese elemento |
| clip_pegar | id o t | lo pone en el portapapeles del PC, espera ~150 ms y pulsa Ctrl+V (pegar directo donde esté el cursor). Con `id` el elemento sube al principio del historial; con `t` (por ejemplo un fijado del celular) no entra al historial. Solo con el escritorio "normal" (si no: "Primero desbloquea el PC") |
| clip_borrar | id (opcional; sin id = todo) | borra del historial; d.n = cuántos borró |

- `id` es un número entero estable mientras el elemento esté en el historial (un repetido conserva su id). Un id que ya no existe responde error.
- Desde v1.4 el helper `hc-control.exe` AVISA cuando el portapapeles cambia (`AddClipboardFormatListener` / `WM_CLIPBOARDUPDATE` en una
  ventana solo-mensajes del hilo STA), siempre (haya celular o no), sin sondear. Si el helper no entiende `clip_escuchar` (más viejo que el
  agente) se vuelve al sondeo cada ~1 s de antes. El helper solo entrega el texto si el escritorio es "normal" y el contenido no está
  excluido; lo excluido ni entra al historial ni se ofrece con el evento `clip`. Un mismo texto repetido en <1,5 s cuenta una sola vez.
- Lo que el propio agente pone en el portapapeles (`clip_set`, `clip_pegar`) no cuenta como "copiado en el PC": ni evento `clip` ni historial.
- Un agente anterior a v1.3 responde "Comando desconocido" a `clip_historial` / `clip_item` / `clip_pegar` / `clip_borrar`: la app muestra
  "Actualiza el agente del PC" y para pegar un fijado usa `clip_set` + `tecla` v con ctrl.
- Los textos fijados viven en el celular (nunca se mandan al PC salvo al pegarlos).

Evento `clip` sigue igual (el PC copió algo nuevo).

## Ahorro de energía (v1.4)

Todo es compatible hacia atrás: una app vieja con un agente nuevo se comporta como antes, y una app nueva con un agente viejo recibe
"Comando desconocido" (sin `r` no hay respuesta, simplemente se ignora) y sigue funcionando como antes.

### `estado_cfg` (celular → PC)

| c | campos | qué hace |
|---|---|---|
| estado_cfg | modo: `"completo"` \| `"ligero"` \| `"nada"` | elige cuánto `estado` manda el agente a ESTA conexión |

- `completo` (por defecto al conectar, y lo que hace un agente con una app que no manda `estado_cfg`): el evento `estado` completo cada 2 s.
  La app lo pide solo con la pestaña **Inicio** visible (es la única que muestra CPU, RAM, volumen, brillo…).
- `ligero`: `estado` con SOLO `{escritorio}` cada 5 s (las demás pestañas necesitan el aviso de pantalla bloqueada / UAC).
- `nada`: no se manda `estado` (la app en segundo plano con una conexión retenida: envío de archivos, tile).
- Al cambiar de modo el agente manda un `estado` enseguida (salvo en `nada`). Modo inválido → error. Responde `{}` si trae `r`.
- El agente guarda en caché lo caro: disco 60 s, batería 30 s, brillo 15 s (se actualiza al instante si se cambia con `brillo`); el
  volumen reutiliza su interfaz COM 30 s.

### Pantalla adaptativa

- Si los cuadros salen idénticos, el agente baja solo su frecuencia de captura: tras ~1 s sin cambios, 2 fps; tras ~10 s, 1 fps
  (`fps` de `pantalla_ini` es el máximo). Vuelve a los fps pedidos al instante cuando llega entrada del celular (`m`, `m_abs`, `boton`,
  `rueda`, `tecla`, `texto`, `clip_pegar`, `media`), cuando aparece un cuadro distinto o cuando se mueve el cursor del PC.
- Mientras duerme, el helper de captura espera sin gastar (Desktop Duplication/DXGI bloquea en el driver; con GDI solo mira el cursor).
- El cuadro de refresco sin cambios sale cada ~2 s, y cada ~10 s si la pantalla lleva más de 10 s quieta.
- La app no necesita hacer nada: ver cuadros más espaciados con la pantalla quieta es normal. `pantalla_ack` sigue igual.

### Modo eficiencia (EcoQoS) del PC

Sin celular conectado (pasados 10 s de la desconexión) el agente pone a Node y a los helpers en el modo eficiencia de Windows 11
(`SetProcessInformation` / `ProcessPowerThrottling`); al conectarse un celular lo quita al instante. No hay comandos nuevos.
