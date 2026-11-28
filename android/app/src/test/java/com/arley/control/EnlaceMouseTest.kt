package com.arley.control

import com.arley.control.net.AcumuladorMouse
import com.arley.control.net.Aceleracion
import com.arley.control.net.Diferencia
import com.arley.control.net.Enlace
import com.arley.control.net.EnlaceInvalido
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EnlaceMouseTest {
    private fun enlace(json: String) =
        "hccontrol://emparejar?d=" + Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    private val llaveB64 = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val jsonOk = """{"v":1,"id":"a1b2c3d4e5f6","n":"MI-PC","k":"$llaveB64","p":8765,"ips":["192.168.1.2","100.64.0.5"]}"""

    @Test
    fun parseaElEnlaceDelQr() {
        val pc = Enlace.parsear(enlace(jsonOk))
        assertEquals("a1b2c3d4e5f6", pc.id)
        assertEquals("MI-PC", pc.nombre)
        assertEquals(8765, pc.puerto)
        assertEquals(listOf("192.168.1.2", "100.64.0.5"), pc.ips)
        assertEquals(32, pc.llave.size)
        assertEquals(5, pc.llave[5].toInt())
    }

    @Test
    fun aceptaEspaciosYSoloElPayload() {
        val d = Base64.getUrlEncoder().encodeToString(jsonOk.toByteArray())
        assertEquals("a1b2c3d4e5f6", Enlace.parsear("  $d \n").id)
        assertEquals("a1b2c3d4e5f6", Enlace.parsear("  " + enlace(jsonOk) + "\n").id)
    }

    @Test
    fun rechazaEnlacesMalos() {
        assertThrows(EnlaceInvalido::class.java) { Enlace.parsear("") }
        assertThrows(EnlaceInvalido::class.java) { Enlace.parsear("https://ejemplo.com/?d=abc") }
        assertThrows(EnlaceInvalido::class.java) { Enlace.parsear("hccontrol://emparejar") }
        assertThrows(EnlaceInvalido::class.java) { Enlace.parsear("hccontrol://emparejar?d=%%%") }
        assertThrows(EnlaceInvalido::class.java) { Enlace.parsear(enlace("""{"v":1,"id":"a1b2c3d4e5f6","k":"AAAA"}""")) }
        assertThrows(EnlaceInvalido::class.java) { Enlace.parsear(enlace(jsonOk.replace("\"v\":1", "\"v\":2"))) }
        assertThrows(EnlaceInvalido::class.java) { Enlace.parsear(enlace(jsonOk.replace("8765", "70000"))) }
    }

    @Test
    fun acumuladorSumaYLimitaA8ms() {
        val a = AcumuladorMouse(8)
        a.agregar(3f, 1f)
        assertEquals(3 to 1, a.sacar(1000))
        a.agregar(2f, 2f)
        assertNull(a.sacar(1004)) // muy pronto
        a.agregar(5f, -1f)
        assertEquals(7 to 1, a.sacar(1008)) // suma lo pendiente
        assertNull(a.sacar(1100)) // nada pendiente
    }

    @Test
    fun acumuladorGuardaElRestoDecimal() {
        val a = AcumuladorMouse(8)
        var tx = 0
        var t = 0L
        repeat(12) { a.agregar(0.25f, 0f); t += 10; a.sacar(t)?.let { tx += it.first } }
        assertEquals(3, tx) // 12 × 0.25 = 3 px, sin perder nada
        assertTrue(!a.hayPendiente())
    }

    @Test
    fun aceleracionCreceConLaVelocidadYEscalaConSensibilidad() {
        val lenta = Aceleracion.ganancia(0.05f, 1f)
        val media = Aceleracion.ganancia(0.6f, 1f)
        val rapida = Aceleracion.ganancia(5f, 1f)
        assertTrue(lenta < media && media < rapida)
        assertEquals(Aceleracion.BASE, lenta, 0.02f)
        assertEquals(rapida, Aceleracion.ganancia(50f, 1f), 1e-4f) // tope
        assertEquals(2 * media, Aceleracion.ganancia(0.6f, 2f), 1e-4f)
        val (x, y) = Aceleracion.aplicar(4f, -2f, 10f, 1f)
        assertTrue(x > 0 && y < 0 && Math.abs(x) > 2 * Math.abs(y) - 0.01f)
        assertEquals(0f to 0f, Aceleracion.aplicar(0f, 0f, 8f, 1.5f))
    }

    @Test
    fun diferenciaDeTextoParaElTeclado() {
        assertEquals(0 to "a", Diferencia.calcular("", "a"))
        assertEquals(0 to "b", Diferencia.calcular("a", "ab"))
        assertEquals(1 to "", Diferencia.calcular("ab", "a"))
        assertEquals(2 to "he", Diferencia.calcular("  teh", "  the"))
        assertEquals(0 to "", Diferencia.calcular("igual", "igual"))
        // un emoji cuenta como un solo carácter a borrar
        assertEquals(1 to "", Diferencia.calcular("x😀", "x"))
    }
}
