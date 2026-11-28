// Proceso helper de CAPTURA (bin/hc-captura.exe), aparte del de mouse/teclado. Se arranca solo cuando hace falta
// (primer pantalla_ini) y se cierra con detener() (pantalla_fin / desconexión).
// Interfaz (la que un objeto falso puede imitar en las pruebas):
//   tam() -> Promise<{ancho, alto}>
//   cuadro({ancho, calidad, maxb, forzar, espera}) -> Promise<{w, h, igual:true} | {w, h, igual:false, nuevo, b, q, ms}>
//       espera: ms que el helper puede aguardar a que cambie algo antes de responder igual:true (opcional; "nuevo" tampoco es obligatorio)
//   despertar() (opcional) corta esa espera
//   detener()   cierra el proceso (se vuelve a arrancar solo con la siguiente llamada)
//   cerrar()    cierra para siempre
"use strict";
const { lanzarHelper } = require("./helpers");

const TIEMPO_ARRANQUE = 20000;
const TIEMPO_RESPUESTA = 8000;

function crearCaptura({ log }) {
  let proc = null;
  let listo = null; // Promise del proceso actual
  let buffer = "";
  let siguienteId = 1;
  let pendientes = new Map();
  let cerrado = false;

  function arrancar() {
    log.info("Iniciando helper de captura de pantalla");
    const p = lanzarHelper("hc-captura.exe");
    proc = p;
    buffer = "";
    let resolverListo, rechazarListo;
    const miListo = new Promise((res, rej) => { resolverListo = res; rechazarListo = rej; });
    miListo.catch(() => {});
    listo = miListo;
    const tListo = setTimeout(() => { rechazarListo(new Error("El helper de captura no arrancó")); matar(p); }, TIEMPO_ARRANQUE);
    p.stdout.setEncoding("utf8");
    p.stdout.on("data", (t) => {
      buffer += t;
      let i;
      while ((i = buffer.indexOf("\n")) >= 0) {
        const linea = buffer.slice(0, i).trim();
        buffer = buffer.slice(i + 1);
        if (linea) recibir(p, linea, resolverListo, tListo);
      }
    });
    let errTxt = "";
    p.stderr.on("data", (t) => { if (errTxt.length < 2000) errTxt += t; });
    p.stdin.on("error", () => {});
    const alTerminar = (code) => {
      clearTimeout(tListo);
      if (proc === p) { proc = null; listo = null; }
      rechazarListo(new Error("El helper de captura terminó"));
      for (const [id, w] of pendientes) {
        if (w.proc === p) { clearTimeout(w.timer); pendientes.delete(id); w.reject(new Error("El helper de captura terminó")); }
      }
      if (!cerrado && code) log.aviso(`El helper de captura terminó (código ${code}). ${errTxt.trim().slice(0, 300)}`);
    };
    p.on("exit", alTerminar);
    p.on("error", (e) => { log.aviso("hc-captura.exe: " + e.message); if (p.pid === undefined) alTerminar(-1); });
  }

  function matar(p) { try { p.stdin.end(); } catch {} setTimeout(() => { try { p.kill(); } catch {} }, 500).unref(); }

  function recibir(p, linea, resolverListo, tListo) {
    let o;
    try { o = JSON.parse(linea); } catch { return; }
    if (o.listo) { clearTimeout(tListo); log.info("Helper de captura listo"); resolverListo(); return; }
    const w = pendientes.get(o.id);
    if (!w || w.proc !== p) return;
    pendientes.delete(o.id);
    clearTimeout(w.timer);
    if (o.ok) w.resolve(o.d || {});
    else w.reject(new Error(o.error || "Error del helper de captura"));
  }

  async function llamar(args, tiempo = TIEMPO_RESPUESTA) {
    if (cerrado) throw new Error("cerrado");
    if (!proc) arrancar();
    const p = proc;
    await listo;
    if (proc !== p) throw new Error("El helper de captura no está disponible");
    const id = siguienteId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pendientes.delete(id);
        reject(new Error("La captura no respondió a tiempo"));
        matar(p); // se reinicia con la siguiente llamada
      }, tiempo);
      pendientes.set(id, { resolve, reject, timer, proc: p });
      try { p.stdin.write(JSON.stringify({ ...args, id }) + "\n"); }
      catch (e) { pendientes.delete(id); clearTimeout(timer); reject(e); }
    });
  }

  function detener() {
    const p = proc;
    if (!p) return;
    proc = null; listo = null;
    for (const [id, w] of pendientes) {
      if (w.proc === p) { clearTimeout(w.timer); pendientes.delete(id); w.reject(new Error("cerrado")); }
    }
    matar(p);
  }

  /** Corta la espera en curso del helper (entrada del celular). Sin respuesta; un helper viejo solo contesta un error sin id, que se ignora. */
  function despertar() {
    const p = proc;
    if (!p || !p.stdin.writable) return;
    try { p.stdin.write('{"op":"despertar"}\n'); } catch {}
  }

  const soloGdi = process.env.HCCONTROL_CAPTURA === "gdi";
  return {
    tam: () => llamar({ op: "tam" }),
    // espera (ms): el helper aguarda ese tiempo a que cambie la imagen o el cursor (0 = responde ya). Un helper viejo la ignora.
    cuadro: ({ ancho, calidad, maxb, forzar, espera }) =>
      llamar({ op: "cuadro", ancho, calidad, maxb, forzar: !!forzar, espera: espera || 0, ...(soloGdi ? { gdi: true } : {}) },
        (espera || 0) + TIEMPO_RESPUESTA),
    despertar,
    detener,
    cerrar() { cerrado = true; detener(); },
  };
}

module.exports = { crearCaptura };
