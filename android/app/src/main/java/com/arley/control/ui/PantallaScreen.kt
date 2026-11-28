package com.arley.control.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.data.Ajustes
import com.arley.control.net.Aceleracion
import com.arley.control.net.AutoCalidad
import com.arley.control.net.Calidad
import com.arley.control.net.ConexionPc
import com.arley.control.net.EstadoConexion
import com.arley.control.net.Encuadre
import com.arley.control.net.MapaPantalla
import com.arley.control.net.ModoPantalla
import com.arley.control.net.NivelPantalla
import com.arley.control.net.cmd
import com.arley.control.net.nivelPara
import com.arley.control.portapapeles.Fijados
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.withFrameNanos

private const val MSG_BLOQUEADA = "No se pudo capturar la pantalla del PC. Reintentando…"
private const val LARGO_PANTALLA_MS = 400L
private const val DOBLE_TOQUE_MS = 300L
private const val DOBLE_DOS_DEDOS_MS = 500L

/** Un cuadro ya decodificado listo para dibujar. */
class Fotograma(val imagen: ImageBitmap, val n: Int, val w: Int, val h: Int)

/**
 * Recibe los cuadros del PC (decodifica en segundo plano, reutiliza bitmaps), manda `pantalla_ack` justo después
 * de dibujar cada uno, mide fps/latencia y, en modo Auto, ajusta ancho/calidad/fps con `pantalla_cfg`.
 */
class VisorPantalla(private val con: ConexionPc) {
    var fotograma by mutableStateOf<Fotograma?>(null)
    var fps by mutableIntStateOf(0)
    var latenciaMs by mutableIntStateOf(0)
    var fallo by mutableStateOf<String?>(null)
    var calidad by mutableStateOf(Calidad.AUTO)

    private val auto = AutoCalidad()
    private val pool = arrayOfNulls<Bitmap>(3)
    private var idx = 0
    @Volatile private var ultimoN = 0
    private val contados = AtomicInteger(0)

    /** Con datos móviles, Auto se queda en Ahorro (ver la pantalla en Alta gasta ~1 MB/s). */
    private var enDatos = false
    private var ahorroBat = false
    private fun nivelActual(): NivelPantalla = nivelPara(calidad, enDatos, ahorroBat, auto.nivel)

    private fun enviarCfg() {
        val n = nivelActual()
        con.enviar(cmd("pantalla_cfg", "ancho" to n.ancho, "calidad" to n.calidad, "fps" to n.fps))
    }

    /** Corre mientras la pestaña está a la vista y hay conexión; al cancelarse, el que llama manda `pantalla_fin`. */
    suspend fun correr() = coroutineScope {
        while (con.cuadros.tryReceive().isSuccess) { /* descarta cuadros de una sesión anterior */ }
        ultimoN = 0
        contados.set(0)
        enDatos = con.enDatosMoviles()
        ahorroBat = con.ahorroBateria()
        while (true) {
            val n = nivelActual()
            val r = con.pedir(cmd("pantalla_ini", "ancho" to n.ancho, "calidad" to n.calidad, "fps" to n.fps), 8000)
            if (r.ok) { fallo = null; break }
            fallo = r.error ?: "No pude abrir la pantalla del PC."
            delay(2000)
        }
        var procesoEma = 0f
        launch {
            var latEma = 0f
            while (true) {
                delay(1000)
                fps = contados.getAndSet(0)
                val t0 = SystemClock.elapsedRealtime()
                // pantalla_ack con "r": el PC responde enseguida, y la respuesta viaja detrás de los cuadros en cola.
                val resp = con.pedir(cmd("pantalla_ack", "n" to ultimoN), 3000)
                val rtt = (SystemClock.elapsedRealtime() - t0).toFloat()
                if (!resp.ok && rtt < 2900f) continue // sin conexión: no es una medida
                latEma = if (latEma == 0f) rtt else 0.6f * latEma + 0.4f * rtt
                latenciaMs = latEma.toInt()
                val datos = con.enDatosMoviles()
                val bat = con.ahorroBateria()
                if (datos != enDatos || bat != ahorroBat) { enDatos = datos; ahorroBat = bat; if (calidad == Calidad.AUTO) enviarCfg(); continue }
                if (calidad == Calidad.AUTO && !enDatos && !ahorroBat) {
                    if (auto.muestra(latEma, procesoEma, SystemClock.elapsedRealtime()) != null) enviarCfg()
                }
            }
        }
        launch { snapshotFlow { calidad }.drop(1).collect { enviarCfg() } }
        for (c in con.cuadros) {
            val bmp = withContext(Dispatchers.Default) { decodificar(c.b64, c.w, c.h) }
            if (bmp != null) {
                fotograma = Fotograma(bmp.asImageBitmap(), c.n, c.w, c.h)
                withFrameNanos { } // espera a que se dibuje
            }
            ultimoN = c.n
            con.enviar(cmd("pantalla_ack", "n" to c.n))
            contados.incrementAndGet()
            procesoEma = 0.7f * procesoEma + 0.3f * (SystemClock.elapsedRealtime() - c.recibidoMs).toFloat()
        }
    }

    private fun decodificar(b64: String, w: Int, h: Int): Bitmap? {
        val bytes = try { Base64.decode(b64, Base64.DEFAULT) } catch (_: IllegalArgumentException) { return null }
        val i = idx
        idx = (idx + 1) % pool.size
        val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val viejo = pool[i]
        if (viejo != null && !viejo.isRecycled && viejo.isMutable && viejo.width == w && viejo.height == h) opts.inBitmap = viejo
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: IllegalArgumentException) {
            opts.inBitmap = null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }
        pool[i] = bmp
        return bmp
    }
}

private tailrec fun Context.actividad(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.actividad()
    else -> null
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun PantallaScreen(
    con: ConexionPc,
    ajustes: Ajustes,
    fijados: Fijados,
    completa: Boolean,
    onCompleta: (Boolean) -> Unit,
    mensaje: (String) -> Unit,
    banner: @Composable () -> Unit,
) {
    val estado by con.estado.collectAsStateWithLifecycle()
    val barraAjuste by ajustes.barraTeclas.collectAsStateWithLifecycle()
    val conectado = estado == EstadoConexion.Conectado
    val modo by ajustes.modoPantalla.collectAsStateWithLifecycle()
    val calidad by ajustes.calidadPantalla.collectAsStateWithLifecycle()
    val indicadores by ajustes.indicadoresPantalla.collectAsStateWithLifecycle()
    val sens by ajustes.sensibilidad.collectAsStateWithLifecycle()
    val natural by ajustes.scrollNatural.collectAsStateWithLifecycle()
    val bloqueada by con.errorPantalla.collectAsStateWithLifecycle()
    val view = LocalView.current
    val ctx = LocalContext.current
    val visor = remember { VisorPantalla(con) }
    SideEffect { visor.calidad = calidad }

    var enc by remember { mutableStateOf(Encuadre()) }
    var teclado by remember { mutableStateOf(false) }
    var barraManual by remember { mutableStateOf(false) }
    var hoja by remember { mutableStateOf(false) }
    val teclas = remember { EstadoTeclas() }
    // La barra de teclas va pegada encima del teclado del celular y, con su botón, también sin él.
    val barraVisible = barraAjuste && conectado && (WindowInsets.isImeVisible || barraManual)
    var pista by remember { mutableStateOf<String?>(null) }

    // ---- ciclo de vida: pantalla_ini al entrar, pantalla_fin al salir / segundo plano / pantalla apagada ----
    val owner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) resumed = true
            if (e == Lifecycle.Event.ON_PAUSE) resumed = false
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(conectado, resumed) {
        if (!conectado || !resumed) return@LaunchedEffect
        try { visor.correr() } finally { con.enviar(cmd("pantalla_fin")) }
    }

    // La pantalla del celular se queda encendida SOLO mientras se ve la del PC (conectado y esta pestaña a la vista); al salir o perder la conexión se suelta.
    DisposableEffect(conectado) {
        view.keepScreenOn = conectado
        onDispose { view.keepScreenOn = false }
    }

    // ---- pantalla completa en horizontal ----
    DisposableEffect(completa) {
        val act = ctx.actividad()
        if (completa && act != null) {
            act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            val c = WindowCompat.getInsetsController(act.window, view)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (completa && act != null) {
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(act.window, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
    DisposableEffect(Unit) { onDispose { onCompleta(false) } }
    BackHandler(enabled = completa) { onCompleta(false) }
    LaunchedEffect(conectado) { if (!conectado) onCompleta(false) }

    LaunchedEffect(modo) {
        pista = if (modo == ModoPantalla.DIRECTO)
            "Toca = clic · Mantén = clic derecho · Mantén y arrastra = arrastrar\nDos dedos: pellizca = zoom, desliza = scroll"
        else
            "Mueve el dedo para mover el cursor · Toca = clic · Mantén = clic derecho\nDos dedos: pellizca = zoom, desliza = scroll"
        delay(5000)
        pista = null
    }

    Column(Modifier.fillMaxSize()) {
        if (!conectado && !completa) banner()
        if (!completa) AvisoEscritorio(con, mostrarSeguro = false) // la hoja de desbloqueo también sirve aquí
        Box(Modifier.weight(1f).fillMaxWidth().background(if (conectado) Color.Black else Color.Transparent)) {
            if (!conectado) {
                Text(
                    "Sin conexión con el PC",
                    modifier = Modifier.align(Alignment.Center).padding(24.dp).alpha(0.45f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                val f = visor.fotograma
                if (f != null) {
                    Image(
                        bitmap = f.imagen,
                        contentDescription = "Pantalla del PC",
                        contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.Low,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = enc.zoom; scaleY = enc.zoom
                            translationX = enc.tx; translationY = enc.ty
                        },
                    )
                } else if (!bloqueada) {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp))
                        Text(
                            visor.fallo ?: "Abriendo la pantalla del PC…",
                            color = Color.White.copy(alpha = 0.8f), modifier = Modifier.padding(top = 12.dp, start = 24.dp, end = 24.dp),
                            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                SuperficieGestos(con, visor, modo, sens, natural, enc, { enc = it }, Modifier.fillMaxSize())

                if (completa) AvisoEscritorio(con, Modifier.align(Alignment.BottomCenter), compacto = true, mostrarSeguro = false)

                if (bloqueada) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (f == null) 0f else 0.65f)), contentAlignment = Alignment.Center) {
                        Text(
                            MSG_BLOQUEADA, color = Color.White, textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(32.dp),
                        )
                    }
                }

                if (indicadores) {
                    Row(Modifier.align(Alignment.TopStart).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Etiqueta("${visor.fps} fps · ${visor.latenciaMs} ms")
                        if (enc.zoom > 1.02f) Etiqueta("%.1f× · volver a 1×".format(enc.zoom), onClick = { enc = Encuadre(); Hap.ok(view) })
                    }
                } else if (enc.zoom > 1.02f) {
                    Row(Modifier.align(Alignment.TopStart).padding(8.dp)) {
                        Etiqueta("%.1f× · volver a 1×".format(enc.zoom), onClick = { enc = Encuadre(); Hap.ok(view) })
                    }
                }

                BarraFlotante(
                    con = con, modo = modo, calidad = calidad, teclado = teclado, indicadores = indicadores, completa = completa,
                    barraTeclas = barraAjuste, barraVisible = barraVisible, onBarraTeclas = { barraManual = !barraManual },
                    onModo = { ajustes.modoPantalla(if (modo == ModoPantalla.DIRECTO) ModoPantalla.TOUCHPAD else ModoPantalla.DIRECTO) },
                    onCalidad = { ajustes.calidadPantalla(it) },
                    onTeclado = { teclado = !teclado },
                    onIndicadores = { ajustes.indicadoresPantalla(!indicadores) },
                    onCompleta = { onCompleta(!completa) },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                )

                pista?.let {
                    Etiqueta(it, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp), centrado = true)
                }
                CampoTeclado(con, teclado, { teclado = false }, teclas)
            }
        }
        if (barraVisible) BarraTeclas(con, teclas, onPortapapeles = { hoja = true })
    }
    if (hoja) HojaPortapapeles(con, fijados, mensaje) { hoja = false }
}

@Composable
private fun Etiqueta(texto: String, modifier: Modifier = Modifier, centrado: Boolean = false, onClick: (() -> Unit)? = null) {
    Text(
        texto,
        color = Color.White,
        fontSize = 12.sp,
        textAlign = if (centrado) TextAlign.Center else TextAlign.Start,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .then(if (onClick != null) Modifier.pointerInput(Unit) { detectTapGestures { onClick() } } else Modifier)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}

@Composable
private fun BarraFlotante(
    con: ConexionPc,
    modo: ModoPantalla,
    calidad: Calidad,
    teclado: Boolean,
    indicadores: Boolean,
    completa: Boolean,
    barraTeclas: Boolean,
    barraVisible: Boolean,
    onBarraTeclas: () -> Unit,
    onModo: () -> Unit,
    onCalidad: (Calidad) -> Unit,
    onTeclado: () -> Unit,
    onIndicadores: () -> Unit,
    onCompleta: () -> Unit,
    modifier: Modifier,
) {
    val view = LocalView.current
    var menuAtajos by remember { mutableStateOf(false) }
    var menuCalidad by remember { mutableStateOf(false) }
    val blanco = IconButtonDefaults.iconButtonColors(contentColor = Color.White)

    fun tecla(k: String, vararg mods: String) {
        Hap.toque(view)
        con.enviar(cmd("tecla", "k" to k, "mods" to mods.toList()))
    }

    Row(
        modifier
            .clip(RoundedCornerShape(28.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .pointerInput(Unit) { detectTapGestures { } } // los toques en la barra no llegan a la pantalla del PC
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { Hap.toque(view); onModo() }, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
            Icon(if (modo == ModoPantalla.DIRECTO) Icons.Filled.TouchApp else Icons.Filled.Mouse, null, Modifier.size(20.dp))
            Text(if (modo == ModoPantalla.DIRECTO) "  Tocar" else "  Touchpad", fontSize = 13.sp)
        }
        IconButton(onClick = { Hap.toque(view); onTeclado() }, colors = blanco) {
            Icon(if (teclado) Icons.Filled.KeyboardHide else Icons.Filled.Keyboard, "Teclado")
        }
        if (barraTeclas) IconButton(onClick = { Hap.toque(view); onBarraTeclas() }, colors = blanco) {
            Icon(Icons.Filled.Terminal, "Barra de teclas", Modifier.alpha(if (barraVisible) 1f else 0.7f))
        }
        Box {
            IconButton(onClick = { Hap.toque(view); menuAtajos = true }, colors = blanco) { Icon(Icons.Filled.Bolt, "Atajos") }
            DropdownMenu(menuAtajos, { menuAtajos = false }) {
                val atajos = listOf<Pair<String, () -> Unit>>(
                    "Ctrl+C" to { tecla("c", "ctrl") },
                    "Ctrl+V" to { tecla("v", "ctrl") },
                    "Ctrl+Z" to { tecla("z", "ctrl") },
                    "Alt+Tab" to { tecla("tab", "alt") },
                    "Win" to { tecla("win") },
                    "Esc" to { tecla("esc") },
                    "Enter" to { tecla("enter") },
                )
                atajos.forEach { (t, f) -> DropdownMenuItem(text = { Text(t) }, onClick = { menuAtajos = false; f() }) }
            }
        }
        Box {
            IconButton(onClick = { Hap.toque(view); menuCalidad = true }, colors = blanco) { Icon(Icons.Filled.HighQuality, "Calidad: ${calidad.etiqueta}") }
            DropdownMenu(menuCalidad, { menuCalidad = false }) {
                Calidad.entries.forEach { c ->
                    DropdownMenuItem(
                        text = { Text(c.etiqueta + when (c) { Calidad.AUTO -> " (se adapta a tu red)"; Calidad.ALTA -> " (más nítida)"; Calidad.AHORRO -> " (menos datos)" }) },
                        leadingIcon = { if (c == calidad) Icon(Icons.Filled.Check, null) },
                        onClick = { menuCalidad = false; onCalidad(c) },
                    )
                }
            }
        }
        IconButton(onClick = { Hap.toque(view); onIndicadores() }, colors = blanco) {
            Icon(Icons.Filled.Speed, if (indicadores) "Ocultar fps y latencia" else "Mostrar fps y latencia", Modifier.alpha(if (indicadores) 1f else 0.5f))
        }
        IconButton(onClick = { Hap.toque(view); onCompleta() }, colors = blanco) {
            Icon(if (completa) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen, if (completa) "Salir de pantalla completa" else "Pantalla completa horizontal")
        }
    }
}

private enum class Fase { PENDIENTE, LARGO, MOVER, ARRASTRAR, DOS }
private enum class Modo2 { NADA, PINCH, SCROLL }

/** Recuerda el último toque (para el doble toque) entre gestos. */
private class Memoria {
    var tapT = 0L; var tapX = 0f; var tapY = 0f; var tapFx = 0f; var tapFy = 0f
    var dosDedosT = 0L
}

/**
 * Capa invisible que interpreta los dedos. Modo DIRECTO: el toque va al punto tocado. Modo TOUCHPAD: el dedo mueve el
 * cursor de forma relativa. En ambos: dos dedos = pellizco (zoom 1×–5×) / desplazar la vista / scroll del PC.
 */
@Composable
private fun SuperficieGestos(
    con: ConexionPc,
    visor: VisorPantalla,
    modo: ModoPantalla,
    sens: Float,
    natural: Boolean,
    enc: Encuadre,
    onEnc: (Encuadre) -> Unit,
    modifier: Modifier,
) {
    val view = LocalView.current
    val densidad = LocalDensity.current.density
    val modoAct by rememberUpdatedState(modo)
    val sensAct by rememberUpdatedState(sens)
    val naturalAct by rememberUpdatedState(natural)
    val encAct by rememberUpdatedState(enc)
    val visorAct by rememberUpdatedState(visor)
    val onEncAct by rememberUpdatedState(onEnc)
    val mem = remember { Memoria() }

    Box(
        modifier.pointerInput(Unit) {
            val slop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                down.consume()
                val fotograma = visorAct.fotograma
                val cw = size.width.toFloat()
                val ch = size.height.toFloat()
                val iw = (fotograma?.w ?: 16).toFloat()
                val ih = (fotograma?.h ?: 10).toFloat()
                var e = encAct
                val directo = modoAct == ModoPantalla.DIRECTO
                val t0 = SystemClock.uptimeMillis()
                val pos0 = down.position

                fun frac(p: Offset, recortar: Boolean): Pair<Float, Float>? =
                    if (fotograma == null) null else MapaPantalla.aFraccion(p.x, p.y, cw, ch, iw, ih, e, recortar)

                fun clic(b: String) = con.enviar(cmd("boton", "b" to b, "a" to "click"))

                var fase = Fase.PENDIENTE
                var maxDedos = 1
                var largoSinMover = false
                var arrastrando = false
                var ultimaFrac: Pair<Float, Float>? = null
                var distPrev = 0f
                var cenPrev = Offset.Zero
                var acumDist = 0f
                var acumMov = 0f
                var modo2 = Modo2.NADA
                var t2 = 0L
                var rx = 0f
                var ry = 0f

                fun soltarArrastre() {
                    if (!arrastrando) return
                    arrastrando = false
                    if (directo) ultimaFrac?.let { con.moverAbsYa(it.first, it.second) }
                    con.enviar(cmd("boton", "b" to "izq", "a" to "arriba"))
                }

                fun moverDedo(ev: PointerEvent) {
                    val c = ev.changes.firstOrNull { it.pressed } ?: return
                    if (directo) {
                        frac(c.position, recortar = true)?.let { con.moverAbs(it.first, it.second); ultimaFrac = it }
                    } else {
                        val d = c.positionChange()
                        val dt = (c.uptimeMillis - c.previousUptimeMillis).toFloat()
                        val (mx, my) = Aceleracion.aplicar(d.x / densidad, d.y / densidad, dt, sensAct)
                        con.moverMouse(mx, my)
                    }
                }

                try {
                    while (true) {
                        val resta = if (fase == Fase.PENDIENTE && maxDedos == 1) LARGO_PANTALLA_MS - (SystemClock.uptimeMillis() - t0) else Long.MAX_VALUE / 4
                        val ev = if (resta <= 0) null else withTimeoutOrNull(resta) { awaitPointerEvent() }
                        if (ev == null) {
                            // Se mantuvo pulsado sin mover: vibra; si suelta ahora = clic derecho, si mueve = arrastrar.
                            if (fase == Fase.PENDIENTE && maxDedos == 1) {
                                fase = Fase.LARGO
                                largoSinMover = true
                                Hap.largo(view)
                                if (directo) frac(pos0, recortar = false)?.let { con.moverAbsYa(it.first, it.second); ultimaFrac = it }
                            }
                            continue
                        }
                        val presionados = ev.changes.filter { it.pressed }
                        if (presionados.size > maxDedos) maxDedos = presionados.size
                        if (presionados.size >= 2 && fase != Fase.DOS) {
                            soltarArrastre()
                            largoSinMover = false
                            fase = Fase.DOS
                            t2 = SystemClock.uptimeMillis()
                            distPrev = 0f
                        }

                        if (presionados.isNotEmpty()) {
                            when (fase) {
                                Fase.PENDIENTE -> {
                                    val c = presionados[0]
                                    if (hypot(c.position.x - pos0.x, c.position.y - pos0.y) > slop) {
                                        fase = Fase.MOVER
                                        if (!directo) moverDedo(ev)
                                    }
                                }
                                Fase.LARGO -> {
                                    val c = presionados[0]
                                    if (hypot(c.position.x - pos0.x, c.position.y - pos0.y) > slop) {
                                        // Mantener y arrastrar: botón abajo (en directo, donde empezó) y seguir al dedo.
                                        largoSinMover = false
                                        fase = Fase.ARRASTRAR
                                        arrastrando = true
                                        if (directo) frac(pos0, recortar = true)?.let { con.moverAbsYa(it.first, it.second); ultimaFrac = it }
                                        con.enviar(cmd("boton", "b" to "izq", "a" to "abajo"))
                                        moverDedo(ev)
                                    }
                                }
                                Fase.MOVER -> {
                                    if (directo) {
                                        // Un dedo sin mantener: si hay zoom, desplaza la vista; sin zoom no hace nada (no clic accidental).
                                        if (e.zoom > 1.02f) {
                                            val d = presionados[0].positionChange()
                                            e = MapaPantalla.desplazar(e, d.x, d.y, cw, ch, iw, ih)
                                            onEncAct(e)
                                        }
                                    } else moverDedo(ev)
                                }
                                Fase.ARRASTRAR -> moverDedo(ev)
                                Fase.DOS -> {
                                    val a = presionados[0].position
                                    val b = presionados[1.coerceAtMost(presionados.lastIndex)].position
                                    val dist = hypot(a.x - b.x, a.y - b.y)
                                    val cen = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                                    if (presionados.size < 2 || distPrev == 0f) {
                                        distPrev = dist; cenPrev = cen
                                    } else {
                                        val dc = cen - cenPrev
                                        acumDist += abs(dist - distPrev)
                                        acumMov += hypot(dc.x, dc.y)
                                        if (modo2 == Modo2.NADA && max(acumDist, acumMov) > slop) {
                                            modo2 = if (acumDist > acumMov) Modo2.PINCH else Modo2.SCROLL
                                        }
                                        when (modo2) {
                                            Modo2.PINCH -> {
                                                e = MapaPantalla.zoomEn(e, e.zoom * dist / distPrev, cenPrev.x, cenPrev.y, cw, ch, iw, ih)
                                                e = MapaPantalla.desplazar(e, dc.x, dc.y, cw, ch, iw, ih)
                                                onEncAct(e)
                                            }
                                            Modo2.SCROLL -> {
                                                if (e.zoom > 1.02f) {
                                                    e = MapaPantalla.desplazar(e, dc.x, dc.y, cw, ch, iw, ih)
                                                    onEncAct(e)
                                                } else {
                                                    val dx = dc.x / densidad
                                                    val dy = dc.y / densidad
                                                    rx += (if (naturalAct) -dx else dx) * RUEDA_POR_DP
                                                    ry += (if (naturalAct) dy else -dy) * RUEDA_POR_DP
                                                    val sx = rx.toInt()
                                                    val sy = ry.toInt()
                                                    if (sx != 0 || sy != 0) {
                                                        rx -= sx; ry -= sy
                                                        con.enviar(cmd("rueda", "y" to sy, "x" to sx))
                                                    }
                                                }
                                            }
                                            Modo2.NADA -> {}
                                        }
                                        distPrev = dist; cenPrev = cen
                                    }
                                }
                            }
                        }
                        ev.changes.forEach { it.consume() }
                        if (ev.changes.all { !it.pressed }) break
                    }
                } finally {
                    soltarArrastre()
                }

                val ahora = SystemClock.uptimeMillis()
                when {
                    fase == Fase.PENDIENTE && maxDedos == 1 -> {
                        // Toque corto.
                        if (directo) {
                            val f = frac(pos0, recortar = false)
                            if (f != null) {
                                val cerca = hypot(pos0.x - mem.tapX, pos0.y - mem.tapY) < 48f * densidad
                                if (ahora - mem.tapT < DOBLE_TOQUE_MS && cerca) {
                                    // Segundo toque: en el MISMO punto de PC que el primero, para que Windows lo cuente como doble clic.
                                    con.moverAbsYa(mem.tapFx, mem.tapFy)
                                    clic("izq")
                                    mem.tapT = 0L
                                } else {
                                    con.moverAbsYa(f.first, f.second)
                                    clic("izq")
                                    mem.tapT = ahora; mem.tapX = pos0.x; mem.tapY = pos0.y; mem.tapFx = f.first; mem.tapFy = f.second
                                }
                                Hap.toque(view)
                            }
                        } else {
                            clic("izq"); Hap.toque(view)
                        }
                    }
                    fase == Fase.LARGO && largoSinMover -> {
                        if (directo) frac(pos0, recortar = false)?.let { con.moverAbsYa(it.first, it.second) }
                        clic("der")
                    }
                    fase == Fase.DOS && modo2 == Modo2.NADA && ahora - t2 < 350 -> {
                        // Toque con dos dedos; dos seguidos = volver a 1×.
                        if (ahora - mem.dosDedosT < DOBLE_DOS_DEDOS_MS) {
                            e = Encuadre(); onEncAct(e); Hap.ok(view); mem.dosDedosT = 0L
                        } else mem.dosDedosT = ahora
                    }
                }
            }
        },
    )
}
