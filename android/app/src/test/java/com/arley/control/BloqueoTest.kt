package com.arley.control

import com.arley.control.net.ESPERA_DESBLOQUEO_MS
import com.arley.control.net.EscritorioPc
import com.arley.control.net.EstadoPc
import com.arley.control.net.ResultadoDesbloqueo
import com.arley.control.net.resolverDesbloqueo
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BloqueoTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Test
    fun escritorioSeLeeDelEstadoYUnAgenteViejoSeTomaComoNormal() {
        fun lee(campo: String) = json.decodeFromString(EstadoPc.serializer(), """{"cpu":3.0$campo}""").tipoEscritorio
        assertEquals(EscritorioPc.NORMAL, lee(""))                                  // agente sin servicio: no manda el campo
        assertEquals(EscritorioPc.NORMAL, lee(""","escritorio":"normal""""))
        assertEquals(EscritorioPc.BLOQUEO, lee(""","escritorio":"bloqueo""""))
        assertEquals(EscritorioPc.SEGURO, lee(""","escritorio":"seguro""""))
        assertEquals(EscritorioPc.SIN_SESION, lee(""","escritorio":"sin_sesion""""))
        assertEquals(EscritorioPc.NORMAL, lee(""","escritorio":"algo_nuevo"""")) // valor desconocido: no rompe
        assertEquals(EscritorioPc.NORMAL, lee(""","escritorio":null"""))
    }

    @Test
    fun soloBloqueoYSinSesionPidenClave() {
        assertTrue(EscritorioPc.BLOQUEO.pideClave)
        assertTrue(EscritorioPc.SIN_SESION.pideClave)
        assertFalse(EscritorioPc.NORMAL.pideClave)
        assertFalse(EscritorioPc.SEGURO.pideClave) // el UAC no se desbloquea con la clave: se mira en la pestaña Pantalla
    }

    @Test
    fun desbloqueoFuncionaSiElEscritorioDejaDeSerBloqueo() {
        val t0 = 1_000L
        assertEquals(ResultadoDesbloqueo.ESPERANDO, resolverDesbloqueo(t0, t0, EscritorioPc.BLOQUEO))
        assertEquals(ResultadoDesbloqueo.ESPERANDO, resolverDesbloqueo(t0, t0 + ESPERA_DESBLOQUEO_MS - 1, EscritorioPc.BLOQUEO))
        assertEquals(ResultadoDesbloqueo.DESBLOQUEADO, resolverDesbloqueo(t0, t0 + 2_000, EscritorioPc.NORMAL))
        assertEquals(ResultadoDesbloqueo.DESBLOQUEADO, resolverDesbloqueo(t0, t0, EscritorioPc.NORMAL)) // incluso al instante
    }

    @Test
    fun siANoVerElCambioEn5SegundosNoSeDesbloqueo() {
        val t0 = 50_000L
        assertEquals(5_000L, ESPERA_DESBLOQUEO_MS)
        assertEquals(ResultadoDesbloqueo.NO_DESBLOQUEO, resolverDesbloqueo(t0, t0 + 5_000, EscritorioPc.BLOQUEO))
        assertEquals(ResultadoDesbloqueo.NO_DESBLOQUEO, resolverDesbloqueo(t0, t0 + 9_000, EscritorioPc.SIN_SESION))
        // si pasó a un aviso de UAC no es "clave incorrecta": ya no pide clave
        assertEquals(ResultadoDesbloqueo.DESBLOQUEADO, resolverDesbloqueo(t0, t0 + 9_000, EscritorioPc.SEGURO))
    }
}
