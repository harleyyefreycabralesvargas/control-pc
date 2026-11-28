package com.arley.control.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.App
import com.arley.control.data.TemaApp
import com.arley.control.net.EstadoConexion
import com.arley.control.net.cmd
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private class AccionPc(val id: String, val nombre: String)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MasScreen(app: App, mensaje: (String) -> Unit, onEscanear: () -> Unit, onPegar: () -> Unit, banner: @Composable () -> Unit) {
    val con = app.conexion
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val estado by con.estado.collectAsStateWithLifecycle()
    val lista by app.repo.estado.collectAsStateWithLifecycle()
    val sens by app.ajustes.sensibilidad.collectAsStateWithLifecycle()
    val natural by app.ajustes.scrollNatural.collectAsStateWithLifecycle()
    val botones by app.ajustes.botonesTouchpad.collectAsStateWithLifecycle()
    val barraTeclas by app.ajustes.barraTeclas.collectAsStateWithLifecycle()
    val tema by app.ajustes.tema.collectAsStateWithLifecycle()
    val conectado = estado == EstadoConexion.Conectado

    var acciones by remember { mutableStateOf<List<AccionPc>?>(null) }
    var olvidar by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(conectado) {
        if (conectado) {
            val r = con.pedir(cmd("acciones"))
            acciones = if (r.ok) r.d?.get("lista")?.jsonArray?.mapNotNull {
                val o = it.jsonObject
                val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                AccionPc(id, o["nombre"]?.jsonPrimitive?.content ?: id)
            } ?: emptyList() else emptyList()
        } else acciones = null
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        banner()

        Seccion("Acciones de tu PC")
        Column(Modifier.padding(horizontal = 16.dp)) {
            when {
                !conectado -> Text("Conéctate a tu PC para ver tus acciones.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                acciones == null -> Text("Cargando…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                acciones!!.isEmpty() -> Text(
                    "Aún no tienes acciones. Se definen en %APPDATA%\\HCControl\\config.json del PC (clave \"acciones\").",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    acciones!!.forEach { a ->
                        FilledTonalButton(onClick = {
                            Hap.toque(view)
                            scope.launch {
                                val r = con.pedir(cmd("accion", "id" to a.id), 15_000)
                                if (r.ok) { Hap.ok(view); mensaje("${a.nombre}: listo") } else { Hap.error(view); mensaje(r.error ?: "No se pudo") }
                            }
                        }) { Text(a.nombre) }
                    }
                }
            }
        }

        Seccion("Mis PCs")
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (lista.pcs.isEmpty()) Text("Todavía no has emparejado ningún PC.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            lista.pcs.forEach { pc ->
                val esActivo = pc.id == lista.activo?.id
                Card(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(if (esActivo) Icons.Filled.CheckCircle else Icons.Filled.DesktopWindows, null, tint = if (esActivo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f)) {
                            Text(pc.nombre, style = MaterialTheme.typography.titleMedium)
                            Text(if (esActivo) "En uso" else "Emparejado", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!esActivo) TextButton(onClick = { app.repo.elegir(pc.id); con.reconectar() }) { Text("Usar") }
                        TextButton(onClick = { olvidar = pc.id }) { Text("Olvidar", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onEscanear) { Icon(Icons.Filled.QrCodeScanner, null); Spacer(Modifier.width(6.dp)); Text("Emparejar otro PC") }
                OutlinedButton(onClick = onPegar) { Text("Pegar enlace") }
            }
        }

        Seccion("Touchpad")
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("Sensibilidad: ${"%.1f".format(sens)}×", style = MaterialTheme.typography.bodyMedium)
            Slider(value = sens, onValueChange = { app.ajustes.sensibilidad((it * 10).toInt() / 10f) }, valueRange = 0.5f..3f)
            FilaSwitch("Mostrar botones izquierdo y derecho", botones) { app.ajustes.botonesTouchpad(it) }
            FilaSwitch("Scroll natural (como en el celular)", natural) { app.ajustes.scrollNatural(it) }
        }

        Seccion("Teclado")
        Column(Modifier.padding(horizontal = 16.dp)) {
            FilaSwitch("Mostrar la barra de teclas (Esc, Tab, Ctrl, flechas…) sobre el teclado del celular", barraTeclas) { app.ajustes.barraTeclas(it) }
        }

        Seccion("Apariencia")
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(TemaApp.OSCURO to "Oscuro", TemaApp.CLARO to "Claro", TemaApp.SISTEMA to "Sistema").forEach { (t, n) ->
                FilterChip(selected = tema == t, onClick = { app.ajustes.tema(t) }, label = { Text(n) })
            }
        }

        Seccion("Cómo emparejar")
        Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.medium) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("1. En el PC, haz doble clic en EMPAREJAR-CELULAR.bat.")
                Text("2. Aparece un código QR en el navegador del PC.")
                Text("3. Aquí toca \"Emparejar otro PC\" y escanea el QR.")
                Text("El celular y el PC deben estar en la misma WiFi.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text("HC Control 1.1.0", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    olvidar?.let { id ->
        val nombre = lista.pcs.firstOrNull { it.id == id }?.nombre ?: "este PC"
        AlertDialog(
            onDismissRequest = { olvidar = null },
            title = { Text("¿Olvidar $nombre?") },
            text = { Text("Tendrás que escanear su QR otra vez para controlarlo.") },
            confirmButton = { TextButton(onClick = { olvidar = null; app.repo.olvidar(id); con.reconectar() }) { Text("Olvidar") } },
            dismissButton = { TextButton(onClick = { olvidar = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun FilaSwitch(texto: String, valor: Boolean, onCambio: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(texto, Modifier.weight(1f))
        Switch(checked = valor, onCheckedChange = onCambio)
    }
}
