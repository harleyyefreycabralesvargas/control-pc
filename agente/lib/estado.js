// Estado del PC para el evento "estado": CPU, RAM y disco desde Node; el resto (volumen, brillo, ventana, batería…) del helper.
"use strict";
const os = require("os");
const fs = require("fs");

function instantaneaCpu() {
  let total = 0, inactivo = 0;
  for (const c of os.cpus()) {
    const t = c.times;
    total += t.user + t.nice + t.sys + t.idle + t.irq;
    inactivo += t.idle;
  }
  return { total, inactivo };
}

const DISCO_TTL_MS = 60000; // el espacio en disco casi no cambia: se consulta como mucho una vez por minuto

function crearMedidor(sistema, { discoRuta = "C:\\", ahora = Date.now, leerDisco = null } = {}) {
  let previa = instantaneaCpu();
  let ultimaCpu = 0;
  let discoCache = null, discoTs = 0;

  function cpu() {
    const actual = instantaneaCpu();
    const dt = actual.total - previa.total;
    const di = actual.inactivo - previa.inactivo;
    if (dt < 200) return ultimaCpu; // ventana demasiado corta (justo tras reiniciar()): no es una medida fiable, se repite la anterior
    previa = actual;
    ultimaCpu = Math.max(0, Math.min(100, Math.round(((dt - di) / dt) * 100)));
    return ultimaCpu;
  }

  function disco() {
    const t = ahora();
    if (discoCache && t - discoTs < DISCO_TTL_MS) return discoCache;
    discoCache = (leerDisco || discoReal)();
    discoTs = t;
    return discoCache;
  }

  function discoReal() {
    try {
      const st = fs.statfsSync(discoRuta);
      const GB = 1024 ** 3;
      return {
        libre: Math.round(((st.bavail * st.bsize) / GB) * 10) / 10,
        total: Math.round(((st.blocks * st.bsize) / GB) * 10) / 10,
      };
    } catch {
      return { libre: 0, total: 0 };
    }
  }

  return {
    /** Reinicia la referencia de CPU (al empezar a medir) para que la primera lectura sea sobre ~2 s. */
    reiniciar() { previa = instantaneaCpu(); },
    /** Estado "ligero": solo el tipo de escritorio (lo que necesita el aviso de bloqueo/UAC de las demás pestañas). */
    async leerLigero() {
      let escritorio = "normal";
      try {
        const h = await sistema.llamar("escritorio");
        if (h && h.escritorio) escritorio = h.escritorio;
      } catch {
        // helper reiniciándose: no se manda nada nuevo
        return null;
      }
      return { escritorio };
    },
    async leer() {
      const MB = 1024 * 1024;
      const total = os.totalmem();
      const e = {
        cpu: cpu(),
        ram: { usada: Math.round((total - os.freemem()) / MB), total: Math.round(total / MB) },
        disco: disco(),
        bateria: null, volumen: null, mute: null, brillo: null, ventana: { titulo: "", app: "" }, activo: 0,
        escritorio: "normal", // "normal" | "bloqueo" | "seguro" | "sin_sesion" (lo calcula el helper; ver PROTOCOLO.md v1.2)
      };
      try {
        const h = await sistema.llamar("estado");
        for (const k of ["bateria", "volumen", "mute", "brillo", "ventana", "activo", "escritorio"]) if (h[k] !== undefined) e[k] = h[k];
      } catch {
        // si el helper está reiniciándose, se manda lo que hay
      }
      return e;
    },
  };
}

module.exports = { crearMedidor, DISCO_TTL_MS };
