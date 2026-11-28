package com.arley.control

import com.arley.control.teclado.EstadoMod
import com.arley.control.teclado.Mod
import com.arley.control.teclado.ModsPegajosos
import com.arley.control.teclado.PasosDeslizamiento
import com.arley.control.teclado.Repeticion
import com.arley.control.teclado.TeclasIme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TeclasTest {
    @Test
    fun unToqueSeAplicaALaProximaTeclaYSeApaga() {
        val p = ModsPegajosos()
        p.tocar(Mod.CTRL, 0)
        assertEquals(EstadoMod.UNA_VEZ, p.estado(Mod.CTRL))
        assertEquals(listOf("ctrl"), p.activos()) // mirar no gasta
        assertEquals(listOf("ctrl"), p.tomar())
        assertEquals(EstadoMod.APAGADO, p.estado(Mod.CTRL))
        assertEquals(emptyList<String>(), p.tomar())
    }

    @Test
    fun dobleToqueBloqueaYOtroToqueApaga() {
        val p = ModsPegajosos(ventanaDobleMs = 400)
        p.tocar(Mod.SHIFT, 1000)
        p.tocar(Mod.SHIFT, 1250)
        assertEquals(EstadoMod.BLOQUEADO, p.estado(Mod.SHIFT))
        // un bloqueado sobrevive a cualquier cantidad de teclas
        repeat(3) { assertEquals(listOf("shift"), p.tomar()) }
        assertEquals(EstadoMod.BLOQUEADO, p.estado(Mod.SHIFT))
        p.tocar(Mod.SHIFT, 9000)
        assertEquals(EstadoMod.APAGADO, p.estado(Mod.SHIFT))
    }

    @Test
    fun segundoToqueFueraDeLaVentanaApagaEnVezDeBloquear() {
        val p = ModsPegajosos(ventanaDobleMs = 400)
        p.tocar(Mod.ALT, 0)
        p.tocar(Mod.ALT, 2000)
        assertEquals(EstadoMod.APAGADO, p.estado(Mod.ALT))
    }

    @Test
    fun combinaVariosYElOrdenEsCtrlAltShift() {
        val p = ModsPegajosos()
        p.tocar(Mod.SHIFT, 0)
        p.tocar(Mod.CTRL, 10)
        p.tocar(Mod.ALT, 20); p.tocar(Mod.ALT, 30) // Alt bloqueado, los otros de un solo uso
        assertEquals(listOf("ctrl", "alt", "shift"), p.tomar())
        assertEquals(listOf("alt"), p.activos())
    }

    @Test
    fun conRepeticionLosPegajososSeGastanUnaVezYLasRepeticionesUsanLosMismos() = runBlocking {
        val p = ModsPegajosos()
        p.tocar(Mod.CTRL, 0)
        // Se pulsa ↑ y se mantiene: los modificadores se toman al pulsar...
        val mods = p.tomar()
        val enviados = ArrayList<List<String>>()
        try {
            var esperas = 0
            Repeticion.repetir({ enviados.add(mods) }) { if (++esperas == 4) throw CancellationException("suelta el dedo") }
        } catch (_: CancellationException) { }
        // ...pulsación + 3 repeticiones, todas con Ctrl...
        assertEquals(4, enviados.size)
        assertEquals(List(4) { listOf("ctrl") }, enviados)
        // ...y el siguiente toque ya no lleva Ctrl.
        assertEquals(emptyList<String>(), p.tomar())
    }

    @Test
    fun repeticionEspera400LuegoCada60() = runBlocking {
        val esperas = ArrayList<Long>()
        val numeros = ArrayList<Int>()
        try {
            Repeticion.repetir({ numeros.add(it) }) { ms -> esperas.add(ms); if (esperas.size == 5) throw CancellationException() }
        } catch (_: CancellationException) { }
        assertEquals(listOf(400L, 60L, 60L, 60L, 60L), esperas)
        assertEquals(listOf(0, 1, 2, 3, 4), numeros) // 0 = la pulsación; 1.. = repeticiones
        assertEquals(400L, Repeticion.ESPERA_MS)
        assertEquals(60L, Repeticion.INTERVALO_MS)
    }

    @Test
    fun deslizarSumaPasosYGuardaElResto() {
        val d = PasosDeslizamiento(26f)
        assertEquals(0, d.agregar(-10f))
        assertEquals(-1, d.agregar(-20f))   // -30 acumulado: un paso arriba, sobran -4
        assertEquals(0, d.agregar(-20f))    // -24
        assertEquals(-1, d.agregar(-5f))    // -29 → un paso, sobran -3
        assertEquals(3, d.agregar(81f))     // +78 → tres pasos abajo
        assertEquals(0, d.agregar(0f))
    }

    @Test
    fun deslizarUnTrazoLargoDaTantosPasosComoCabenEnEl() {
        val d = PasosDeslizamiento(25f)
        var total = 0
        repeat(100) { total += d.agregar(-3f) } // 300 px hacia arriba
        assertEquals(-12, total)
    }

    @Test
    fun laLetraDelTecladoDelCelularSeConvierteEnTecla() {
        assertEquals("c", TeclasIme.nombreDe("c"))
        assertEquals("c", TeclasIme.nombreDe("C"))
        assertEquals("7", TeclasIme.nombreDe("7"))
        assertEquals("enter", TeclasIme.nombreDe("\n"))
        assertEquals("espacio", TeclasIme.nombreDe(" "))
        assertNull(TeclasIme.nombreDe("ñ"))
        assertNull(TeclasIme.nombreDe("/"))
        assertNull(TeclasIme.nombreDe("hola"))
        assertNull(TeclasIme.nombreDe(""))
    }
}
