// Cómo se lanzan los helpers nativos (bin\hc-control.exe, bin\hc-captura.exe).
//  - Como servicio (HCCONTROL_SERVICIO=1, lo pone HCControlServicio.exe): este proceso es SYSTEM en la sesión 0, así que los helpers
//    se lanzan a través de bin\hc-lanzar.exe, que los pone en la sesión de consola activa con token SYSTEM y les pasa los pipes.
//  - Sin servicio (pruebas, desarrollo, o el usuario corriendo `node agente.js`): el helper se lanza directo, como el propio usuario.
"use strict";
const { spawn, execFile } = require("child_process");
const path = require("path");

const BIN = path.join(__dirname, "..", "bin");

function modoServicio() { return process.env.HCCONTROL_SERVICIO === "1"; }

const rutaHelper = (nombre) => path.join(BIN, nombre);
const rutaLanzador = () => path.join(BIN, "hc-lanzar.exe");

/** Arranca un helper ("hc-control.exe" | "hc-captura.exe") con stdio por pipes. */
function lanzarHelper(nombre) {
  const exe = rutaHelper(nombre);
  const [cmd, args] = modoServicio() ? [rutaLanzador(), ["sesion", exe]] : [exe, []];
  return spawn(cmd, args, { windowsHide: true, stdio: ["pipe", "pipe", "pipe"], cwd: BIN });
}

/**
 * Modo eficiencia de Windows 11 (EcoQoS) para ESTE proceso de Node. Node no puede llamar a SetProcessInformation sin addons nativos,
 * así que se le pide a hc-lanzar.exe ("eco <pid> on|off"), que ya es SYSTEM. Solo con el servicio (sin servicio no hay hc-lanzar
 * instalado ni hace falta). Devuelve una Promise<boolean>; nunca rechaza.
 */
function ecoNode(on, { pid = process.pid } = {}) {
  if (!modoServicio()) return Promise.resolve(false);
  return new Promise((resolve) => {
    execFile(rutaLanzador(), ["eco", String(pid), on ? "on" : "off"], { windowsHide: true, timeout: 10000 }, (err) => resolve(!err));
  });
}

module.exports = { modoServicio, rutaHelper, rutaLanzador, lanzarHelper, ecoNode, BIN };
