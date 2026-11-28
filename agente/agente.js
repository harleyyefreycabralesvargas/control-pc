// HC Control - agente del PC. Entrada: `node agente.js`.
// Normalmente lo lanza HCControlServicio.exe (servicio de Windows, SYSTEM) con HCCONTROL_DIR=C:\ProgramData\HCControl y HCCONTROL_SERVICIO=1.
// Variables de entorno opcionales (para pruebas): HCCONTROL_DIR, HCCONTROL_PUERTO, HCCONTROL_UDP, HCCONTROL_DESCARGAS, HCCONTROL_SERVICIO.
"use strict";
const { crearAgente } = require("./lib/servidor");

if (require.main === module) {
  crearAgente({ consola: process.stdout.isTTY === true })
    .then((agente) => {
      const salir = async () => { await agente.cerrar(); process.exit(0); };
      process.on("SIGINT", salir);
      process.on("SIGTERM", salir);
      process.on("uncaughtException", (e) => agente.log.error(`Excepción no controlada: ${e && e.message}`));
      process.on("unhandledRejection", (e) => agente.log.error(`Promesa rechazada: ${e && e.message}`));
    })
    .catch(() => process.exit(1)); // el motivo (p. ej. puerto ocupado por otro agente) ya quedó en agente.log
}

module.exports = { crearAgente };
