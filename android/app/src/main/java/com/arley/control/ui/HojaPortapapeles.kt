package com.arley.control.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.net.ConexionPc
import com.arley.control.net.EstadoConexion
import com.arley.control.net.cmd
import com.arley.control.portapapeles.Fijados
import com.arley.control.portapapeles.FilaClip
import com.arley.control.portapapeles.ItemClip
import com.arley.control.portapapeles.ListaClip
import com.arley.control.portapapeles.Tiempo
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Hoja "Portapapeles": historial de lo que se copió en el PC + textos fijados (que viven en el celular).
 * Tocar una fila pega en el PC donde esté el cursor (clip_pegar) y cierra la hoja. Se refresca sola con el evento `clip`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HojaPortapapeles(con: ConexionPc, fijados: Fijados, mensaje: (String) -> Unit, onCerrar: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val estado by con.estado.collectAsStateWithLifecycle()
    val eventos by con.clipEventos.collectAsStateWithLifecycle()
    val pins by fijados.lista.collectAsStateWithLifecycle()
    val conectado = estado == EstadoConexion.Conectado

    var historial by remember { mutableStateOf<List<ItemClip>>(emptyList()) }
    var recibidoEn by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var reloj by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var agenteViejo by remember { mutableStateOf(false) }
    var errorCarga by remember { mutableStateOf<String?>(null) }
    var cargando by remember { mutableStateOf(false) }
    var consulta by remember { mutableStateOf("") }
    var nuevoFijado by remember { mutableStateOf(false) }

    suspend fun cargar() {
        if (!conectado) return
        cargando = true
        val r = con.pedir(cmd("clip_historial"))
        cargando = false
        if (r.ok) {
            agenteViejo = false; errorCarga = null
            historial = ListaClip.parsearHistorial(r.d, System.currentTimeMillis())
            recibidoEn = SystemClock.elapsedRealtime()
        } else if (ListaClip.agenteViejo(r.error)) {
            agenteViejo = true; errorCarga = null; historial = emptyList()
        } else errorCarga = r.error ?: "No pude leer el historial del PC."
    }

    // Al abrir, al conectar y cada vez que el PC copia algo.
    LaunchedEffect(conectado, eventos) { cargar() }
    // Las horas relativas ("hace 5 min") avanzan solas.
    LaunchedEffect(Unit) { while (true) { delay(30_000); reloj = SystemClock.elapsedRealtime() } }

    /** Texto completo de una fila (la del historial viene recortada a 300 caracteres). Null si no se pudo. */
    suspend fun textoCompleto(f: FilaClip): String? {
        if (!f.recortado) return f.texto
        val r = con.pedir(cmd("clip_item", "id" to f.id))
        return if (r.ok) r.d?.get("t")?.jsonPrimitive?.contentOrNull else { mensaje(r.error ?: "No pude leer ese elemento."); null }
    }

    suspend fun pegar(f: FilaClip) {
        var r = if (f.id != null) con.pedir(cmd("clip_pegar", "id" to f.id)) else con.pedir(cmd("clip_pegar", "t" to f.texto))
        if (!r.ok && f.id == null && ListaClip.agenteViejo(r.error)) {
            // Agente sin historial: lo mismo en dos pasos con lo que ya existía (clip_set + Ctrl+V).
            r = con.pedir(cmd("clip_set", "t" to f.texto))
            if (r.ok) { delay(150); r = con.pedir(cmd("tecla", "k" to "v", "mods" to listOf("ctrl"))) }
        }
        if (r.ok) { Hap.ok(view); onCerrar() } else { Hap.error(view); mensaje(r.error ?: "No se pudo pegar.") }
    }

    val filas = ListaClip.combinar(pins, historial, consulta)
    val edadExtra = (reloj - recibidoEn).coerceAtLeast(0)

    ModalBottomSheet(onDismissRequest = onCerrar, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).navigationBarsPadding().imePadding().padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Portapapeles", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { Hap.toque(view); nuevoFijado = true }) { Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Text(" Nuevo fijado") }
            }
            OutlinedTextField(
                value = consulta, onValueChange = { consulta = it }, singleLine = true,
                placeholder = { Text("Buscar") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (consulta.isNotEmpty()) IconButton(onClick = { consulta = "" }) { Icon(Icons.Filled.Close, "Borrar búsqueda") } },
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            when {
                agenteViejo -> Aviso("Actualiza el agente del PC para ver el historial. Tus fijados siguen funcionando.")
                errorCarga != null -> Aviso(errorCarga!!)
                !conectado -> Aviso("Sin conexión con el PC: puedes ver y copiar tus fijados, pero no pegar.")
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (filas.isEmpty()) item {
                    Text(
                        when {
                            consulta.isNotBlank() -> "Sin resultados para \"$consulta\"."
                            cargando -> "Cargando…"
                            conectado && !agenteViejo -> "Aún no hay nada copiado en el PC. Lo que copies allá aparece aquí."
                            else -> "Aún no hay nada fijado. Usa \"Nuevo fijado\" para guardar comandos que uses mucho."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                items(filas, key = { (if (it.fijado) "f:" else "h:") + (it.id ?: it.texto) }) { f ->
                    FilaPortapapeles(
                        f, edadExtra,
                        onPegar = { Hap.toque(view); scope.launch { pegar(f) } },
                        onCopiar = {
                            scope.launch {
                                val t = textoCompleto(f)
                                if (t != null) { ctx.copiar(t); Hap.ok(view); mensaje("Copiado en tu celular") }
                            }
                        },
                        onFijar = {
                            if (f.fijado) { fijados.quitar(f.texto); mensaje("Ya no está fijado") }
                            else scope.launch {
                                val t = textoCompleto(f)
                                if (t != null) { if (fijados.agregar(t)) mensaje("Fijado") else mensaje("No se pudo fijar (vacío o muy largo).") }
                            }
                        },
                        onBorrar = {
                            if (f.fijado) fijados.quitar(f.texto)
                            else scope.launch {
                                val r = con.pedir(cmd("clip_borrar", "id" to f.id))
                                if (r.ok) cargar() else mensaje(r.error ?: "No se pudo borrar.")
                            }
                        },
                    )
                }
            }
        }
    }

    if (nuevoFijado) DialogoNuevoFijado(onCerrar = { nuevoFijado = false }) { t ->
        nuevoFijado = false
        if (fijados.agregar(t)) mensaje("Fijado") else mensaje("No se pudo fijar (vacío o muy largo).")
    }
}

@Composable
private fun Aviso(texto: String) {
    Card(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        shape = MaterialTheme.shapes.medium,
    ) { Text(texto, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium) }
}

@Composable
private fun FilaPortapapeles(f: FilaClip, edadExtraMs: Long, onPegar: () -> Unit, onCopiar: () -> Unit, onFijar: () -> Unit, onBorrar: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onPegar),
        colors = CardDefaults.cardColors(containerColor = if (f.fijado) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(f.texto, maxLines = 3, overflow = TextOverflow.Ellipsis, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                Text(
                    if (f.fijado) "Fijado" else Tiempo.relativo((f.edadMs ?: 0) + edadExtraMs),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onCopiar) { Icon(Icons.Filled.ContentCopy, "Copiar en el celular") }
            IconButton(onClick = onFijar) {
                Icon(if (f.fijado) Icons.Filled.Star else Icons.Filled.StarBorder, if (f.fijado) "Quitar de fijados" else "Fijar", tint = if (f.fijado) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onBorrar) { Icon(Icons.Filled.Delete, "Borrar") }
        }
    }
}

@Composable
private fun DialogoNuevoFijado(onCerrar: () -> Unit, onGuardar: (String) -> Unit) {
    var texto by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCerrar,
        title = { Text("Nuevo fijado") },
        text = {
            OutlinedTextField(
                value = texto, onValueChange = { texto = it }, placeholder = { Text("git status") },
                minLines = 1, maxLines = 6, modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onGuardar(texto) }, enabled = texto.isNotBlank()) { Text("Fijar") } },
        dismissButton = { TextButton(onClick = onCerrar) { Text("Cancelar") } },
    )
}
