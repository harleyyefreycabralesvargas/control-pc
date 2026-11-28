"use strict";
// emparejar.js: muestra el QR en consola (sin páginas web) y --nuevo regenera la llave. Todo en una carpeta temporal.
const test = require("node:test");
const assert = require("node:assert");
const fs = require("fs");
const os = require("os");
const path = require("path");
const { emparejar, textoQr } = require("../emparejar");
const { cargarConfig } = require("../lib/config");

function carpeta() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "hcc-e-"));
  return { dir, limpiar: () => fs.rmSync(dir, { recursive: true, force: true }) };
}

test("textoQr: hccontrol://emparejar?d=<base64url(JSON)> con id, nombre, llave, puerto e ips", () => {
  const cfg = { id: "0123456789ab", nombre: "PC-X", llave: Buffer.alloc(32, 7).toString("base64"), puerto: 8765 };
  const t = textoQr(cfg, ["192.168.1.2", "100.64.0.5"]);
  assert.ok(t.startsWith("hccontrol://emparejar?d="));
  const j = JSON.parse(Buffer.from(t.split("d=")[1], "base64url").toString("utf8"));
  assert.deepStrictEqual(j, { v: 1, id: "0123456789ab", n: "PC-X", k: cfg.llave, p: 8765, ips: ["192.168.1.2", "100.64.0.5"] });
});

test("emparejar muestra nombre, IPs y un QR de terminal, y NO imprime la llave", async () => {
  const { dir, limpiar } = carpeta();
  try {
    const api = cargarConfig({ dir, proteger: false });
    const salida = [];
    const cod = await emparejar({ dir, proteger: false, salida: (t) => salida.push(t), ips: ["10.0.0.9"] });
    assert.strictEqual(cod, 0);
    const todo = salida.join("\n");
    assert.ok(todo.includes(api.cfg.nombre) && todo.includes("10.0.0.9") && todo.includes(String(api.cfg.puerto)));
    assert.ok(/[█▀▄]/.test(todo), "debe dibujar bloques de QR");
    assert.ok(!todo.includes(api.cfg.llave), "la llave solo va dentro del QR");
  } finally { limpiar(); }
});

test("emparejar --nuevo cambia la llave (y la deja guardada); sin --nuevo la conserva", async () => {
  const { dir, limpiar } = carpeta();
  try {
    const antes = cargarConfig({ dir, proteger: false }).cfg.llave;
    await emparejar({ dir, proteger: false, salida() {}, ips: [] });
    assert.strictEqual(JSON.parse(fs.readFileSync(path.join(dir, "config.json"), "utf8")).llave, antes);
    const salida = [];
    assert.strictEqual(await emparejar({ dir, nuevo: true, proteger: false, salida: (t) => salida.push(t), ips: [] }), 0);
    const despues = JSON.parse(fs.readFileSync(path.join(dir, "config.json"), "utf8")).llave;
    assert.notStrictEqual(despues, antes);
    assert.ok(salida.join("\n").includes("Llave nueva"));
    assert.ok(!fs.existsSync(path.join(dir, "config.json.tmp")));
  } finally { limpiar(); }
});

test("emparejar sin instalar: avisa y no crea ningún config", async () => {
  const { dir, limpiar } = carpeta();
  try {
    const salida = [];
    assert.strictEqual(await emparejar({ dir, proteger: false, salida: (t) => salida.push(t) }), 1);
    assert.ok(/no está instalado/.test(salida.join("\n")));
    assert.ok(!fs.existsSync(path.join(dir, "config.json")));
  } finally { limpiar(); }
});

test("config: un error de permisos NO se 'repara' creando una llave nueva encima; recargar() ignora basura", () => {
  const { dir, limpiar } = carpeta();
  try {
    const api = cargarConfig({ dir, proteger: false });
    const llave = api.cfg.llave;
    const real = fs.readFileSync;
    fs.readFileSync = (p, ...r) => { if (String(p).endsWith("config.json")) { const e = new Error("EPERM"); e.code = "EPERM"; throw e; } return real(p, ...r); };
    try {
      assert.throws(() => cargarConfig({ dir, proteger: false }), /EPERM/);
      assert.strictEqual(api.recargar(), null); // no se pudo leer: se conserva lo que había
    } finally { fs.readFileSync = real; }
    assert.strictEqual(api.cfg.llave, llave);
    fs.writeFileSync(path.join(dir, "config.json"), "no json");
    assert.strictEqual(api.recargar(), null);
    assert.strictEqual(api.cfg.llave, llave);
  } finally { limpiar(); }
});

test("emparejar --enlace imprime además el enlace hccontrol:// (equivale al QR)", async () => {
  const { dir, limpiar } = carpeta();
  try {
    const api = cargarConfig({ dir, proteger: false });
    const salida = [];
    await emparejar({ dir, enlace: true, proteger: false, salida: (t) => salida.push(t), ips: ["10.0.0.9"] });
    const enlace = salida.join("\n").match(/hccontrol:\/\/emparejar\?d=[A-Za-z0-9_-]+/);
    assert.ok(enlace);
    const j = JSON.parse(Buffer.from(enlace[0].split("d=")[1], "base64url").toString("utf8"));
    assert.strictEqual(j.k, api.cfg.llave);
    const sin = [];
    await emparejar({ dir, proteger: false, salida: (t) => sin.push(t), ips: [] });
    assert.ok(!/hccontrol:\/\//.test(sin.join("\n")));
  } finally { limpiar(); }
});
