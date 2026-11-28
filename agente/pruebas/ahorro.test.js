"use strict";
// Ahorro de energÃ­a (PROTOCOLO.md v1.4): backoff de fps de la pantalla (reloj falso), estado_cfg, cachÃ© del disco,
// portapapeles por eventos y modo eficiencia (EcoQoS).
const test = require("node:test");
const assert = require("node:assert");
const fs = require("fs");
const os = require("os");
const path = require("path");
const crypto = require("crypto");
const WebSocket = require("ws");
const { Sesion } = require("../cripto");
const { crearAgente } = require("../lib/servidor");
const { crearComandos, ErrorUsuario } = require("../lib/comandos");
const { crearMedidor, DISCO_TTL_MS } = require("../lib/estado");
const { crearPantalla, fpsSegunQuietud, QUIETO_LENTO_MS, QUIETO_MUY_LENTO_MS, REFRESCO_QUIETO_MS } = require("../lib/pantalla");

const logFalso = { info() {}, aviso() {}, error() {} };
const esperar = (ms) => new Promise((r) => setTimeout(r, ms));
const flush = async () => { for (let i = 0; i < 20; i++) await new Promise((r) => setImmediate(r)); };

/** Reloj virtual: ahora(), setTimeout/clearTimeout falsos y avanzar(ms) que ejecuta los temporizadores vencidos en orden. */
function relojFalso() {
  let t = 1_000_000, id = 0;
  const timers = new Map();
  return {
    ahora: () => t,
    setTimeout(fn, ms) { const i = ++id; timers.set(i, { en: t + Math.max(0, ms), fn }); return i; },
    clearTimeout(i) { timers.delete(i); },
    async avanzar(ms) {
      const fin = t + ms;
      for (;;) {
        await flush();
        let sig = null, sid = null;
        for (const [i, x] of timers) if (x.en <= fin && (!sig || x.en < sig.en)) { sig = x; sid = i; }
        if (!sig) break;
        timers.delete(sid);
        if (sig.en > t) t = sig.en;
        sig.fn();
      }
      t = fin;
      await flush();
    },
  };
}

/** Captura falsa con reloj: anota instante y parÃ¡metros de cada llamada; `sinNuevo` imita al helper viejo (sin campo `nuevo`). */
function capturaFalsa(reloj, { sinNuevo = false } = {}) {
  const c = {
    llamadas: [], despertaciones: 0, modo: "igual", proximoCambio: false, n: 0,
    async tam() { return { ancho: 1920, alto: 1080 }; },
    async cuadro(args) {
      c.llamadas.push({ t: reloj.ahora(), ...args });
      const cambio = c.modo === "cambia" || c.proximoCambio;
      if (!cambio && !args.forzar) return { w: 1280, h: 720, igual: true };
      if (c.proximoCambio) c.proximoCambio = false;
      c.n++;
      const r = { w: 1280, h: 720, igual: false, b: Buffer.from("x" + c.n).toString("base64") };
      if (!sinNuevo) r.nuevo = cambio;
      return r;
    },
    despertar() { c.despertaciones++; },
    detener() {}, cerrar() {},
  };
  return c;
}
const entre = (v, a, b, msg) => assert.ok(v >= a && v <= b, `${msg}: ${v} no estÃ¡ entre ${a} y ${b}`);
const llamadasEn = (c, desde, hasta) => c.llamadas.filter((x) => x.t >= desde && x.t < hasta).length;

// ---------------- backoff de fps ----------------

test("fpsSegunQuietud: escalones 10 â†’ 2 â†’ 1 y nunca por encima de lo pedido", () => {
  assert.strictEqual(fpsSegunQuietud(0, 10), 10);
  assert.strictEqual(fpsSegunQuietud(QUIETO_LENTO_MS - 1, 10), 10);
  assert.strictEqual(fpsSegunQuietud(QUIETO_LENTO_MS, 10), 2);
  assert.strictEqual(fpsSegunQuietud(QUIETO_MUY_LENTO_MS - 1, 10), 2);
  assert.strictEqual(fpsSegunQuietud(QUIETO_MUY_LENTO_MS, 10), 1);
  assert.strictEqual(fpsSegunQuietud(5000, 1), 1); // si pidieron 1 fps, no se sube a 2
  assert.strictEqual(fpsSegunQuietud(5000, 2), 2);
});

for (const sinNuevo of [false, true]) {
  test(`pantalla quieta: baja a 2 fps tras ~1 s y a 1 fps tras ~10 s; la entrada lo devuelve al instante (helper ${sinNuevo ? "viejo" : "nuevo"})`, async () => {
    const reloj = relojFalso();
    const captura = capturaFalsa(reloj, { sinNuevo });
    const enviados = [];
    const conn = {};
    let p;
    p = crearPantalla({
      captura, log: logFalso, ahora: reloj.ahora, setTimeout: reloj.setTimeout, clearTimeout: reloj.clearTimeout,
      enviar: (c, o) => { enviados.push({ t: reloj.ahora(), n: o.n }); const n = o.n; Promise.resolve().then(() => p.ack(conn, n)); return true; },
    });
    const t0 = reloj.ahora();
    await p.iniciar(conn, { ancho: 1280, calidad: 60, fps: 10 });
    await reloj.avanzar(22000);

    entre(llamadasEn(captura, t0, t0 + 1000), 9, 11, "activo: 10 fps el primer segundo");
    entre(llamadasEn(captura, t0 + 2000, t0 + 8000), 10, 16, "2 fps entre 2 s y 8 s");
    entre(llamadasEn(captura, t0 + 12000, t0 + 22000), 9, 12, "1 fps pasados los 10 s");
    // En modo lento el helper espera ~ el periodo (no se pide un cuadro forzado salvo el refresco)
    const lentas = captura.llamadas.filter((x) => x.t >= t0 + 3000 && x.t < t0 + 8000 && !x.forzar);
    assert.ok(lentas.length > 5 && lentas.every((x) => x.espera === 500), "espera = 500 ms a 2 fps");
    const muyLentas = captura.llamadas.filter((x) => x.t >= t0 + 13000 && !x.forzar);
    assert.ok(muyLentas.length > 5 && muyLentas.every((x) => x.espera === 1000), "espera = 1000 ms a 1 fps");
    // Cuadros enviados con la pantalla quieta: solo el inicial y los refrescos (cada 2 s, y cada 10 s al llevar mucho quieta)
    entre(enviados.filter((e) => e.t >= t0 + 11000 && e.t < t0 + 22000).length, 1, 2, "refresco cada ~10 s en quietud profunda");
    assert.strictEqual(captura.despertaciones, 0);

    // Entrada del celular: vuelve a los 10 fps de inmediato y se corta la espera del helper
    const t1 = reloj.ahora();
    p.actividad(conn);
    assert.strictEqual(captura.despertaciones, 1);
    p.actividad(conn); // ya estaba activo: no vuelve a despertar
    assert.strictEqual(captura.despertaciones, 1);
    await reloj.avanzar(900);
    entre(llamadasEn(captura, t1, t1 + 900), 8, 11, "10 fps tras la entrada");
    p.fin(conn);
  });
}

test("un cuadro distinto devuelve los fps pedidos; un refresco forzado NO cuenta como cambio", async () => {
  const reloj = relojFalso();
  const captura = capturaFalsa(reloj);
  const conn = {};
  let p;
  p = crearPantalla({
    captura, log: logFalso, ahora: reloj.ahora, setTimeout: reloj.setTimeout, clearTimeout: reloj.clearTimeout,
    enviar: (c, o) => { const n = o.n; Promise.resolve().then(() => p.ack(conn, n)); return true; },
  });
  await p.iniciar(conn, { ancho: 1280, calidad: 60, fps: 10 });
  await reloj.avanzar(6000);
  const quietas = captura.llamadas.length;
  assert.ok(captura.llamadas.slice(-3).every((x) => x.espera > 0 || x.forzar), "ya estÃ¡ en modo lento");
  // aparece un cambio real
  captura.proximoCambio = true;
  await reloj.avanzar(600);
  const t1 = reloj.ahora();
  await reloj.avanzar(1000);
  entre(llamadasEn(captura, t1, t1 + 1000), 9, 11, "10 fps tras un cuadro distinto");
  assert.ok(captura.llamadas.length > quietas);
  // y vuelve a bajar solo si sigue quieta
  await reloj.avanzar(3000);
  const t2 = reloj.ahora();
  await reloj.avanzar(4000);
  entre(llamadasEn(captura, t2, t2 + 4000), 6, 10, "otra vez 2 fps");
  p.fin(conn);
});

test("pantalla_cfg cuenta como actividad (vuelve a los fps pedidos)", async () => {
  const reloj = relojFalso();
  const captura = capturaFalsa(reloj);
  const conn = {};
  let p;
  p = crearPantalla({
    captura, log: logFalso, ahora: reloj.ahora, setTimeout: reloj.setTimeout, clearTimeout: reloj.clearTimeout,
    enviar: (c, o) => { const n = o.n; Promise.resolve().then(() => p.ack(conn, n)); return true; },
  });
  await p.iniciar(conn, { ancho: 1280, calidad: 60, fps: 10 });
  await reloj.avanzar(5000);
  const antes = captura.llamadas.length;
  p.configurar(conn, { calidad: 40 });
  const t1 = reloj.ahora();
  await reloj.avanzar(900);
  entre(llamadasEn(captura, t1, t1 + 900), 8, 11, "10 fps tras pantalla_cfg");
  assert.strictEqual(captura.llamadas[antes].forzar, true); // y el primer cuadro sale aunque no haya cambiado
  p.fin(conn);
});

// ---------------- estado: cachÃ© y modos ----------------

test("medidor: el disco se consulta como mucho una vez por minuto (reloj inyectable)", async () => {
  let t = 5_000_000, lecturas = 0;
  const sistema = { async llamar() { return {}; } };
  const m = crearMedidor(sistema, { ahora: () => t, leerDisco: () => { lecturas++; return { libre: 100, total: 500 }; } });
  assert.deepStrictEqual((await m.leer()).disco, { libre: 100, total: 500 });
  t += 2000; await m.leer();
  t += 30000; await m.leer();
  assert.strictEqual(lecturas, 1);
  t += DISCO_TTL_MS; await m.leer();
  assert.strictEqual(lecturas, 2);
});

test("medidor ligero: solo escritorio (una llamada barata al helper)", async () => {
  const llamadas = [];
  const sistema = { async llamar(op) { llamadas.push(op); return op === "escritorio" ? { escritorio: "bloqueo" } : {}; } };
  const m = crearMedidor(sistema);
  assert.deepStrictEqual(await m.leerLigero(), { escritorio: "bloqueo" });
  assert.deepStrictEqual(llamadas, ["escritorio"]);
  const roto = crearMedidor({ async llamar() { throw new Error("reiniciando"); } });
  assert.strictEqual(await roto.leerLigero(), null);
});

test("estado_cfg: valida el modo", async () => {
  const modos = [];
  const cmd = crearComandos({ sistema: { async llamar() { return {}; } }, config: { acciones: () => [] }, log: logFalso, receptorDe: () => null, pantalla: {}, estadoCfg: (c, m) => modos.push(m) });
  assert.ok(cmd.existe("estado_cfg"));
  for (const m of ["completo", "ligero", "nada"]) await cmd.ejecutar({ c: "estado_cfg", modo: m }, {});
  assert.deepStrictEqual(modos, ["completo", "ligero", "nada"]);
  for (const mal of [{}, { modo: "todo" }, { modo: 1 }, { modo: null }]) {
    await assert.rejects(cmd.ejecutar({ c: "estado_cfg", ...mal }, {}), ErrorUsuario, JSON.stringify(mal));
  }
});

// ---------------- agente real con sistema falso ----------------

function sistemaFalso({ eventos = false, escuchaFalla = false } = {}) {
  const f = {
    llamadas: [], escritorio: "normal", ecos: [], suscriptores: {}, listoFns: [],
    listo: Promise.resolve(), mover() {}, moverAbs() {},
    async llamar(op, args) {
      f.llamadas.push(op);
      switch (op) {
        case "escritorio": return { escritorio: f.escritorio };
        case "pantalla": return { ancho: 1920, alto: 1080 };
        case "estado": return { volumen: 30, mute: false, brillo: null, ventana: { titulo: "T", app: "app" }, activo: 3, bateria: { n: 50, cargando: false }, escritorio: f.escritorio };
        case "clip_poll": return { seq: 1 };
        case "clip_escuchar": if (escuchaFalla) throw new Error("Operacion desconocida"); return {};
        default: return {};
      }
    },
    async ejecutar() { return { codigo: 0 }; }, async ejecutarUsuario() { return { codigo: 0 }; }, cerrar() {},
  };
  if (eventos) {
    f.suscribir = (ev, fn) => { (f.suscriptores[ev] = f.suscriptores[ev] || []).push(fn); };
    f.alListo = (fn) => { f.listoFns.push(fn); fn(); };
    f.emitir = (ev, o) => (f.suscriptores[ev] || []).forEach((fn) => fn({ ev, ...o }));
  }
  return f;
}

class Cliente {
  constructor(puerto, llave) { this.puerto = puerto; this.llave = llave; this.cola = []; this.esperas = []; }
  conectar() {
    return new Promise((resolve, reject) => {
      this.ws = new WebSocket(`ws://127.0.0.1:${this.puerto}/ws`);
      this.ws.on("error", reject);
      this.ws.once("message", (d) => {
        const hola = JSON.parse(d.toString());
        this.sesion = new Sesion(this.llave, Buffer.from(hola.sn, "base64"), "celular");
        this.ws.on("message", (m) => { this.cola.push(this.sesion.descifrar(m.toString())); const e = this.esperas; this.esperas = []; e.forEach((f) => f()); });
        resolve(this);
      });
    });
  }
  enviar(o) { this.ws.send(this.sesion.cifrar(o)); }
  async esperar(pred, ms = 3000) {
    const fin = Date.now() + ms;
    for (;;) {
      const i = this.cola.findIndex(pred);
      if (i >= 0) return this.cola.splice(i, 1)[0];
      if (Date.now() > fin) throw new Error("tiempo agotado esperando mensaje");
      await new Promise((r) => { this.esperas.push(r); setTimeout(r, 50); });
    }
  }
  async autenticar() { this.enviar({ c: "auth", cn: crypto.randomBytes(16).toString("base64"), disp: "POCO" }); await this.esperar((m) => m.e === "bienvenido"); }
}

async function montar(extra = {}, fabrica = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hcc-a-"));
  const sistema = sistemaFalso(fabrica);
  const agente = await crearAgente({
    dir, puerto: 0, puertoUdp: null, sistema, proteger: false, descargas: path.join(dir, "d"),
    intervaloEstadoMs: 100, intervaloEstadoLigeroMs: 200, intervaloClipMs: 100, vigilarConfigMs: 100, ...extra,
  });
  return { dir, sistema, agente, nuevo: () => new Cliente(agente.puerto, agente.config.llaveBuf()).conectar(), async fin() { await agente.cerrar(); fs.rmSync(dir, { recursive: true, force: true }); } };
}

test("estado_cfg: ligero manda solo escritorio, nada calla, completo vuelve a mandar todo (y sin estado_cfg es completo)", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    const e0 = await c.esperar((m) => m.e === "estado"); // sin estado_cfg: igual que antes (app vieja)
    assert.ok(e0.ram && e0.disco && e0.volumen === 30);

    c.enviar({ c: "estado_cfg", r: 1, modo: "ligero" });
    assert.strictEqual((await c.esperar((m) => m.r === 1)).ok, true);
    await esperar(100);
    c.cola.length = 0;
    t.sistema.llamadas.length = 0;
    const l = await c.esperar((m) => m.e === "estado");
    assert.deepStrictEqual(Object.keys(l).filter((k) => k !== "s").sort(), ["e", "escritorio"]);
    await esperar(450);
    assert.ok(!t.sistema.llamadas.includes("estado"), "en ligero no se pide el estado completo al helper");
    assert.ok(t.sistema.llamadas.includes("escritorio"));

    t.sistema.escritorio = "bloqueo"; // el aviso de bloqueo sigue llegando en ligero
    await c.esperar((m) => m.e === "estado" && m.escritorio === "bloqueo");

    c.enviar({ c: "estado_cfg", r: 2, modo: "nada" });
    await c.esperar((m) => m.r === 2);
    await esperar(150);
    c.cola.length = 0;
    await esperar(500);
    assert.ok(!c.cola.some((m) => m.e === "estado"), "en 'nada' no se manda estado");

    c.enviar({ c: "estado_cfg", r: 3, modo: "completo" });
    const completo = await c.esperar((m) => m.e === "estado" && m.ram); // llega enseguida, sin esperar el siguiente tic
    assert.strictEqual(completo.volumen, 30);

    c.enviar({ c: "estado_cfg", r: 4, modo: "raro" });
    assert.strictEqual((await c.esperar((m) => m.r === 4)).ok, false);
    c.ws.close();
  } finally { await t.fin(); }
});

test("portapapeles por eventos: entra al historial y se ofrece al celular, sin sondeo", async () => {
  const t = await montar({}, { eventos: true });
  try {
    const c = await t.nuevo();
    await c.autenticar();
    await esperar(350);
    assert.ok(t.sistema.llamadas.includes("clip_escuchar"));
    assert.ok(!t.sistema.llamadas.includes("clip_poll"), "no se sondea");
    t.sistema.emitir("clip", { seq: 7, t: "hola desde el PC" });
    const ev = await c.esperar((m) => m.e === "clip");
    assert.strictEqual(ev.t, "hola desde el PC");
    c.enviar({ c: "clip_historial", r: 1 });
    const h = await c.esperar((m) => m.r === 1);
    assert.strictEqual(h.d.lista[0].t, "hola desde el PC");
    t.sistema.emitir("clip", { seq: 8, t: "x".repeat(110 * 1024) }); // pasa de 100 KB: ni historial ni evento
    await esperar(150);
    assert.ok(!c.cola.some((m) => m.e === "clip"));
    c.ws.close();
  } finally { await t.fin(); }
});

test("portapapeles: si el helper no soporta eventos (clip_escuchar falla) se vuelve al sondeo", async () => {
  const t = await montar({}, { eventos: true, escuchaFalla: true });
  try {
    await esperar(450);
    assert.ok(t.sistema.llamadas.filter((x) => x === "clip_poll").length >= 2, "sondea");
  } finally { await t.fin(); }
});

test("modo eficiencia: se activa sin celular, se quita al conectar y vuelve tras un rato sin celular", async () => {
  const ecos = [];
  const t = await montar({ eco: (on) => ecos.push(on), ecoRetardoMs: 250 });
  try {
    assert.deepStrictEqual(ecos, [true]); // arranca sin celular
    const c = await t.nuevo();
    await c.autenticar();
    assert.deepStrictEqual(ecos, [true, false]); // celular: a toda velocidad
    c.ws.close();
    await esperar(120);
    assert.deepStrictEqual(ecos, [true, false]); // desconexiÃ³n breve: aÃºn no
    const c2 = await t.nuevo(); // reconecta antes del retardo: no se alterna
    await c2.autenticar();
    await esperar(400);
    assert.deepStrictEqual(ecos, [true, false]);
    c2.ws.close();
    await esperar(500);
    assert.deepStrictEqual(ecos, [true, false, true]);
  } finally { await t.fin(); }
});

test("la entrada del celular despierta la captura (m, m_abs, botonâ€¦) y un cuadro vuelve a los fps pedidos", async () => {
  const reloj = { ahora: Date.now };
  const captura = capturaFalsa(reloj);
  const t = await montar({ captura });
  try {
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "pantalla_ini", r: 1, ancho: 960, calidad: 40, fps: 20 });
    await c.esperar((m) => m.r === 1);
    c.enviar({ c: "pantalla_ack", n: 1 });
    await esperar(1500); // ya lleva >1 s quieta: modo lento
    assert.ok(captura.llamadas[captura.llamadas.length - 1].espera > 0);
    c.enviar({ c: "m", x: 3, y: 1 });
    await esperar(150);
    assert.strictEqual(captura.despertaciones, 1);
    c.enviar({ c: "pantalla_fin", r: 2 });
    await c.esperar((m) => m.r === 2);
    c.ws.close();
  } finally { await t.fin(); }
});

