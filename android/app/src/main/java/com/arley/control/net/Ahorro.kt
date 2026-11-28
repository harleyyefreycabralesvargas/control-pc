package com.arley.control.net

import kotlin.math.abs

/**
 * Lógica pura de ahorro de batería (se prueba en la JVM, ver AhorroTest).
 */

/**
 * Espera entre reintentos cuando no se encuentra el PC (app visible): 1, 2, 4, 8 s durante el primer minuto y
 * después 16 y 30 s (antes se quedaba en 8 s para siempre: la radio WiFi se despertaba cada ~11 s sin motivo).
 * Se reinicia al conectarse. `ahora` se inyecta para probarlo.
 */
class Reintento(private val ahora: () -> Long = { System.currentTimeMillis() }) {
    private var primerFallo = 0L
    private var ultima = 0L

    /** true pasado el primer minuto de fallos seguidos. */
    val largoPlazo: Boolean get() = ultima != 0L && ahora() - primerFallo >= PRIMER_MINUTO_MS

    /** Milisegundos a esperar antes del siguiente intento (llamar una vez por cada fallo). */
    fun siguiente(): Long {
        val t = ahora()
        if (ultima == 0L) {
            primerFallo = t
            ultima = BASE_MS
            return ultima
        }
        val tope = if (t - primerFallo >= PRIMER_MINUTO_MS) TOPE_LARGO_MS else TOPE_CORTO_MS
        ultima = minOf(ultima * 2, tope)
        return ultima
    }

    fun reiniciar() {
        primerFallo = 0L
        ultima = 0L
    }

    companion object {
        const val BASE_MS = 1_000L
        const val TOPE_CORTO_MS = 8_000L
        const val TOPE_LARGO_MS = 30_000L
        const val PRIMER_MINUTO_MS = 60_000L
    }
}

/**
 * Cuánto `estado` necesita la app del agente (comando `estado_cfg`, PROTOCOLO.md v1.4):
 * completo = pestaña Inicio visible (medidores, volumen, brillo); ligero = solo el aviso de bloqueo/UAC de las otras pestañas;
 * nada = app en segundo plano con la conexión retenida (envío de archivos, tile).
 */
object ModoEstado {
    const val COMPLETO = "completo"
    const val LIGERO = "ligero"
    const val NADA = "nada"

    fun para(pestana: Int, primerPlano: Boolean): String = when {
        !primerPlano -> NADA
        pestana == 0 -> COMPLETO
        else -> LIGERO
    }
}

/** Un medidor solo se anima si el valor cambió de verdad; los vaivenes de 1-2 % (CPU) se muestran sin animar para no redibujar a 60 fps. */
object AnimacionMedidor {
    const val UMBRAL = 0.03f
    fun animar(anterior: Float, nuevo: Float): Boolean = abs(nuevo - anterior) >= UMBRAL
}
