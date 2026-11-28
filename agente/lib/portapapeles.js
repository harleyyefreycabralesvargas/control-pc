// Historial del portapapeles del PC (PROTOCOLO.md, "Historial del portapapeles (v1.3)").
// Vive SOLO en memoria (nunca en disco): los últimos `max` textos copiados, más reciente primero. Un texto repetido sube al
// principio en vez de duplicarse. Lo que pase de `maxBytes` (UTF-8) o esté vacío no entra. El contenido nunca va al log.
"use strict";

const MAX_ITEMS = 50;
const MAX_BYTES = 100 * 1024;
const VISTA = 300; // caracteres de la vista previa en clip_historial

/** Corta a `n` unidades UTF-16 sin partir un par sustituto (emoji). */
function recortar(t, n) {
  if (t.length <= n) return t;
  let fin = n;
  const c = t.charCodeAt(fin - 1);
  if (c >= 0xd800 && c <= 0xdbff) fin--; // era la mitad alta de un par
  return t.slice(0, fin);
}

function crearHistorial({ max = MAX_ITEMS, maxBytes = MAX_BYTES, ahora = Date.now } = {}) {
  let items = []; // {id, t, ts}; el más reciente primero
  let siguiente = 1;

  const buscar = (id) => items.findIndex((x) => x.id === id);

  return {
    /** Agrega (o sube al principio si ya estaba). Devuelve el elemento, o null si no es válido (no texto, vacío, demasiado grande). */
    agregar(t) {
      if (typeof t !== "string" || t.trim().length === 0) return null;
      if (Buffer.byteLength(t, "utf8") > maxBytes) return null;
      const i = items.findIndex((x) => x.t === t);
      let it;
      if (i >= 0) { it = items.splice(i, 1)[0]; it.ts = ahora(); }
      else it = { id: siguiente++, t, ts: ahora() };
      items.unshift(it);
      if (items.length > max) items.length = max;
      return it;
    },
    /** [{id, t (vista previa ≤ 300), largo, ts}], más reciente primero. */
    lista() {
      return items.map((x) => ({ id: x.id, t: recortar(x.t, VISTA), largo: x.t.length, ts: x.ts }));
    },
    obtener(id) { const i = buscar(id); return i >= 0 ? items[i] : null; },
    /** Como obtener(), pero lo sube al principio (se acaba de usar). */
    usar(id) {
      const i = buscar(id);
      if (i < 0) return null;
      const it = items.splice(i, 1)[0];
      it.ts = ahora();
      items.unshift(it);
      return it;
    },
    /** Sin id borra todo. Devuelve cuántos borró. */
    borrar(id) {
      if (id === undefined) { const n = items.length; items = []; return n; }
      const i = buscar(id);
      if (i < 0) return 0;
      items.splice(i, 1);
      return 1;
    },
    get tam() { return items.length; },
  };
}

module.exports = { crearHistorial, MAX_ITEMS, MAX_BYTES, VISTA };
