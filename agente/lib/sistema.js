// "Control de Windows": un proceso nativo persistente (bin/hc-control.exe, C# compilado con csc) que habla por líneas.
// Con el servicio de Windows corre en la sesión del usuario con token SYSTEM (ve y controla bloqueo/UAC); ver lib/helpers.js.
// Interfaz que usa el servidor (y que un objeto falso puede imitar en las pruebas):
//   listo: Promise                      se resuelve cuando el helper está compilado y atendiendo
//   mover(dx, dy)                       movimiento de mouse sin respuesta, con acumulación mientras se escribe
//   moverAbs(fx, fy)                    cursor a una fracción 0..1 del monitor principal (sin respuesta, solo cuenta el último)
//   llamar(op, args) -> Promise<d>      comando con respuesta
//   ejecutar(cmd, args, {timeout}) -> Promise<{codigo}>   execFile sin shell (como el usuario de este proceso: SYSTEM si es servicio)
//   ejecutarUsuario(cmd, args, {timeout}) -> Promise<{codigo}>   igual, pero COMO el usuario con sesión iniciada (nunca SYSTEM);
//                                       sin sesión: error "Primero inicia sesión en el PC"
//   cerrar()
"use strict";
const { execFile } = require("child_process");
const { modoServicio, lanzarHelper, rutaLanzador } = require("./helpers");

const TIEMPO_RESPUESTA = 10000;

// El JSON que se manda al helper va en ASCII puro (lo no-ASCII como \uXXXX): no depende de la codificación de la consola.
function jsonAscii(obj) {
  return JSON.stringify(obj).replace(/[\u007f-￿]/g, (c) => "\\u" + c.charCodeAt(0).toString(16).padStart(4, "0"));
}

function crearSistema({ log }) {
  let proc = null;
  let cerrado = false;
  let siguienteId = 1;
  let pendientes = new Map(); // id -> {resolve, reject, timer}
  let buffer = "";
  let listoResolve;
  let listo = new Promise((r) => (listoResolve = r));
  let esperaReinicio = 500;
  let cola = [];
  let escribiendo = false;
  let yaListo = false;
  let ecoDeseado = null; // true/false una vez que el agente lo pide
  const suscriptores = new Map(); // evento -> [fn]
  const alListoFns = [];

  function arrancar() {
    if (cerrado) return;
    log.info("Iniciando helper de control (hc-control.exe)");
    let p;
    try { p = lanzarHelper("hc-control.exe"); }
    catch (e) { log.error("No se pudo lanzar hc-control.exe: " + e.message); setTimeout(arrancar, esperaReinicio); esperaReinicio = Math.min(esperaReinicio * 2, 15000); return; }
    proc = p;
    buffer = "";
    escribiendo = false;
    cola = [];
    p.stdout.setEncoding("utf8");
    p.stdout.on("data", (t) => {
      buffer += t;
      let i;
      while ((i = buffer.indexOf("\n")) >= 0) {
        const linea = buffer.slice(0, i).trim();
        buffer = buffer.slice(i + 1);
        if (linea) recibir(linea);
      }
    });
    // stderr del helper: solo se anota que hubo error (detalles técnicos, no datos del usuario).
    let errTxt = "";
    p.stderr.on("data", (t) => { if (errTxt.length < 2000) errTxt += t; });
    p.stdin.on("error", () => {});
    const alTerminar = (code) => {
      if (proc !== p) return;
      proc = null;
      yaListo = false;
      listo = new Promise((r) => (listoResolve = r));
      for (const [, w] of pendientes) { clearTimeout(w.timer); w.reject(new Error("El helper de Windows se reinició")); }
      pendientes = new Map();
      if (cerrado) return;
      log.error(`El helper de control terminó (código ${code}). ${errTxt.trim().slice(0, 300)} Reiniciando en ${esperaReinicio} ms`);
      setTimeout(arrancar, esperaReinicio);
      esperaReinicio = Math.min(esperaReinicio * 2, 15000);
    };
    p.on("exit", alTerminar);
    // Si el exe no existe (falta compilar) o no se pudo crear el proceso, Node avisa con "error" y no con "exit".
    p.on("error", (e) => { log.error("hc-control.exe: " + e.message); if (p.pid === undefined) alTerminar(-1); });
  }

  function recibir(linea) {
    let o;
    try { o = JSON.parse(linea); } catch { return; }
    if (o.listo) {
      log.info("Helper de control listo");
      esperaReinicio = 500;
      yaListo = true;
      listoResolve();
      if (ecoDeseado !== null) llamar("eco", { on: ecoDeseado }).catch(() => {}); // el helper nuevo arranca sin modo eficiencia
      for (const fn of alListoFns) { try { fn(); } catch {} }
      return;
    }
    if (o.ev) { // evento espontáneo del helper (p. ej. {"ev":"clip","seq":n,"t":"..."})
      for (const fn of suscriptores.get(o.ev) || []) { try { fn(o); } catch {} }
      return;
    }
    const w = pendientes.get(o.id);
    if (!w) return;
    pendientes.delete(o.id);
    clearTimeout(w.timer);
    if (o.ok) w.resolve(o.d || {});
    else w.reject(new Error(o.error || "Error del helper"));
  }

  function escribir(texto, cb) {
    if (!proc || !proc.stdin.writable) return false;
    proc.stdin.write(texto, "utf8", cb);
    return true;
  }

  // Cola ordenada de movimientos sin respuesta. Se funden: relativos consecutivos se suman y de varios
  // absolutos consecutivos solo cuenta el último (un absoluto además anula los relativos pendientes anteriores).
  // Mientras una escritura está en curso los nuevos movimientos solo se acumulan en la cola.
  function volcar() {
    if (cola.length === 0) return;
    const texto = cola.map((o) => (o.t === "A" ? `A ${o.x.toFixed(5)} ${o.y.toFixed(5)}` : `M ${o.x} ${o.y}`)).join("\n") + "\n";
    cola = [];
    escribiendo = true;
    if (!escribir(texto, () => { escribiendo = false; volcar(); })) escribiendo = false;
  }

  function mover(dx, dy) {
    const lim = (v) => Math.max(-5000, Math.min(5000, Math.trunc(Number(v) || 0)));
    const ult = cola[cola.length - 1];
    if (ult && ult.t === "M") { ult.x = lim(ult.x + lim(dx)); ult.y = lim(ult.y + lim(dy)); }
    else cola.push({ t: "M", x: lim(dx), y: lim(dy) });
    if (!escribiendo) volcar();
  }

  /** Cursor a una fracción (0..1) del monitor principal. */
  function moverAbs(fx, fy) {
    const f = (v) => Math.max(0, Math.min(1, Number(v) || 0));
    while (cola.length && cola[cola.length - 1].t === "M") cola.pop();
    const ult = cola[cola.length - 1];
    if (ult && ult.t === "A") { ult.x = f(fx); ult.y = f(fy); }
    else cola.push({ t: "A", x: f(fx), y: f(fy) });
    if (!escribiendo) volcar();
  }

  async function llamar(op, args = {}, { timeout = TIEMPO_RESPUESTA } = {}) {
    // Sin helper todavía (arranque, o cambio de sesión de consola): se espera un rato, no para siempre.
    let t;
    try {
      await Promise.race([listo, new Promise((_, rej) => { t = setTimeout(() => rej(new Error("El helper de Windows no está listo")), 5000); })]);
    } finally { clearTimeout(t); }
    if (!proc) throw new Error("El helper de Windows no está disponible");
    volcar(); // conserva el orden: primero los movimientos pendientes
    const id = siguienteId++;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        pendientes.delete(id);
        reject(new Error("El helper de Windows no respondió a tiempo"));
      }, timeout);
      pendientes.set(id, { resolve, reject, timer });
      if (!escribir(jsonAscii({ ...args, id, op }) + "\n")) {
        pendientes.delete(id);
        clearTimeout(timer);
        reject(new Error("El helper de Windows no está disponible"));
      }
    });
  }

  // execFile sin shell: cmd y args nunca pasan por cmd.exe.
  function ejecutar(cmd, args = [], { timeout = 30000 } = {}) {
    return new Promise((resolve, reject) => {
      execFile(cmd, args, { windowsHide: true, timeout, maxBuffer: 1024 * 1024 }, (err) => {
        if (!err) return resolve({ codigo: 0 });
        if (typeof err.code === "number") return resolve({ codigo: err.code });
        reject(err);
      });
    });
  }

  /** Como ejecutar(), pero como el usuario con sesión iniciada. Sin servicio ya somos ese usuario: es lo mismo. */
  function ejecutarUsuario(cmd, args = [], { timeout = 30000 } = {}) {
    if (!modoServicio()) return ejecutar(cmd, args, { timeout });
    return new Promise((resolve, reject) => {
      execFile(rutaLanzador(), ["usuario", String(timeout), cmd, ...args], { windowsHide: true, timeout: timeout + 10000, maxBuffer: 1024 * 1024 }, (err) => {
        if (!err) return resolve({ codigo: 0 });
        if (err.code === 100) return reject(new Error("Primero inicia sesión en el PC"));
        if (err.code === 101 || err.code === 102) return reject(new Error("No se pudo ejecutar como el usuario"));
        if (typeof err.code === "number") return resolve({ codigo: err.code });
        reject(err);
      });
    });
  }

  function cerrar() {
    cerrado = true;
    for (const [, w] of pendientes) { clearTimeout(w.timer); w.reject(new Error("cerrado")); }
    pendientes = new Map();
    if (proc) {
      try { proc.stdin.end(); } catch {}
      const p = proc;
      setTimeout(() => { try { p.kill(); } catch {} }, 1500).unref();
    }
  }

  /** Se suscribe a un evento espontáneo del helper (línea {"ev":"<nombre>",...}). */
  function suscribir(ev, fn) {
    if (!suscriptores.has(ev)) suscriptores.set(ev, []);
    suscriptores.get(ev).push(fn);
  }
  /** fn se llama cada vez que el helper queda listo (la primera vez y después de cada reinicio); ya listo: de inmediato. */
  function alListo(fn) {
    alListoFns.push(fn);
    if (yaListo) { try { fn(); } catch {} }
  }
  /** Modo eficiencia (EcoQoS) del helper de control: true sin celular, false con celular. Se reaplica si el helper se reinicia. */
  function setEco(on) {
    ecoDeseado = !!on;
    if (yaListo) llamar("eco", { on: ecoDeseado }).catch(() => {});
  }

  arrancar();
  return {
    get listo() { return listo; },
    mover, moverAbs, llamar, ejecutar, ejecutarUsuario, cerrar, suscribir, alListo, setEco,
  };
}

module.exports = { crearSistema };
