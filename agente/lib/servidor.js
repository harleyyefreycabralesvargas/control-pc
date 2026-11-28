// Servidor del agente: WebSocket (/ws, protocolo cifrado) + UDP de descubrimiento. NO sirve ninguna página web:
// emparejar se hace con emparejar.js (consola de administrador), porque cualquier proceso local podía leer la llave por HTTP.
// crearAgente() acepta opciones para pruebas: dir (config/log), puerto, puertoUdp (null = sin UDP),
// sistema (objeto falso con la interfaz de sistema.js), descargas, intervalos, vigilarConfigMs, proteger,
// modoServicio (fuerza el modo servicio) y recibidos (carpeta de recepción del modo servicio).
"use strict";
const http = require("http");
const dgram = require("dgram");
const fs = require("fs");
const os = require("os");
const path = require("path");
const crypto = require("crypto");
const { WebSocketServer } = require("ws");

const { Sesion } = require("../cripto");
const { cargarConfig, carpetaPorDefecto } = require("./config");
const { crearLog } = require("./log");
const { crearSistema } = require("./sistema");
const { crearCaptura } = require("./captura");
const { crearPantalla } = require("./pantalla");
const { crearComandos } = require("./comandos");
const { crearMedidor } = require("./estado");
const { Receptor } = require("./archivos");
const { crearHistorial } = require("./portapapeles");
const { ipsLocales } = require("./red");
const { modoServicio: esModoServicio, ecoNode } = require("./helpers");
const VERSION = require("../package.json").version;

const MAX_CLIP_EVENTO = 100 * 1024;
const MAX_PENDIENTES = 400; // comandos en cola por conexión antes de cortar (anti-inundación)
const MAX_SIN_AUTENTICAR = 8;
const RAPIDOS = new Set(["pantalla_ack"]); // m_abs va en la cola: debe respetar el orden con los botones (arrastrar)
// Entrada del celular: la pantalla va a cambiar, así que la captura vuelve a los fps pedidos al instante (lib/pantalla.js).
const ENTRADAS = new Set(["m", "m_abs", "boton", "rueda", "tecla", "texto", "clip_pegar", "media"]);
const SIN_CELULAR_ECO_MS = 10000; // sin celular durante este tiempo -> modo eficiencia (no se alterna por una desconexión breve)

/** Texto de error seguro para el celular: nada de rutas ni códigos internos. */
function textoError(e) {
  if (e && e.code && typeof e.code === "string") return "Error del sistema (" + e.code + ")";
  const m = e && e.message ? String(e.message) : "Error";
  return m.slice(0, 200);
}

async function crearAgente(opts = {}) {
  const dir = opts.dir || carpetaPorDefecto();
  const log = crearLog(dir, { consola: !!opts.consola });
  const cfgApi = cargarConfig({
    dir,
    puerto: opts.puerto || Number(process.env.HCCONTROL_PUERTO) || undefined,
    proteger: opts.proteger !== false,
  });
  const cfg = cfgApi.cfg;
  const puertoDeseado =
    opts.puerto !== undefined ? opts.puerto : process.env.HCCONTROL_PUERTO ? Number(process.env.HCCONTROL_PUERTO) : cfg.puerto;
  const puertoUdpDeseado =
    opts.puertoUdp !== undefined ? opts.puertoUdp : process.env.HCCONTROL_UDP ? Number(process.env.HCCONTROL_UDP) : 8766;
  const intervaloConfig = opts.vigilarConfigMs || 5000;
  // Archivos recibidos. Servicio (SYSTEM): se reciben en una carpeta protegida (ProgramData\HCControl\recibidos) y el helper los
  // entrega a "Descargas\HC Control" del usuario con sesión SUPLANTÁNDOLO (dueño correcto y sin riesgo de enlaces plantados).
  // Sin servicio (pruebas/desarrollo) o con carpeta fija: se escribe directo ahí.
  const modoServicio = opts.modoServicio !== undefined ? !!opts.modoServicio : esModoServicio();
  const descargasFijas = opts.descargas || process.env.HCCONTROL_DESCARGAS || null;
  const entregaPorHelper = modoServicio && !descargasFijas;
  const descargas = descargasFijas ||
    (entregaPorHelper
      ? opts.recibidos || path.join(process.env.ProgramData || "C:\\ProgramData", "HCControl", "recibidos")
      : path.join(os.homedir(), "Downloads", "HC Control"));
  const intervaloEstado = opts.intervaloEstadoMs || 2000;
  const intervaloEstadoLigero = opts.intervaloEstadoLigeroMs || 5000;
  const intervaloClip = opts.intervaloClipMs || 1000;

  let puertoReal = 0;
  let activo = null; // conexión autenticada actual
  let sinAutenticar = 0;
  let sistema = null;
  let sistemaPropio = false;
  let comandos = null;
  let pantalla = null;
  let captura = null;
  let capturaPropia = false;
  let medidor = null;
  let cerrando = false;
  let timerConfig = null;

  // ---------------- HTTP ----------------
  // Solo existe para el upgrade a WebSocket en /ws: cualquier petición HTTP normal recibe 404 (no hay /emparejar ni /qr.png).
  const server = http.createServer((req, res) => {
    res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" });
    res.end("No encontrado");
  });

  // ---------------- WebSocket ----------------
  const wss = new WebSocketServer({ noServer: true, maxPayload: 1024 * 1024 });

  server.on("upgrade", (req, socket, head) => {
    let ruta = "";
    try { ruta = new URL(req.url, "http://localhost").pathname; } catch {}
    if (ruta !== "/ws" || sinAutenticar >= MAX_SIN_AUTENTICAR) { socket.destroy(); return; }
    wss.handleUpgrade(req, socket, head, (ws) => wss.emit("connection", ws, req));
  });

  function enviar(conn, obj) {
    if (conn.ws.readyState !== 1) return false;
    if (conn.ws.bufferedAmount > 4 * 1024 * 1024) return false;
    conn.ws.send(conn.sesion.cifrar(obj));
    return true;
  }

  function cerrarConn(conn, codigo, motivo) {
    try { conn.ws.close(codigo, motivo); } catch {}
    // Por si el otro lado no completa el cierre.
    setTimeout(() => { try { conn.ws.terminate(); } catch {} }, 2000).unref();
  }

  const receptorDe = (conn) => (conn.receptor = conn.receptor || new Receptor(descargas));

  /** Servicio: mueve el archivo recibido a Descargas\HC Control del usuario (como él). Devuelve la ruta final. */
  async function entregar(ruta) {
    try {
      const d = await sistema.llamar("entregar", { origen: ruta, nombre: path.basename(ruta) }, { timeout: 30 * 60 * 1000 });
      return d.ruta;
    } catch (e) {
      try { fs.unlinkSync(ruta); } catch {}
      throw e;
    }
  }

  async function procesar(conn, msg) {
    const conR = msg.r !== undefined && (typeof msg.r === "number" || (typeof msg.r === "string" && msg.r.length <= 64));
    try {
      const d = await comandos.ejecutar(msg, conn);
      if (conR) enviar(conn, { r: msg.r, ok: true, d: d || {} });
    } catch (e) {
      log.aviso(`Comando "${msg.c}" falló: ${textoError(e)}`);
      if (conR) enviar(conn, { r: msg.r, ok: false, error: textoError(e) });
    }
  }

  function alMensaje(conn, data, esBinario) {
    if (esBinario) return cerrarConn(conn, 1003, "Solo texto");
    let msg;
    try {
      msg = conn.sesion.descifrar(data.toString("utf8"));
    } catch {
      // No descifra (sin cifrar, otra llave, repetido…): se cierra sin responder nada.
      return cerrarConn(conn, 1008, "Mensaje no válido");
    }
    if (!msg || typeof msg !== "object" || typeof msg.c !== "string") return cerrarConn(conn, 1008, "Mensaje no válido");
    conn.ultimo = Date.now();

    if (!conn.auth) {
      const cn = typeof msg.cn === "string" ? msg.cn : "";
      if (msg.c !== "auth" || Buffer.from(cn, "base64").length !== 16) return cerrarConn(conn, 1008, "Autenticación inválida");
      conn.auth = true;
      sinAutenticar--;
      conn.contado = false;
      clearTimeout(conn.timerAuth);
      conn.disp = String(msg.disp || "celular").replace(/[\u0000-\u001f\u007f]/g, "").slice(0, 40) || "celular";
      // Un solo celular a la vez: el anterior se cierra.
      if (activo && activo !== conn) cerrarConn(activo, 4001, "Otro celular se conectó");
      activo = conn;
      log.info(`Celular conectado: ${conn.disp}`);
      aplicarEco(false); // con celular: a toda velocidad
      iniciarBucles(conn);
      conn.cadena = conn.cadena.then(async () => {
        let pantalla = { ancho: 0, alto: 0 };
        try { const p = await sistema.llamar("pantalla"); pantalla = { ancho: p.ancho, alto: p.alto }; } catch {}
        enviar(conn, { e: "bienvenido", cn, nombre: cfg.nombre, version: VERSION, pantalla, ips: ipsLocales() });
      });
      return;
    }

    if (pantalla && ENTRADAS.has(msg.c)) pantalla.actividad(conn); // antes de encolar: tiene que ser instantáneo

    switch (msg.c) {
      case "ping": return;
      case "auth": return;
      case "m": {
        const dx = Number(msg.x), dy = Number(msg.y);
        if (Number.isFinite(dx) && Number.isFinite(dy)) sistema.mover(dx, dy);
        return;
      }
    }
    if (RAPIDOS.has(msg.c)) { // no espera en la cola: es frecuente y no depende del orden del resto
      procesar(conn, msg);
      return;
    }
    if (!comandos.existe(msg.c)) {
      if (msg.r !== undefined && (typeof msg.r === "number" || typeof msg.r === "string")) enviar(conn, { r: msg.r, ok: false, error: "Comando desconocido" });
      return;
    }
    if (++conn.pendientes > MAX_PENDIENTES) return cerrarConn(conn, 1008, "Demasiados comandos");
    // Los comandos se atienden en orden (importa para las partes de archivo).
    conn.cadena = conn.cadena.then(() => procesar(conn, msg)).finally(() => { conn.pendientes--; });
  }

  wss.on("connection", (ws) => {
    const sn = crypto.randomBytes(16);
    const conn = {
      ws, sesion: new Sesion(cfgApi.llaveBuf(), sn, "pc"), auth: false, disp: "", receptor: null,
      cadena: Promise.resolve(), pendientes: 0, ultimo: Date.now(), timerAuth: null, timerVivo: null, contado: true,
    };
    sinAutenticar++;
    ws.send(JSON.stringify({ hola: 1, id: cfg.id, sn: sn.toString("base64") }));
    conn.timerAuth = setTimeout(() => { if (!conn.auth) cerrarConn(conn, 1008, "Sin autenticar"); }, 5000);
    conn.timerVivo = setInterval(() => {
      if (Date.now() - conn.ultimo > 30000) { log.info("Conexión sin actividad: se cierra"); cerrarConn(conn, 1001, "Sin actividad"); }
    }, 5000);
    ws.on("message", (data, esBinario) => {
      try { alMensaje(conn, data, esBinario); } catch (e) { log.error(`Error en mensaje: ${e.message}`); cerrarConn(conn, 1011, "Error"); }
    });
    ws.on("error", () => {});
    ws.on("close", () => {
      clearTimeout(conn.timerAuth);
      clearInterval(conn.timerVivo);
      if (!conn.auth) sinAutenticar--;
      if (conn.receptor) conn.receptor.abortar(); // sin parciales huérfanos
      if (pantalla) pantalla.fin(conn);
      if (activo === conn) {
        activo = null;
        detenerBucles();
        log.info(`Celular desconectado: ${conn.disp}`);
        programarEco();
      }
    });
  });

  // ---------------- Eventos periódicos (solo con alguien conectado) ----------------
  // El "estado" depende de lo que la app esté mostrando (comando estado_cfg, PROTOCOLO.md v1.4):
  //   completo (por defecto, también para apps viejas): todo, cada 2 s · ligero: solo `escritorio`, cada 5 s · nada: no se manda.
  let timerEstado = null, estadoEnCurso = false, modoEstado = "completo";

  async function tickEstado(conn) {
    if (activo !== conn || estadoEnCurso || modoEstado === "nada") return;
    estadoEnCurso = true;
    const modo = modoEstado;
    try {
      const e = modo === "ligero" ? await medidor.leerLigero() : await medidor.leer();
      if (e && activo === conn && modoEstado === modo) enviar(conn, { e: "estado", ...e });
    } catch (err) {
      log.aviso(`No se pudo leer el estado: ${err.message}`);
    } finally { estadoEnCurso = false; }
  }

  function programarEstado(conn) {
    clearInterval(timerEstado);
    timerEstado = null;
    if (modoEstado === "nada") return;
    timerEstado = setInterval(() => tickEstado(conn), modoEstado === "ligero" ? intervaloEstadoLigero : intervaloEstado);
  }

  function cambiarModoEstado(conn, modo) {
    if (activo !== conn || modo === modoEstado) return;
    modoEstado = modo;
    if (modo === "completo") medidor.reiniciar();
    programarEstado(conn);
    if (modo !== "nada") tickEstado(conn); // la pestaña que se abre ve datos ya, sin esperar al siguiente tic
  }

  function iniciarBucles(conn) {
    detenerBucles();
    modoEstado = "completo";
    medidor.reiniciar();
    programarEstado(conn);
  }
  function detenerBucles() {
    clearInterval(timerEstado);
    timerEstado = null;
    estadoEnCurso = false;
  }

  // ---------------- Modo eficiencia (EcoQoS de Windows 11) ----------------
  // Sin celular: Node y el helper de control en EcoQoS (menos frecuencia, núcleos eficientes). Con celular: se quita al instante.
  // Node no puede llamar a SetProcessInformation solo, así que lo pide a hc-lanzar.exe (lib/helpers.js). opts.eco(on) sustituye todo (pruebas).
  let ecoActual = null, timerEco = null;
  function aplicarEco(on) {
    clearTimeout(timerEco);
    timerEco = null;
    if (ecoActual === on) return;
    ecoActual = on;
    try {
      if (opts.eco) opts.eco(on);
      else { ecoNode(on); if (sistema && typeof sistema.setEco === "function") sistema.setEco(on); }
    } catch (e) { log.aviso(`Modo eficiencia: ${e.message}`); }
  }
  function programarEco() {
    clearTimeout(timerEco);
    timerEco = setTimeout(() => { timerEco = null; if (!activo) aplicarEco(true); }, opts.ecoRetardoMs !== undefined ? opts.ecoRetardoMs : SIN_CELULAR_ECO_MS);
    timerEco.unref();
  }

  // ---------------- Portapapeles del PC (siempre, haya celular conectado o no) ----------------
  // El helper avisa cuando el portapapeles cambió y ya filtró lo que no debe guardarse (formatos de exclusión de los gestores de
  // claves, escritorio de bloqueo...). Cada texto nuevo entra al historial en memoria y, si hay celular, sale como evento "clip".
  // El contenido nunca se registra en el log.
  const historial = crearHistorial();
  let clipSeq = null, clipEnCurso = false, timerClip = null;
  const seqPropios = new Set(); // cambios hechos por nosotros (clip_set / clip_pegar): no son "copiados en el PC"

  /** Un texto nuevo copiado en el PC (ya filtrado por el helper): historial en memoria y, si hay celular, evento `clip`. */
  function procesarClip(d) {
    if (cerrando || seqPropios.delete(d.seq)) return;
    if (typeof d.t === "string" && d.t.length && Buffer.byteLength(d.t, "utf8") <= MAX_CLIP_EVENTO) {
      historial.agregar(d.t);
      if (activo) enviar(activo, { e: "clip", t: d.t });
    }
  }

  // Modo antiguo (helper sin `clip_escuchar`, o sistema falso sin eventos): sondeo cada ~1 s.
  async function sondearClip() {
    if (clipEnCurso || cerrando || !sistema) return;
    clipEnCurso = true;
    try {
      const d = await sistema.llamar("clip_poll", { seq: clipSeq === null ? -1 : clipSeq });
      const primera = clipSeq === null;
      const cambio = d.seq !== clipSeq;
      clipSeq = d.seq;
      if (primera || !cambio) return;
      procesarClip(d);
    } catch {
      // el helper puede estar reiniciándose; se reintenta en el siguiente ciclo
    } finally { clipEnCurso = false; }
  }

  // ---------------- Arranque ----------------
  await new Promise((resolve, reject) => {
    server.once("error", reject);
    server.listen(puertoDeseado, "0.0.0.0", () => { server.off("error", reject); resolve(); });
  }).catch((e) => {
    if (e.code === "EADDRINUSE") {
      log.error(`El puerto ${puertoDeseado} ya está ocupado: probablemente ya hay otro agente de HC Control corriendo. Esta copia se cierra.`);
    } else {
      log.error(`No se pudo abrir el puerto ${puertoDeseado}: ${e.message}`);
    }
    throw e;
  });
  puertoReal = server.address().port;
  server.on("error", (e) => log.error(`Error del servidor: ${e.message}`));

  if (opts.sistema) {
    sistema = opts.sistema;
  } else {
    sistema = crearSistema({ log });
    sistemaPropio = true;
  }
  if (opts.captura) {
    captura = opts.captura;
  } else {
    captura = crearCaptura({ log }); // el helper de captura solo se arranca con el primer pantalla_ini
    capturaPropia = true;
  }
  pantalla = crearPantalla({ captura, log, enviar });
  comandos = crearComandos({
    sistema, config: cfgApi, log, receptorDe, pantalla, entregar: entregaPorHelper ? entregar : null, historial,
    pausaPegarMs: opts.pausaPegarMs, estadoCfg: cambiarModoEstado,
  });
  comandos.handlers._alClipSet = (seq) => { if (seqPropios.size > 20) seqPropios.clear(); seqPropios.add(seq); };
  const arrancarSondeoClip = () => { if (!timerClip && !cerrando) { timerClip = setInterval(sondearClip, intervaloClip); timerClip.unref(); } };
  if (typeof sistema.suscribir === "function" && typeof sistema.alListo === "function") {
    // Por eventos: el helper avisa con WM_CLIPBOARDUPDATE; en reposo no se despierta nada. Si el helper no lo soporta, sondeo.
    sistema.suscribir("clip", procesarClip);
    sistema.alListo(async () => {
      try {
        await sistema.llamar("clip_escuchar");
        clearInterval(timerClip); timerClip = null;
        log.info("Portapapeles: por eventos");
      } catch (e) {
        log.aviso(`Portapapeles por eventos no disponible (${textoError(e)}): se sondea cada ${intervaloClip} ms`);
        arrancarSondeoClip();
      }
    });
  } else arrancarSondeoClip();
  medidor = crearMedidor(sistema, opts.discoRuta ? { discoRuta: opts.discoRuta } : {});
  aplicarEco(true); // arranca sin celular

  // UDP de descubrimiento: "HCC?<id>" -> "HCC!<id>:<puerto>"; sin el id correcto no responde nada.
  let udp = null;
  let puertoUdpReal = null;
  if (puertoUdpDeseado !== null && puertoUdpDeseado !== undefined) {
    udp = dgram.createSocket({ type: "udp4", reuseAddr: false });
    udp.on("error", (e) => {
      log.aviso(`UDP de descubrimiento no disponible: ${e.message}`);
      try { udp.close(); } catch {}
      udp = null;
    });
    udp.on("message", (buf, rinfo) => {
      if (buf.length > 64) return;
      if (buf.toString("utf8").trim() !== "HCC?" + cfg.id) return;
      udp.send(Buffer.from(`HCC!${cfg.id}:${puertoReal}`), rinfo.port, rinfo.address);
    });
    await new Promise((resolve) => {
      udp.once("error", resolve);
      udp.bind(puertoUdpDeseado, "0.0.0.0", () => { puertoUdpReal = udp ? udp.address().port : null; resolve(); });
    });
  }

  if (entregaPorHelper) { // restos de recepciones cortadas por un reinicio
    try { for (const n of fs.readdirSync(descargas)) fs.rmSync(path.join(descargas, n), { force: true, recursive: true }); } catch {}
  }

  // Si otro proceso cambia el config (emparejar.js --nuevo regenera la llave): se vuelve a leer y, si la llave cambió,
  // se corta la sesión activa con 4002. El archivo solo lo pueden escribir SYSTEM y Administradores.
  let firmaConfig = "";
  const firma = () => { try { const st = fs.statSync(cfgApi.ruta); return st.mtimeMs + ":" + st.size; } catch { return ""; } };
  firmaConfig = firma();
  timerConfig = setInterval(() => {
    const f = firma();
    if (f === firmaConfig) return;
    firmaConfig = f;
    const r = cfgApi.recargar();
    if (r && r.llaveCambio) {
      log.info("La llave cambió (emparejar de nuevo): se cierran las conexiones");
      for (const c of wss.clients) { try { c.close(4002, "Llave regenerada"); } catch {} }
    }
  }, intervaloConfig);
  timerConfig.unref();

  log.info(`Agente "${cfg.nombre}" (id ${cfg.id}) escuchando en el puerto ${puertoReal}${puertoUdpReal ? ` (UDP ${puertoUdpReal})` : ""}`);

  async function cerrar() {
    if (cerrando) return;
    cerrando = true;
    clearInterval(timerConfig);
    clearInterval(timerClip);
    clearTimeout(timerEco);
    detenerBucles();
    if (pantalla) pantalla.fin();
    if (capturaPropia) captura.cerrar();
    if (sistemaPropio) sistema.cerrar();
    for (const c of wss.clients) { try { c.terminate(); } catch {} }
    wss.close();
    await new Promise((r) => { server.close(() => r()); server.closeAllConnections?.(); });
    if (udp) { try { udp.close(); } catch {} }
    log.info("Agente detenido");
  }

  return {
    puerto: puertoReal,
    puertoUdp: puertoUdpReal,
    config: cfgApi,
    log,
    conectado: () => !!activo,
    cerrar,
  };
}

module.exports = { crearAgente, textoError };
