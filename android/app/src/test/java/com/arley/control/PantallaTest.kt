package com.arley.control

import com.arley.control.net.AutoCalidad
import com.arley.control.net.Encuadre
import com.arley.control.net.MapaPantalla
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PantallaTest {
    // Contenedor vertical 1000x2000 px con una imagen 16:10 (1920x1200): ocupa 1000x625 centrada (barras arriba y abajo).
    private val cw = 1000f
    private val ch = 2000f
    private val iw = 1920f
    private val ih = 1200f

    private fun frac(x: Float, y: Float, enc: Encuadre = Encuadre(), recortar: Boolean = false) =
        MapaPantalla.aFraccion(x, y, cw, ch, iw, ih, enc, recortar)

    private fun assertFrac(esperado: Pair<Float, Float>?, real: Pair<Float, Float>?, eps: Float = 1e-4f) {
        if (esperado == null) { assertNull(real); return }
        assertNotNull(real)
        assertEquals(esperado.first, real!!.first, eps)
        assertEquals(esperado.second, real.second, eps)
    }

    @Test
    fun rectBaseAjustaConBarras() {
        val r = MapaPantalla.rectBase(cw, ch, iw, ih)
        assertEquals(0f, r.izq, 1e-3f)
        assertEquals(1000f, r.ancho, 1e-3f)
        assertEquals(625f, r.alto, 1e-3f)
        assertEquals(687.5f, r.arr, 1e-3f)
        // Contenedor horizontal más ancho que la imagen: barras a los lados.
        val h = MapaPantalla.rectBase(2400f, 1000f, iw, ih)
        assertEquals(1600f, h.ancho, 1e-3f)
        assertEquals(1000f, h.alto, 1e-3f)
        assertEquals(400f, h.izq, 1e-3f)
        assertEquals(0f, h.arr, 1e-3f)
    }

    @Test
    fun sinZoomMapeaEsquinasYCentro() {
        assertFrac(0.5f to 0.5f, frac(500f, 1000f))
        assertFrac(0f to 0f, frac(0f, 687.5f, recortar = true)) // justo en el borde: recortar evita fallos por redondeo
        assertFrac(1f to 1f, frac(1000f, 1312.5f, recortar = true))
        assertFrac(0.25f to 0.75f, frac(250f, 687.5f + 0.75f * 625f))
    }

    @Test
    fun barrasNegrasNoSonImagen() {
        assertNull(frac(500f, 100f))      // barra de arriba
        assertNull(frac(500f, 1900f))     // barra de abajo
        // Si se arrastra por la barra, se recorta al borde (para no soltar fuera).
        assertFrac(0.5f to 0f, frac(500f, 100f, recortar = true))
        assertFrac(0.5f to 1f, frac(500f, 1900f, recortar = true))
        assertFrac(1f to 0.5f, frac(1500f, 1000f, recortar = true))
    }

    @Test
    fun conZoomElCentroSeQuedaYLosBordesSeAcercan() {
        val z2 = Encuadre(2f, 0f, 0f)
        assertFrac(0.5f to 0.5f, frac(500f, 1000f, z2))
        // A 2x, lo que se ve en x=0 del contenedor es la fracción 0.25 de la imagen.
        assertFrac(0.25f to 0.5f, frac(0f, 1000f, z2))
        assertFrac(0.75f to 0.5f, frac(1000f, 1000f, z2))
        // A 2x ya no hay barra negra en y=500: ahí cae dentro de la imagen.
        assertNotNull(frac(500f, 700f, z2))
    }

    @Test
    fun conZoomYDesplazamiento() {
        // Se desplazó la vista 200 px a la izquierda (se ve más de la derecha): el centro del contenedor ya no es el centro del PC.
        val enc = Encuadre(2f, -200f, 0f)
        assertFrac(0.6f to 0.5f, frac(500f, 1000f, enc))
        // Con zoom 4x y desplazamiento en ambos ejes.
        val e4 = Encuadre(4f, 300f, -100f)
        val (fx, fy) = frac(420f, 900f, e4)!!
        // Ida y vuelta: dónde se ve ese punto del PC debe ser donde se tocó.
        val (px, py) = MapaPantalla.aPantalla(fx, fy, cw, ch, iw, ih, e4)
        assertEquals(420f, px, 1e-2f)
        assertEquals(900f, py, 1e-2f)
    }

    @Test
    fun idaYVueltaEnVariosEncuadres() {
        val casos = listOf(Encuadre(), Encuadre(1.5f, 50f, 30f), Encuadre(3f, -400f, 120f), Encuadre(5f, 900f, -700f))
        for (enc in casos) for (f in listOf(0.1f to 0.1f, 0.5f to 0.5f, 0.9f to 0.3f, 0.33f to 0.77f)) {
            val (px, py) = MapaPantalla.aPantalla(f.first, f.second, cw, ch, iw, ih, enc)
            val r = frac(px, py, enc, recortar = true)
            assertFrac(f, r, 1e-3f)
        }
    }

    @Test
    fun limitarNoDejaVerFueraDeLaImagen() {
        // Sin zoom, la imagen siempre centrada.
        assertEquals(Encuadre(1f, 0f, 0f), MapaPantalla.limitar(Encuadre(1f, 500f, 500f), cw, ch, iw, ih))
        // A 2x la imagen mide 2000 de ancho en un contenedor de 1000: puede desplazarse como máximo 500 a cada lado.
        val l = MapaPantalla.limitar(Encuadre(2f, 9999f, -9999f), cw, ch, iw, ih)
        assertEquals(500f, l.tx, 1e-3f)
        // Alto: 625*2 = 1250 < 2000 → no puede moverse en vertical.
        assertEquals(0f, l.ty, 1e-3f)
        // Zoom fuera de rango se recorta a 1..5.
        assertEquals(5f, MapaPantalla.limitar(Encuadre(9f), cw, ch, iw, ih).zoom, 1e-6f)
        assertEquals(1f, MapaPantalla.limitar(Encuadre(0.2f), cw, ch, iw, ih).zoom, 1e-6f)
    }

    @Test
    fun zoomEnDejaQuietoElPuntoDelPellizco() {
        // Pellizcar sobre un punto de la imagen: ese punto del PC debe seguir bajo los dedos.
        val foco = 300f to 1000f // en el centro vertical: la imagen 16:10 no llena el alto, ahí no hay desplazamiento vertical posible
        val antes = frac(foco.first, foco.second)!!
        var enc = Encuadre()
        for (z in listOf(1.3f, 1.8f, 2.5f, 3.7f)) {
            enc = MapaPantalla.zoomEn(enc, z, foco.first, foco.second, cw, ch, iw, ih)
            val ahora = frac(foco.first, foco.second, enc)!!
            // limitar() puede mover el encuadre si el foco queda cerca de un borde, pero aquí es interior y debe cumplirse.
            assertFrac(antes, ahora, 1e-3f)
        }
        assertEquals(3.7f, enc.zoom, 1e-6f)
        // El zoom nunca pasa de 5x ni baja de 1x.
        assertEquals(5f, MapaPantalla.zoomEn(enc, 50f, 500f, 1000f, cw, ch, iw, ih).zoom, 1e-6f)
        assertEquals(1f, MapaPantalla.zoomEn(enc, 0.1f, 500f, 1000f, cw, ch, iw, ih).zoom, 1e-6f)
        // Al volver a 1x se recentra.
        val uno = MapaPantalla.zoomEn(enc, 1f, 300f, 1000f, cw, ch, iw, ih)
        assertEquals(0f, uno.tx, 1e-3f)
        assertEquals(0f, uno.ty, 1e-3f)
    }

    @Test
    fun desplazarRespetaLosLimites() {
        var enc = MapaPantalla.zoomEn(Encuadre(), 3f, 500f, 1000f, cw, ch, iw, ih)
        enc = MapaPantalla.desplazar(enc, 100000f, 0f, cw, ch, iw, ih)
        assertEquals((1000f * 3f - 1000f) / 2f, enc.tx, 1e-3f)
        // Desplazada al máximo hacia la derecha, el borde izquierdo del contenedor coincide con el borde izquierdo del PC.
        assertFrac(0f to 0.5f, frac(0f, 1000f, enc), 1e-3f)
    }

    // ---------------- Calidad automática ----------------

    private fun auto() = AutoCalidad()

    @Test
    fun autoBajaTrasDosMuestrasLentasYBloqueaSubir() {
        val a = auto()
        val inicial = a.indice
        assertNull(a.muestra(400f, 10f, 1_000))            // una sola muestra lenta: aún no
        val n = a.muestra(400f, 10f, 2_000)                 // segunda seguida: baja
        assertNotNull(n)
        assertEquals(inicial - 1, a.indice)
        assertEquals(a.nivel, n)
        // Muchas muestras holgadas pero dentro del bloqueo de 15 s: no sube.
        var t = 2_000L
        repeat(10) { t += 1_000; assertNull(a.muestra(20f, 5f, t)) } // t llega a 12 s: sigue bloqueado
        assertEquals(inicial - 1, a.indice)
    }

    @Test
    fun autoMuyLentoBajaAlInstante() {
        val a = auto()
        val i = a.indice
        assertNotNull(a.muestra(900f, 10f, 1_000)) // latencia grave cuenta doble
        assertEquals(i - 1, a.indice)
    }

    @Test
    fun autoSubeConHolguraSostenidaYNoAntes() {
        val a = auto()
        val i = a.indice
        var t = 0L
        repeat(AutoCalidad.HOLGADAS_PARA_SUBIR - 1) { t += 1_000; assertNull(a.muestra(30f, 5f, t)) }
        t += 1_000
        assertNotNull(a.muestra(30f, 5f, t))
        assertEquals(i + 1, a.indice)
    }

    @Test
    fun autoNoOscilaEnLaZonaIntermedia() {
        val a = auto()
        val i = a.indice
        var t = 0L
        repeat(50) { t += 1_000; assertNull(a.muestra(150f, 20f, t)) } // ni lento (>220) ni holgado (<80)
        assertEquals(i, a.indice)
        // Una muestra holgada suelta no basta, y rompe la racha de las lentas.
        assertNull(a.muestra(500f, 5f, t + 1))
        assertNull(a.muestra(30f, 5f, t + 2))
        assertNull(a.muestra(500f, 5f, t + 3))
        assertEquals(i, a.indice)
    }

    @Test
    fun autoSeDetieneEnLosExtremos() {
        val a = auto()
        var t = 0L
        repeat(40) { t += 1_000; a.muestra(2000f, 500f, t) }
        assertEquals(0, a.indice)
        assertNull(a.muestra(2000f, 500f, t + 1_000)) // ya en el nivel más bajo: no hay más que bajar
        val b = AutoCalidad(inicial = AutoCalidad.NIVELES.lastIndex)
        repeat(30) { t += 1_000; assertNull(b.muestra(10f, 1f, t)) }
        assertEquals(AutoCalidad.NIVELES.lastIndex, b.indice)
    }

    @Test
    fun autoBajaSiElCelularTardaMuchoEnDibujar() {
        val a = auto()
        val i = a.indice
        // Latencia de red buena, pero decodificar+dibujar tarda más que el 80 % del intervalo entre cuadros.
        val intervalo = 1000f / a.nivel.fps
        a.muestra(20f, intervalo, 1_000)
        assertNotNull(a.muestra(20f, intervalo, 2_000))
        assertTrue(a.indice < i)
    }
}
