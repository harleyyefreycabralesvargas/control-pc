package com.arley.control.ui

import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowForward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arley.control.net.ConexionPc
import com.arley.control.net.cmd
import com.arley.control.teclado.EstadoMod
import com.arley.control.teclado.Mod
import com.arley.control.teclado.ModsPegajosos
import com.arley.control.teclado.PasosDeslizamiento
import com.arley.control.teclado.Repeticion
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Estado compartido entre la barra de teclas y el teclado del celular ([CampoTeclado]): los modificadores pegajosos
 * se encienden en la barra y se aplican a la próxima tecla, sea de la barra o una letra escrita en el IME.
 */
class EstadoTeclas {
    val mods = ModsPegajosos()
    /** Sube con cada cambio para que la interfaz se redibuje (ModsPegajosos no depende de Compose). */
    var version by mutableIntStateOf(0)
        private set

    fun tocar(m: Mod) { mods.tocar(m, SystemClock.uptimeMillis()); version++ }

    /** Para la próxima tecla: devuelve los modificadores encendidos y apaga los de un solo uso. */
    fun tomar(): List<String> {
        val r = mods.tomar()
        if (r.isNotEmpty()) version++
        return r
    }

    fun estado(m: Mod): EstadoMod { version; return mods.estado(m) }
}

/** Qué hace una tecla al pulsarla. */
private enum class Accion {
    /** Manda la tecla al pulsar y repite si se mantiene (flechas, ⌫Palabra, RePág, AvPág). */
    REPITE,
    /** Manda la tecla al soltar (Esc, Tab, Inicio, Fin, Win). */
    TECLA,
    /** Solo toque: enciende un modificador o abre el historial. */
    TOQUE,
}

private val PASO_DESLIZAR = 26.dp

/** Lo que comparten todas las teclas de la barra. */
private class Entorno(val teclas: EstadoTeclas, val view: View, val enviar: (k: String, mods: List<String>) -> Unit)

/**
 * Barra de teclas tipo Termux, en dos filas. Ctrl/Alt/Shift son pegajosos (un toque = la próxima tecla; doble toque = bloqueado).
 * Mantener pulsada una flecha repite; deslizar el dedo en vertical sobre la barra manda ↑/↓ en pasos (recorrer el historial de comandos).
 */
@Composable
fun BarraTeclas(con: ConexionPc, teclas: EstadoTeclas, onPortapapeles: () -> Unit, modifier: Modifier = Modifier) {
    val view = LocalView.current
    val e = remember(con, teclas, view) {
        // El mismo envío de teclas que el resto de la app: comando `tecla` con modificadores.
        Entorno(teclas, view) { k, mods -> con.enviar(cmd("tecla", "k" to k, "mods" to mods)) }
    }

    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .border(BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant))
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TeclaTexto(e, "Esc", 1f, "esc")
            TeclaTexto(e, "Tab", 1f, "tab")
            TeclaMod(e, "Ctrl", 1.1f, Mod.CTRL)
            TeclaMod(e, "Alt", 1f, Mod.ALT)
            TeclaMod(e, "Shift", 1.2f, Mod.SHIFT)
            TeclaFlecha(e, Icons.Filled.ArrowUpward, "Arriba", 1.5f, "arriba")
            TeclaTexto(e, "Inicio", 1.2f, "inicio")
            TeclaTexto(e, "Fin", 1f, "fin")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TeclaTexto(e, "⌫Palabra", 1.7f, "backspace", fijos = listOf("ctrl"), accion = Accion.REPITE)
            TeclaTexto(e, "Win", 1f, "win")
            TeclaFlecha(e, Icons.Filled.ArrowBack, "Izquierda", 1.4f, "izquierda")
            TeclaFlecha(e, Icons.Filled.ArrowDownward, "Abajo", 1.4f, "abajo")
            TeclaFlecha(e, Icons.Filled.ArrowForward, "Derecha", 1.4f, "derecha")
            TeclaTexto(e, "RePág", 1.2f, "repag", accion = Accion.REPITE)
            TeclaTexto(e, "AvPág", 1.2f, "avpag", accion = Accion.REPITE)
            TeclaBase(
                e, Modifier.weight(1f), null, Icons.Filled.ContentPaste, "Historial del portapapeles", Accion.TOQUE,
                alTeclear = null, mod = null, alToque = onPortapapeles,
            )
        }
    }
}

@Composable
private fun RowScope.TeclaTexto(e: Entorno, texto: String, peso: Float, k: String, fijos: List<String> = emptyList(), accion: Accion = Accion.TECLA) =
    TeclaBase(
        e, Modifier.weight(peso), texto, null, texto, accion,
        alTeclear = { pegajosos -> e.enviar(k, fijos + pegajosos.filter { it !in fijos }) }, mod = null, alToque = null,
    )

@Composable
private fun RowScope.TeclaFlecha(e: Entorno, icono: androidx.compose.ui.graphics.vector.ImageVector, desc: String, peso: Float, k: String) =
    TeclaBase(e, Modifier.weight(peso), null, icono, desc, Accion.REPITE, alTeclear = { pegajosos -> e.enviar(k, pegajosos) }, mod = null, alToque = null)

@Composable
private fun RowScope.TeclaMod(e: Entorno, texto: String, peso: Float, mod: Mod) =
    TeclaBase(e, Modifier.weight(peso), texto, null, texto, Accion.TOQUE, alTeclear = null, mod = mod, alToque = { e.teclas.tocar(mod) })

/**
 * Una tecla. Todo el gesto de un dedo va aquí: si se desliza en vertical se convierte en ↑/↓ por pasos (en cualquier tecla,
 * aunque el dedo salga de la barra); si no, es una pulsación según [accion].
 */
@Composable
private fun TeclaBase(
    e: Entorno,
    modifier: Modifier,
    texto: String?,
    icono: androidx.compose.ui.graphics.vector.ImageVector?,
    desc: String,
    accion: Accion,
    alTeclear: ((List<String>) -> Unit)?, // recibe los modificadores pegajosos que había encendidos
    mod: Mod?,                            // si es una tecla de modificador
    alToque: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    var presionada by remember { mutableStateOf(false) }
    val teclear by rememberUpdatedState(alTeclear)
    val tocar by rememberUpdatedState(alToque)
    val estado = if (mod != null) e.teclas.estado(mod) else EstadoMod.APAGADO
    val esFlecha = icono != null && accion == Accion.REPITE

    val esquema = MaterialTheme.colorScheme
    val (fondo, color) = when {
        estado == EstadoMod.BLOQUEADO -> esquema.primary to esquema.onPrimary
        estado == EstadoMod.UNA_VEZ -> esquema.primaryContainer to esquema.onPrimaryContainer
        presionada -> esquema.secondaryContainer to esquema.onSecondaryContainer
        esFlecha -> esquema.surfaceContainerHighest to esquema.onSurface
        else -> esquema.surfaceContainerHigh to esquema.onSurface
    }

    Box(
        modifier
            .height(if (esFlecha) 48.dp else 44.dp)
            .clip(MaterialTheme.shapes.small)
            .background(fondo)
            .then(if (estado == EstadoMod.UNA_VEZ) Modifier.border(BorderStroke(1.5.dp, esquema.primary), MaterialTheme.shapes.small) else Modifier)
            .semantics {
                contentDescription = desc + when (estado) { EstadoMod.UNA_VEZ -> ", encendido"; EstadoMod.BLOQUEADO -> ", bloqueado"; else -> "" }
            }
            .pointerInput(accion) { // clave estable: si se reiniciara a mitad de un gesto se cortaría la repetición
                val slop = viewConfiguration.touchSlop
                val paso = PASO_DESLIZAR.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    presionada = true
                    Hap.toque(e.view)
                    var repeticion: Job? = null
                    var modsPulsacion: List<String>? = null
                    if (accion == Accion.REPITE) {
                        // Los pegajosos se gastan una sola vez; todas las repeticiones usan los mismos.
                        val m = e.teclas.tomar().also { modsPulsacion = it }
                        repeticion = scope.launch {
                            Repeticion.repetir({ n -> teclear?.invoke(m); if (n > 0) Hap.tic(e.view) })
                        }
                    }
                    var deslizando = false
                    var pasos: PasosDeslizamiento? = null
                    var yAnterior = down.position.y
                    var soltado = false
                    try {
                        while (true) {
                            val ev = awaitPointerEvent()
                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) { c.consume(); soltado = true; break }
                            val dy = c.position.y - down.position.y
                            val dx = c.position.x - down.position.x
                            if (!deslizando && abs(dy) > slop * 1.5f && abs(dy) > abs(dx)) {
                                deslizando = true
                                repeticion?.cancel()
                                pasos = PasosDeslizamiento(paso)
                                yAnterior = c.position.y
                                if (modsPulsacion == null) modsPulsacion = e.teclas.tomar()
                            }
                            if (deslizando) {
                                val n = pasos!!.agregar(c.position.y - yAnterior)
                                yAnterior = c.position.y
                                repeat(abs(n)) {
                                    Hap.tic(e.view)
                                    e.enviar(if (n < 0) "arriba" else "abajo", modsPulsacion ?: emptyList())
                                }
                            }
                            c.consume()
                        }
                    } finally {
                        repeticion?.cancel()
                        presionada = false
                    }
                    if (soltado && !deslizando) {
                        when (accion) {
                            Accion.TECLA -> teclear?.invoke(e.teclas.tomar())
                            Accion.TOQUE -> tocar?.invoke()
                            Accion.REPITE -> {}
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (icono != null) Icon(icono, null, Modifier.size(if (esFlecha) 26.dp else 22.dp), tint = color)
        else Text(
            texto.orEmpty(), color = color, fontSize = 12.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
            textAlign = TextAlign.Center, fontWeight = if (mod != null && estado != EstadoMod.APAGADO) FontWeight.Bold else FontWeight.Medium,
        )
        if (estado == EstadoMod.BLOQUEADO) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(width = 14.dp, height = 2.dp).background(color))
        }
    }
}
