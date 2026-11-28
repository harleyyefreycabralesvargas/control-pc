"use strict";
const test = require("node:test");
const assert = require("node:assert");
const crypto = require("crypto");
const { Sesion } = require("../cripto");

const llave = crypto.randomBytes(32);
const sn = crypto.randomBytes(16);

test("ida y vuelta celular -> PC y PC -> celular", () => {
  const pc = new Sesion(llave, sn, "pc");
  const cel = new Sesion(llave, sn, "celular");
  const a = pc.descifrar(cel.cifrar({ c: "ping", t: "ñandú ✓" }));
  assert.strictEqual(a.c, "ping");
  assert.strictEqual(a.t, "ñandú ✓");
  assert.strictEqual(a.s, 1);
  const b = cel.descifrar(pc.cifrar({ e: "clip" }));
  assert.strictEqual(b.e, "clip");
});

test("rechaza mensajes repetidos y viejos", () => {
  const pc = new Sesion(llave, sn, "pc");
  const cel = new Sesion(llave, sn, "celular");
  const m1 = cel.cifrar({ c: "a" });
  const m2 = cel.cifrar({ c: "b" });
  pc.descifrar(m2);
  assert.throws(() => pc.descifrar(m2), /secuencia/);
  assert.throws(() => pc.descifrar(m1), /secuencia/);
});

test("rechaza otra llave", () => {
  const pc = new Sesion(llave, sn, "pc");
  const otra = new Sesion(crypto.randomBytes(32), sn, "celular");
  assert.throws(() => pc.descifrar(otra.cifrar({ c: "a" })));
});

test("rechaza otro sn (otra sesión)", () => {
  const pc = new Sesion(llave, sn, "pc");
  const otra = new Sesion(llave, crypto.randomBytes(16), "celular");
  assert.throws(() => pc.descifrar(otra.cifrar({ c: "a" })));
});

test("rechaza dirección cambiada (reflejo de un mensaje del propio PC)", () => {
  const pc = new Sesion(llave, sn, "pc");
  const eco = pc.cifrar({ e: "bienvenido" }); // dirección 2
  const pc2 = new Sesion(llave, sn, "pc"); // espera dirección 1
  assert.throws(() => pc2.descifrar(eco));
});

test("rechaza texto sin cifrar y basura", () => {
  const pc = new Sesion(llave, sn, "pc");
  assert.throws(() => pc.descifrar('{"s":1,"c":"auth"}'));
  assert.throws(() => pc.descifrar(""));
  assert.throws(() => pc.descifrar("AAAA"));
});

test("rechaza mensaje alterado", () => {
  const pc = new Sesion(llave, sn, "pc");
  const cel = new Sesion(llave, sn, "celular");
  const b = Buffer.from(cel.cifrar({ c: "a" }), "base64");
  b[15] ^= 1;
  assert.throws(() => pc.descifrar(b.toString("base64")));
});
