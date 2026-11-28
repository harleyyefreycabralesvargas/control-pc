// Empareja un celular: dibuja el QR (con la llave) en ESTA consola. Se ejecuta con permisos de administrador
// (EMPAREJAR-CELULAR.bat lo eleva): la llave vive en C:\ProgramData\HCControl\config.json, que solo leen SYSTEM y Administradores.
//   node emparejar.js           muestra el QR del config actual
//   node emparejar.js --enlace  ademas del QR imprime el enlace hccontrol:// (para pegarlo a mano en la app si no se puede escanear)
//   node emparejar.js --nuevo   genera una llave nueva (el celular anterior deja de funcionar: el servicio, que vigila el
//                               config, corta su sesión con 4002 en un par de segundos) y muestra el QR
"use strict";
const fs = require("fs");
const path = require("path");
const QRCode = require("qrcode");
const { cargarConfig, carpetaPorDefecto } = require("./lib/config");
const { ipsLocales } = require("./lib/red");

/** Texto del QR (ver PROTOCOLO.md "Emparejamiento"). */
function textoQr(cfg, ips) {
  const j = { v: 1, id: cfg.id, n: cfg.nombre, k: cfg.llave, p: cfg.puerto, ips };
  return "hccontrol://emparejar?d=" + Buffer.from(JSON.stringify(j), "utf8").toString("base64url");
}

/**
 * Lógica testeable: `salida(texto)` recibe lo que se muestra (nunca la llave en claro: solo va dentro del QR).
 * Devuelve el código de salida del proceso.
 */
async function emparejar({ dir = carpetaPorDefecto(), nuevo = false, enlace = false, proteger = true, salida = (t) => console.log(t), ips = ipsLocales() } = {}) {
  const ruta = path.join(dir, "config.json");
  if (!fs.existsSync(ruta)) {
    salida(`HC Control no está instalado (no existe ${ruta}).\nEjecuta primero INSTALAR-HC-CONTROL.bat.`);
    return 1;
  }
  let api;
  try {
    api = cargarConfig({ dir, proteger });
  } catch (e) {
    if (e && (e.code === "EACCES" || e.code === "EPERM")) {
      salida("No tengo permiso para leer la configuración. Ejecuta EMPAREJAR-CELULAR.bat (pide permiso de administrador).");
    } else {
      salida("No se pudo leer la configuración: " + (e && e.message));
    }
    return 1;
  }
  if (nuevo) {
    api.regenerarLlave();
    salida("Llave nueva generada: el celular anterior ya no queda emparejado (el servicio le corta la sesión en unos segundos).\n");
  }
  const cfg = api.cfg;
  const qr = await QRCode.toString(textoQr(cfg, ips), { type: "terminal", small: true, errorCorrectionLevel: "M" });
  salida(`PC: ${cfg.nombre}   Puerto: ${cfg.puerto}`);
  salida(`IPs: ${ips.length ? ips.join(", ") : "(sin red)"}\n`);
  salida(qr);
  if (enlace) salida("Enlace (equivale al QR, contiene la llave: no lo compartas):\n" + textoQr(cfg, ips) + "\n");
  salida("En el celular: abre HC Control > Agregar PC > escanear este QR.");
  salida("Si el QR se ve deformado, agranda la ventana o usa Windows Terminal.");
  return 0;
}

if (require.main === module) {
  emparejar({ nuevo: process.argv.includes("--nuevo"), enlace: process.argv.includes("--enlace") })
    .then((c) => process.exit(c))
    .catch((e) => { console.error("Error: " + (e && e.message)); process.exit(1); });
}

module.exports = { emparejar, textoQr };
