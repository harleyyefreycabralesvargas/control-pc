package com.arley.control.net

/**
 * En qué escritorio está el PC (campo `escritorio` del evento `estado`, ver PROTOCOLO.md v1.2).
 * Un agente viejo (sin servicio) no manda el campo: se toma como NORMAL.
 */
enum class EscritorioPc {
    NORMAL,
    /** Pantalla de bloqueo o de inicio de sesión: se puede desbloquear desde el celular. */
    BLOQUEO,
    /** Aviso de administrador (UAC) u otro escritorio seguro: se resuelve desde la pestaña Pantalla. */
    SEGURO,
    /** Nadie ha iniciado sesión todavía (pantalla de inicio de sesión). */
    SIN_SESION;

    /** true si hay que escribir la clave de Windows para entrar. */
    val pideClave: Boolean get() = this == BLOQUEO || this == SIN_SESION

    companion object {
        fun de(texto: String?): EscritorioPc = when (texto) {
            "bloqueo" -> BLOQUEO
            "seguro" -> SEGURO
            "sin_sesion" -> SIN_SESION
            else -> NORMAL
        }
    }
}

/** Qué hacer mientras se espera ver si el desbloqueo funcionó. */
enum class ResultadoDesbloqueo { ESPERANDO, DESBLOQUEADO, NO_DESBLOQUEO }

/** Tiempo que se espera, desde que el PC confirmó que escribió la clave, a que `escritorio` deje de ser bloqueo. */
const val ESPERA_DESBLOQUEO_MS = 5_000L

/**
 * Decide si el desbloqueo funcionó. El PC responde `ok` cuando YA escribió la clave (no sabe si era correcta): desde
 * ese momento [respondidoEn] se espera a que `estado.escritorio` salga de "bloqueo"/"sin_sesion". Si a los
 * [ESPERA_DESBLOQUEO_MS] sigue pidiendo clave, no se desbloqueó (clave incorrecta).
 */
fun resolverDesbloqueo(respondidoEn: Long, ahora: Long, escritorio: EscritorioPc, esperaMs: Long = ESPERA_DESBLOQUEO_MS): ResultadoDesbloqueo = when {
    !escritorio.pideClave -> ResultadoDesbloqueo.DESBLOQUEADO
    ahora - respondidoEn >= esperaMs -> ResultadoDesbloqueo.NO_DESBLOQUEO
    else -> ResultadoDesbloqueo.ESPERANDO
}
