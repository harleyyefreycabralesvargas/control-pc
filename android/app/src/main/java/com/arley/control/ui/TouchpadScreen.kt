package com.arley.control.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.data.Ajustes
import com.arley.control.net.Aceleracion
import com.arley.control.net.ConexionPc
import com.arley.control.net.Diferencia
import com.arley.control.net.EstadoConexion
import com.arley.control.net.cmd
import com.arley.control.portapapeles.Fijados
import com.arley.control.teclado.TeclasIme
import kotlin.math.abs
import kotlin.math.hypot
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Las teclas de volumen del celular controlan el PC solo mientras esta pestaña está abierta. */
object TeclasVolumen {
    @Volatile var activo = false
}

private const val LARGO_MS = 380L
/** Unidades de rueda (120 = una muesca) por cada dp que se arrastran los dedos. */
internal const val RUEDA_POR_DP = 4f

private enum class Modo { PENDIENTE, MOVER, ARRASTRAR, DOS }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TouchpadScreen(con: ConexionPc, ajustes: Ajustes, fijados: Fijados, mensaje: (String) -> Unit, banner: @Composable () -> Unit) {
    val estado by con.estado.collectAsStateWithLifecycle()
    val barraAjuste by ajustes.barraTeclas.collectAsStateWithLifecycle()
    val sens by ajustes.sensibilidad.collectAsStateWithLifecycle()
    val natural by ajustes.scrollNatural.collectAsStateWithLifecycle()
    val botones by ajustes.botonesTouchpad.collectAsStateWithLifecycle()
    val conectado = estado == EstadoConexion.Conectado
    var presentacion by remember { mutableStateOf(false) }
    var teclado by remember { mutableStateOf(false) }
    var barraManual by remember { mutableStateOf(false) }
    var hoja by remember { mutableStateOf(false) }
    val teclas = remember { EstadoTeclas() }
    val view = LocalView.current
    // La barra va pegada encima del teclado del celular (o cuando se pide con su botón).
    val barraVisible = barraAjuste && (WindowInsets.isImeVisible || barraManual)

    if (presentacion) {
        Presentacion(con) { presentacion = false }
        return
    }

    Column(Modifier.fillMaxSize()) {
        if (!conectado) banner()
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Touchpad", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            MenuAtajos(con)
            Spacer(Modifier.width(6.dp))
            if (barraAjuste) {
                FilledTonalIconButton(onClick = { Hap.toque(view); barraManual = !barraManual }) { Icon(Icons.Filled.Terminal, "Barra de teclas") }
                Spacer(Modifier.width(6.dp))
            }
            FilledTonalIconButton(onClick = { Hap.toque(view); presentacion = true }) { Icon(Icons.Filled.Slideshow, "Modo presentación") }
            Spacer(Modifier.width(6.dp))
            FilledTonalIconButton(onClick = { Hap.toque(view); teclado = !teclado }) {
                Icon(if (teclado) Icons.Filled.KeyboardHide else Icons.Filled.Keyboard, "Teclado del celular")
            }
        }

        Superficie(con, sens, natural, conectado, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp))

        if (botones) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BotonMouse("Clic izquierdo", "izq", con, Modifier.weight(1f))
                BotonMouse("Clic derecho", "der", con, Modifier.weight(1f))
            }
        }
        if (barraVisible) BarraTeclas(con, teclas, onPortapapeles = { hoja = true })
        CampoTeclado(con, teclado, { teclado = false }, teclas)
    }
    if (hoja) HojaPortapapeles(con, fijados, mensaje) { hoja = false }
}

@Composable
private fun Superficie(con: ConexionPc, sens: Float, scrollNatural: Boolean, conectado: Boolean, modifier: Modifier) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val sensActual by rememberUpdatedState(sens)
    val naturalActual by rememberUpdatedState(scrollNatural)
    val inercia = remember { arrayOfNulls<Job>(1) }
    val colorBorde = MaterialTheme.colorScheme.outlineVariant

    Box(
        modifier
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(BorderStroke(1.dp, colorBorde), MaterialTheme.shapes.large)
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    inercia[0]?.cancel()
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val t0 = SystemClock.uptimeMillis()
                    val pos0 = down.position
                    var modo = Modo.PENDIENTE
                    var maxDedos = 1
                    var scrolleo = false
                    var movDos = 0f
                    var acumX = 0f
                    var acumY = 0f
                    var vx = 0f
                    var vy = 0f
                    var ultimoMov = 0L
                    var abajo = false
                    try {
                        while (true) {
                            val resta = if (modo == Modo.PENDIENTE && maxDedos == 1) LARGO_MS - (SystemClock.uptimeMillis() - t0) else Long.MAX_VALUE / 4
                            val ev = if (resta <= 0) null else withTimeoutOrNull(resta) { awaitPointerEvent() }
                            if (ev == null) {
                                // Se mantuvo pulsado sin mover: empieza el arrastre (botón abajo).
                                if (modo == Modo.PENDIENTE && maxDedos == 1) {
                                    modo = Modo.ARRASTRAR
                                    abajo = true
                                    con.enviar(cmd("boton", "b" to "izq", "a" to "abajo"))
                                    Hap.largo(view)
                                }
                                continue
                            }
                            val presionados = ev.changes.filter { it.pressed }
                            if (presionados.size > maxDedos) maxDedos = presionados.size
                            if (presionados.size >= 2 && modo != Modo.DOS && modo != Modo.ARRASTRAR) modo = Modo.DOS

                            if (presionados.isNotEmpty()) {
                                if (modo == Modo.PENDIENTE) {
                                    val c = presionados[0]
                                    if (hypot(c.position.x - pos0.x, c.position.y - pos0.y) > slop) modo = Modo.MOVER
                                }
                                when (modo) {
                                    Modo.MOVER, Modo.ARRASTRAR -> {
                                        val c = presionados[0]
                                        val d = c.positionChange()
                                        val dt = (c.uptimeMillis - c.previousUptimeMillis).toFloat()
                                        val (mx, my) = Aceleracion.aplicar(d.x / density, d.y / density, dt, sensActual)
                                        con.moverMouse(mx, my)
                                    }
                                    Modo.DOS -> {
                                        var dx = 0f
                                        var dy = 0f
                                        var dt = 1f
                                        for (c in presionados) {
                                            val d = c.positionChange()
                                            dx += d.x; dy += d.y
                                            dt = (c.uptimeMillis - c.previousUptimeMillis).toFloat().coerceAtLeast(1f)
                                        }
                                        dx = dx / presionados.size / density
                                        dy = dy / presionados.size / density
                                        movDos += hypot(dx, dy) * density
                                        if (movDos > slop * 1.2f) scrolleo = true
                                        if (scrolleo) {
                                            val ux = (if (naturalActual) -dx else dx) * RUEDA_POR_DP
                                            val uy = (if (naturalActual) dy else -dy) * RUEDA_POR_DP
                                            acumX += ux; acumY += uy
                                            vx = 0.6f * vx + 0.4f * (ux / dt)
                                            vy = 0.6f * vy + 0.4f * (uy / dt)
                                            ultimoMov = SystemClock.uptimeMillis()
                                            val sx = acumX.toInt()
                                            val sy = acumY.toInt()
                                            if (sx != 0 || sy != 0) {
                                                acumX -= sx; acumY -= sy
                                                con.enviar(cmd("rueda", "y" to sy, "x" to sx))
                                            }
                                        }
                                    }
                                    Modo.PENDIENTE -> {}
                                }
                            }
                            ev.changes.forEach { it.consume() }
                            if (ev.changes.all { !it.pressed }) break
                        }
                    } finally {
                        if (abajo) con.enviar(cmd("boton", "b" to "izq", "a" to "arriba"))
                    }
                    val dur = SystemClock.uptimeMillis() - t0
                    when {
                        modo == Modo.PENDIENTE && maxDedos == 1 -> { con.enviar(cmd("boton", "b" to "izq", "a" to "click")); Hap.toque(view) }
                        modo == Modo.DOS && !scrolleo && dur < 450 -> { con.enviar(cmd("boton", "b" to "der", "a" to "click")); Hap.toque(view) }
                        modo == Modo.DOS && scrolleo && SystemClock.uptimeMillis() - ultimoMov < 90 && (abs(vx) > 0.25f || abs(vy) > 0.25f) -> {
                            // Inercia corta: sigue deslizando y frena.
                            val job = scope.launch {
                                var ax = vx; var ay = vy
                                var rx = 0f; var ry = 0f
                                while (isActive && (abs(ax) > 0.05f || abs(ay) > 0.05f)) {
                                    rx += ax * 16; ry += ay * 16
                                    val sx = rx.toInt(); val sy = ry.toInt()
                                    if (sx != 0 || sy != 0) { rx -= sx; ry -= sy; con.enviar(cmd("rueda", "y" to sy, "x" to sx)) }
                                    ax *= 0.9f; ay *= 0.9f
                                    delay(16)
                                }
                            }
                            inercia[0] = job
                        }
                    }
                }
            }
    ) {
        Text(
            if (conectado) "Mueve un dedo · toca = clic\nDos dedos: toca = clic derecho, arrastra = scroll\nMantén y mueve = arrastrar"
            else "Sin conexión con el PC",
            modifier = Modifier.align(Alignment.Center).padding(24.dp).alpha(0.45f),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun BotonMouse(texto: String, boton: String, con: ConexionPc, modifier: Modifier) {
    val view = LocalView.current
    Box(
        modifier
            .height(56.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .pointerInput(boton) {
                detectTapGestures(onPress = {
                    Hap.toque(view)
                    con.enviar(cmd("boton", "b" to boton, "a" to "abajo"))
                    try { tryAwaitRelease() } finally { con.enviar(cmd("boton", "b" to boton, "a" to "arriba")) }
                })
            },
        contentAlignment = Alignment.Center,
    ) { Text(texto, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer) }
}

/** Los atajos de siempre (Ctrl+C, Alt+Tab, Win+D…) en un menú: la fila de teclas ahora es la [BarraTeclas]. */
@Composable
private fun MenuAtajos(con: ConexionPc) {
    val view = LocalView.current
    var abierto by remember { mutableStateOf(false) }
    var confirmaAltF4 by remember { mutableStateOf(false) }
    LaunchedEffect(confirmaAltF4) { if (confirmaAltF4) { delay(3000); confirmaAltF4 = false } }

    fun tecla(k: String, vararg mods: String) {
        Hap.toque(view)
        con.enviar(cmd("tecla", "k" to k, "mods" to mods.toList()))
    }

    Box {
        FilledTonalIconButton(onClick = { Hap.toque(view); abierto = true }) { Icon(Icons.Filled.Bolt, "Atajos") }
        DropdownMenu(abierto, { abierto = false; confirmaAltF4 = false }) {
            val atajos = listOf<Pair<String, () -> Unit>>(
                "Ctrl+C" to { tecla("c", "ctrl") },
                "Ctrl+V" to { tecla("v", "ctrl") },
                "Ctrl+Z" to { tecla("z", "ctrl") },
                "Alt+Tab" to { tecla("tab", "alt") },
                "Win+D (escritorio)" to { tecla("d", "win") },
                "Imprimir pantalla" to { tecla("imprpant") },
                "F5" to { tecla("f5") },
                "F11" to { tecla("f11") },
            )
            atajos.forEach { (t, f) -> DropdownMenuItem(text = { Text(t) }, onClick = { abierto = false; f() }) }
            DropdownMenuItem(
                text = { Text(if (confirmaAltF4) "¿Cerrar la ventana? Toca otra vez" else "Alt+F4 (cerrar ventana)", color = if (confirmaAltF4) MaterialTheme.colorScheme.error else Color.Unspecified) },
                onClick = {
                    if (confirmaAltF4) { confirmaAltF4 = false; abierto = false; tecla("f4", "alt") } else { Hap.largo(view); confirmaAltF4 = true }
                },
            )
        }
    }
}

private const val SEMILLA = "            " // espacios: dejan "borrar" aunque el campo esté vacío

/** Campo invisible que abre el teclado del celular y manda lo escrito al PC (diferencias, sin duplicar). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CampoTeclado(con: ConexionPc, activo: Boolean, onCerrado: () -> Unit, teclas: EstadoTeclas? = null) {
    val foco = remember { FocusRequester() }
    val kb = LocalSoftwareKeyboardController.current
    var valor by remember { mutableStateOf(TextFieldValue(SEMILLA, TextRange(SEMILLA.length))) }
    var previo by remember { mutableStateOf(SEMILLA) }
    val imeVisible = WindowInsets.isImeVisible
    var vioIme by remember { mutableStateOf(false) }

    LaunchedEffect(activo) {
        if (activo) { foco.requestFocus(); kb?.show() } else kb?.hide()
    }
    LaunchedEffect(imeVisible) {
        if (imeVisible) vioIme = true else if (vioIme) { vioIme = false; onCerrado() }
    }

    if (!activo) return
    BasicTextField(
        value = valor,
        onValueChange = { nuevo ->
            val (borrar, escribir) = Diferencia.calcular(previo, nuevo.text)
            // Ctrl/Alt/Shift pegajosos de la barra: se aplican a la próxima letra (Ctrl + "c" = Ctrl+C) o a un borrar (Ctrl+⌫).
            val mods = if (teclas != null && (borrar > 0 || escribir.isNotEmpty())) teclas.tomar() else emptyList()
            if (mods.isNotEmpty()) {
                val nombre = TeclasIme.nombreDe(escribir)
                if (escribir.isEmpty() && borrar > 0) {
                    con.enviar(cmd("tecla", "k" to "backspace", "mods" to mods))
                } else if (nombre != null && borrar == 0) {
                    con.enviar(cmd("tecla", "k" to nombre, "mods" to mods))
                } else {
                    // Sin tecla equivalente (ñ, signos…): se escribe como siempre, el modificador ya se gastó.
                    repeat(borrar.coerceAtMost(60)) { con.enviar(cmd("tecla", "k" to "backspace")) }
                    if (escribir.isNotEmpty()) con.enviar(cmd("texto", "t" to escribir))
                }
                // El IME vuelve a empezar: así no corrige/reemplaza la letra que ya se mandó como atajo.
                previo = SEMILLA
                valor = TextFieldValue(SEMILLA, TextRange(SEMILLA.length))
                return@BasicTextField
            }
            repeat(borrar.coerceAtMost(60)) { con.enviar(cmd("tecla", "k" to "backspace")) }
            if (escribir.isNotEmpty()) {
                val partes = escribir.split('\n')
                partes.forEachIndexed { i, p ->
                    if (p.isNotEmpty()) con.enviar(cmd("texto", "t" to p))
                    if (i < partes.lastIndex) con.enviar(cmd("tecla", "k" to "enter"))
                }
            }
            previo = nuevo.text
            valor = if (nuevo.composition == null && (nuevo.text.length < 4 || nuevo.text.length > 160)) {
                previo = SEMILLA
                TextFieldValue(SEMILLA, TextRange(SEMILLA.length))
            } else nuevo
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = true, keyboardType = KeyboardType.Text, imeAction = ImeAction.Default),
        modifier = Modifier.size(1.dp).alpha(0f).focusRequester(foco),
    )
}

@Composable
private fun Presentacion(con: ConexionPc, onSalir: () -> Unit) {
    val view = LocalView.current
    fun tecla(k: String) { Hap.toque(view); con.enviar(cmd("tecla", "k" to k)) }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Presentación", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = onSalir) { Text("Salir") }
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { tecla("izquierda") }, modifier = Modifier.weight(1f).fillMaxSize(), shape = MaterialTheme.shapes.large) {
                Icon(Icons.Filled.ArrowBack, "Anterior", Modifier.size(72.dp))
            }
            Button(onClick = { tecla("derecha") }, modifier = Modifier.weight(1f).fillMaxSize(), shape = MaterialTheme.shapes.large) {
                Icon(Icons.Filled.ArrowForward, "Siguiente", Modifier.size(72.dp))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton(onClick = { tecla("f5") }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Iniciar (F5)") }
            FilledTonalButton(onClick = { tecla("esc") }, modifier = Modifier.weight(1f).height(52.dp)) { Text("Terminar (Esc)") }
        }
    }
}
