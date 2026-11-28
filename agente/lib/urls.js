// Validación de URLs para el comando "abrir": solo http: y https:, sin credenciales embebidas.
"use strict";

/** Devuelve la URL normalizada (href) o null si no es aceptable. */
function validarUrl(entrada) {
  if (typeof entrada !== "string") return null;
  const t = entrada.trim();
  if (t.length === 0 || t.length > 2048) return null;
  if (/[\u0000-\u001f\u007f]/.test(t)) return null;
  let u;
  try {
    u = new URL(t);
  } catch {
    return null;
  }
  if (u.protocol !== "http:" && u.protocol !== "https:") return null;
  if (!u.hostname) return null;
  if (u.username || u.password) return null;
  return u.href;
}

module.exports = { validarUrl };
