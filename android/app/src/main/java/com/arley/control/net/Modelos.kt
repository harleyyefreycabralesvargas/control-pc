package com.arley.control.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

sealed interface EstadoConexion {
    /** No hay ningún PC emparejado. */
    data object SinEmparejar : EstadoConexion
    data object Buscando : EstadoConexion
    data class Conectando(val ip: String) : EstadoConexion
    data object Conectado : EstadoConexion

    /** El PC se está apagando/suspendiendo (se cortó la conexión a propósito). */
    data class PcApagandose(val texto: String) : EstadoConexion

    /** [reemparejar] = la llave ya no sirve: hay que escanear el QR otra vez. */
    data class Error(val mensaje: String, val reemparejar: Boolean = false) : EstadoConexion
}

@Serializable data class Ram(val usada: Double = 0.0, val total: Double = 0.0)
@Serializable data class Disco(val libre: Double = 0.0, val total: Double = 0.0)
@Serializable data class Bateria(val n: Double = 0.0, val cargando: Boolean = false)
@Serializable data class Ventana(val titulo: String? = null, val app: String? = null)

/** Evento `estado` del PC (cada 2 s). */
@Serializable
data class EstadoPc(
    val cpu: Double = 0.0,
    val ram: Ram? = null,
    val disco: Disco? = null,
    val bateria: Bateria? = null,
    val volumen: Double? = null,
    val mute: Boolean = false,
    val brillo: Double? = null,
    val ventana: Ventana? = null,
    val activo: Double? = null,
    /** "normal" | "bloqueo" | "seguro" | "sin_sesion" (agente v1.2+; un agente viejo no lo manda y se toma como normal). */
    val escritorio: String = "normal",
) {
    val tipoEscritorio: EscritorioPc get() = EscritorioPc.de(escritorio)
}

data class Respuesta(val ok: Boolean, val d: JsonObject? = null, val error: String? = null)

/** Arma un comando: `cmd("energia", "a" to "bloquear")`. Acepta String, Number, Boolean, List<String>. */
fun cmd(c: String, vararg campos: Pair<String, Any?>): JsonObject {
    val m = LinkedHashMap<String, JsonElement>()
    m["c"] = JsonPrimitive(c)
    for ((k, v) in campos) {
        m[k] = when (v) {
            null -> JsonNull
            is String -> JsonPrimitive(v)
            is Boolean -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            is List<*> -> JsonArray(v.map { JsonPrimitive(it.toString()) })
            else -> JsonPrimitive(v.toString())
        }
    }
    return JsonObject(m)
}
