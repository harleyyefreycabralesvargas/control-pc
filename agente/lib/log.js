// Log a archivo con rotación (~1 MB). Nunca recibe llaves, portapapeles ni texto tecleado: solo mensajes propios.
"use strict";
const fs = require("fs");
const path = require("path");

const MAX = 1024 * 1024;

function crearLog(dir, { consola = false } = {}) {
  const archivo = path.join(dir, "agente.log");
  let tam = 0;
  try {
    fs.mkdirSync(dir, { recursive: true });
    tam = fs.existsSync(archivo) ? fs.statSync(archivo).size : 0;
  } catch {}

  function escribir(nivel, msg) {
    const linea = `${new Date().toISOString()} ${nivel} ${msg}\n`;
    try {
      if (tam + linea.length > MAX) {
        try { fs.renameSync(archivo, archivo + ".1"); } catch {}
        tam = 0;
      }
      fs.appendFileSync(archivo, linea);
      tam += linea.length;
    } catch {}
    if (consola) process.stdout.write(linea);
  }
  return {
    archivo,
    info: (m) => escribir("INFO ", m),
    aviso: (m) => escribir("AVISO", m),
    error: (m) => escribir("ERROR", m),
  };
}

module.exports = { crearLog };
