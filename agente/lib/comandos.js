// Comandos del celular → acciones en el PC. Todo se valida aquí; nada del celular llega a un shell:
// solo operaciones fijas del helper, `shutdown.exe` con argumentos fijos y las acciones definidas a mano en config.json.
// El agente corre como SYSTEM: lo que abre programas (abrir, acciones, bloquear) va por sistema.ejecutarUsuario (como el usuario).
"use strict";
const { validarUrl } = require("./urls");
const { crearHistorial } = require("./portapapeles");

const MAX_TEXTO = 20000; // caracteres por comando "texto"
const MAX_CLIP_SET = 900 * 1024;
const MAX_CLIP_GET = 500 * 1024;

const ACCIONES_ENERGIA = ["apagar", "reiniciar", "suspender", "hibernar", "bloquear", "cerrar_sesion", "pantalla_off", "cancelar"];
const BOTONES = ["izq", "der", "medio"];
const ACCIONES_BOTON = ["click", "doble", "abajo", "arriba"];
const TECLAS = new Set([
  ..."abcdefghijklmnopqrstuvwxyz0123456789",
  "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9", "f10", "f11", "f12",
  "enter", "esc", "tab", "backspace", "suprimir", "espacio", "arriba", "abajo", "izquierda", "derecha",
  "inicio", "fin", "repag", "avpag", "imprpant", "menu", "win", "insertar",
]);
const MODS = ["ctrl", "alt", "shift", "win"];
const MEDIA = ["play", "siguiente", "anterior", "stop"];

class ErrorUsuario extends Error {}
const falla = (m) => { throw new ErrorUsuario(m); };

function entero(v, min, max, nombre) {
  if (typeof v !== "number" || !Number.isFinite(v)) falla(`${nombre} inválido`);
  const n = Math.round(v);
  if (n < min || n > max) falla(`${nombre} fuera de rango`);
  return n;
}

const PANTALLA_CAMPOS = [["ancho", 480, 1920, 1280], ["calidad", 20, 90, 60], ["fps", 1, 20, 10]];

/** Valida ancho/calidad/fps de pantalla_ini (completo: faltantes = valor por defecto) o pantalla_cfg (solo los presentes). */
function parametrosPantalla(msg, completo) {
  const p = {};
  for (const [k, min, max, def] of PANTALLA_CAMPOS) {
    if (msg[k] === undefined) { if (completo) p[k] = def; }
    else p[k] = entero(msg[k], min, max, k);
  }
  return p;
}

function fraccion(v, nombre) {
  if (typeof v !== "number" || !Number.isFinite(v) || v < -0.01 || v > 1.01) falla(`${nombre} inválido`);
  return Math.max(0, Math.min(1, v));
}

const MAX_PIN = 128;
/** La clave de desbloqueo: texto de 1 a 128 caracteres sin controles (C0, DEL ni C1). */
function validarPin(p) {
  return typeof p === "string" && p.length >= 1 && p.length <= MAX_PIN && !/[\u0000-\u001f\u007f-\u009f]/.test(p);
}

const MODOS_ESTADO = ["completo", "ligero", "nada"];

function crearComandos({ sistema, config, log, descargasDir, receptorDe, pantalla, entregar = null, historial = crearHistorial(), pausaPegarMs = 150, estadoCfg = () => {} }) {
  /** Ejecuta `cmd` con retardo corto para que la respuesta llegue al celular antes de apagar/suspender. */
  function diferir(fn) {
    setTimeout(() => { Promise.resolve().then(fn).catch((e) => log.error(`Acción de energía falló: ${e.message}`)); }, 250);
  }

  const energia = {
    async apagar(msg) {
      const seg = msg.seg === undefined ? 0 : entero(msg.seg, 0, 86400, "seg");
      diferir(() => sistema.ejecutar("shutdown.exe", ["/s", "/t", String(seg)]));
    },
    async reiniciar(msg) {
      const seg = msg.seg === undefined ? 0 : entero(msg.seg, 0, 86400, "seg");
      diferir(() => sistema.ejecutar("shutdown.exe", ["/r", "/t", String(seg)]));
    },
    async cancelar() {
      const r = await sistema.ejecutar("shutdown.exe", ["/a"]);
      if (r.codigo !== 0) falla("No hay ningún apagado programado");
    },
    // WTSLogoffSession sobre la sesión del usuario (shutdown /l como SYSTEM cerraría la sesión equivocada).
    async cerrar_sesion() {
      const d = await sistema.llamar("escritorio");
      if (d.escritorio === "sin_sesion") falla("Primero inicia sesión en el PC");
      diferir(() => sistema.llamar("cerrar_sesion"));
    },
    async suspender() { await sistema.llamar("suspender"); },
    async hibernar() { await sistema.llamar("hibernar"); },
    // LockWorkStation con el token del usuario (un proceso SYSTEM no siempre puede bloquear la sesión interactiva).
    async bloquear() { await sistema.ejecutarUsuario("rundll32.exe", ["user32.dll,LockWorkStation"], { timeout: 10000 }); },
    async pantalla_off() { await sistema.llamar("pantalla_off"); },
  };

  const handlers = {
    async energia(msg) {
      if (!ACCIONES_ENERGIA.includes(msg.a)) falla("Acción de energía inválida");
      log.info(`Energía: ${msg.a}`);
      await energia[msg.a](msg);
      return {};
    },

    /** Cuánto "estado" necesita la app según su pestaña: completo (Inicio), ligero (solo escritorio) o nada. Ver PROTOCOLO.md v1.4. */
    async estado_cfg(msg, conn) {
      if (!MODOS_ESTADO.includes(msg.modo)) falla("Modo de estado inválido");
      estadoCfg(conn, msg.modo);
      return {};
    },

    async boton(msg) {
      if (!BOTONES.includes(msg.b)) falla("Botón inválido");
      if (!ACCIONES_BOTON.includes(msg.a)) falla("Acción de botón inválida");
      await sistema.llamar("boton", { b: msg.b, a: msg.a });
      return {};
    },

    async rueda(msg) {
      // Se pasa tal cual en unidades WHEEL_DELTA (120 = una muesca); + arriba/derecha.
      const y = msg.y === undefined ? 0 : entero(msg.y, -12000, 12000, "y");
      const x = msg.x === undefined ? 0 : entero(msg.x, -12000, 12000, "x");
      if (x === 0 && y === 0) return {};
      await sistema.llamar("rueda", { x, y });
      return {};
    },

    async texto(msg) {
      if (typeof msg.t !== "string") falla("Texto inválido");
      if (msg.t.length > MAX_TEXTO) falla("Texto demasiado largo");
      if (msg.t.length) await sistema.llamar("texto", { t: msg.t }); // el contenido nunca se registra en el log
      return {};
    },

    async tecla(msg) {
      const k = typeof msg.k === "string" ? msg.k.toLowerCase() : "";
      if (!TECLAS.has(k)) falla("Tecla desconocida");
      const mods = msg.mods === undefined ? [] : msg.mods;
      if (!Array.isArray(mods) || mods.length > 4 || mods.some((m) => !MODS.includes(m))) falla("Modificadores inválidos");
      await sistema.llamar("tecla", { k, mods });
      return {};
    },

    async media(msg) {
      if (!MEDIA.includes(msg.k)) falla("Tecla multimedia inválida");
      await sistema.llamar("media", { k: msg.k });
      return {};
    },

    async volumen(msg) {
      const args = {};
      if (msg.n !== undefined) args.n = entero(msg.n, 0, 100, "n");
      else if (msg.delta !== undefined) args.delta = entero(msg.delta, -100, 100, "delta");
      if (msg.mute !== undefined) {
        if (typeof msg.mute !== "boolean") falla("mute inválido");
        args.mute = msg.mute; // true = alterna (ver PROTOCOLO.md)
      }
      return await sistema.llamar("volumen", args);
    },

    async brillo(msg) {
      const n = entero(msg.n, 0, 100, "n");
      try {
        return await sistema.llamar("brillo", { n });
      } catch (e) {
        falla("Este equipo no permite cambiar el brillo");
      }
    },

    async desbloquear(msg) {
      const pin = msg.pin;
      if (!validarPin(pin)) falla("Clave inválida");
      const d = await sistema.llamar("escritorio");
      if (d.escritorio !== "bloqueo" && d.escritorio !== "sin_sesion") falla("El PC no está bloqueado");
      log.info("Desbloquear solicitado"); // la clave NUNCA se registra, ni siquiera su largo
      await sistema.llamar("desbloquear", { pin });
      return {};
    },

    async m_abs(msg) {
      sistema.moverAbs(fraccion(msg.x, "x"), fraccion(msg.y, "y"));
      return {};
    },

    async pantalla_ini(msg, conn) {
      const p = parametrosPantalla(msg, true);
      try { return await pantalla.iniciar(conn, p); }
      catch (e) { falla("No se pudo capturar la pantalla del PC"); }
    },
    async pantalla_cfg(msg, conn) {
      const p = parametrosPantalla(msg, false);
      try { pantalla.configurar(conn, p); } catch (e) { falla("La pantalla no está activa"); }
      return {};
    },
    async pantalla_ack(msg, conn) {
      pantalla.ack(conn, entero(msg.n, 0, 2147483647, "n"));
      return {};
    },
    async pantalla_fin(msg, conn) { pantalla.fin(conn); return {}; },

    async clip_get() {
      const d = await sistema.llamar("clip_get");
      let t = typeof d.t === "string" ? d.t : "";
      if (t.length > MAX_CLIP_GET) t = t.slice(0, MAX_CLIP_GET);
      return { t };
    },

    async clip_set(msg) {
      if (typeof msg.t !== "string" || msg.t.length > MAX_CLIP_SET) falla("Texto inválido o demasiado largo");
      const d = await sistema.llamar("clip_set", { t: msg.t });
      if (typeof d.seq === "number") handlers._alClipSet(d.seq);
      return {};
    },

    // ---- Historial del portapapeles (v1.3). Nada de esto registra el contenido en el log. ----
    async clip_historial() { return { lista: historial.lista(), ahora: Date.now() }; }, // ahora: para que el celular calcule "hace 5 min" sin depender de su reloj

    async clip_item(msg) {
      const it = historial.obtener(entero(msg.id, 1, 2147483647, "id"));
      if (!it) falla("Ese elemento ya no está en el historial");
      return { t: it.t };
    },

    /** Pone el texto en el portapapeles del PC y pulsa Ctrl+V, con una pausa para que la app destino vea el texto nuevo. */
    async clip_pegar(msg) {
      let texto, id = null;
      if (msg.id !== undefined) {
        const it = historial.obtener(entero(msg.id, 1, 2147483647, "id"));
        if (!it) falla("Ese elemento ya no está en el historial");
        texto = it.t; id = it.id;
      } else if (typeof msg.t === "string" && msg.t.length > 0 && msg.t.length <= MAX_CLIP_SET) {
        texto = msg.t;
      } else falla("Texto inválido o demasiado largo");
      // Nunca se pega sobre la pantalla de bloqueo / inicio de sesión / UAC: ahí el texto acabaría en un campo de claves.
      const esc = await sistema.llamar("escritorio");
      if (esc.escritorio !== "normal") falla("Primero desbloquea el PC");
      const d = await sistema.llamar("clip_set", { t: texto });
      if (typeof d.seq === "number") handlers._alClipSet(d.seq);
      if (id !== null) historial.usar(id);
      await new Promise((r) => setTimeout(r, pausaPegarMs));
      await sistema.llamar("tecla", { k: "v", mods: ["ctrl"] });
      return {};
    },

    async clip_borrar(msg) {
      const n = historial.borrar(msg.id === undefined ? undefined : entero(msg.id, 1, 2147483647, "id"));
      return { n };
    },

    async abrir(msg) {
      const url = validarUrl(msg.url);
      if (!url) falla("Solo se pueden abrir direcciones http:// o https://");
      // rundll32 abre la URL con el navegador predeterminado; sin shell y COMO EL USUARIO (nunca como SYSTEM).
      await sistema.ejecutarUsuario("rundll32.exe", ["url.dll,FileProtocolHandler", url], { timeout: 15000 });
      return {};
    },

    async archivo_ini(msg, conn) {
      const r = receptorDe(conn).ini({ id: msg.id, nombre: msg.nombre, tam: msg.tam });
      log.info(`Recibiendo archivo (${msg.tam} bytes)`);
      return { nombre: r.nombre };
    },
    async archivo_parte(msg, conn) { return receptorDe(conn).parte({ id: msg.id, i: msg.i, b: msg.b }); },
    async archivo_fin(msg, conn) {
      const r = receptorDe(conn).fin({ id: msg.id });
      log.info(`Archivo recibido (${r.tam} bytes)`);
      // Servicio: el helper lo mueve a Descargas\HC Control del usuario con sesión, creándolo como él.
      const ruta = entregar ? await entregar(r.ruta) : r.ruta;
      return { ruta };
    },

    async acciones() {
      return { lista: config.acciones().map((a) => ({ id: a.id, nombre: a.nombre })) };
    },

    async accion(msg) {
      const a = config.acciones().find((x) => x.id === msg.id);
      if (!a) falla("Acción desconocida");
      log.info(`Ejecutando acción "${a.id}"`);
      const r = await sistema.ejecutarUsuario(a.cmd, a.args, { timeout: 30000 }); // como el usuario, nunca SYSTEM
      if (r.codigo !== 0) falla(`La acción terminó con error (código ${r.codigo})`);
      return { codigo: 0 };
    },

    _alClipSet() {}, // lo reemplaza el servidor para no devolver como evento lo que el propio celular puso
  };

  const publicos = new Set(Object.keys(handlers).filter((k) => !k.startsWith("_")));

  return {
    handlers,
    existe: (c) => typeof c === "string" && publicos.has(c),
    ejecutar: (msg, conn) => handlers[msg.c](msg, conn),
    ErrorUsuario,
  };
}

module.exports = { crearComandos, ErrorUsuario, parametrosPantalla, validarPin, MODOS_ESTADO };
