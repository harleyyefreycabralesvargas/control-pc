package com.arley.control.net

import kotlin.math.min

/** Cómo se maneja el PC con el dedo sobre la imagen de la pantalla. */
enum class ModoPantalla { DIRECTO, TOUCHPAD }

/** Parámetros que se piden al agente (pantalla_ini / pantalla_cfg). */
data class NivelPantalla(val ancho: Int, val calidad: Int, val fps: Int)

enum class Calidad(val etiqueta: String, val fijo: NivelPantalla?) {
    AUTO("Auto", null),
    ALTA("Alta", NivelPantalla(1920, 70, 12)),
    AHORRO("Ahorro", NivelPantalla(800, 40, 6)),
}

/**
 * Nivel que se pide al PC. Fijo si el usuario eligió Alta/Ahorro; en Auto: Ahorro con datos móviles o con el
 * Ahorro de batería del celular activado (menos radio y menos decodificación), y si no, el que decide [AutoCalidad].
 */
fun nivelPara(calidad: Calidad, enDatos: Boolean, ahorroBateria: Boolean, auto: NivelPantalla): NivelPantalla =
    calidad.fijo ?: if (enDatos || ahorroBateria) Calidad.AHORRO.fijo!! else auto

/**
 * Zoom y desplazamiento de la imagen. Se aplica respecto al CENTRO del contenedor (igual que graphicsLayer):
 * punto en pantalla = centro + zoom * (punto a zoom 1 − centro) + (tx, ty).
 */
data class Encuadre(val zoom: Float = 1f, val tx: Float = 0f, val ty: Float = 0f)

/** Rectángulo (px) que ocupa la imagen a zoom 1 dentro del contenedor: se ajusta manteniendo proporción, con barras. */
data class RectImagen(val izq: Float, val arr: Float, val ancho: Float, val alto: Float)

/** Matemática de coordenadas toque → fracción de la pantalla del PC (0..1), con zoom, desplazamiento y barras negras. */
object MapaPantalla {
    const val ZOOM_MIN = 1f
    const val ZOOM_MAX = 5f

    fun rectBase(cw: Float, ch: Float, iw: Float, ih: Float): RectImagen {
        if (cw <= 0f || ch <= 0f || iw <= 0f || ih <= 0f) return RectImagen(0f, 0f, 0f, 0f)
        val s = min(cw / iw, ch / ih)
        val w = iw * s
        val h = ih * s
        return RectImagen((cw - w) / 2f, (ch - h) / 2f, w, h)
    }

    /**
     * Posición del toque (px del contenedor) → fracción (x, y) del monitor del PC.
     * Si cae fuera de la imagen (barras negras): `null`, o el borde más cercano si [recortar].
     */
    fun aFraccion(px: Float, py: Float, cw: Float, ch: Float, iw: Float, ih: Float, enc: Encuadre, recortar: Boolean): Pair<Float, Float>? {
        val r = rectBase(cw, ch, iw, ih)
        if (r.ancho <= 0f || r.alto <= 0f) return null
        val z = enc.zoom.coerceAtLeast(ZOOM_MIN)
        val cx = cw / 2f
        val cy = ch / 2f
        val qx = cx + (px - enc.tx - cx) / z
        val qy = cy + (py - enc.ty - cy) / z
        val fx = (qx - r.izq) / r.ancho
        val fy = (qy - r.arr) / r.alto
        if (!recortar && (fx < 0f || fx > 1f || fy < 0f || fy > 1f)) return null
        return fx.coerceIn(0f, 1f) to fy.coerceIn(0f, 1f)
    }

    /** Inversa de [aFraccion]: dónde se ve en el contenedor el punto (fx, fy) del PC. */
    fun aPantalla(fx: Float, fy: Float, cw: Float, ch: Float, iw: Float, ih: Float, enc: Encuadre): Pair<Float, Float> {
        val r = rectBase(cw, ch, iw, ih)
        val qx = r.izq + fx * r.ancho
        val qy = r.arr + fy * r.alto
        val cx = cw / 2f
        val cy = ch / 2f
        return (cx + enc.zoom * (qx - cx) + enc.tx) to (cy + enc.zoom * (qy - cy) + enc.ty)
    }

    /** Impide que se vea fuera de la imagen: con zoom, los bordes de la imagen no pasan de los del contenedor. */
    fun limitar(enc: Encuadre, cw: Float, ch: Float, iw: Float, ih: Float): Encuadre {
        val z = enc.zoom.coerceIn(ZOOM_MIN, ZOOM_MAX)
        val r = rectBase(cw, ch, iw, ih)
        val mx = maxOf(0f, (r.ancho * z - cw) / 2f)
        val my = maxOf(0f, (r.alto * z - ch) / 2f)
        return Encuadre(z, enc.tx.coerceIn(-mx, mx), enc.ty.coerceIn(-my, my))
    }

    /** Cambia el zoom dejando quieto el punto (fx, fy) del contenedor (el centro del pellizco). */
    fun zoomEn(enc: Encuadre, nuevoZoom: Float, fx: Float, fy: Float, cw: Float, ch: Float, iw: Float, ih: Float): Encuadre {
        val z = enc.zoom
        val z2 = nuevoZoom.coerceIn(ZOOM_MIN, ZOOM_MAX)
        val cx = cw / 2f
        val cy = ch / 2f
        val k = z2 / z
        val tx = fx - cx - k * (fx - cx - enc.tx)
        val ty = fy - cy - k * (fy - cy - enc.ty)
        return limitar(Encuadre(z2, tx, ty), cw, ch, iw, ih)
    }

    fun desplazar(enc: Encuadre, dx: Float, dy: Float, cw: Float, ch: Float, iw: Float, ih: Float): Encuadre =
        limitar(enc.copy(tx = enc.tx + dx, ty = enc.ty + dy), cw, ch, iw, ih)
}

/**
 * Calidad automática con histéresis. Cada ~1 s recibe la latencia (ida y vuelta de un `pantalla_ack`, que incluye
 * la cola de cuadros en la red) y el tiempo de decodificar+dibujar en el celular.
 *  - Lento 2 muestras seguidas (o 1 muy lenta ×2) → baja un nivel y no sube en 15 s.
 *  - Holgado 8 muestras seguidas (y pasado el bloqueo) → sube un nivel.
 *  - En medio no se toca nada: así no oscila.
 */
class AutoCalidad(private val niveles: List<NivelPantalla> = NIVELES, inicial: Int = INICIAL) {
    var indice = inicial.coerceIn(0, niveles.lastIndex)
        private set
    val nivel: NivelPantalla get() = niveles[indice]

    private var lentos = 0
    private var holgados = 0
    private var bloqueoSubirHasta = Long.MIN_VALUE

    /** Devuelve el nivel nuevo si cambió, o null. */
    fun muestra(latenciaMs: Float, procesoMs: Float, ahoraMs: Long): NivelPantalla? {
        val intervalo = 1000f / nivel.fps
        val grave = latenciaMs > LAT_GRAVE
        val lento = latenciaMs > LAT_LENTA || procesoMs > intervalo * 0.8f
        val holgado = latenciaMs < LAT_HOLGADA && procesoMs < intervalo * 0.4f
        when {
            lento -> { lentos += if (grave) 2 else 1; holgados = 0 }
            holgado -> { holgados++; lentos = 0 }
            else -> { lentos = 0; holgados = 0 }
        }
        if (lentos >= 2) {
            lentos = 0
            if (indice > 0) {
                indice--
                holgados = 0
                bloqueoSubirHasta = ahoraMs + BLOQUEO_MS
                return nivel
            }
        }
        if (holgados >= HOLGADAS_PARA_SUBIR && indice < niveles.lastIndex && ahoraMs >= bloqueoSubirHasta) {
            holgados = 0
            indice++
            return nivel
        }
        return null
    }

    companion object {
        const val LAT_LENTA = 220f
        const val LAT_GRAVE = 600f
        const val LAT_HOLGADA = 80f
        const val HOLGADAS_PARA_SUBIR = 8
        const val BLOQUEO_MS = 15_000L
        const val INICIAL = 3
        val NIVELES = listOf(
            NivelPantalla(640, 35, 6),
            NivelPantalla(800, 40, 8),
            NivelPantalla(960, 50, 10),
            NivelPantalla(1280, 60, 12),
            NivelPantalla(1600, 65, 15),
            NivelPantalla(1920, 70, 15),
        )
    }
}

/** Cuadro recibido del PC (el JPEG sigue en base64: se decodifica fuera del hilo del WebSocket). */
class CuadroPc(val n: Int, val w: Int, val h: Int, val b64: String, val recibidoMs: Long)
