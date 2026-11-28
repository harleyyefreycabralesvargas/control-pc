"use strict";
// Prueba los helpers NATIVOS reales (bin\*.exe, compilados con compilar.ps1) corriendo como usuario normal en el escritorio Default:
// mismo protocolo de líneas que usan lib/sistema.js y lib/captura.js. No prueba la parte SYSTEM/servicio (eso necesita instalarlo).
// Mueve el cursor un instante (m_abs) y lo deja donde estaba; no escribe texto ni hace clics.
const test = require("node:test");
const assert = require("node:assert");
const fs = require("fs");
const path = require("path");
const { spawnSync } = require("child_process");
const { crearSistema } = require("../lib/sistema");
const { crearCaptura } = require("../lib/captura");
const { rutaHelper, rutaLanzador } = require("../lib/helpers");

const hayExes = process.platform === "win32" && ["hc-control.exe", "hc-captura.exe", "hc-lanzar.exe"].every((n) => fs.existsSync(rutaHelper(n)));
const opts = { skip: hayExes ? false : "faltan los exes: corre compilar.ps1" };
const logFalso = { info() {}, aviso() {}, error() {} };

test("hc-control: ping, pantalla, cursor, escritorio y estado (mismo protocolo que control.ps1)", opts, async () => {
  const s = crearSistema({ log: logFalso });
  try {
    await s.listo;
    assert.deepStrictEqual(await s.llamar("ping"), {});
    const pant = await s.llamar("pantalla");
    assert.ok(pant.ancho >= 640 && pant.alto >= 480, JSON.stringify(pant));
    // como usuario normal en Default: "normal"
    assert.strictEqual((await s.llamar("escritorio")).escritorio, "normal");
    const est = await s.llamar("estado");
    assert.strictEqual(est.escritorio, "normal");
    for (const k of ["volumen", "mute", "brillo", "ventana", "activo", "bateria"]) assert.ok(k in est, "falta " + k);
    assert.ok(typeof est.ventana.titulo === "string" && typeof est.ventana.app === "string");
    await assert.rejects(s.llamar("no_existe"), /Operacion desconocida/);
    // desbloquear con el escritorio normal: el helper se niega (y NO manda ninguna tecla)
    await assert.rejects(s.llamar("desbloquear", { pin: "0000" }), /no esta bloqueado/);
    // cerrar_sesion NO se prueba (cerraría la sesión). entregar fuera de la carpeta protegida se rechaza:
    await assert.rejects(s.llamar("entregar", { origen: "C:\\Windows\\win.ini", nombre: "x.txt" }), /Origen no permitido/);
  } finally { s.cerrar(); }
});

test("hc-control: m_abs (A fx fy) pone el cursor en la fracción pedida del monitor principal", opts, async () => {
  const s = crearSistema({ log: logFalso });
  try {
    await s.listo;
    const { ancho: W, alto: H } = await s.llamar("pantalla");
    const antes = await s.llamar("cursor");
    const casos = [[0, 0], [1, 1], [0.5, 0.5], [0.25, 0.75]];
    for (const [fx, fy] of casos) {
      s.moverAbs(fx, fy);
      const esperado = { x: Math.round(fx * (W - 1)), y: Math.round(fy * (H - 1)) };
      const c = await s.llamar("cursor"); // llamar() vuelca antes lo pendiente: el orden está garantizado
      assert.ok(Math.abs(c.x - esperado.x) <= 1 && Math.abs(c.y - esperado.y) <= 1, `(${fx},${fy}) -> ${JSON.stringify(c)} esperado ${JSON.stringify(esperado)}`);
    }
    s.moverAbs(antes.x / (W - 1), antes.y / (H - 1)); // restaura
    const c = await s.llamar("cursor");
    assert.ok(Math.abs(c.x - antes.x) <= 1 && Math.abs(c.y - antes.y) <= 1);
  } finally { s.cerrar(); }
});

test("hc-control: el portapapeles (hilo STA aparte) responde sin tocar el contenido", opts, async () => {
  const s = crearSistema({ log: logFalso });
  try {
    await s.listo;
    const d = await s.llamar("clip_poll", { seq: -1 });
    assert.ok(Number.isFinite(d.seq));
    assert.ok(!("t" in d)); // la primera lectura solo da el número de secuencia
  } finally { s.cerrar(); }
});

// Toca el portapapeles REAL del usuario (lo guarda y lo restaura, solo texto): solo corre con HCC_PROBAR_PORTAPAPELES=1.
test("hc-control: clip_poll entrega el texto nuevo y respeta los formatos de exclusión de los gestores de claves", { skip: hayExes && process.env.HCC_PROBAR_PORTAPAPELES === "1" ? false : "define HCC_PROBAR_PORTAPAPELES=1 (usa el portapapeles real)" }, async () => {
  const s = crearSistema({ log: logFalso });
  const copiarExcluido = (formato, bytes) => spawnSync("powershell.exe", ["-NoProfile", "-STA", "-Command",
    "Add-Type -AssemblyName System.Windows.Forms; $d = New-Object System.Windows.Forms.DataObject; $d.SetText('texto-excluido-prueba');" +
    `$d.SetData('${formato}', (New-Object IO.MemoryStream (,[byte[]](${bytes})))); [System.Windows.Forms.Clipboard]::SetDataObject($d, $true)`],
    { encoding: "utf8", windowsHide: true });
  const original = await (async () => { await s.listo; return (await s.llamar("clip_get")).t; })();
  try {
    let seq = (await s.llamar("clip_poll", { seq: -1 })).seq;
    // 1) texto normal: llega con su seq nuevo
    await s.llamar("clip_set", { t: "texto-de-prueba-hcc" });
    let d = await s.llamar("clip_poll", { seq });
    assert.notStrictEqual(d.seq, seq);
    assert.strictEqual(d.t, "texto-de-prueba-hcc");
    seq = d.seq;
    // sin cambios: solo seq, sin texto
    d = await s.llamar("clip_poll", { seq });
    assert.strictEqual(d.seq, seq);
    assert.ok(!("t" in d));
    // 2) ExcludeClipboardContentFromMonitorProcessing: cambia el seq pero NO entrega el texto
    assert.strictEqual(copiarExcluido("ExcludeClipboardContentFromMonitorProcessing", "1,0,0,0").status, 0);
    d = await s.llamar("clip_poll", { seq });
    assert.notStrictEqual(d.seq, seq);
    assert.ok(!("t" in d), "no debe entregar lo excluido");
    seq = d.seq;
    // 3) CanIncludeInClipboardHistory = 0: excluido; = 1: se entrega
    assert.strictEqual(copiarExcluido("CanIncludeInClipboardHistory", "0,0,0,0").status, 0);
    d = await s.llamar("clip_poll", { seq });
    assert.ok(!("t" in d), "CanIncludeInClipboardHistory=0 no debe entregarse");
    seq = d.seq;
    assert.strictEqual(copiarExcluido("CanIncludeInClipboardHistory", "1,0,0,0").status, 0);
    d = await s.llamar("clip_poll", { seq });
    assert.strictEqual(d.t, "texto-excluido-prueba");
  } finally {
    try { await s.llamar("clip_set", { t: original || "" }); } catch {}
    s.cerrar();
  }
});

test("hc-captura: tam y cuadros JPEG; mide los milisegundos", opts, async () => {
  const c = crearCaptura({ log: logFalso });
  try {
    const tam = await c.tam();
    assert.ok(tam.ancho >= 640 && tam.alto >= 480);
    const ms = [], bytes = [];
    for (let i = 0; i < 15; i++) {
      const t0 = Date.now();
      const r = await c.cuadro({ ancho: 1280, calidad: 60, maxb: 500000, forzar: true });
      ms.push(Date.now() - t0);
      assert.strictEqual(r.igual, false);
      assert.strictEqual(r.w, Math.min(1280, tam.ancho));
      assert.strictEqual(r.h, Math.round((tam.alto * r.w) / tam.ancho));
      const jpeg = Buffer.from(r.b, "base64");
      assert.strictEqual(jpeg[0], 0xff); assert.strictEqual(jpeg[1], 0xd8); // SOI
      assert.ok(jpeg.length <= 500000, "el JPEG nunca pasa de ~500 KB");
      bytes.push(jpeg.length);
    }
    // sin forzar, la misma imagen puede llegar como igual:true (si nada cambió en pantalla)
    const r2 = await c.cuadro({ ancho: 640, calidad: 40, maxb: 500000, forzar: true });
    assert.strictEqual(r2.w, Math.min(640, tam.ancho));
    ms.sort((a, b) => a - b);
    const media = ms.reduce((a, b) => a + b, 0) / ms.length;
    console.log(`# captura 1280 px q60: media ${media.toFixed(0)} ms, mediana ${ms[ms.length >> 1]} ms, máx ${ms[ms.length - 1]} ms, JPEG ~${Math.round(bytes[0] / 1024)} KB`);
    assert.ok(media < 500, `captura demasiado lenta: ${media} ms`);
  } finally { c.cerrar(); }
});

test("hc-lanzar: solo lanza helpers de su carpeta y el modo usuario falla limpio sin privilegios", opts, () => {
  const lanz = rutaLanzador();
  // un programa cualquiera NO se puede lanzar como SYSTEM por aquí
  let r = spawnSync(lanz, ["sesion", "C:\\Windows\\System32\\cmd.exe"], { encoding: "utf8", windowsHide: true });
  assert.strictEqual(r.status, 2);
  r = spawnSync(lanz, ["sesion", path.join(path.dirname(lanz), "hc-lanzar.exe")], { encoding: "utf8", windowsHide: true });
  assert.strictEqual(r.status, 2);
  r = spawnSync(lanz, [], { encoding: "utf8", windowsHide: true });
  assert.strictEqual(r.status, 2);
  // como usuario normal no hay SeTcbPrivilege: WTSQueryUserToken falla -> 101 (o 100 si no hubiera sesión). Nunca ejecuta nada.
  r = spawnSync(lanz, ["usuario", "3000", "cmd.exe", "/c", "exit", "0"], { encoding: "utf8", windowsHide: true });
  assert.ok([100, 101].includes(r.status), "código " + r.status);
});

test("servicio: se niega a arrancar si no está bajo Program Files (aquí está en una carpeta de usuario)", opts, () => {
  const exe = rutaHelper("HCControlServicio.exe");
  const r = spawnSync(exe, [process.execPath], { encoding: "utf8", windowsHide: true });
  assert.strictEqual(r.status, 1);
});
