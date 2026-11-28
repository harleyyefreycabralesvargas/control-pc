# Recomendaciones de Fable: HC Control

Revisión del 2026-11-23. No cambié código. Lo marcado **(verificar)** es una sospecha por confirmar. Las recomendaciones comunes están en `../RECOMENDACIONES-FABLE.md`.

## Estado

- App: versión 1.1.2 (código 7), 28 archivos Kotlin, 59 pruebas JVM.
- Agente Node (`agente/`): `ws` 8.18.3 y `qrcode` 1.5.4 con versiones fijas, 9 archivos de prueba.

## Lo que está bien (no romperlo)

El protocolo (`PROTOCOLO.md`) está bien pensado:

- AES-256-GCM con AAD por sesión y dirección.
- Números de secuencia contra repeticiones.
- Desafío `cn` para detectar un PC falso.
- El agente no sirve páginas y nunca ejecuta texto del celular como comando de shell (solo `execFile` de acciones definidas en `config.json`).
- `config.json` solo es legible por SYSTEM y Administradores.

Cualquier cambio debe mantener esas propiedades y actualizar `PROTOCOLO.md` en los dos lados.

## Prioridad alta

1. **Corrección (2026-11-23):** en la primera versión de este archivo dije que `envio/Envios.kt:50` tragaba errores de envío. Al revisarlo de nuevo, ese `catch` es solo la lectura del nombre y tamaño del archivo con valores de respaldo, y `enviarArchivo` sí lanza errores con texto claro. No hay nada que arreglar ahí. El `catch` de `ConexionPc.kt:411` (un mensaje de estado mal formado) también es razonable: se ignora ese mensaje.
2. **Accesibilidad:** hay 28 íconos sin descripción, y en un control remoto casi todos los botones son solo ícono. Poner `contentDescription` a los botones del tablero, el touchpad y las acciones. Sirve para TalkBack y para la etiqueta al mantener pulsado.

## Prioridad media

- **Archivos grandes:** `ui/PantallaScreen.kt` (720 líneas) y `net/ConexionPc.kt` (529). Separar la pantalla en partes (visor, barra de controles, gestos) y la conexión en transporte, cifrado y despachador de comandos.
- **Sin secreto perfecto hacia adelante.** La llave del QR es fija, así que si alguien grabara el tráfico y luego robara `config.json`, podría descifrar sesiones viejas. En la red de la casa o por Tailscale el riesgo es bajo. Si se quiere cerrar: un intercambio X25519 por sesión, firmado con la llave del QR.
- **Registro del agente:** confirmar que `lib/log.js` rota el archivo y que nunca registra el contenido de `texto` ni del portapapeles **(verificar)**.
- `npm audit` en `agente/` de vez en cuando; las versiones fijas son buena idea, pero hay que actualizarlas a mano.

## Ideas nuevas

- **Encender el PC (Wake-on-LAN).** No existe hoy. Al emparejar, el agente podría mandar la MAC de su tarjeta de red y la app enviar el «paquete mágico» por broadcast. Requiere activar Wake-on-LAN en la BIOS y en Windows, y solo funciona en la misma red (o con un equipo encendido en casa que lo reenvíe).
- **Más accesos en ajustes rápidos:** ya hay un `TileService`. Añadir «Bloquear PC» y «Pausar/reproducir».
- **Widget** con 4 acciones favoritas definidas en `config.json`.

## Cómo comprobar

- `cd agente && npm test` y `proyectos.ps1 -Proyecto HCControl -Accion pruebas`.
- Probar un envío de archivo con el PC desconectado a mitad de la transferencia: la app debe decir que falló.
