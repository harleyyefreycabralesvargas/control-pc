// Cifrado de la sesión (ver PROTOCOLO.md): AES-256-GCM con la llave del QR, AAD = sn | dirección,
// y número de secuencia que siempre sube en cada sentido (un mensaje repetido o viejo se rechaza).
"use strict";
const crypto = require("crypto");

const DIR_CELULAR = 1; // celular → PC
const DIR_PC = 2; // PC → celular

class Sesion {
  /** @param {Buffer} llave 32 bytes  @param {Buffer} sn nonce de sesión, 16 bytes */
  constructor(llave, sn, soy = "pc") {
    if (llave.length !== 32) throw new Error("llave inválida");
    this.llave = llave;
    this.sn = sn;
    this.dirEnvio = soy === "pc" ? DIR_PC : DIR_CELULAR;
    this.dirRecibo = soy === "pc" ? DIR_CELULAR : DIR_PC;
    this.sigEnvio = 1;
    this.ultimoRecibido = 0;
  }

  aad(dir) {
    return Buffer.concat([this.sn, Buffer.from([dir])]);
  }

  cifrar(obj) {
    const iv = crypto.randomBytes(12);
    const c = crypto.createCipheriv("aes-256-gcm", this.llave, iv);
    c.setAAD(this.aad(this.dirEnvio));
    const claro = Buffer.from(JSON.stringify({ ...obj, s: this.sigEnvio++ }), "utf8");
    const cif = Buffer.concat([c.update(claro), c.final()]);
    return Buffer.concat([iv, cif, c.getAuthTag()]).toString("base64");
  }

  /** Devuelve el objeto o lanza si no es auténtico, es de otra sesión o es repetido. */
  descifrar(texto) {
    const b = Buffer.from(String(texto), "base64");
    if (b.length < 12 + 16 + 2) throw new Error("mensaje corto");
    const iv = b.subarray(0, 12);
    const tag = b.subarray(b.length - 16);
    const cif = b.subarray(12, b.length - 16);
    const d = crypto.createDecipheriv("aes-256-gcm", this.llave, iv);
    d.setAAD(this.aad(this.dirRecibo));
    d.setAuthTag(tag);
    const claro = Buffer.concat([d.update(cif), d.final()]);
    const obj = JSON.parse(claro.toString("utf8"));
    if (!Number.isSafeInteger(obj.s) || obj.s <= this.ultimoRecibido) throw new Error("secuencia inválida");
    this.ultimoRecibido = obj.s;
    return obj;
  }
}

module.exports = { Sesion };
