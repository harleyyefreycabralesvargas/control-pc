// Configuración: config.json con id, nombre, llave, puerto, acciones.
// Vive en C:\ProgramData\HCControl (HCCONTROL_DIR lo pone el servicio), con permisos solo para SYSTEM y Administradores:
// un programa normal del usuario no puede leer la llave. (Versiones <= 1.1 lo guardaban en %APPDATA%\HCControl.)
"use strict";
const fs = require("fs");
const os = require("os");
const path = require("path");
const crypto = require("crypto");
const { execFileSync } = require("child_process");

function carpetaProgramData() {
  return path.join(process.env.ProgramData || "C:\\ProgramData", "HCControl");
}
function carpetaLegada() {
  return path.join(process.env.APPDATA || path.join(os.homedir(), "AppData", "Roaming"), "HCControl");
}

/**
 * HCCONTROL_DIR si está; si no, ProgramData\HCControl. Excepción de transición: si todavía no se instaló el servicio
 * (no hay config en ProgramData) pero sí hay uno viejo en %APPDATA%, se sigue usando ese para no perder el emparejamiento.
 */
function carpetaPorDefecto() {
  if (process.env.HCCONTROL_DIR) return process.env.HCCONTROL_DIR;
  const nueva = carpetaProgramData();
  const legada = carpetaLegada();
  if (!fs.existsSync(path.join(nueva, "config.json")) && fs.existsSync(path.join(legada, "config.json"))) return legada;
  return nueva;
}

function nueva(puerto) {
  return {
    id: crypto.randomBytes(6).toString("hex"),
    nombre: os.hostname(),
    llave: crypto.randomBytes(32).toString("base64"),
    puerto: puerto || 8765,
    acciones: [],
  };
}

/** Deja el archivo legible solo por SYSTEM y Administradores (en Windows con icacls; sin herencia). Falla si no se pudo. */
function protegerArchivo(ruta) {
  try { fs.chmodSync(ruta, 0o600); } catch {}
  if (process.platform === "win32") {
    execFileSync("icacls.exe", [ruta, "/inheritance:r", "/grant:r", "*S-1-5-18:F", "*S-1-5-32-544:F"], {
      windowsHide: true, timeout: 15000, stdio: "ignore",
    });
  }
}

function guardar(ruta, cfg, { proteger = true } = {}) {
  fs.mkdirSync(path.dirname(ruta), { recursive: true });
  const tmp = ruta + ".tmp";
  fs.writeFileSync(tmp, JSON.stringify(cfg, null, 2), { mode: 0o600 });
  try {
    if (proteger) protegerArchivo(tmp); // antes de renombrar: la llave nunca queda ni un instante con permisos amplios
    fs.renameSync(tmp, ruta);
  } catch (e) {
    try { fs.unlinkSync(tmp); } catch {}
    throw e;
  }
}

/** Acepta solo acciones bien formadas: {id, nombre, cmd, args[]} con textos. */
function limpiarAcciones(lista) {
  if (!Array.isArray(lista)) return [];
  const r = [];
  for (const a of lista) {
    if (!a || typeof a.id !== "string" || typeof a.cmd !== "string" || !a.id || !a.cmd) continue;
    const args = Array.isArray(a.args) ? a.args.filter((x) => typeof x === "string") : [];
    r.push({ id: a.id, nombre: typeof a.nombre === "string" && a.nombre ? a.nombre : a.id, cmd: a.cmd, args });
  }
  return r;
}

/** Lee y parsea el config. null si no existe o no es JSON; un error de permisos SÍ se propaga (nunca se "repara" encima). */
function leer(ruta) {
  let texto;
  try { texto = fs.readFileSync(ruta, "utf8"); }
  catch (e) { if (e.code === "ENOENT") return null; throw e; }
  try { return JSON.parse(texto); } catch { return null; }
}

/** Carga el config (lo crea si no existe) y devuelve { cfg, ruta, dir, guardar-ish, regenerarLlave(), recargar() }. */
function cargarConfig({ dir = carpetaPorDefecto(), puerto, proteger = true } = {}) {
  const ruta = path.join(dir, "config.json");
  let cfg = leer(ruta);
  let cambio = false;
  if (!cfg || typeof cfg !== "object") {
    cfg = nueva(puerto);
    cambio = true;
  }
  const base = nueva(puerto);
  if (!/^[0-9a-f]{12}$/.test(cfg.id || "")) { cfg.id = base.id; cambio = true; }
  if (typeof cfg.nombre !== "string" || !cfg.nombre) { cfg.nombre = base.nombre; cambio = true; }
  if (typeof cfg.llave !== "string" || Buffer.from(cfg.llave, "base64").length !== 32) { cfg.llave = base.llave; cambio = true; }
  if (!Number.isInteger(cfg.puerto) || cfg.puerto < 0 || cfg.puerto > 65535) { cfg.puerto = base.puerto; cambio = true; }
  if (!Array.isArray(cfg.acciones)) { cfg.acciones = []; cambio = true; }
  if (cambio) guardar(ruta, cfg, { proteger });
  const api = {
    cfg,
    ruta,
    dir,
    acciones: () => limpiarAcciones(cfg.acciones),
    llaveBuf: () => Buffer.from(cfg.llave, "base64"),
    regenerarLlave() {
      cfg.llave = crypto.randomBytes(32).toString("base64");
      guardar(ruta, cfg, { proteger });
    },
    /**
     * Vuelve a leer el archivo (lo cambió otro proceso, p. ej. emparejar.js --nuevo). Actualiza `cfg` en sitio y devuelve
     * { llaveCambio } o null si el archivo no se pudo leer / no es válido (se conserva lo que había).
     */
    recargar() {
      let n;
      try { n = leer(ruta); } catch { return null; }
      if (!n || typeof n !== "object") return null;
      if (!/^[0-9a-f]{12}$/.test(n.id || "") || typeof n.llave !== "string" || Buffer.from(n.llave, "base64").length !== 32) return null;
      const llaveCambio = n.llave !== cfg.llave;
      cfg.id = n.id;
      cfg.llave = n.llave;
      if (typeof n.nombre === "string" && n.nombre) cfg.nombre = n.nombre;
      if (Array.isArray(n.acciones)) cfg.acciones = n.acciones;
      return { llaveCambio };
    },
  };
  return api;
}

module.exports = { cargarConfig, carpetaPorDefecto, carpetaProgramData, limpiarAcciones };
