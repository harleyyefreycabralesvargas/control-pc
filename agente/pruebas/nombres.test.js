"use strict";
const test = require("node:test");
const assert = require("node:assert");
const fs = require("fs");
const os = require("os");
const path = require("path");
const { limpiarNombre, nombreLibre } = require("../lib/nombres");

test("quita rutas y '..'", () => {
  assert.strictEqual(limpiarNombre("..\\..\\Windows\\system32\\a.txt"), "a.txt");
  assert.strictEqual(limpiarNombre("/etc/passwd"), "passwd");
  assert.strictEqual(limpiarNombre("C:\\x\\y\\foto.jpg"), "foto.jpg");
  assert.ok(!limpiarNombre("a..b.txt").includes(".."));
});

test("caracteres inválidos de Windows y de control", () => {
  assert.strictEqual(limpiarNombre('a<b>c:d"e|f?g*h.txt'), "a_b_c_d_e_f_g_h.txt");
  assert.strictEqual(limpiarNombre("a\u0000b\nc.txt"), "a_b_c.txt");
});

test("nombres vacíos, solo puntos y reservados", () => {
  assert.strictEqual(limpiarNombre(""), "archivo");
  assert.strictEqual(limpiarNombre(".."), "archivo");
  assert.strictEqual(limpiarNombre("..."), "archivo");
  assert.strictEqual(limpiarNombre(null), "archivo");
  assert.strictEqual(limpiarNombre("CON.txt"), "_CON.txt");
  assert.strictEqual(limpiarNombre("nul"), "_nul");
  assert.strictEqual(limpiarNombre("archivo.txt. . "), "archivo.txt");
});

test("conserva acentos y limita la longitud", () => {
  assert.strictEqual(limpiarNombre("canción ñandú.mp3"), "canción ñandú.mp3");
  const largo = limpiarNombre("a".repeat(400) + ".mp4");
  assert.ok(largo.length <= 150 && largo.endsWith(".mp4"));
});

test("nombreLibre agrega (2), (3)…", () => {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), "hcc-n-"));
  try {
    assert.strictEqual(nombreLibre(d, "a.txt"), "a.txt");
    fs.writeFileSync(path.join(d, "a.txt"), "x");
    assert.strictEqual(nombreLibre(d, "a.txt"), "a (2).txt");
    fs.writeFileSync(path.join(d, "a (2).txt"), "x");
    assert.strictEqual(nombreLibre(d, "a.txt"), "a (3).txt");
    fs.writeFileSync(path.join(d, "b.txt.parcial"), "x");
    assert.strictEqual(nombreLibre(d, "b.txt"), "b (2).txt");
  } finally {
    fs.rmSync(d, { recursive: true, force: true });
  }
});
