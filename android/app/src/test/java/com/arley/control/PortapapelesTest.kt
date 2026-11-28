package com.arley.control

import com.arley.control.portapapeles.Fijados
import com.arley.control.portapapeles.ItemClip
import com.arley.control.portapapeles.ListaClip
import com.arley.control.portapapeles.Tiempo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PortapapelesTest {
    private fun item(id: Int, t: String, largo: Int = t.length, edad: Long = 0) = ItemClip(id, t, largo, edad)

    @Test
    fun busquedaNoDistingueMayusculasYPidePalabrasSueltas() {
        assertTrue(ListaClip.coincide("git status --short", "GIT"))
        assertTrue(ListaClip.coincide("git status --short", "status git"))
        assertFalse(ListaClip.coincide("git status", "docker"))
        assertTrue(ListaClip.coincide("lo que sea", ""))
        assertTrue(ListaClip.coincide("lo que sea", "   "))
    }

    @Test
    fun ordenFijadosPrimeroLuegoHistorialMasRecienteArriba() {
        val filas = ListaClip.combinar(
            fijados = listOf("git status", "npm test"),
            historial = listOf(item(7, "docker ps"), item(5, "ls -la")),
            consulta = "",
        )
        assertEquals(listOf("git status", "npm test", "docker ps", "ls -la"), filas.map { it.texto })
        assertEquals(listOf(true, true, false, false), filas.map { it.fijado })
        assertEquals(listOf(null, null, 7, 5), filas.map { it.id })
    }

    @Test
    fun unElementoDelHistorialIgualAUnFijadoNoSeRepite() {
        val filas = ListaClip.combinar(listOf("git status"), listOf(item(1, "git status"), item(2, "otro")), "")
        assertEquals(listOf("git status", "otro"), filas.map { it.texto })
        assertTrue(filas[0].fijado)
    }

    @Test
    fun laBusquedaFiltraFijadosEHistorial() {
        val filas = ListaClip.combinar(listOf("git status", "npm test"), listOf(item(1, "git log"), item(2, "docker ps")), "git")
        assertEquals(listOf("git status", "git log"), filas.map { it.texto })
        assertTrue(ListaClip.combinar(listOf("a"), listOf(item(1, "b")), "zzz").isEmpty())
    }

    @Test
    fun unElementoLargoSabeQueEstaRecortado() {
        val corto = ListaClip.combinar(emptyList(), listOf(item(1, "hola")), "").single()
        assertFalse(corto.recortado)
        val largo = ListaClip.combinar(emptyList(), listOf(item(2, "x".repeat(300), largo = 5000)), "").single()
        assertTrue(largo.recortado)
        // un fijado nunca está "recortado" (se guarda completo)
        assertFalse(ListaClip.combinar(listOf("x".repeat(500)), emptyList(), "").single().recortado)
    }

    @Test
    fun tiempoRelativo() {
        assertEquals("hace un momento", Tiempo.relativo(10_000))
        assertEquals("hace 1 min", Tiempo.relativo(60_000))
        assertEquals("hace 5 min", Tiempo.relativo(5 * 60_000L + 20_000))
        assertEquals("hace 59 min", Tiempo.relativo(59 * 60_000L))
        assertEquals("hace 2 h", Tiempo.relativo(2 * 3_600_000L + 1000))
        assertEquals("hace 3 d", Tiempo.relativo(3 * 86_400_000L))
    }

    @Test
    fun leeLaRespuestaDeClipHistorialUsandoElRelojDelPc() {
        val d = Json.parseToJsonElement(
            """{"lista":[{"id":9,"t":"npm test","largo":8,"ts":1700000100000},{"id":8,"t":"git status","largo":10,"ts":1700000000000}],"ahora":1700000400000}"""
        ) as JsonObject
        // el reloj del celular va muy desfasado: no importa, se usa el `ahora` del PC
        val l = ListaClip.parsearHistorial(d, ahoraLocalMs = 5L)
        assertEquals(listOf(9, 8), l.map { it.id })
        assertEquals(listOf(300_000L, 400_000L), l.map { it.edadMs })
        assertEquals("hace 5 min", Tiempo.relativo(l[0].edadMs))
        assertTrue(ListaClip.parsearHistorial(null, 0).isEmpty())
    }

    @Test
    fun reconoceUnAgenteSinHistorial() {
        assertTrue(ListaClip.agenteViejo("Comando desconocido"))
        assertFalse(ListaClip.agenteViejo("Ese elemento ya no está en el historial"))
        assertFalse(ListaClip.agenteViejo(null))
    }

    // ---- fijados (persisten en el celular) ----
    private class Almacen { var guardado: String? = null }

    @Test
    fun fijadosSeGuardanYSobrevivenAUnReinicio() {
        val a = Almacen()
        val f1 = Fijados({ a.guardado }, { a.guardado = it })
        assertTrue(f1.agregar("git status"))
        assertTrue(f1.agregar("npm test"))
        assertEquals(listOf("npm test", "git status"), f1.lista.value) // el último fijado arriba
        // "reinicio": otra instancia leyendo lo guardado
        val f2 = Fijados({ a.guardado }, { a.guardado = it })
        assertEquals(listOf("npm test", "git status"), f2.lista.value)
        f2.quitar("npm test")
        assertEquals(listOf("git status"), Fijados({ a.guardado }, { a.guardado = it }).lista.value)
    }

    @Test
    fun fijadosRechazaVaciosYRepetidosSoloSuben() {
        val a = Almacen()
        val f = Fijados({ a.guardado }, { a.guardado = it })
        assertFalse(f.agregar(""))
        assertFalse(f.agregar("   \n"))
        assertFalse(f.agregar("x".repeat(Fijados.MAX_LARGO + 1)))
        f.agregar("uno"); f.agregar("dos"); f.agregar("uno")
        assertEquals(listOf("uno", "dos"), f.lista.value)
        assertTrue(f.contiene("dos"))
        f.quitar("no existe")
        assertEquals(2, f.lista.value.size)
    }

    @Test
    fun fijadosConTopeYConAlmacenDanado() {
        val a = Almacen()
        val f = Fijados({ a.guardado }, { a.guardado = it })
        repeat(Fijados.MAX + 5) { f.agregar("cmd $it") }
        assertEquals(Fijados.MAX, f.lista.value.size)
        assertEquals("cmd ${Fijados.MAX + 4}", f.lista.value.first())
        // un guardado corrupto no tumba la app: empieza vacío
        assertEquals(emptyList<String>(), Fijados({ "esto no es json" }, { }).lista.value)
        assertNull(Almacen().guardado)
    }

    @Test
    fun fijadosConCaracteresEspecialesSeConservan() {
        val a = Almacen()
        val f = Fijados({ a.guardado }, { a.guardado = it })
        val t = "echo \"hola\" && dir C:\\Users\\x\nñandú 😀"
        f.agregar(t)
        assertEquals(t, Fijados({ a.guardado }, { a.guardado = it }).lista.value.single())
    }
}
