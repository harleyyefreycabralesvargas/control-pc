// Ver la pantalla (PROTOCOLO.md "Ver la pantalla v1.1" y "Ahorro de energía v1.4"): bucle de cuadros con control de flujo.
//  - Respeta los fps pedidos MIENTRAS HAYA ACTIVIDAD.
//  - Adaptativo: si los cuadros salen idénticos, baja solo la frecuencia de captura: tras ~1 s sin cambios pasa a 2 fps y tras ~10 s a
//    1 fps. Vuelve a los fps pedidos al instante cuando llega entrada del celular (actividad()), cuando aparece un cuadro distinto o
//    cuando se mueve el cursor (eso último lo vigila el helper mientras espera, sin capturar).
//  - Nunca más de MAX_SIN_ACK cuadros sin pantalla_ack: si el celular va lento se espera ANTES de capturar,
//    así el cuadro que se manda es siempre el más reciente (no se acumulan viejos).
//  - Si la imagen no cambió, el helper responde igual:true y no se manda nada (salvo un cuadro de refresco cada ~2 s, cada ~10 s si lleva
//    mucho rato quieta).
//  - Si la captura falla de verdad (con el servicio, bloqueo y UAC sí se capturan) manda pantalla_error una vez y reintenta cada 1 s.
// `captura` es el objeto de lib/captura.js (o uno falso en las pruebas); `enviar(conn, obj)` devuelve false si no pudo.
// `ahora`, `setTimeout` y `clearTimeout` se pueden inyectar (reloj falso en las pruebas).
"use strict";

const MAX_SIN_ACK = 2;
const REFRESCO_MS = 2000;
const REFRESCO_QUIETO_MS = 10000;
const REINTENTO_ERROR_MS = 1000;
const MAX_BYTES_JPEG = 500 * 1024; // el JSON cifrado en base64 (≈ ×1,78) debe caber en el maxPayload de 1 MB

// Escalones del backoff de fps según el tiempo sin cambios.
const QUIETO_LENTO_MS = 1000;
const QUIETO_MUY_LENTO_MS = 10000;
const FPS_LENTO = 2;
const FPS_MUY_LENTO = 1;

const MSG_BLOQUEADA = "No se pudo capturar la pantalla del PC."; // con el servicio (SYSTEM) ya no aplica a bloqueo/UAC: solo si la captura falla de verdad

/** fps que se usan según cuánto lleva la pantalla sin cambios (ms) y los fps pedidos. */
function fpsSegunQuietud(quietoMs, fpsPedidos) {
  if (quietoMs >= QUIETO_MUY_LENTO_MS) return Math.min(fpsPedidos, FPS_MUY_LENTO);
  if (quietoMs >= QUIETO_LENTO_MS) return Math.min(fpsPedidos, FPS_LENTO);
  return fpsPedidos;
}

function crearPantalla({ captura, log, enviar, ahora = Date.now, setTimeout: st = setTimeout, clearTimeout: ct = clearTimeout }) {
  let actual = null;

  const dormir = (s, ms) => new Promise((resolve) => {
    const t = st(() => { s.despertar = null; resolve(); }, ms);
    s.despertar = () => { ct(t); s.despertar = null; resolve(); };
  });
  const despertar = (s) => { if (s.despertar) s.despertar(); };

  async function ciclo(s) {
    while (s.vivo) {
      if (s.n - s.ack >= MAX_SIN_ACK) { await dormir(s, 100); continue; } // el celular va lento: se espera
      const t0 = ahora();
      const quieto = t0 - s.ultimaActividad;
      const fpsEf = fpsSegunQuietud(quieto, s.fps);
      s.lento = fpsEf < s.fps;
      const periodo = 1000 / fpsEf;
      if (!s.lento) { // activo: se respeta el ritmo pedido durmiendo aquí
        const espera = s.ultimoInicio + periodo - t0;
        if (espera > 1) { await dormir(s, espera); continue; }
      }
      s.ultimoInicio = t0;
      const refresco = quieto >= QUIETO_MUY_LENTO_MS ? REFRESCO_QUIETO_MS : REFRESCO_MS;
      const forzar = t0 - s.ultimoEnvio >= refresco;
      let r;
      try {
        r = await captura.cuadro({
          ancho: s.ancho, calidad: s.calidad, maxb: MAX_BYTES_JPEG, forzar,
          // en modo lento el helper espera (sin gastar) a que cambie algo; en modo activo responde ya
          espera: s.lento && !forzar ? Math.round(periodo) : 0,
        });
      } catch (e) {
        if (!s.vivo) break;
        if (!s.errorAvisado) {
          s.errorAvisado = true;
          log.aviso(`Captura de pantalla falló: ${String(e && e.message).slice(0, 160)}`);
          enviar(s.conn, { e: "pantalla_error", t: MSG_BLOQUEADA });
        }
        await dormir(s, REINTENTO_ERROR_MS);
        continue;
      }
      if (!s.vivo) break;
      s.errorAvisado = false;
      if (r.igual) {
        // Un helper que no sabe esperar responde al instante: se completa aquí el periodo para no girar en caliente.
        const falta = s.ultimoInicio + periodo - ahora();
        if (s.lento && falta > 5 && s.vivo) await dormir(s, falta);
        continue; // sin cambios: no se manda
      }
      // "nuevo" lo dice el helper nuevo (false = salió solo por ser un refresco); sin él, un cuadro no forzado es un cambio real.
      const cambio = r.nuevo !== undefined ? !!r.nuevo : !forzar;
      if (cambio) s.ultimaActividad = ahora();
      s.n++;
      if (enviar(s.conn, { e: "cuadro", n: s.n, w: r.w, h: r.h, b: r.b })) {
        s.ultimoEnvio = ahora();
      } else {
        s.n--; // conexión saturada o cerrada: no se cuenta
        await dormir(s, 50);
      }
    }
  }

  function finalizar(s, dejarHelper = false) {
    if (!s.vivo) return;
    s.vivo = false;
    despertar(s);
    if (actual === s) { actual = null; if (!dejarHelper) { try { captura.detener(); } catch {} } }
    log.info("Pantalla: fin");
  }

  return {
    /** Empieza (o reinicia) el envío de cuadros para `conn`. Devuelve el tamaño real del escritorio. */
    async iniciar(conn, params) {
      if (actual) finalizar(actual, true); // se reutiliza el helper ya arrancado
      let tam;
      try { tam = await captura.tam(); } catch (e) { try { captura.detener(); } catch {} throw e; }
      const s = {
        conn, ancho: params.ancho, calidad: params.calidad, fps: params.fps,
        n: 0, ack: 0, ultimoInicio: 0, ultimoEnvio: 0, vivo: true, errorAvisado: false, despertar: null,
        ultimaActividad: ahora(), lento: false,
      };
      actual = s;
      log.info(`Pantalla: inicio (${s.ancho} px, calidad ${s.calidad}, ${s.fps} fps)`);
      ciclo(s).catch((e) => { log.error(`Bucle de pantalla: ${e && e.message}`); finalizar(s); });
      return { ancho: tam.ancho, alto: tam.alto };
    },
    /** Cambia calidad/tamaño/fps sin cortar (solo los campos presentes). */
    configurar(conn, params) {
      if (!actual || actual.conn !== conn) throw new Error("La pantalla no está activa");
      if (params.ancho !== undefined) actual.ancho = params.ancho;
      if (params.calidad !== undefined) actual.calidad = params.calidad;
      if (params.fps !== undefined) actual.fps = params.fps;
      actual.ultimoEnvio = 0; // el siguiente cuadro sale aunque no haya cambiado (cambió el tamaño/calidad)
      actual.ultimaActividad = ahora();
      despertar(actual);
    },
    /**
     * Llegó entrada del celular (mouse, botón, rueda, tecla, texto, pegar, multimedia): la pantalla va a cambiar, así que se vuelve
     * a los fps pedidos YA (y se corta la espera del helper). Es muy barata: se llama con cada movimiento del mouse.
     */
    actividad(conn) {
      const s = actual;
      if (!s || (conn !== undefined && s.conn !== conn)) return;
      s.ultimaActividad = ahora();
      if (s.lento) {
        s.lento = false;
        despertar(s);
        if (typeof captura.despertar === "function") { try { captura.despertar(); } catch {} }
      }
    },
    ack(conn, n) {
      const s = actual;
      if (!s || s.conn !== conn) return;
      if (n > s.n) n = s.n; // un ack de un cuadro que no mandé no cuenta
      if (n > s.ack) { s.ack = n; despertar(s); }
    },
    /** Termina la pantalla de `conn` (o la que haya si no se indica). */
    fin(conn) {
      if (actual && (conn === undefined || actual.conn === conn)) finalizar(actual);
    },
    activa: (conn) => !!actual && actual.conn === conn,
    MSG_BLOQUEADA,
  };
}

module.exports = {
  crearPantalla, fpsSegunQuietud, MAX_SIN_ACK, REFRESCO_MS, REFRESCO_QUIETO_MS, MAX_BYTES_JPEG, MSG_BLOQUEADA,
  QUIETO_LENTO_MS, QUIETO_MUY_LENTO_MS, FPS_LENTO, FPS_MUY_LENTO,
};
