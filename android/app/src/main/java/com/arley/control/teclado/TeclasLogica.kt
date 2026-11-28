package com.arley.control.teclado

import kotlinx.coroutines.delay

/** Los modificadores pegajosos de la barra de teclas (Win no es pegajoso: es una tecla normal). */
enum class Mod(val nombre: String) { CTRL("ctrl"), ALT("alt"), SHIFT("shift") }

enum class EstadoMod { APAGADO, UNA_VEZ, BLOQUEADO }

/**
 * Máquina de estados de Ctrl/Alt/Shift pegajosos:
 *  - un toque = se aplica a la PRÓXIMA tecla (o letra del teclado del celular) y se apaga sola;
 *  - doble toque (dentro de [ventanaDobleMs]) = bloqueado hasta tocarlo otra vez;
 *  - tocar uno encendido fuera de esa ventana lo apaga.
 * Sin Android ni Compose: se prueba en la JVM. La interfaz la envuelve y se redibuja al cambiar.
 */
class ModsPegajosos(private val ventanaDobleMs: Long = 400) {
    private val estado = HashMap<Mod, EstadoMod>()
    private val primerToque = HashMap<Mod, Long>()

    fun estado(m: Mod): EstadoMod = estado[m] ?: EstadoMod.APAGADO

    fun tocar(m: Mod, ahoraMs: Long) {
        when (estado(m)) {
            EstadoMod.APAGADO -> { estado[m] = EstadoMod.UNA_VEZ; primerToque[m] = ahoraMs }
            EstadoMod.UNA_VEZ ->
                estado[m] = if (ahoraMs - (primerToque[m] ?: Long.MIN_VALUE / 2) <= ventanaDobleMs) EstadoMod.BLOQUEADO else EstadoMod.APAGADO
            EstadoMod.BLOQUEADO -> estado[m] = EstadoMod.APAGADO
        }
    }

    /** Los modificadores encendidos (en orden ctrl, alt, shift), sin gastarlos. */
    fun activos(): List<String> = Mod.entries.filter { estado(it) != EstadoMod.APAGADO }.map { it.nombre }

    /** Para la PRÓXIMA tecla: devuelve los encendidos y apaga los de un solo uso (los bloqueados siguen). */
    fun tomar(): List<String> {
        val r = activos()
        for (m in Mod.entries) if (estado(m) == EstadoMod.UNA_VEZ) estado[m] = EstadoMod.APAGADO
        return r
    }

    fun limpiar() { estado.clear(); primerToque.clear() }
}

/** Repetición al mantener pulsado, como un teclado de verdad: una vez al instante, ~400 ms de espera y luego cada ~60 ms. */
object Repeticion {
    const val ESPERA_MS = 400L
    const val INTERVALO_MS = 60L

    /**
     * Llama a [accion] con 0 (la pulsación), 1, 2… (las repeticiones) hasta que se cancele la corrutina.
     * [esperar] se inyecta para poder probarlo sin reloj real.
     */
    suspend fun repetir(accion: (Int) -> Unit, esperar: suspend (Long) -> Unit = { delay(it) }) {
        var n = 0
        accion(n++)
        esperar(ESPERA_MS)
        while (true) {
            accion(n++)
            esperar(INTERVALO_MS)
        }
    }
}

/** Deslizar a lo largo de la barra: cada [pasoPx] recorridos en vertical = una pulsación de ↑ (dedo hacia arriba) o ↓. */
class PasosDeslizamiento(private val pasoPx: Float) {
    private var acum = 0f

    /** [dy] positivo = el dedo baja. Devuelve los pasos completos nuevos: negativo = ↑, positivo = ↓. */
    fun agregar(dy: Float): Int {
        acum += dy
        val n = (acum / pasoPx).toInt() // hacia cero: el resto parcial se conserva
        acum -= n * pasoPx
        return n
    }
}

/** Cuando un modificador está encendido y se escribe una letra en el teclado del celular, ¿qué tecla del PC es? */
object TeclasIme {
    fun nombreDe(texto: String): String? {
        if (texto.length != 1) return null
        val c = texto[0]
        return when (c) {
            in 'a'..'z' -> c.toString()
            in 'A'..'Z' -> c.lowercaseChar().toString()
            in '0'..'9' -> c.toString()
            '\n' -> "enter"
            ' ' -> "espacio"
            else -> null
        }
    }
}
