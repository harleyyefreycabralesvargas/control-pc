package com.arley.control

import com.arley.control.net.Sesion
import com.arley.control.net.cmd
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CriptoTest {
    private val llave = ByteArray(32) { it.toByte() }
    private val sn = ByteArray(16) { (100 + it).toByte() }

    // Generados con agente/cripto.js: new Sesion(llave, sn, "pc").cifrar(...) (ver pruebas-compat/vectores.js)
    private val vectorNode1 =
        "45a462YihVCPpfVG2qKlLyMtqMgDZeN8Gthpm3sx6x0LlchXlQJ9jxdTTDIyBREymh3lfvpxv1Ib9DEL8XF1SCUC+eaDq/KfJxT8+st8oMUbcHZzE9PDKam9ONgbXWV8Kb7qA03aWxFYSuFnhPCjWZxqjMTmaJLP3C+Qmrdu0g=="
    private val vectorNode2 =
        "bcgbV0I+gji8mXNmC1QZR233DQdVYn5/PtfNqGJmjvEHWg2NMDq6THViEWKTun0cC+BcjjHiMR6A353UuYJ64fY="

    // Hecho por Kotlin con iv fijo (160..171); verificado con `node vectores.js verificar <esto>`
    private val vectorKotlin =
        "oKGio6SlpqeoqaqrnTofD3/pdtoaEejxK1i0/EqOmoHz2SavJi7EBNOJWSOhVH3O0jb94b0DQaAfPuC0kA7qv7U="

    @Test
    fun descifraMensajesDelAgenteNode() {
        val cel = Sesion(llave, sn, soyCelular = true)
        val m1 = cel.descifrar(vectorNode1)
        assertEquals("bienvenido", m1["e"]!!.jsonPrimitive.content)
        assertEquals("PRUEBA-ñ-€", m1["nombre"]!!.jsonPrimitive.content)
        assertEquals("1", m1["s"]!!.jsonPrimitive.content)
        val m2 = cel.descifrar(vectorNode2)
        assertEquals("hola ñandú", m2["t"]!!.jsonPrimitive.content)
        assertEquals("2", m2["s"]!!.jsonPrimitive.content)
    }

    @Test
    fun cifradoKotlinCoincideByteAByteConElVectorQueNodeDescifra() {
        val cel = Sesion(llave, sn, soyCelular = true)
        val iv = ByteArray(12) { (160 + it).toByte() }
        assertEquals(vectorKotlin, cel.cifrar(cmd("texto", "t" to "Ñandú €"), iv))
    }

    @Test
    fun idaYVuelta() {
        val cel = Sesion(llave, sn, soyCelular = true)
        val pc = Sesion(llave, sn, soyCelular = false)
        val x = pc.descifrar(cel.cifrar(cmd("ping")))
        assertEquals("ping", x["c"]!!.jsonPrimitive.content)
        val y = cel.descifrar(pc.cifrar(cmd("x")))
        assertEquals("x", y["c"]!!.jsonPrimitive.content)
    }

    @Test
    fun rechazaMensajeRepetidoOViejo() {
        val cel = Sesion(llave, sn, soyCelular = true)
        cel.descifrar(vectorNode1)
        assertThrows(IllegalArgumentException::class.java) { cel.descifrar(vectorNode1) }
        // el nodo 2 (s=2) sí entra; volver al 1 ya no
        cel.descifrar(vectorNode2)
        assertThrows(IllegalArgumentException::class.java) { cel.descifrar(vectorNode1) }
    }

    @Test
    fun rechazaDireccionLlaveOSesionDistinta() {
        // un mensaje PC->celular no se acepta como celular->PC (AAD con otra dirección)
        val comoPc = Sesion(llave, sn, soyCelular = false)
        assertThrows(Exception::class.java) { comoPc.descifrar(vectorNode1) }
        val otraLlave = Sesion(ByteArray(32) { 9 }, sn, soyCelular = true)
        assertThrows(Exception::class.java) { otraLlave.descifrar(vectorNode1) }
        val otroSn = Sesion(llave, ByteArray(16) { 1 }, soyCelular = true)
        assertThrows(Exception::class.java) { otroSn.descifrar(vectorNode1) }
    }

    @Test
    fun laSecuenciaDeEnvioSube() {
        val cel = Sesion(llave, sn, soyCelular = true)
        val pc = Sesion(llave, sn, soyCelular = false)
        repeat(3) { i -> assertEquals("${i + 1}", pc.descifrar(cel.cifrar(cmd("ping")))["s"]!!.jsonPrimitive.content) }
    }
}
