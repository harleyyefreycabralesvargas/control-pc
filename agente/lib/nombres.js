// Limpieza de nombres de archivo recibidos del celular (nada de rutas, "..", ni caracteres inválidos de Windows).
"use strict";
const fs = require("fs");
const path = require("path");

const RESERVADOS = /^(con|prn|aux|nul|com[1-9]|lpt[1-9])$/i;

/** Devuelve un nombre de archivo seguro (solo el nombre, sin carpetas). Nunca vacío. */
function limpiarNombre(entrada) {
  let n = String(entrada == null ? "" : entrada);
  n = n.normalize("NFC");
  // Quedarse solo con lo que hay tras la última / o \ (descarta cualquier ruta).
  n = n.split(/[\\/]/).pop();
  // Caracteres inválidos en Windows y de control.
  n = n.replace(/[<>:"|?*\u0000-\u001f\u007f]/g, "_");
  // Sin puntos/espacios al final (Windows los elimina) ni espacios al inicio.
  n = n.replace(/^\s+/, "").replace(/[. ]+$/, "");
  // Sin ".." ni nombres hechos solo de puntos.
  if (/^\.+$/.test(n)) n = "";
  n = n.replace(/\.{2,}/g, ".");
  if (n.length > 150) {
    const ext = path.extname(n).slice(0, 20);
    n = n.slice(0, 150 - ext.length) + ext;
  }
  const base = n.replace(/\.[^.]*$/, "");
  if (RESERVADOS.test(base)) n = "_" + n;
  if (!n) n = "archivo";
  return n;
}

/** Si `nombre` ya existe en `dir` (o su .parcial), prueba "nombre (2).ext", "nombre (3).ext"… */
function nombreLibre(dir, nombre) {
  const ext = path.extname(nombre);
  const base = nombre.slice(0, nombre.length - ext.length);
  const existe = (n) => fs.existsSync(path.join(dir, n)) || fs.existsSync(path.join(dir, n + ".parcial"));
  let candidato = nombre;
  for (let i = 2; existe(candidato); i++) {
    candidato = `${base} (${i})${ext}`;
    if (i > 10000) throw new Error("demasiados archivos con el mismo nombre");
  }
  return candidato;
}

module.exports = { limpiarNombre, nombreLibre };
