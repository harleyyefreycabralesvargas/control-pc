package com.arley.control

import com.arley.control.net.AnimacionMedidor
import com.arley.control.net.Calidad
import com.arley.control.net.Descubrir
import com.arley.control.net.ModoEstado
import com.arley.control.net.NivelPantalla
import com.arley.control.net.Reintento
import com.arley.control.net.nivelPara
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AhorroTest {
    @Test
    fun reintentoSube1_2_4_8EnElPrimerMinutoYLuegoHasta30() {
        var t = 0L
        val r = Reintento { t }
        assertFalse(r.largoPlazo)
        val primeros = List(5) { r.siguiente() }
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 8000L), primeros) // el primer minuto no pasa de 8 s
        t = 59_000
        assertEquals(8000L, r.siguiente())
        assertFalse(r.largoPlazo)
        t = 60_000
        assertTrue(r.largoPlazo)
        assertEquals(16_000L, r.siguiente()) // tras el primer minuto
        assertEquals(30_000L, r.siguiente())
        assertEquals(30_000L, r.siguiente()) // y se queda en 30 s
    }

    @Test
    fun reintentoSeReiniciaAlConectar() {
        var t = 0L
        val r = Reintento { t }
        repeat(4) { r.siguiente() }
        t = 120_000
        assertTrue(r.largoPlazo)
        r.reiniciar()
        assertFalse(r.largoPlazo)
        assertEquals(1000L, r.siguiente())
        assertEquals(2000L, r.siguiente())
    }

    @Test
    fun modoDeEstadoSegunPestanaYPrimerPlano() {
        assertEquals("completo", ModoEstado.para(0, true))
        for (p in 1..4) assertEquals("ligero", ModoEstado.para(p, true))
        assertEquals("nada", ModoEstado.para(0, false)) // conexión retenida con la app en segundo plano
        assertEquals("nada", ModoEstado.para(2, false))
    }

    @Test
    fun autoPideAhorroConDatosOConAhorroDeBateria() {
        val auto = NivelPantalla(1280, 60, 12)
        val ahorro = Calidad.AHORRO.fijo!!
        assertEquals(auto, nivelPara(Calidad.AUTO, enDatos = false, ahorroBateria = false, auto = auto))
        assertEquals(ahorro, nivelPara(Calidad.AUTO, enDatos = true, ahorroBateria = false, auto = auto))
        assertEquals(ahorro, nivelPara(Calidad.AUTO, enDatos = false, ahorroBateria = true, auto = auto))
        // Lo que el usuario fija a mano manda sobre el Ahorro de batería
        assertEquals(Calidad.ALTA.fijo, nivelPara(Calidad.ALTA, enDatos = true, ahorroBateria = true, auto = auto))
        assertEquals(ahorro, nivelPara(Calidad.AHORRO, enDatos = false, ahorroBateria = false, auto = auto))
    }

    @Test
    fun medidorSoloAnimaCambiosApreciables() {
        assertFalse(AnimacionMedidor.animar(0.50f, 0.50f))
        assertFalse(AnimacionMedidor.animar(0.50f, 0.52f)) // vaivén de CPU
        assertTrue(AnimacionMedidor.animar(0.50f, 0.60f))
        assertTrue(AnimacionMedidor.animar(0.90f, 0.10f))
    }

    @Test
    fun rafagasUdpSonTresYSeAcortanConElTiempoLimite() {
        assertEquals(listOf(0L, 500L, 1500L), Descubrir.instantesEnvio(3500))
        assertEquals(listOf(0L, 500L, 1500L), Descubrir.instantesEnvio(2500))
        assertEquals(listOf(0L, 500L), Descubrir.instantesEnvio(1000))
    }
}
