// Compatibilidad Kotlin <-> Node del cifrado (PROTOCOLO.md).
//   node vectores.js generar            -> imprime un mensaje PC->celular cifrado por agente/cripto.js
//   node vectores.js verificar <base64> -> descifra como PC un mensaje celular->PC hecho por Kotlin
// Llave y sn fijos de prueba (los mismos que CriptoTest.kt).
"use strict";
const { Sesion } = require("../../agente/cripto.js");

const llave = Buffer.from(Array.from({ length: 32 }, (_, i) => i));
const sn = Buffer.from(Array.from({ length: 16 }, (_, i) => 100 + i));

const modo = process.argv[2];
if (modo === "generar") {
  const pc = new Sesion(llave, sn, "pc");
  console.log(pc.cifrar({ e: "bienvenido", cn: "AAAAAAAAAAAAAAAAAAAAAA==", nombre: "PRUEBA-ñ-€", version: "1.0.0" }));
  console.log(pc.cifrar({ e: "clip", t: "hola ñandú" }));
} else if (modo === "verificar") {
  const pc = new Sesion(llave, sn, "pc");
  const obj = pc.descifrar(process.argv[3]);
  console.log(JSON.stringify(obj));
  if (obj.c !== "texto" || obj.t !== "Ñandú €" || obj.s !== 1) {
    console.error("NO COINCIDE");
    process.exit(1);
  }
  console.log("OK");
} else {
  console.error("uso: node vectores.js generar | verificar <base64>");
  process.exit(2);
}
