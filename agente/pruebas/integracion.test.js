"use strict";
// Levanta el agente real en un puerto libre con config temporal y un "control de Windows" falso (no toca el sistema).
const test = require("node:test");
const assert = require("node:assert");
const fs = require("fs");
const os = require("os");
const path = require("path");
const http = require("http");
const dgram = require("dgram");
const crypto = require("crypto");
const WebSocket = require("ws");
const { Sesion } = require("../cripto");
const { crearAgente } = require("../lib/servidor");

function sistemaFalso() {
  const f = {
    movs: [], ejecuciones: [], ejecucionesUsuario: [], llamadas: [], escritorio: "normal", seqClip: 1, clipSets: [],
    listo: Promise.resolve(),
    mover(dx, dy) { f.movs.push([dx, dy]); },
    async llamar(op, args) {
      f.llamadas.push([op, args]);
      switch (op) {
        case "escritorio": return { escritorio: f.escritorio };
        case "entregar": return { ruta: "C:\\Users\\x\\Downloads\\HC Control\\" + path.basename(args.origen), tam: 1 };
        case "clip_get": return { t: "texto del portapapeles falso", seq: 1 };
        case "pantalla": return { ancho: 1920, alto: 1080 };
        case "estado": return { volumen: 30, mute: false, brillo: null, ventana: { titulo: "T", app: "app" }, activo: 3, bateria: { n: 50, cargando: false }, escritorio: f.escritorio };
        case "clip_poll": return { seq: f.seqClip, t: f.seqClip > 1 && !f.clipExcluido ? (f.textoClip || "nuevo") : undefined };
        case "clip_set": f.clipSets.push(args.t); return f.clipSetDevuelveSeq ? { seq: ++f.seqClip } : {};
        default: return {};
      }
    },
    async ejecutar(cmd, args) { f.ejecuciones.push([cmd, args]); return { codigo: 0 }; },
    async ejecutarUsuario(cmd, args) { f.ejecucionesUsuario.push([cmd, args]); return { codigo: 0 }; },
    cerrar() {},
  };
  return f;
}

/** Cliente de pruebas: hace el saludo y cifra/descifra como la app. */
class Cliente {
  constructor(puerto, llave) { this.puerto = puerto; this.llave = llave; this.cola = []; this.esperas = []; this.cerrado = null; }
  conectar() {
    return new Promise((resolve, reject) => {
      this.ws = new WebSocket(`ws://127.0.0.1:${this.puerto}/ws`);
      this.ws.on("error", reject);
      this.ws.on("close", (c) => { this.cerrado = c; this._avisar(); });
      this.ws.once("message", (d) => {
        this.hola = JSON.parse(d.toString());
        this.sesion = new Sesion(this.llave, Buffer.from(this.hola.sn, "base64"), "celular");
        this.ws.on("message", (m) => {
          try { this.cola.push(this.sesion.descifrar(m.toString())); } catch { this.cola.push({ _invalido: true }); }
          this._avisar();
        });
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
      await new Promise((r) => { this.esperas.push(r); setTimeout(r, 100); });
    }
  }
  async esperarCierre(ms = 3000) {
    const fin = Date.now() + ms;
    while (this.cerrado === null) {
      if (Date.now() > fin) throw new Error("la conexión no se cerró");
      await new Promise((r) => { this.esperas.push(r); setTimeout(r, 50); });
    }
    return this.cerrado;
  }
  async autenticar(cn = crypto.randomBytes(16).toString("base64")) {
    this.enviar({ c: "auth", cn, disp: "POCO" });
    return { cn, resp: await this.esperar((m) => m.e === "bienvenido") };
  }
  cerrar() { try { this.ws.close(); } catch {} }
}

function http1(puerto, ruta, { host, metodo = "GET", cuerpo, cabeceras = {} } = {}) {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: "127.0.0.1", port: puerto, path: ruta, method: metodo, headers: { Host: host || `localhost:${puerto}`, ...cabeceras } }, (res) => {
      const partes = [];
      res.on("data", (c) => partes.push(c));
      res.on("end", () => resolve({ estado: res.statusCode, cabeceras: res.headers, cuerpo: Buffer.concat(partes) }));
    });
    req.on("error", reject);
    if (cuerpo) req.write(cuerpo);
    req.end();
  });
}

async function montar(extra = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hcc-t-"));
  const descargas = path.join(dir, "descargas");
  const sistema = sistemaFalso();
  const agente = await crearAgente({
    dir, puerto: 0, puertoUdp: 0, sistema, descargas, proteger: false,
    intervaloEstadoMs: 150, intervaloClipMs: 100, vigilarConfigMs: 100, ...extra,
  });
  const llave = agente.config.llaveBuf();
  return {
    dir, descargas, sistema, agente, llave,
    nuevo: () => new Cliente(agente.puerto, llave).conectar(),
    async fin() { await agente.cerrar(); fs.rmSync(dir, { recursive: true, force: true }); },
  };
}

test("saludo + auth con eco de cn + clip_get falso + estado", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    assert.strictEqual(c.hola.hola, 1);
    assert.strictEqual(c.hola.id, t.agente.config.cfg.id);
    assert.strictEqual(Buffer.from(c.hola.sn, "base64").length, 16);
    const { cn, resp } = await c.autenticar();
    assert.strictEqual(resp.cn, cn);
    assert.strictEqual(resp.pantalla.ancho, 1920);
    assert.ok(resp.nombre && resp.version);
    c.enviar({ c: "clip_get", r: 7 });
    const r = await c.esperar((m) => m.r === 7);
    assert.strictEqual(r.ok, true);
    assert.strictEqual(r.d.t, "texto del portapapeles falso");
    const est = await c.esperar((m) => m.e === "estado");
    assert.strictEqual(est.volumen, 30);
    assert.ok(typeof est.cpu === "number" && est.ram.total > 0 && est.disco);
    assert.deepStrictEqual(est.bateria, { n: 50, cargando: false });
    c.cerrar();
  } finally { await t.fin(); }
});

test("un mensaje sin cifrar cierra la conexión sin responder", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    c.ws.send(JSON.stringify({ s: 1, c: "auth", cn: crypto.randomBytes(16).toString("base64") }));
    await c.esperarCierre();
    assert.ok(!c.cola.some((m) => m.e === "bienvenido"));
  } finally { await t.fin(); }
});

test("llave equivocada: se cierra; mensaje repetido: se cierra", async () => {
  const t = await montar();
  try {
    const mala = await new Cliente(t.agente.puerto, crypto.randomBytes(32)).conectar();
    mala.enviar({ c: "auth", cn: crypto.randomBytes(16).toString("base64") });
    await mala.esperarCierre();

    const c = await t.nuevo();
    await c.autenticar();
    const m = c.sesion.cifrar({ c: "ping" });
    c.ws.send(m);
    c.ws.send(m); // repetido
    await c.esperarCierre();
  } finally { await t.fin(); }
});

test("cn inválido y primer comando distinto de auth cierran", async () => {
  const t = await montar();
  try {
    const a = await t.nuevo();
    a.enviar({ c: "clip_get", r: 1 });
    await a.esperarCierre();
    const b = await t.nuevo();
    b.enviar({ c: "auth", cn: "corto" });
    await b.esperarCierre();
  } finally { await t.fin(); }
});

test("solo un celular a la vez: el segundo desplaza al primero", async () => {
  const t = await montar();
  try {
    const a = await t.nuevo();
    await a.autenticar();
    const b = await t.nuevo();
    await b.autenticar();
    assert.strictEqual(await a.esperarCierre(), 4001);
    b.enviar({ c: "acciones", r: 1 });
    assert.strictEqual((await b.esperar((m) => m.r === 1)).ok, true);
  } finally { await t.fin(); }
});

test("m no responde y llega al control; boton/tecla se validan", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "m", x: 5, y: -3 });
    c.enviar({ c: "tecla", k: "enter", mods: ["ctrl"], r: 1 });
    c.enviar({ c: "tecla", k: "formatear", r: 2 });
    c.enviar({ c: "boton", b: "izq", a: "click", r: 3 });
    c.enviar({ c: "comando_raro", r: 4 });
    assert.strictEqual((await c.esperar((m) => m.r === 1)).ok, true);
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, false);
    assert.strictEqual((await c.esperar((m) => m.r === 3)).ok, true);
    assert.strictEqual((await c.esperar((m) => m.r === 4)).ok, false);
    assert.deepStrictEqual(t.sistema.movs, [[5, -3]]);
    c.cerrar();
  } finally { await t.fin(); }
});

test("energía: apagar usa shutdown.exe con argumentos fijos", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "energia", a: "apagar", seg: 30, r: 1 });
    c.enviar({ c: "energia", a: "formatear", r: 2 });
    c.enviar({ c: "energia", a: "reiniciar", seg: "1; calc", r: 3 });
    assert.strictEqual((await c.esperar((m) => m.r === 1)).ok, true);
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, false);
    assert.strictEqual((await c.esperar((m) => m.r === 3)).ok, false);
    await new Promise((r) => setTimeout(r, 500));
    assert.deepStrictEqual(t.sistema.ejecuciones, [["shutdown.exe", ["/s", "/t", "30"]]]);
    c.cerrar();
  } finally { await t.fin(); }
});

test("abrir solo acepta http(s)", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "abrir", url: "file:///C:/Windows/System32/calc.exe", r: 1 });
    c.enviar({ c: "abrir", url: "https://example.com/", r: 2 });
    assert.strictEqual((await c.esperar((m) => m.r === 1)).ok, false);
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, true);
    // como el usuario con sesión (nunca como SYSTEM): va por ejecutarUsuario, no por ejecutar
    assert.deepStrictEqual(t.sistema.ejecucionesUsuario, [["rundll32.exe", ["url.dll,FileProtocolHandler", "https://example.com/"]]]);
    assert.deepStrictEqual(t.sistema.ejecuciones, []);
    c.cerrar();
  } finally { await t.fin(); }
});

test("evento clip cuando cambia el portapapeles", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    await new Promise((r) => setTimeout(r, 350)); // línea base
    t.sistema.seqClip = 2;
    const e = await c.esperar((m) => m.e === "clip");
    assert.strictEqual(e.t, "nuevo");
    c.cerrar();
  } finally { await t.fin(); }
});

test("archivos: recibe en partes, valida y limpia el nombre", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    const datos = crypto.randomBytes(1000);
    c.enviar({ c: "archivo_ini", id: "f1", nombre: "..\\..\\evil:name.bin", tam: 1000, r: 1 });
    const ini = await c.esperar((m) => m.r === 1);
    assert.strictEqual(ini.ok, true);
    c.enviar({ c: "archivo_parte", id: "f1", i: 0, b: datos.subarray(0, 600).toString("base64"), r: 2 });
    c.enviar({ c: "archivo_parte", id: "f1", i: 1, b: datos.subarray(600).toString("base64"), r: 3 });
    c.enviar({ c: "archivo_fin", id: "f1", r: 4 });
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, true);
    assert.strictEqual((await c.esperar((m) => m.r === 3)).ok, true);
    const fin = await c.esperar((m) => m.r === 4);
    assert.strictEqual(fin.ok, true);
    assert.strictEqual(path.dirname(fin.d.ruta), t.descargas);
    assert.ok(fs.readFileSync(fin.d.ruta).equals(datos));
    assert.ok(!fs.readdirSync(t.descargas).some((n) => n.endsWith(".parcial")));

    // mismo nombre -> " (2)"
    c.enviar({ c: "archivo_ini", id: "f2", nombre: "..\\..\\evil:name.bin", tam: 0, r: 5 });
    c.enviar({ c: "archivo_fin", id: "f2", r: 6 });
    await c.esperar((m) => m.r === 5);
    const f2 = await c.esperar((m) => m.r === 6);
    assert.ok(/\(2\)\.bin$/.test(f2.d.ruta));

    // parte fuera de orden -> error y sin parcial
    c.enviar({ c: "archivo_ini", id: "f3", nombre: "x.bin", tam: 10, r: 7 });
    c.enviar({ c: "archivo_parte", id: "f3", i: 0, b: Buffer.alloc(5).toString("base64") });
    c.enviar({ c: "archivo_parte", id: "f3", i: 5, b: Buffer.alloc(5).toString("base64"), r: 8 });
    await c.esperar((m) => m.r === 7);
    assert.strictEqual((await c.esperar((m) => m.r === 8)).ok, false);
    assert.ok(!fs.readdirSync(t.descargas).some((n) => n.endsWith(".parcial")));
    c.cerrar();
  } finally { await t.fin(); }
});

test("archivos: si se corta la conexión se borra el parcial", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "archivo_ini", id: "g1", nombre: "grande.bin", tam: 5000, r: 1 });
    c.enviar({ c: "archivo_parte", id: "g1", i: 0, b: Buffer.alloc(100).toString("base64"), r: 2 });
    await c.esperar((m) => m.r === 2);
    assert.ok(fs.readdirSync(t.descargas).some((n) => n.endsWith(".parcial")));
    c.cerrar();
    await new Promise((r) => setTimeout(r, 400));
    assert.deepStrictEqual(fs.readdirSync(t.descargas), []);
  } finally { await t.fin(); }
});

test("acciones del config: lista y ejecución con execFile", async () => {
  const t = await montar();
  try {
    t.agente.config.cfg.acciones = [{ id: "bloc", nombre: "Bloc de notas", cmd: "notepad.exe", args: ["a.txt"] }, { roto: true }];
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "acciones", r: 1 });
    c.enviar({ c: "accion", id: "bloc", r: 2 });
    c.enviar({ c: "accion", id: "inexistente", r: 3 });
    assert.deepStrictEqual((await c.esperar((m) => m.r === 1)).d.lista, [{ id: "bloc", nombre: "Bloc de notas" }]);
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, true);
    assert.strictEqual((await c.esperar((m) => m.r === 3)).ok, false);
    assert.deepStrictEqual(t.sistema.ejecucionesUsuario, [["notepad.exe", ["a.txt"]]]);
    assert.deepStrictEqual(t.sistema.ejecuciones, []);
    c.cerrar();
  } finally { await t.fin(); }
});

test("ya no hay páginas web: /emparejar, /qr.png y cualquier ruta dan 404 (también desde localhost)", async () => {
  const t = await montar();
  try {
    const p = t.agente.puerto;
    for (const ruta of ["/emparejar", "/emparejar/estado", "/qr.png", "/", "/otra"]) {
      const r = await http1(p, ruta);
      assert.strictEqual(r.estado, 404, ruta);
      assert.ok(!r.cuerpo.toString().includes(t.agente.config.cfg.llave));
    }
    assert.strictEqual((await http1(p, "/emparejar/regenerar", { metodo: "POST", cuerpo: "token=x" })).estado, 404);
  } finally { await t.fin(); }
});

test("si otro proceso cambia la llave en config.json (emparejar --nuevo), se corta la sesión con 4002 y la llave nueva sirve", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    const antes = t.agente.config.cfg.llave;
    // lo que hace emparejar.js --nuevo: escribe un config con otra llave (otro proceso)
    const archivo = path.join(t.dir, "config.json");
    const cfg = JSON.parse(fs.readFileSync(archivo, "utf8"));
    cfg.llave = crypto.randomBytes(32).toString("base64");
    fs.writeFileSync(archivo + ".tmp", JSON.stringify(cfg));
    fs.renameSync(archivo + ".tmp", archivo);
    assert.strictEqual(await c.esperarCierre(), 4002);
    assert.notStrictEqual(t.agente.config.cfg.llave, antes);
    // con la llave nueva se puede conectar y autenticar; con la vieja no
    const nuevo = await new Cliente(t.agente.puerto, t.agente.config.llaveBuf()).conectar();
    await nuevo.autenticar();
    nuevo.cerrar();
    const viejo = await new Cliente(t.agente.puerto, Buffer.from(antes, "base64")).conectar();
    viejo.enviar({ c: "auth", cn: crypto.randomBytes(16).toString("base64") });
    await viejo.esperarCierre();
    // un config ilegible o inválido no tumba nada ni cambia la llave
    const llave = t.agente.config.cfg.llave;
    fs.writeFileSync(archivo, "{no es json");
    await new Promise((r) => setTimeout(r, 400));
    assert.strictEqual(t.agente.config.cfg.llave, llave);
  } finally { await t.fin(); }
});

test("desbloquear: solo con el PC bloqueado, valida la clave y nunca la registra", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    const PIN = "pin-secreto-8421";
    // escritorio normal: error
    c.enviar({ c: "desbloquear", pin: PIN, r: 1 });
    const r1 = await c.esperar((m) => m.r === 1);
    assert.strictEqual(r1.ok, false);
    assert.strictEqual(r1.error, "El PC no está bloqueado");
    assert.ok(!t.sistema.llamadas.some(([op]) => op === "desbloquear"));
    // escritorio seguro (UAC): tampoco
    t.sistema.escritorio = "seguro";
    c.enviar({ c: "desbloquear", pin: PIN, r: 2 });
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, false);
    // clave inválida (vacía, larga, con controles, no texto)
    t.sistema.escritorio = "bloqueo";
    let n = 10;
    for (const mala of ["", "x".repeat(129), "a\nb", "a\u0000b", "a\u007fb", "a\u0085b", 1234, null, undefined, ["1"]]) {
      c.enviar({ c: "desbloquear", pin: mala, r: ++n });
      assert.strictEqual((await c.esperar((m) => m.r === n)).ok, false, JSON.stringify(mala));
    }
    assert.ok(!t.sistema.llamadas.some(([op]) => op === "desbloquear"));
    // bloqueo y sin_sesion: se manda al helper
    for (const esc of ["bloqueo", "sin_sesion"]) {
      t.sistema.escritorio = esc;
      c.enviar({ c: "desbloquear", pin: PIN, r: 100 });
      assert.strictEqual((await c.esperar((m) => m.r === 100)).ok, true);
    }
    c.enviar({ c: "desbloquear", pin: "x".repeat(128), r: 101 }); // el máximo exacto
    assert.strictEqual((await c.esperar((m) => m.r === 101)).ok, true);
    assert.deepStrictEqual(t.sistema.llamadas.filter(([op]) => op === "desbloquear").map(([, a]) => a.pin), [PIN, PIN, "x".repeat(128)]);
    // el log nunca tiene la clave (ni su largo)
    const log = fs.readFileSync(path.join(t.dir, "agente.log"), "utf8");
    assert.ok(!log.includes(PIN) && !log.includes("x".repeat(20)));
    assert.ok(!/pin|clave.*\d/i.test(log.replace("Desbloquear solicitado", "")));
    c.cerrar();
  } finally { await t.fin(); }
});

test("estado trae escritorio (normal / bloqueo / seguro / sin_sesion)", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    assert.strictEqual((await c.esperar((m) => m.e === "estado")).escritorio, "normal");
    t.sistema.escritorio = "seguro";
    await c.esperar((m) => m.e === "estado" && m.escritorio === "seguro");
    t.sistema.escritorio = "sin_sesion";
    await c.esperar((m) => m.e === "estado" && m.escritorio === "sin_sesion");
    c.cerrar();
  } finally { await t.fin(); }
});

test("bloquear usa el token del usuario; cerrar_sesion va por el helper y falla sin sesión", async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "energia", a: "bloquear", r: 1 });
    assert.strictEqual((await c.esperar((m) => m.r === 1)).ok, true);
    assert.deepStrictEqual(t.sistema.ejecucionesUsuario, [["rundll32.exe", ["user32.dll,LockWorkStation"]]]);
    c.enviar({ c: "energia", a: "cerrar_sesion", r: 2 });
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, true);
    await new Promise((r) => setTimeout(r, 450));
    assert.ok(t.sistema.llamadas.some(([op]) => op === "cerrar_sesion"));
    assert.deepStrictEqual(t.sistema.ejecuciones, []); // ya no usa shutdown /l como SYSTEM
    t.sistema.escritorio = "sin_sesion";
    c.enviar({ c: "energia", a: "cerrar_sesion", r: 3 });
    const r3 = await c.esperar((m) => m.r === 3);
    assert.strictEqual(r3.ok, false);
    assert.strictEqual(r3.error, "Primero inicia sesión en el PC");
    c.cerrar();
  } finally { await t.fin(); }
});

test("modo servicio: el archivo se recibe en la carpeta protegida y el helper lo entrega al usuario", async () => {
  const dirBase = fs.mkdtempSync(path.join(os.tmpdir(), "hcc-rec-"));
  const recibidos = path.join(dirBase, "recibidos");
  fs.mkdirSync(recibidos);
  fs.writeFileSync(path.join(recibidos, "viejo.parcial"), "resto de un reinicio");
  const t = await montar({ modoServicio: true, descargas: null, recibidos });
  try {
    assert.deepStrictEqual(fs.readdirSync(recibidos), []); // restos limpiados al arrancar
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "archivo_ini", id: "s1", nombre: "doc.txt", tam: 5, r: 1 });
    c.enviar({ c: "archivo_parte", id: "s1", i: 0, b: Buffer.from("hola!").toString("base64"), r: 2 });
    c.enviar({ c: "archivo_fin", id: "s1", r: 3 });
    assert.strictEqual((await c.esperar((m) => m.r === 1)).ok, true);
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, true);
    const fin = await c.esperar((m) => m.r === 3);
    assert.strictEqual(fin.ok, true);
    const ent = t.sistema.llamadas.find(([op]) => op === "entregar");
    assert.ok(ent, "se debe pedir la entrega al helper");
    assert.strictEqual(path.dirname(ent[1].origen), recibidos);
    assert.strictEqual(ent[1].nombre, "doc.txt");
    assert.ok(fin.d.ruta.endsWith("HC Control\\doc.txt")); // la ruta final la da el helper (Descargas del usuario)
    c.cerrar();
  } finally { await t.fin(); fs.rmSync(dirBase, { recursive: true, force: true }); }
});

test("UDP de descubrimiento: solo responde con el id correcto", async () => {
  const t = await montar();
  try {
    const cli = dgram.createSocket("udp4");
    const preguntar = (texto, esperar) => new Promise((resolve) => {
      let resp = null;
      cli.once("message", (m) => { resp = m.toString(); });
      cli.send(Buffer.from(texto), t.agente.puertoUdp, "127.0.0.1");
      setTimeout(() => resolve(resp), esperar);
    });
    const id = t.agente.config.cfg.id;
    assert.strictEqual(await preguntar("HCC?" + id, 300), `HCC!${id}:${t.agente.puerto}`);
    assert.strictEqual(await preguntar("HCC?000000000000", 300), null);
    cli.close();
  } finally { await t.fin(); }
});

test("sin autenticarse en 5 s el agente cierra", { timeout: 9000 }, async () => {
  const t = await montar();
  try {
    const c = await t.nuevo();
    assert.strictEqual(await c.esperarCierre(6500), 1008);
  } finally { await t.fin(); }
});

// ---------------- Historial del portapapeles (v1.3) ----------------

/** Simula "el usuario copió algo en el PC": sube el seq y el siguiente sondeo trae el texto. */
async function copiarEnPc(t, texto, { excluido = false } = {}) {
  t.sistema.textoClip = texto;
  t.sistema.clipExcluido = excluido;
  t.sistema.seqClip++;
  await new Promise((r) => setTimeout(r, 350));
}

test("historial: el agente sondea el portapapeles SIN celular conectado y respeta lo excluido", async () => {
  const t = await montar();
  try {
    await new Promise((r) => setTimeout(r, 300)); // línea base
    await copiarEnPc(t, "git status");
    await copiarEnPc(t, "secreto del gestor de claves", { excluido: true });
    await copiarEnPc(t, "npm test");
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "clip_historial", r: 1 });
    const r = await c.esperar((m) => m.r === 1);
    assert.strictEqual(r.ok, true);
    assert.deepStrictEqual(r.d.lista.map((x) => x.t), ["npm test", "git status"]);
    assert.strictEqual(r.d.lista[0].largo, 8);
    assert.ok(Number.isInteger(r.d.lista[0].id) && r.d.lista[0].ts > 0);
    c.cerrar();
  } finally { await t.fin(); }
});

test("historial: repetido sube al frente, clip_item y clip_borrar (uno y todo)", async () => {
  const t = await montar();
  try {
    await new Promise((r) => setTimeout(r, 300));
    await copiarEnPc(t, "uno"); await copiarEnPc(t, "dos"); await copiarEnPc(t, "uno");
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "clip_historial", r: 1 });
    const l = (await c.esperar((m) => m.r === 1)).d.lista;
    assert.deepStrictEqual(l.map((x) => x.t), ["uno", "dos"]);
    c.enviar({ c: "clip_item", id: l[1].id, r: 2 });
    assert.strictEqual((await c.esperar((m) => m.r === 2)).d.t, "dos");
    c.enviar({ c: "clip_borrar", id: l[0].id, r: 3 });
    assert.strictEqual((await c.esperar((m) => m.r === 3)).d.n, 1);
    c.enviar({ c: "clip_item", id: l[0].id, r: 4 });
    const noEsta = await c.esperar((m) => m.r === 4);
    assert.strictEqual(noEsta.ok, false);
    assert.match(noEsta.error, /historial/);
    c.enviar({ c: "clip_borrar", r: 5 }); // sin id = todo
    assert.strictEqual((await c.esperar((m) => m.r === 5)).d.n, 1);
    c.enviar({ c: "clip_historial", r: 6 });
    assert.deepStrictEqual((await c.esperar((m) => m.r === 6)).d.lista, []);
    c.cerrar();
  } finally { await t.fin(); }
});

test("historial: validación de clip_item / clip_pegar / clip_borrar", async () => {
  const t = await montar({ pausaPegarMs: 5 });
  try {
    const c = await t.nuevo();
    await c.autenticar();
    const casos = [
      { c: "clip_item" }, { c: "clip_item", id: "1" }, { c: "clip_item", id: -3 }, { c: "clip_item", id: 1.5e12 },
      { c: "clip_pegar" }, { c: "clip_pegar", t: "" }, { c: "clip_pegar", t: 5 }, { c: "clip_pegar", id: "x" }, { c: "clip_pegar", id: 999 },
      { c: "clip_borrar", id: "todo" }, // (el tope de 900 KB de clip_pegar t no se prueba aquí: no cabe en un mensaje de 1 MB)
    ];
    let r = 100;
    for (const caso of casos) {
      c.enviar({ ...caso, r: ++r });
      const resp = await c.esperar((m) => m.r === r);
      assert.strictEqual(resp.ok, false, JSON.stringify(caso).slice(0, 60));
    }
    assert.deepStrictEqual(t.sistema.clipSets, []); // nada llegó a escribirse en el portapapeles
    assert.ok(!t.sistema.llamadas.some(([op]) => op === "tecla"));
    c.cerrar();
  } finally { await t.fin(); }
});

test("clip_pegar: pone el texto, espera y pulsa Ctrl+V (por id y por texto)", async () => {
  const t = await montar({ pausaPegarMs: 30 });
  try {
    t.sistema.clipSetDevuelveSeq = true;
    await new Promise((r) => setTimeout(r, 300));
    await copiarEnPc(t, "docker ps");
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "clip_historial", r: 1 });
    const id = (await c.esperar((m) => m.r === 1)).d.lista[0].id;
    t.sistema.llamadas.length = 0;
    c.enviar({ c: "clip_pegar", id, r: 2 });
    assert.strictEqual((await c.esperar((m) => m.r === 2)).ok, true);
    c.enviar({ c: "clip_pegar", t: "texto suelto", r: 3 });
    assert.strictEqual((await c.esperar((m) => m.r === 3)).ok, true);
    assert.deepStrictEqual(t.sistema.clipSets, ["docker ps", "texto suelto"]);
    const ops = t.sistema.llamadas.filter(([op]) => op === "clip_set" || op === "tecla");
    assert.deepStrictEqual(ops.map(([op]) => op), ["clip_set", "tecla", "clip_set", "tecla"]);
    assert.deepStrictEqual(ops[1][1], { k: "v", mods: ["ctrl"] });
    // lo que pusimos nosotros no vuelve como "copiado en el PC": ni evento clip ni entrada nueva en el historial
    await new Promise((r) => setTimeout(r, 400));
    assert.ok(!c.cola.some((m) => m.e === "clip"));
    c.enviar({ c: "clip_historial", r: 4 });
    assert.deepStrictEqual((await c.esperar((m) => m.r === 4)).d.lista.map((x) => x.t), ["docker ps"]);
    c.cerrar();
  } finally { await t.fin(); }
});

test("clip_pegar: con el PC bloqueado se niega y no escribe nada", async () => {
  const t = await montar({ pausaPegarMs: 5 });
  try {
    const c = await t.nuevo();
    await c.autenticar();
    t.sistema.escritorio = "bloqueo";
    c.enviar({ c: "clip_pegar", t: "clave", r: 1 });
    const r = await c.esperar((m) => m.r === 1);
    assert.strictEqual(r.ok, false);
    assert.match(r.error, /desbloquea/);
    assert.deepStrictEqual(t.sistema.clipSets, []);
    assert.ok(!t.sistema.llamadas.some(([op]) => op === "tecla"));
    c.cerrar();
  } finally { await t.fin(); }
});

test("historial: el contenido copiado nunca llega al log", async () => {
  const t = await montar();
  try {
    await new Promise((r) => setTimeout(r, 300));
    await copiarEnPc(t, "CONTENIDO-SECRETO-12345");
    const c = await t.nuevo();
    await c.autenticar();
    c.enviar({ c: "clip_pegar", t: "OTRO-SECRETO-67890", r: 1 });
    await c.esperar((m) => m.r === 1);
    c.cerrar();
    await new Promise((r) => setTimeout(r, 100));
    for (const n of fs.readdirSync(t.dir)) {
      const p = path.join(t.dir, n);
      if (fs.statSync(p).isFile() && /log/i.test(n)) {
        const txt = fs.readFileSync(p, "utf8");
        assert.ok(!txt.includes("SECRETO"), "el log contiene el texto del portapapeles");
      }
    }
  } finally { await t.fin(); }
});
