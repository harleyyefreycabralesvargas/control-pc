package com.arley.control.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.envio.Envios
import com.arley.control.envio.EnvioService
import com.arley.control.net.ConexionPc
import com.arley.control.net.EstadoConexion
import com.arley.control.net.cmd
import com.arley.control.portapapeles.Fijados
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Si es solo un link http(s), devuelve el link limpio. */
fun comoLink(texto: String): String? {
    val t = texto.trim()
    return if (Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(t)) t else null
}

@Composable
fun EnviarScreen(con: ConexionPc, fijados: Fijados, mensaje: (String) -> Unit, banner: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val estado by con.estado.collectAsStateWithLifecycle()
    val clipPc by con.clipPc.collectAsStateWithLifecycle()
    val progreso by Envios.progreso.collectAsStateWithLifecycle()
    val conectado = estado == EstadoConexion.Conectado

    var texto by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var traido by remember { mutableStateOf<String?>(null) }
    var hoja by remember { mutableStateOf(false) }

    fun accion(c: kotlinx.serialization.json.JsonObject, ok: String, tras: (com.arley.control.net.Respuesta) -> Unit = {}) {
        Hap.toque(view)
        scope.launch {
            val r = con.pedir(c)
            if (r.ok) { Hap.ok(view); mensaje(ok); tras(r) } else { Hap.error(view); mensaje(r.error ?: "No se pudo.") }
        }
    }

    val elegir = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            EnvioService.enviar(ctx, uris)
            mensaje("Enviando ${uris.size} archivo(s)…")
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        banner()

        // Aviso: el PC copió algo (se ofrece, no se copia solo)
        clipPc?.let { t ->
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
                shape = MaterialTheme.shapes.large,
            ) {
                Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("El PC copió:", style = MaterialTheme.typography.labelMedium)
                        Text(t, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { ctx.copiar(t); Hap.ok(view); mensaje("Copiado en tu celular"); con.descartarClip() }) { Text("Copiar") }
                    IconButton(onClick = { con.descartarClip() }) { Icon(Icons.Filled.Close, "Descartar") }
                }
            }
        }

        Seccion("Texto")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = texto, onValueChange = { texto = it },
                label = { Text("Escribe o pega algo para el PC") },
                modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { accion(cmd("clip_set", "t" to texto), "Copiado en el portapapeles del PC") { texto = "" } },
                    enabled = conectado && texto.isNotEmpty(), modifier = Modifier.weight(1f),
                ) { Icon(Icons.Filled.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("Al portapapeles") }
                OutlinedButton(
                    onClick = { accion(cmd("texto", "t" to texto), "Escrito en el PC") { texto = "" } },
                    enabled = conectado && texto.isNotEmpty(), modifier = Modifier.weight(1f),
                ) { Icon(Icons.Filled.Keyboard, null); Spacer(Modifier.width(6.dp)); Text("Escribir allá") }
            }
            OutlinedButton(
                onClick = {
                    val t = ctx.textoDelPortapapeles()
                    if (t == null) mensaje("Tu portapapeles está vacío.")
                    else accion(cmd("clip_set", "t" to t), "Tu portapapeles ya está en el PC")
                },
                enabled = conectado, modifier = Modifier.fillMaxWidth(),
            ) { Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text("Mandar el portapapeles del celular al PC") }
        }

        Seccion("Portapapeles del PC")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { Hap.toque(view); hoja = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.History, null); Spacer(Modifier.width(6.dp)); Text("Historial y fijados (pegar en el PC)")
            }
            OutlinedButton(
                onClick = { accion(cmd("clip_get"), "Listo") { r -> traido = r.d?.get("t")?.jsonPrimitive?.contentOrNull ?: "" } },
                enabled = conectado, modifier = Modifier.fillMaxWidth(),
            ) { Icon(Icons.Filled.Download, null); Spacer(Modifier.width(6.dp)); Text("Traer lo que copié en el PC") }
            traido?.let { t ->
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (t.isEmpty()) "El portapapeles del PC está vacío." else t, maxLines = 6, overflow = TextOverflow.Ellipsis)
                        if (t.isNotEmpty()) TextButton(onClick = { ctx.copiar(t); Hap.ok(view); mensaje("Copiado en tu celular") }) { Text("Copiar en el celular") }
                    }
                }
            }
        }

        Seccion("Abrir un link en el PC")
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = url, onValueChange = { url = it }, singleLine = true,
                label = { Text("https://…") }, modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    val u = url.trim().let { if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else "https://$it" }
                    accion(cmd("abrir", "url" to u), "Abriendo en el PC") { url = "" }
                },
                enabled = conectado && url.isNotBlank(),
            ) { Icon(Icons.Filled.Link, "Abrir en el PC") }
        }

        Seccion("Archivos")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { Hap.toque(view); elegir.launch("*/*") }, enabled = conectado, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.UploadFile, null); Spacer(Modifier.width(8.dp)); Text("Elegir archivos para el PC")
            }
            progreso?.let { p ->
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (p.terminado) {
                            Text(p.error ?: "Archivos enviados. Los encuentras en Descargas\\HC Control del PC.")
                        } else {
                            Text("Enviando ${p.numero} de ${p.total}: ${p.archivo}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                            LinearProgressIndicator(progress = { p.fraccion }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            Text(
                "Tip: desde cualquier app toca Compartir y elige HC Control para mandar links, textos o archivos.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (hoja) HojaPortapapeles(con, fijados, mensaje) { hoja = false }
}
