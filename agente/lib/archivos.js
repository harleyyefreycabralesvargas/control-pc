// Recepción de archivos del celular: un solo archivo a la vez, a un .parcial que se renombra al terminar.
"use strict";
const fs = require("fs");
const path = require("path");
const { limpiarNombre, nombreLibre } = require("./nombres");

const MAX_TAM = 2 * 1024 * 1024 * 1024; // 2 GB
const MAX_PARTE = 256 * 1024; // 256 KB por parte

class Receptor {
  constructor(carpeta) {
    this.carpeta = carpeta;
    this.actual = null; // {id, tam, recibido, siguiente, fd, parcial, final}
  }

  get enCurso() { return this.actual !== null; }

  ini({ id, nombre, tam }) {
    if (this.actual) throw new Error("Ya hay un archivo en curso");
    if (typeof id !== "string" || !/^[A-Za-z0-9_.-]{1,64}$/.test(id)) throw new Error("id de archivo inválido");
    if (!Number.isSafeInteger(tam) || tam < 0 || tam > MAX_TAM) throw new Error("Tamaño de archivo inválido (máx. 2 GB)");
    fs.mkdirSync(this.carpeta, { recursive: true });
    let libre = Infinity;
    try {
      const st = fs.statfsSync(this.carpeta);
      libre = st.bavail * st.bsize;
    } catch {}
    if (libre < tam + 50 * 1024 * 1024) throw new Error("No hay espacio suficiente en el disco");
    const final = nombreLibre(this.carpeta, limpiarNombre(nombre));
    const parcial = path.join(this.carpeta, final + ".parcial");
    const fd = fs.openSync(parcial, "wx"); // 'wx': nunca pisa nada existente
    this.actual = { id, tam, recibido: 0, siguiente: null, fd, parcial, final: path.join(this.carpeta, final) };
    return { nombre: final };
  }

  parte({ id, i, b }) {
    const a = this.actual;
    if (!a || a.id !== id) throw new Error("No hay un archivo en curso con ese id");
    try {
      if (!Number.isSafeInteger(i) || i < 0) throw new Error("Número de parte inválido");
      // La numeración puede empezar en 0 o en 1; desde ahí debe ser consecutiva.
      if (a.siguiente === null) {
        if (i !== 0 && i !== 1) throw new Error("La primera parte debe ser la 0 o la 1");
      } else if (i !== a.siguiente) {
        throw new Error("Parte fuera de orden");
      }
      if (typeof b !== "string" || b.length > Math.ceil(MAX_PARTE / 3) * 4 + 8) throw new Error("Parte demasiado grande");
      const datos = Buffer.from(b, "base64");
      if (datos.length > MAX_PARTE) throw new Error("Parte demasiado grande");
      if (a.recibido + datos.length > a.tam) throw new Error("Se recibió más de lo anunciado");
      fs.writeSync(a.fd, datos, 0, datos.length);
      a.recibido += datos.length;
      a.siguiente = i + 1;
    } catch (e) {
      this.abortar();
      throw e;
    }
    return { recibido: a.recibido };
  }

  fin({ id }) {
    const a = this.actual;
    if (!a || a.id !== id) throw new Error("No hay un archivo en curso con ese id");
    try {
      if (a.recibido !== a.tam) throw new Error("El archivo está incompleto");
      fs.fsyncSync(a.fd);
      fs.closeSync(a.fd);
      a.fd = null;
      let destino = a.final;
      if (fs.existsSync(destino)) {
        destino = path.join(this.carpeta, nombreLibre(this.carpeta, path.basename(destino)));
      }
      fs.renameSync(a.parcial, destino);
      this.actual = null;
      return { ruta: destino, tam: a.tam };
    } catch (e) {
      this.abortar();
      throw e;
    }
  }

  /** Cierra y borra el parcial (conexión cortada o error). */
  abortar() {
    const a = this.actual;
    if (!a) return;
    this.actual = null;
    try { if (a.fd !== null) fs.closeSync(a.fd); } catch {}
    try { fs.unlinkSync(a.parcial); } catch {}
  }
}

module.exports = { Receptor, MAX_TAM, MAX_PARTE };
