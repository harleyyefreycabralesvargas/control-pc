package com.arley.control.envio

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.arley.control.net.ConexionPc
import com.arley.control.net.Respuesta
import com.arley.control.net.cmd
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonPrimitive

data class ProgresoEnvio(
    val archivo: String,
    val numero: Int,
    val total: Int,
    val bytesEnviados: Long,
    val bytesTotal: Long,
    val terminado: Boolean = false,
    val error: String? = null,
) {
    val fraccion: Float get() = if (bytesTotal > 0) (bytesEnviados.toFloat() / bytesTotal).coerceIn(0f, 1f) else 0f
}

/** Estado global del envío de archivos (lo muestran la pantalla Enviar y la notificación). */
object Envios {
    private val _progreso = MutableStateFlow<ProgresoEnvio?>(null)
    val progreso: StateFlow<ProgresoEnvio?> = _progreso
    fun publicar(p: ProgresoEnvio?) { _progreso.value = p }

    class Archivo(val uri: Uri, val nombre: String, val tam: Long)

    fun describir(cr: ContentResolver, uri: Uri): Archivo {
        var nombre: String? = null
        var tam = -1L
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { nombre = c.getString(it) }
                    c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let { tam = c.getLong(it) }
                }
            }
        } catch (_: Exception) { }
        if (tam < 0) tam = try { cr.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L } catch (_: Exception) { -1L }
        return Archivo(uri, nombre ?: uri.lastPathSegment ?: "archivo", tam)
    }

    private const val PARTE = 128 * 1024 // bytes crudos; en base64 ≈ 175 KB (límite del protocolo: 256 KB)
    private const val VENTANA = 4

    /** Envía un archivo con ventana de [VENTANA] partes en vuelo. Lanza Exception con texto humano si falla. */
    suspend fun enviarArchivo(
        con: ConexionPc,
        cr: ContentResolver,
        cache: File,
        a: Archivo,
        onBytes: (Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var uri = a.uri
        var tam = a.tam
        var temporal: File? = null
        if (tam < 0) { // sin tamaño conocido: copiar a caché para saberlo
            val f = File(cache, "envio-${UUID.randomUUID()}")
            cr.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } } ?: error("No pude leer el archivo.")
            temporal = f; tam = f.length(); uri = Uri.fromFile(f)
        }
        try {
            val id = UUID.randomUUID().toString().replace("-", "").take(16)
            val ini = con.pedir(cmd("archivo_ini", "id" to id, "nombre" to a.nombre, "tam" to tam), 15_000)
            if (!ini.ok) error(ini.error ?: "El PC no aceptó el archivo.")
            val enVuelo = ArrayDeque<Parte>()
            var i = 0
            var enviados = 0L
            val buf = ByteArray(PARTE)
            val entrada = (if (uri.scheme == "file") java.io.FileInputStream(uri.path!!) else cr.openInputStream(uri))
                ?: error("No pude leer el archivo.")
            entrada.use { ins ->
                while (true) {
                    var n = 0
                    while (n < PARTE) {
                        val r = ins.read(buf, n, PARTE - n)
                        if (r < 0) break
                        n += r
                    }
                    if (n == 0) break
                    val b64 = Base64.getEncoder().encodeToString(if (n == PARTE) buf else buf.copyOf(n))
                    enVuelo.addLast(Parte(con.pedirDiferido(cmd("archivo_parte", "id" to id, "i" to i++, "b" to b64)), n))
                    while (enVuelo.size >= VENTANA) {
                        val x = enVuelo.removeFirst()
                        val r = withTimeoutOrNull(30_000) { x.resp.await() } ?: error("El PC dejó de responder.")
                        if (!r.ok) error(r.error ?: "Falló el envío.")
                        enviados += x.bytes; onBytes(enviados)
                    }
                    if (n < PARTE) break
                }
            }
            while (enVuelo.isNotEmpty()) {
                val x = enVuelo.removeFirst()
                val r = withTimeoutOrNull(30_000) { x.resp.await() } ?: error("El PC dejó de responder.")
                if (!r.ok) error(r.error ?: "Falló el envío.")
                enviados += x.bytes; onBytes(enviados)
            }
            val fin = con.pedir(cmd("archivo_fin", "id" to id), 30_000)
            if (!fin.ok) error(fin.error ?: "El PC no pudo guardar el archivo.")
            onBytes(tam)
            fin.d?.get("ruta")?.jsonPrimitive?.content
        } finally {
            temporal?.delete()
        }
    }

    private class Parte(val resp: CompletableDeferred<Respuesta>, val bytes: Int)
}
