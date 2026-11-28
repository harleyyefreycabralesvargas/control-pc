package com.arley.control.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.arley.control.App
import com.arley.control.net.Enlace
import com.arley.control.net.EnlaceInvalido
import com.arley.control.net.EstadoConexion
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

fun Context.app(): App = applicationContext as App

fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

fun Context.copiar(texto: String) {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("HC Control", texto))
}

fun Context.textoDelPortapapeles(): String? {
    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    return cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.takeIf { it.isNotEmpty() }
}

/** Empareja desde el texto de un enlace. Devuelve null si salió bien, o el motivo en español. */
fun Context.emparejarDesdeTexto(texto: String): String? = try {
    val pc = Enlace.parsear(texto)
    val a = app()
    a.repo.guardar(pc)
    a.conexion.reconectar()
    null
} catch (e: EnlaceInvalido) {
    e.message
} catch (e: Exception) {
    "No pude guardar el emparejado: ${e.message}"
}

/** Escanea el QR con Google Code Scanner (sin permiso de cámara). */
fun escanearQr(ctx: Context, onTexto: (String) -> Unit, onError: (String) -> Unit) {
    val opts = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(ctx, opts).startScan()
        .addOnSuccessListener { b -> b.rawValue?.let(onTexto) ?: onError("No pude leer ese código.") }
        .addOnFailureListener { e ->
            val m = e.message.orEmpty()
            if (m.contains("cancel", ignoreCase = true)) return@addOnFailureListener
            onError("No pude abrir el escáner (${m.ifBlank { "sin Google Play Services" }}). Pega el enlace a mano.")
        }
}

@Composable
fun DialogoPegarEnlace(onCerrar: () -> Unit, onEnlace: (String) -> Unit) {
    var texto by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCerrar,
        title = { Text("Pegar enlace de emparejado") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "En el PC ejecuta EMPAREJAR-CELULAR.bat --enlace, copia el enlace que empieza con hccontrol:// y pégalo aquí.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(value = texto, onValueChange = { texto = it }, placeholder = { Text("hccontrol://emparejar?d=…") })
            }
        },
        confirmButton = { TextButton(onClick = { onEnlace(texto) }, enabled = texto.isNotBlank()) { Text("Emparejar") } },
        dismissButton = { TextButton(onClick = onCerrar) { Text("Cancelar") } },
    )
}

/** Estado vacío / error en lenguaje humano, con sus botones. */
@Composable
fun BannerConexion(
    estado: EstadoConexion,
    onReintentar: () -> Unit,
    onEscanear: () -> Unit,
    onPegar: () -> Unit,
    compacto: Boolean = false,
) {
    when (estado) {
        EstadoConexion.Conectado -> {}
        EstadoConexion.SinEmparejar -> Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Filled.QrCodeScanner, null, Modifier.size(44.dp))
                Text("Empareja tu PC", style = MaterialTheme.typography.titleLarge)
                Text(
                    "En tu PC haz doble clic en EMPAREJAR-CELULAR.bat y escanea el código QR que aparece.",
                    textAlign = TextAlign.Center,
                )
                Button(onClick = onEscanear) { Icon(Icons.Filled.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text("Escanear QR") }
                OutlinedButton(onClick = onPegar) { Text("Pegar enlace a mano") }
            }
        }
        is EstadoConexion.PcApagandose -> Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text(estado.texto, Modifier.padding(14.dp)) }
        EstadoConexion.Buscando, is EstadoConexion.Conectando -> Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.5.dp)
                Text(if (estado is EstadoConexion.Conectando) "Conectando con tu PC…" else "Buscando tu PC en la WiFi…")
            }
        }
        is EstadoConexion.Error -> Surface(
            color = MaterialTheme.colorScheme.errorContainer,
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Column(Modifier.padding(if (compacto) 12.dp else 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(if (estado.reemparejar) Icons.Filled.SearchOff else Icons.Filled.CloudOff, null)
                    Text(estado.mensaje, style = MaterialTheme.typography.bodyMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (estado.reemparejar) {
                        Button(onClick = onEscanear) { Text("Escanear QR") }
                        OutlinedButton(onClick = onPegar) { Text("Pegar enlace") }
                    } else {
                        Button(onClick = onReintentar) { Icon(Icons.Filled.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Reintentar") }
                    }
                }
            }
        }
    }
}

@Composable
fun Seccion(titulo: String) {
    Text(
        titulo,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp),
    )
}

@Composable
fun EspacioV(alto: Int) = Spacer(Modifier.height(alto.dp))
