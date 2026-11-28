package com.arley.control.net

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Junta los movimientos del dedo y deja salir uno cada [intervaloMs] (~8 ms), sumando dx/dy pendientes.
 * Guarda el resto decimal para no perder movimientos lentos.
 */
class AcumuladorMouse(private val intervaloMs: Long = 8) {
    private var px = 0f
    private var py = 0f
    private var ultimoEnvio = Long.MIN_VALUE / 2

    @Synchronized
    fun agregar(dx: Float, dy: Float) {
        px += dx
        py += dy
    }

    @Synchronized
    fun hayPendiente() = abs(px) >= 1f || abs(py) >= 1f

    /** Devuelve (dx, dy) enteros listos para enviar, o null si es muy pronto o no hay nada. */
    @Synchronized
    fun sacar(ahoraMs: Long): Pair<Int, Int>? {
        if (ahoraMs - ultimoEnvio < intervaloMs) return null
        val ix = px.toInt()
        val iy = py.toInt()
        if (ix == 0 && iy == 0) return null
        px -= ix
        py -= iy
        ultimoEnvio = ahoraMs
        return ix to iy
    }

    @Synchronized
    fun limpiar() {
        px = 0f
        py = 0f
    }
}

/** Diferencia entre dos textos: cuántos caracteres borrar del final de [antes] y qué escribir (para el teclado). */
object Diferencia {
    fun calcular(antes: String, despues: String): Pair<Int, String> {
        var p = 0
        val max = minOf(antes.length, despues.length)
        while (p < max && antes[p] == despues[p]) p++
        // no partir un par sustituto (emoji)
        if (p > 0 && p < antes.length + 1 && Character.isHighSurrogate(antes[p - 1])) p--
        val borrar = antes.substring(p).codePointCount(0, antes.length - p)
        return borrar to despues.substring(p)
    }
}

/** Aceleración tipo touchpad de portátil: más rápido el dedo, más lejos va el cursor. */
object Aceleracion {
    /** Píxeles de pantalla del PC por cada dp que se mueve el dedo, con el dedo lento y sensibilidad 1. */
    const val BASE = 2f
    /** Velocidad del dedo (dp/ms) a la que se llega a la ganancia máxima. */
    private const val V_REF = 1.2f
    private const val EXTRA_MAX = 1.8f

    fun ganancia(velocidadPxMs: Float, sensibilidad: Float): Float {
        val t = min(velocidadPxMs / V_REF, 1f).coerceAtLeast(0f)
        return BASE * sensibilidad * (1f + EXTRA_MAX * t * t)
    }

    /** Convierte el desplazamiento del dedo (dp) en el del cursor (px del PC), dado el tiempo transcurrido (ms). */
    fun aplicar(dx: Float, dy: Float, dtMs: Float, sensibilidad: Float): Pair<Float, Float> {
        val dt = dtMs.coerceAtLeast(1f)
        val g = ganancia(hypot(dx, dy) / dt, sensibilidad)
        return dx * g to dy * g
    }
}
