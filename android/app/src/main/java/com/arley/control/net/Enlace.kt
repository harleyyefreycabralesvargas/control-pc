package com.arley.control.net

import java.net.URLDecoder
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Un PC emparejado: lo que trae el QR (`hccontrol://emparejar?d=<base64url(JSON)>`). */
class PcEmparejado(
    val id: String,
    val nombre: String,
    val llave: ByteArray,
    val puerto: Int,
    val ips: List<String>,
)

class EnlaceInvalido(mensaje: String) : Exception(mensaje)

object Enlace {
    private val json = Json { ignoreUnknownKeys = true }

    /** Acepta el enlace completo, o solo el valor de `d`. Lanza [EnlaceInvalido] con un texto humano. */
    fun parsear(texto: String): PcEmparejado {
        val t = texto.trim()
        if (t.isEmpty()) throw EnlaceInvalido("No hay nada que emparejar.")
        val d = if (t.contains("://") || t.contains("?")) {
            if (!t.startsWith("hccontrol://emparejar", ignoreCase = true)) {
                throw EnlaceInvalido("Ese código no es de HC Control.")
            }
            val q = t.substringAfter('?', "").substringBefore('#')
            val par = q.split('&').firstOrNull { it.startsWith("d=") }
                ?: throw EnlaceInvalido("Al enlace le falta el código del PC.")
            try { URLDecoder.decode(par.substring(2), "UTF-8") } catch (e: IllegalArgumentException) { throw EnlaceInvalido("No pude leer ese código. Escanea el QR otra vez.") }
        } else t
        try {
            val bytes = Base64.getUrlDecoder().decode(d.trim().trimEnd('='))
            val o = json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
            val v = o["v"]?.jsonPrimitive?.intOrNull ?: 1
            if (v != 1) throw EnlaceInvalido("Este código es de otra versión. Actualiza la app y el agente del PC.")
            val id = o["id"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (!Regex("[0-9A-Za-z]{4,64}").matches(id)) throw EnlaceInvalido("El código del PC no es válido.")
            val nombre = o["n"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } ?: "Mi PC"
            val llave = Base64.getDecoder().decode(o["k"]!!.jsonPrimitive.content.trim())
            if (llave.size != 32) throw EnlaceInvalido("La llave del PC no es válida.")
            val puerto = o["p"]?.jsonPrimitive?.int ?: 8765
            if (puerto !in 1..65535) throw EnlaceInvalido("El puerto del PC no es válido.")
            val ips = (o["ips"] as? JsonArray ?: JsonArray(emptyList())).jsonArray
                .map { it.jsonPrimitive.content.trim() }.filter { it.isNotEmpty() }
            return PcEmparejado(id, nombre, llave, puerto, ips)
        } catch (e: EnlaceInvalido) {
            throw e
        } catch (e: Exception) {
            throw EnlaceInvalido("No pude leer ese código. Escanea el QR otra vez.")
        }
    }
}
