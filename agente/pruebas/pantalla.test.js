"use strict";
// Validación de los comandos de pantalla / m_abs y control de flujo del envío de cuadros, con captura y sistema falsos.
const test = require("node:test");
const assert = require("node:assert");
const fs = require("fs");
const os = require("os");
const path = require("path");
const crypto = require("crypto");
const WebSocket = require("ws");
const { Sesion } = require("../cripto");
const { crearAgente } = require("../lib/servidor");
const { crearComandos, ErrorUsuario, parametrosPantalla } = require("../lib/comandos");
const { crearPantalla, MAX_SIN_ACK, REFRESCO_MS } = require("../lib/pantalla");

const esperar = (ms) => new Promise((r) => setTimeout(r, ms));
const logFalso = { info() {}, aviso() {}, error() {} };

/** Captura falsa: cada llamada a cuadro() devuelve lo que diga `modo` y anota los parámetros recibidos. */
function capturaFalsa() {
  const c = {
    llamadas: [], detenciones: 0, modo: "cambia", contador: 0,
    async tam() { return { ancho: 1920, alto: 1200 }; },
    async cuadro(args) {
      c.llamadas.push(args);
      if (c.modo === "error") throw new Error("handle invalido");
      if (c.modo === "igual" && !args.forzar) return { w: 1280, h: 800, igual: true };
      c.contador++;
      return { w: 1280, h: 800, igual: false, b: Buffer.from("jpeg" + c.contador).toString("base64"), q: args.calidad, ms: 1 };
    },
    detener() { c.detenciones++; },
    cerrar() {},
  };
  return c;
}

// ---------------- validación ----------------

test("parametrosPantalla: valores por defecto, parciales y fuera de rango", () => {
  assert.deepStrictEqual(parametrosPantalla({}, true), { ancho: 1280, calidad: 60, fps: 10 });
  assert.deepStrictEqual(parametrosPantalla({ ancho: 800, fps: 5 }, true), { ancho: 800, calidad: 60, fps: 5 });
  assert.deepStrictEqual(parametrosPantalla({ calidad: 45 }, false), { calidad: 45 }); // pantalla_cfg: solo lo presente
  assert.deepStrictEqual(parametrosPantalla({}, false), {});
  for (const mal of [{ ancho: 479 }, { ancho: 1921 }, { calidad: 19 }, { calidad: 91 }, { fps: 0 }, { fps: 21 }, { fps: "10" }, { ancho: NaN }, { fps: null }]) {
    assert.throws(() => parametrosPantalla(mal, true), ErrorUsuario, JSON.stringify(mal));
  }
});

test("comandos nuevos: m_abs y pantalla_* validan lo que llega del celular", async () => {
  const llamadas = [];
  const sistema = { moverAbs: (x, y) => llamadas.push([x, y]), async llamar() { return {}; } };
  const pantalla = {
    iniciar: async (conn, p) => ({ ancho: 1920, alto: 1200, p }),
    configurar: (conn, p) => { if (!p.ok) {} },
    ack: (conn, n) => llamadas.push(["ack", n]),
    fin: () => llamadas.push(["fin"]),
  };
  const cmd = crearComandos({ sistema, config: { acciones: () => [] }, log: logFalso, receptorDe: () => null, pantalla });
  for (const c of ["m_abs", "pantalla_ini", "pantalla_cfg", "pantalla_ack", "pantalla_fin"]) assert.ok(cmd.existe(c), c);

  await cmd.ejecutar({ c: "m_abs", x: 0.25, y: 1 }, {});
  await cmd.ejecutar({ c: "m_abs", x: 1.005, y: -0.005 }, {}); // pequeña tolerancia de redondeo: se recorta a 0..1
  assert.deepStrictEqual(llamadas, [[0.25, 1], [1, 0]]);
  for (const mal of [{ x: 2, y: 0 }, { x: 0, y: -1 }, { x: "0.5", y: 0 }, { x: 0.5 }, { x: NaN, y: 0 }, { x: Infinity, y: 0 }]) {
    await assert.rejects(cmd.ejecutar({ c: "m_abs", ...mal }, {}), ErrorUsuario, JSON.stringify(mal));
  }

  const r = await cmd.ejecutar({ c: "pantalla_ini" }, {});
  assert.strictEqual(r.ancho, 1920);
  assert.deepStrictEqual(r.p, { ancho: 1280, calidad: 60, fps: 10 });
  await assert.rejects(cmd.ejecutar({ c: "pantalla_ini", ancho: 99999 }, {}), ErrorUsuario);

  llamadas.length = 0;
  await cmd.ejecutar({ c: "pantalla_ack", n: 7 }, {});
  await assert.rejects(cmd.ejecutar({ c: "pantalla_ack", n: -1 }, {}), ErrorUsuario);
  await assert.rejects(cmd.ejecutar({ c: "pantalla_ack" }, {}), ErrorUsuario);
  await cmd.ejecutar({ c: "pantalla_fin" }, {});
  assert.deepStrictEqual(llamadas, [["ack", 7], ["fin"]]);
});

// ---------------- control de flujo ----------------

test("flujo: nunca más de 2 cuadros sin ack y reanuda al recibir ack", async () => {
  const captura = capturaFalsa();
  const enviados = [];
  const conn = { id: 1 };
  const p = crearPantalla({ captura, log: logFalso, enviar: (c, o) => { enviados.push(o); return true; } });
  const tam = await p.iniciar(conn, { ancho: 1280, calidad: 60, fps: 20 });
  assert.deepStrictEqual(tam, { ancho: 1920, alto: 1200 });
  await esperar(400);
  assert.strictEqual(enviados.length, MAX_SIN_ACK); // sin ack se queda en 2
  assert.deepStrictEqual(enviados.map((e) => e.n), [1, 2]);
  assert.ok(enviados.every((e) => e.e === "cuadro" && e.w === 1280 && e.h === 800 && typeof e.b === "string"));
  const capturadasEspera = captura.llamadas.length;

  p.ack(conn, 1);
  await esperar(250);
  assert.strictEqual(enviados.length, 3);
  p.ack(conn, 99); // ack de cuadros que no mandé: solo cuenta hasta el último enviado
  await esperar(250);
  assert.strictEqual(enviados.length, 5);
  // Sin ack no se captura de más: así el cuadro siguiente es siempre el más reciente.
  assert.strictEqual(captura.llamadas.length, capturadasEspera + 3);

  p.fin(conn);
  const total = enviados.length;
  await esperar(150);
  assert.strictEqual(enviados.length, total);
  assert.strictEqual(captura.detenciones, 1);
});

test("flujo: si la imagen no cambió no se manda, salvo un cuadro de refresco", async () => {
  const captura = capturaFalsa();
  captura.modo = "igual";
  const enviados = [];
  let adelanto = 0;
  const conn = {};
  const p = crearPantalla({ captura, log: logFalso, enviar: (c, o) => { enviados.push(o); return true; }, ahora: () => Date.now() + adelanto });
  await p.iniciar(conn, { ancho: 800, calidad: 50, fps: 20 });
  await esperar(300);
  assert.strictEqual(enviados.length, 1); // el primero siempre sale (forzar)
  p.ack(conn, 1);
  assert.ok(captura.llamadas[0].forzar === true);
  assert.ok(captura.llamadas.slice(1).every((a) => a.forzar === false));
  adelanto = REFRESCO_MS + 100; // pasan ~2 s sin cambios
  await esperar(200);
  assert.strictEqual(enviados.length, 2);
  assert.ok(captura.llamadas.some((a, i) => i > 0 && a.forzar === true));
  assert.ok(captura.llamadas.every((a) => a.ancho === 800 && a.calidad === 50 && a.maxb > 0));
  p.fin(conn);
});

test("flujo: pantalla_cfg cambia calidad/ancho/fps sin cortar", async () => {
  const captura = capturaFalsa();
  const conn = {};
  const p = crearPantalla({ captura, log: logFalso, enviar: () => true });
  await p.iniciar(conn, { ancho: 1280, calidad: 60, fps: 20 });
  await esperar(100);
  p.ack(conn, 5);
  p.configurar(conn, { ancho: 640, calidad: 30 });
  await esperar(200);
  const ult = captura.llamadas[captura.llamadas.length - 1];
  assert.strictEqual(ult.ancho, 640);
  assert.strictEqual(ult.calidad, 30);
  assert.throws(() => p.configurar({}, { fps: 5 })); // otra conexión: no está activa
  p.fin(conn);
});

test("flujo: captura bloqueada avisa pantalla_error UNA vez y se recupera sola", async () => {
  const captura = capturaFalsa();
  captura.modo = "error";
  const enviados = [];
  const conn = {};
  const p = crearPantalla({ captura, log: logFalso, enviar: (c, o) => { enviados.push(o); return true; } });
  await p.iniciar(conn, { ancho: 1280, calidad: 60, fps: 20 });
  await esperar(2300); // ~3 reintentos de 1 s
  const errores = enviados.filter((e) => e.e === "pantalla_error");
  assert.strictEqual(errores.length, 1);
  assert.match(errores[0].t, /capturar la pantalla/);
  assert.ok(captura.llamadas.length >= 2); // sigue intentando
  assert.strictEqual(enviados.filter((e) => e.e === "cuadro").length, 0);
  captura.modo = "cambia";
  await esperar(1200);
  assert.ok(enviados.some((e) => e.e === "cuadro"));
  p.fin(conn);
});

test("flujo: iniciar de nuevo reemplaza el anterior; ack de otra conexión no cuenta", async () => {
  const captura = capturaFalsa();
  const enviados = [];
  const a = { n: "a" }, b = { n: "b" };
  const p = crearPantalla({ captura, log: logFalso, enviar: (c, o) => { enviados.push([c.n, o.n]); return true; } });
  await p.iniciar(a, { ancho: 1280, calidad: 60, fps: 20 });
  await esperar(150);
  await p.iniciar(b, { ancho: 1280, calidad: 60, fps: 20 });
  assert.ok(!p.activa(a) && p.activa(b));
  await esperar(250);
  p.ack(a, 10); // no es la conexión activa
  await esperar(150);
  assert.strictEqual(enviados.filter(([c]) => c === "b").length, MAX_SIN_ACK);
  p.fin(b);
  assert.ok(!p.activa(b));
});

// ---------------- extremo a extremo (agente real + sistema y captura falsos) ----------------

class Cliente {
  constructor(puerto, llave) { this.puerto = puerto; this.llave = llave; this.cola = []; this.esperas = []; this.cerrado = null; }
  conectar() {
    return new Promise((resolve, reject) => {
      this.ws = new WebSocket(`ws://127.0.0.1:${this.puerto}/ws`);
      this.ws.on("error", reject);
      this.ws.on("close", (c) => { this.cerrado = c; });
      this.ws.once("message", (d) => {
        const hola = JSON.parse(d.toString());
        this.sesion = new Sesion(this.llave, Buffer.from(hola.sn, "base64"), "celular");
        this.ws.on("message", (m) => { this.cola.push(this.sesion.descifrar(m.toString())); this._avisar(); });
        resolve(this);
      });
    });
  }
  _avisar() { const e = this.esperas; this.esperas = []; e.forEach((f) => f()); }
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
}

test("extremo a extremo: pantalla_ini → cuadros → ack → pantalla_fin; m_abs; desconexión detiene la captura", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hcc-p-"));
  const abs = [];
  const sistema = {
    listo: Promise.resolve(), mover() {}, moverAbs: (x, y) => abs.push([x, y]),
    async llamar(op) { return op === "pantalla" ? { ancho: 1920, alto: 1200 } : op === "estado" ? {} : op === "clip_poll" ? { seq: 1 } : {}; },
    async ejecutar() { return { codigo: 0 }; }, cerrar() {},
  };
  const captura = capturaFalsa();
  const agente = await crearAgente({ dir, puerto: 0, puertoUdp: null, sistema, captura, proteger: false, intervaloEstadoMs: 5000, intervaloClipMs: 5000 });
  try {
    const c = await new Cliente(agente.puerto, agente.config.llaveBuf()).conectar();
    c.enviar({ c: "auth", cn: crypto.randomBytes(16).toString("base64"), disp: "POCO" });
    await c.esperar((m) => m.e === "bienvenido");

    c.enviar({ c: "pantalla_ini", r: 1, ancho: 960, calidad: 40, fps: 20 });
    const r = await c.esperar((m) => m.r === 1);
    assert.strictEqual(r.ok, true);
    assert.deepStrictEqual(r.d, { ancho: 1920, alto: 1200 });
    const f1 = await c.esperar((m) => m.e === "cuadro" && m.n === 1);
    const f2 = await c.esperar((m) => m.e === "cuadro" && m.n === 2);
    assert.strictEqual(f1.w, 1280);
    assert.ok(Buffer.from(f1.b, "base64").toString().startsWith("jpeg"));
    assert.ok(f2.n === 2);
    await esperar(300);
    assert.ok(!c.cola.some((m) => m.e === "cuadro")); // sin ack no llega el 3.º
    assert.strictEqual(captura.llamadas[0].ancho, 960);

    c.enviar({ c: "pantalla_ack", n: 2 });
    await c.esperar((m) => m.e === "cuadro" && m.n === 3);

    c.enviar({ c: "m_abs", x: 0.5, y: 0.25 });
    c.enviar({ c: "m_abs", r: 9, x: 5, y: 0 }); // inválido: responde error
    const e = await c.esperar((m) => m.r === 9);
    assert.strictEqual(e.ok, false);
    assert.deepStrictEqual(abs, [[0.5, 0.25]]);

    c.enviar({ c: "pantalla_cfg", r: 2, calidad: 25 });
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, true);

    c.enviar({ c: "pantalla_fin", r: 3 });
    await c.esperar((m) => m.r === 3);
    assert.ok(captura.detenciones >= 1);
    c.enviar({ c: "pantalla_cfg", r: 4, calidad: 25 }); // ya no está activa
    assert.strictEqual((await c.esperar((m) => m.r === 4)).ok, false);

    // Desconexión con la pantalla activa: se detiene la captura.
    c.enviar({ c: "pantalla_ini", r: 5 });
    await c.esperar((m) => m.r === 5);
    const antes = captura.detenciones;
    c.ws.close();
    await esperar(300);
    assert.ok(captura.detenciones > antes);
  } finally { await agente.cerrar(); fs.rmSync(dir, { recursive: true, force: true }); }
});
