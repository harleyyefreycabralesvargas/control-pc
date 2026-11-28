package com.arley.control.net

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Cifrado de la sesión (PROTOCOLO.md): AES-256-GCM, AAD = sn(16) | dirección(1), `s` creciente por sentido. */
class Sesion(
    private val llave: ByteArray,
    private val sn: ByteArray,
    soyCelular: Boolean = true,
    private val random: SecureRandom = SecureRandom(),
) {
    private val dirEnvio: Byte = if (soyCelular) DIR_CELULAR else DIR_PC
    private val dirRecibo: Byte = if (soyCelular) DIR_PC else DIR_CELULAR
    private var sigEnvio = 1L
    private var ultimoRecibido = 0L

    init {
        require(llave.size == 32) { "llave inválida" }
        require(sn.size == 16) { "sn inválido" }
    }

    private fun aad(dir: Byte) = sn + byteArrayOf(dir)

    private fun cipher(modo: Int, iv: ByteArray, dir: Byte): Cipher {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(modo, SecretKeySpec(llave, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad(dir))
        return c
    }

    /** Agrega `s` al objeto y lo devuelve como base64(iv | cifrado | tag). `ivFijo` solo para vectores de prueba. */
    @Synchronized
    fun cifrar(obj: JsonObject, ivFijo: ByteArray? = null): String {
        val iv = ivFijo ?: ByteArray(12).also { random.nextBytes(it) }
        val conS = JsonObject(obj.filterKeys { it != "s" } + ("s" to JsonPrimitive(sigEnvio)))
        sigEnvio++
        val claro = JSON.encodeToString(JsonObject.serializer(), conS).toByteArray(Charsets.UTF_8)
        val cif = cipher(Cipher.ENCRYPT_MODE, iv, dirEnvio).doFinal(claro) // cifrado | tag(16)
        return Base64.getEncoder().encodeToString(iv + cif)
    }

    /** Devuelve el objeto o lanza si no es auténtico, es de otra sesión/llave o es repetido o viejo. */
    @Synchronized
    fun descifrar(texto: String): JsonObject {
        val b = Base64.getDecoder().decode(texto.trim())
        require(b.size >= 12 + 16 + 2) { "mensaje corto" }
        val iv = b.copyOfRange(0, 12)
        val claro = cipher(Cipher.DECRYPT_MODE, iv, dirRecibo).doFinal(b, 12, b.size - 12)
        val obj = JSON.parseToJsonElement(String(claro, Charsets.UTF_8)).jsonObject
        val s = obj["s"]?.jsonPrimitive?.longOrNull
        require(s != null && s > ultimoRecibido) { "secuencia inválida" }
        ultimoRecibido = s
        return obj
    }

    companion object {
        const val DIR_CELULAR: Byte = 1
        const val DIR_PC: Byte = 2
        private val JSON = Json { encodeDefaults = true }

        fun nuevoNonce16(): String {
            val b = ByteArray(16)
            SecureRandom().nextBytes(b)
            return Base64.getEncoder().encodeToString(b)
        }
    }
}
