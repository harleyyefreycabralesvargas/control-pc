package com.arley.control.portapapeles

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Un elemento del historial del PC (clip_historial). [t] es la vista previa (≤ 300 caracteres); [largo] el tamaño real. */
data class ItemClip(val id: Int, val t: String, val largo: Int, val edadMs: Long)

/** Una fila de la hoja: fijado (vive en el celular) o del historial del PC (tiene [id]). */
data class FilaClip(val texto: String, val fijado: Boolean, val id: Int?, val largo: Int, val edadMs: Long?) {
    /** El texto está recortado (vista previa): para copiar/fijar hay que pedir el completo con clip_item. */
    val recortado: Boolean get() = id != null && largo > texto.length
}

object ListaClip {
    /** Todas las palabras de [consulta] deben estar en [texto] (sin importar mayúsculas). Consulta vacía = todo. */
    fun coincide(texto: String, consulta: String): Boolean {
        val palabras = consulta.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (palabras.isEmpty()) return true
        val t = texto.lowercase()
        return palabras.all { t.contains(it) }
    }

    /**
     * Orden de la hoja: primero los fijados (el último fijado arriba), luego el historial del PC (lo más reciente arriba).
     * Un elemento del historial igual a un fijado no se repite. La búsqueda filtra ambas partes.
     */
    fun combinar(fijados: List<String>, historial: List<ItemClip>, consulta: String): List<FilaClip> {
        val filasFijadas = fijados.filter { coincide(it, consulta) }.map { FilaClip(it, true, null, it.length, null) }
        val textosFijados = fijados.toHashSet()
        val filasHistorial = historial
            .filter { !(it.t in textosFijados && it.largo == it.t.length) && coincide(it.t, consulta) }
            .map { FilaClip(it.t, false, it.id, it.largo, it.edadMs) }
        return filasFijadas + filasHistorial
    }

    /** Lee la respuesta de clip_historial. `ahora` del PC (si viene) evita depender de que los relojes coincidan. */
    fun parsearHistorial(d: JsonObject?, ahoraLocalMs: Long): List<ItemClip> {
        val lista = d?.get("lista") as? JsonArray ?: return emptyList()
        val ahora = d["ahora"]?.jsonPrimitive?.longOrNull ?: ahoraLocalMs
        return lista.mapNotNull {
            val o = it.jsonObject
            val id = o["id"]?.jsonPrimitive?.intOrNull ?: return@mapNotNull null
            val t = o["t"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val ts = o["ts"]?.jsonPrimitive?.longOrNull ?: ahora
            ItemClip(id, t, o["largo"]?.jsonPrimitive?.intOrNull ?: t.length, (ahora - ts).coerceAtLeast(0))
        }
    }

    /** Un agente anterior a v1.3 responde "Comando desconocido" a clip_historial / clip_pegar. */
    fun agenteViejo(error: String?): Boolean = error?.contains("desconocido", ignoreCase = true) == true
}

object Tiempo {
    /** "hace un momento", "hace 5 min", "hace 2 h", "hace 3 d". */
    fun relativo(edadMs: Long): String {
        val s = edadMs / 1000
        return when {
            s < 60 -> "hace un momento"
            s < 3600 -> "hace ${s / 60} min"
            s < 86_400 -> "hace ${s / 3600} h"
            else -> "hace ${s / 86_400} d"
        }
    }
}

/**
 * Textos fijados (comandos que se usan mucho). Se guardan en el celular, así que sobreviven a que el PC se reinicie.
 * [leer]/[guardar] se inyectan (SharedPreferences en la app, memoria en las pruebas).
 */
class Fijados(private val leer: () -> String?, private val guardar: (String) -> Unit) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serial = ListSerializer(String.serializer())
    private val _lista = MutableStateFlow(cargar())
    val lista: StateFlow<List<String>> = _lista

    private fun cargar(): List<String> = try {
        leer()?.let { json.decodeFromString(serial, it) } ?: emptyList()
    } catch (_: Exception) { emptyList() }

    /** Agrega (arriba del todo). Devuelve false si está vacío o es demasiado largo. Uno repetido solo sube. */
    fun agregar(texto: String): Boolean {
        if (texto.isBlank() || texto.length > MAX_LARGO) return false
        val nueva = (listOf(texto) + _lista.value.filter { it != texto }).take(MAX)
        _lista.value = nueva
        guardar(json.encodeToString(serial, nueva))
        return true
    }

    fun quitar(texto: String) {
        val nueva = _lista.value.filter { it != texto }
        if (nueva.size == _lista.value.size) return
        _lista.value = nueva
        guardar(json.encodeToString(serial, nueva))
    }

    fun contiene(texto: String) = texto in _lista.value

    companion object {
        const val MAX = 100
        const val MAX_LARGO = 20_000 // igual que el comando "texto"
    }
}
