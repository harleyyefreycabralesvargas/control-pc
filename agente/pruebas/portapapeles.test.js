"use strict";
// Historial del portapapeles en memoria: tope, repetidos al frente, borrar y límites (PROTOCOLO.md v1.3).
const test = require("node:test");
const assert = require("node:assert");
const { crearHistorial, MAX_ITEMS, MAX_BYTES, VISTA } = require("../lib/portapapeles");

function reloj() { let t = 1000; return () => ++t; }

test("historial: más reciente primero, con id, largo y hora", () => {
  const h = crearHistorial({ ahora: reloj() });
  h.agregar("uno"); h.agregar("dos");
  const l = h.lista();
  assert.deepStrictEqual(l.map((x) => x.t), ["dos", "uno"]);
  assert.deepStrictEqual(l.map((x) => x.largo), [3, 3]);
  assert.ok(l[0].ts > l[1].ts);
  assert.ok(Number.isInteger(l[0].id) && l[0].id !== l[1].id);
});

test("historial: tope de 50, el más viejo sale", () => {
  const h = crearHistorial();
  for (let i = 0; i < MAX_ITEMS + 10; i++) h.agregar("texto " + i);
  assert.strictEqual(h.tam, MAX_ITEMS);
  const l = h.lista();
  assert.strictEqual(l[0].t, "texto " + (MAX_ITEMS + 9));
  assert.strictEqual(l[l.length - 1].t, "texto 10");
});

test("historial: un repetido sube al frente (sin duplicar) y conserva su id", () => {
  const h = crearHistorial({ ahora: reloj() });
  const a = h.agregar("a"); h.agregar("b"); h.agregar("c");
  const otra = h.agregar("a");
  assert.strictEqual(otra.id, a.id);
  assert.deepStrictEqual(h.lista().map((x) => x.t), ["a", "c", "b"]);
});

test("historial: usar(id) sube al frente; id inexistente = null", () => {
  const h = crearHistorial();
  h.agregar("a"); const b = h.agregar("b"); h.agregar("c");
  assert.strictEqual(h.usar(b.id).t, "b");
  assert.deepStrictEqual(h.lista().map((x) => x.t), ["b", "c", "a"]);
  assert.strictEqual(h.usar(9999), null);
  assert.strictEqual(h.obtener(9999), null);
});

test("historial: borrar uno, borrar uno que no existe y borrar todo", () => {
  const h = crearHistorial();
  const a = h.agregar("a"); h.agregar("b"); h.agregar("c");
  assert.strictEqual(h.borrar(a.id), 1);
  assert.strictEqual(h.borrar(a.id), 0);
  assert.deepStrictEqual(h.lista().map((x) => x.t), ["c", "b"]);
  assert.strictEqual(h.borrar(), 2);
  assert.deepStrictEqual(h.lista(), []);
});

test("historial: ignora vacíos, solo espacios, no-texto y lo que pasa de 100 KB", () => {
  const h = crearHistorial();
  assert.strictEqual(h.agregar(""), null);
  assert.strictEqual(h.agregar("   \n\t "), null);
  assert.strictEqual(h.agregar(null), null);
  assert.strictEqual(h.agregar(42), null);
  assert.strictEqual(h.agregar("x".repeat(MAX_BYTES + 1)), null);
  assert.ok(h.agregar("x".repeat(MAX_BYTES)));
  // el límite es en bytes UTF-8, no en caracteres: 'ñ' pesa 2
  assert.strictEqual(h.agregar("ñ".repeat(MAX_BYTES / 2 + 1)), null);
  assert.strictEqual(h.tam, 1);
});

test("historial: la vista previa es de 300 caracteres y no parte un emoji; el texto completo sigue intacto", () => {
  const h = crearHistorial();
  const largo = "a".repeat(VISTA - 1) + "😀" + "b".repeat(50); // el emoji ocupa las posiciones 299-300
  const it = h.agregar(largo);
  const v = h.lista()[0];
  assert.ok(v.t.length <= VISTA);
  assert.ok(!/[\ud800-\udbff]$/.test(v.t), "no termina a la mitad de un par sustituto");
  assert.strictEqual(v.largo, largo.length);
  assert.strictEqual(h.obtener(it.id).t, largo);
  assert.strictEqual(h.lista()[0].t, "a".repeat(VISTA - 1));
});
