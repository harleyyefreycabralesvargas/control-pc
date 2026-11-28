"use strict";
const test = require("node:test");
const assert = require("node:assert");
const { validarUrl } = require("../lib/urls");

test("acepta http y https", () => {
  assert.strictEqual(validarUrl("https://example.com/a?b=1"), "https://example.com/a?b=1");
  assert.strictEqual(validarUrl("  http://example.com "), "http://example.com/");
});

test("rechaza otros esquemas", () => {
  for (const u of ["file:///C:/Windows/System32/cmd.exe", "javascript:alert(1)", "ftp://x.com", "data:text/html,hola",
    "calculator:", "ms-settings:", "\\\\servidor\\share", "cmd.exe /c calc", "C:\\Windows\\notepad.exe"]) {
    assert.strictEqual(validarUrl(u), null, u);
  }
});

test("rechaza vacío, tipos raros, credenciales y control", () => {
  assert.strictEqual(validarUrl(""), null);
  assert.strictEqual(validarUrl(null), null);
  assert.strictEqual(validarUrl(123), null);
  assert.strictEqual(validarUrl({}), null);
  assert.strictEqual(validarUrl("https://user:pw@example.com"), null);
  assert.strictEqual(validarUrl("https://example.com/\u0000"), null);
  assert.strictEqual(validarUrl("https://example.com/" + "a".repeat(3000)), null);
});

test("lo que sale siempre es http(s) bien formado (sin espacios)", () => {
  const r = validarUrl("https://example.com/ a b&c=d");
  assert.ok(r.startsWith("https://example.com/"));
  assert.ok(!r.includes(" "));
});
