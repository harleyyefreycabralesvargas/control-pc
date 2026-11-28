package com.arley.control.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.BrightnessMedium
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.TvOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.net.AnimacionMedidor
import com.arley.control.net.ConexionPc
import com.arley.control.net.EstadoConexion
import com.arley.control.net.cmd
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun InicioScreen(con: ConexionPc, mensaje: (String) -> Unit, banner: @Composable () -> Unit) {
    val estadoCon by con.estado.collectAsStateWithLifecycle()
    val pc by con.estadoPc.collectAsStateWithLifecycle()
    val nombre by con.nombrePc.collectAsStateWithLifecycle()
    val programado by con.apagadoProgramado.collectAsStateWithLifecycle()
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val conectado = estadoCon == EstadoConexion.Conectado

    fun ejecutar(c: kotlinx.serialization.json.JsonObject, ok: String? = null, tras: (() -> Unit)? = null) {
        Hap.toque(view)
        scope.launch {
            val r = con.pedir(c)
            if (r.ok) {
                Hap.ok(view); ok?.let(mensaje); tras?.invoke()
                val a = c["a"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                if (c["c"]?.toString() == "\"energia\"" && c["seg"] == null) when (a) {
                    "apagar" -> con.energiaOk("El PC se está apagando…")
                    "reiniciar" -> con.energiaOk("El PC se está reiniciando…")
                    "suspender", "hibernar" -> con.energiaOk("El PC se suspendió.")
                }
            } else { Hap.error(view); mensaje(r.error ?: "No se pudo.") }
        }
    }

    var hojaEnergia by remember { mutableStateOf<String?>(null) } // "apagar" | "reiniciar"
    var confirmaCerrar by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        banner()
        AvisoEscritorio(con) // "Tu PC está bloqueado" + Desbloquear, o aviso de UAC (agente v1.2+)

        // --- Tarjeta del PC ---
        Card(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            shape = MaterialTheme.shapes.large,
        ) {
            Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Filled.DesktopWindows, null, Modifier.size(46.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(11.dp).clip(CircleShape).background(if (conectado) Color(0xFF22C55E) else Color(0xFFEF4444)))
                        Text(
                            nombre ?: con.estadoNombreGuardado(),
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val v = pc?.ventana
                    Text(
                        when {
                            !conectado -> "Sin conexión"
                            v?.app.isNullOrBlank() && v?.titulo.isNullOrBlank() -> "Conectado"
                            else -> listOfNotNull(v?.app?.takeIf { it.isNotBlank() }, v?.titulo?.takeIf { it.isNotBlank() }).joinToString(" · ")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // --- Medidores ---
        pc?.let { e ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Medidor("CPU", (e.cpu / 100).toFloat(), "${e.cpu.toInt()}%", MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                val ram = e.ram
                if (ram != null && ram.total > 0) {
                    Medidor("RAM", (ram.usada / ram.total).toFloat(), "${(ram.usada / ram.total * 100).toInt()}%", MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                }
                val d = e.disco
                if (d != null && d.total > 0) {
                    val usado = (d.total - d.libre) / d.total
                    Medidor("Disco", usado.toFloat(), "${d.libre.toInt()} GB", MaterialTheme.colorScheme.primary, Modifier.weight(1f), "libres")
                }
                e.bateria?.let { b ->
                    Medidor("Batería", (b.n / 100).toFloat(), "${b.n.toInt()}%", if (b.n < 20 && !b.cargando) Color(0xFFEF4444) else MaterialTheme.colorScheme.secondary, Modifier.weight(1f), rayo = b.cargando)
                }
            }
        }

        // --- Multimedia ---
        Seccion("Multimedia")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BotonMedia(Icons.Filled.SkipPrevious, "Anterior", conectado, Modifier.weight(1f)) { ejecutar(cmd("media", "k" to "anterior")) }
            BotonMedia(Icons.Filled.PlayArrow, "Reproducir o pausar", conectado, Modifier.weight(1.4f), principal = true) { ejecutar(cmd("media", "k" to "play")) }
            BotonMedia(Icons.Filled.SkipNext, "Siguiente", conectado, Modifier.weight(1f)) { ejecutar(cmd("media", "k" to "siguiente")) }
        }

        // --- Volumen ---
        var localVol by remember { mutableFloatStateOf(50f) }
        var arrastrando by remember { mutableStateOf(false) }
        var soltadoEn by remember { mutableLongStateOf(0L) }
        var tick by remember { mutableIntStateOf(0) }
        var ultimoEnvio by remember { mutableLongStateOf(0L) }
        LaunchedEffect(soltadoEn) { if (soltadoEn > 0) { delay(2600); tick++ } }
        val real = pc?.volumen?.toFloat()
        val usaLocal = tick < 0 || arrastrando || System.currentTimeMillis() - soltadoEn < 2500 || real == null
        val mostrado = if (usaLocal) localVol else real!!
        val silencio = pc?.mute == true

        Seccion("Volumen")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = { ejecutar(cmd("volumen", "mute" to true)) }, enabled = conectado, modifier = Modifier.size(56.dp)) {
                Icon(if (silencio) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp, if (silencio) "Quitar el silencio" else "Silenciar", Modifier.size(28.dp))
            }
            Slider(
                value = mostrado.coerceIn(0f, 100f),
                onValueChange = {
                    if (!arrastrando) Hap.tic(view)
                    arrastrando = true; localVol = it
                    val t = System.currentTimeMillis()
                    if (t - ultimoEnvio > 60) { ultimoEnvio = t; con.enviar(cmd("volumen", "n" to it.toInt())) }
                },
                onValueChangeFinished = {
                    arrastrando = false; soltadoEn = System.currentTimeMillis()
                    con.enviar(cmd("volumen", "n" to localVol.toInt()))
                },
                valueRange = 0f..100f,
                enabled = conectado,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { contentDescription = "Volumen" },
            )
            Text("${mostrado.toInt()}", Modifier.width(36.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.titleMedium)
        }

        // --- Brillo ---
        pc?.brillo?.let { brilloReal ->
            var localBr by remember { mutableFloatStateOf(brilloReal.toFloat()) }
            var arrBr by remember { mutableStateOf(false) }
            var soltBr by remember { mutableLongStateOf(0L) }
            var envBr by remember { mutableLongStateOf(0L) }
            val usaBr = arrBr || System.currentTimeMillis() - soltBr < 2500
            Seccion("Brillo")
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.BrightnessMedium, null, Modifier.padding(horizontal = 16.dp).size(28.dp))
                Slider(
                    value = (if (usaBr) localBr else brilloReal.toFloat()).coerceIn(0f, 100f),
                    onValueChange = {
                        arrBr = true; localBr = it
                        val t = System.currentTimeMillis()
                        if (t - envBr > 150) { envBr = t; con.enviar(cmd("brillo", "n" to it.toInt())) }
                    },
                    onValueChangeFinished = { arrBr = false; soltBr = System.currentTimeMillis(); con.enviar(cmd("brillo", "n" to localBr.toInt())) },
                    valueRange = 0f..100f,
                    enabled = conectado,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "Brillo" },
                )
            }
        }

        // --- Acciones rápidas ---
        Seccion("Acciones rápidas")
        val acciones = buildList {
            add(Triple(Icons.Filled.Lock, "Bloquear") { ejecutar(cmd("energia", "a" to "bloquear"), "PC bloqueado") })
            add(Triple(Icons.Filled.TvOff, "Apagar pantalla") { ejecutar(cmd("energia", "a" to "pantalla_off")) })
            add(Triple(Icons.Filled.Bedtime, "Suspender") { ejecutar(cmd("energia", "a" to "suspender"), "Suspendiendo el PC…") })
            add(Triple(Icons.Filled.RestartAlt, "Reiniciar") { hojaEnergia = "reiniciar" })
            add(Triple(Icons.Filled.PowerSettingsNew, "Apagar") { hojaEnergia = "apagar" })
            add(Triple(Icons.AutoMirrored.Filled.Logout, "Cerrar sesión") { confirmaCerrar = true })
        }
        acciones.chunked(3).forEach { fila ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                fila.forEach { (ic, txt, accion) -> AccionGrande(ic, txt, conectado, Modifier.weight(1f), accion) }
            }
        }
        if (programado) {
            Button(
                onClick = { ejecutar(cmd("energia", "a" to "cancelar"), "Apagado cancelado") { con.marcarApagadoProgramado(false) } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Icon(Icons.Filled.Cancel, null); Spacer(Modifier.width(8.dp)); Text("Cancelar apagado programado") }
        }
    }

    hojaEnergia?.let { accion ->
        var minutos by remember { mutableIntStateOf(0) }
        val verbo = if (accion == "apagar") "Apagar" else "Reiniciar"
        ModalBottomSheet(onDismissRequest = { hojaEnergia = null }) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$verbo el PC", style = MaterialTheme.typography.titleLarge)
                Text("¿Cuándo?", style = MaterialTheme.typography.bodyMedium)
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Ahora", 1 to "En 1 min", 5 to "En 5 min", 15 to "En 15 min", 30 to "En 30 min", 60 to "En 1 hora").forEach { (m, t) ->
                        FilterChip(selected = minutos == m, onClick = { Hap.tic(view); minutos = m }, label = { Text(t) })
                    }
                }
                Button(
                    onClick = {
                        val seg = minutos * 60
                        val c = if (seg > 0) cmd("energia", "a" to accion, "seg" to seg) else cmd("energia", "a" to accion)
                        hojaEnergia = null
                        ejecutar(c, if (seg > 0) "$verbo programado en $minutos min" else "$verbo…") { if (seg > 0) con.marcarApagadoProgramado(true) }
                    },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text(if (minutos == 0) "$verbo ahora" else "$verbo en $minutos min") }
                TextButton(onClick = { hojaEnergia = null }, modifier = Modifier.fillMaxWidth()) { Text("Cancelar") }
            }
        }
    }

    if (confirmaCerrar) {
        AlertDialog(
            onDismissRequest = { confirmaCerrar = false },
            title = { Text("¿Cerrar sesión en el PC?") },
            text = { Text("Se cerrarán tus programas abiertos en el PC. Guarda tu trabajo antes.") },
            confirmButton = {
                TextButton(onClick = { confirmaCerrar = false; ejecutar(cmd("energia", "a" to "cerrar_sesion"), "Cerrando sesión…") }) { Text("Cerrar sesión") }
            },
            dismissButton = { TextButton(onClick = { confirmaCerrar = false }) { Text("Cancelar") } },
        )
    }
}

private fun ConexionPc.estadoNombreGuardado(): String = nombreGuardado()

@Composable
private fun BotonMedia(icono: ImageVector, desc: String, activo: Boolean, modifier: Modifier, principal: Boolean = false, onClick: () -> Unit) {
    val colores = if (principal) IconButtonDefaults.filledIconButtonColors() else IconButtonDefaults.filledTonalIconButtonColors()
    androidx.compose.material3.FilledIconButton(onClick = onClick, enabled = activo, modifier = modifier.height(64.dp), colors = colores, shape = MaterialTheme.shapes.large) {
        Icon(icono, desc, Modifier.size(34.dp))
    }
}

@Composable
private fun AccionGrande(icono: ImageVector, texto: String, activo: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val v = LocalView.current
    Card(
        modifier = modifier.aspectRatio(1.05f).clip(MaterialTheme.shapes.large).clickable(enabled = activo) { Hap.toque(v); onClick() },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (activo) 1f else 0.5f)),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icono, null, Modifier.size(38.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(8.dp))
            Text(texto, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center, maxLines = 2)
        }
    }
}

@Composable
private fun Medidor(titulo: String, fraccion: Float, centro: String, color: Color, modifier: Modifier, subtitulo: String? = null, rayo: Boolean = false) {
    // Solo se anima un cambio apreciable; los vaivenes de 1-2 % (CPU cada 2 s) se pintan directos: sin animación no hay cuadros de más.
    val destino = fraccion.coerceIn(0f, 1f)
    val previo = remember { floatArrayOf(destino) }
    val animada by animateFloatAsState(destino, if (AnimacionMedidor.animar(previo[0], destino)) tween(500) else snap(), label = "medidor")
    SideEffect { previo[0] = destino }
    val pista = MaterialTheme.colorScheme.surfaceVariant
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                // 20 segmentos separados por un hueco: se enciende uno por cada 5 % (como el medidor de un equipo de audio).
                val grosor = 9.dp.toPx()
                val lado = size.minDimension - grosor
                val tl = Offset((size.width - lado) / 2, (size.height - lado) / 2)
                val n = 20
                val paso = 270f / n
                val huecoGrados = 3.5f
                for (i in 0 until n) {
                    val encendido = (i + 1) <= Math.round(animada * n)
                    drawArc(if (encendido) color else pista, 135f + i * paso + huecoGrados / 2, paso - huecoGrados, false, tl, Size(lado, lado), style = Stroke(grosor, cap = StrokeCap.Butt))
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (rayo) Icon(Icons.Filled.FlashOn, "Cargando", Modifier.size(14.dp), tint = color)
                Text(centro, fontSize = 13.sp, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                if (subtitulo != null) Text(subtitulo, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(titulo, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
