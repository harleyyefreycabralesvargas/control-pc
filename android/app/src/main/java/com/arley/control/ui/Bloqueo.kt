package com.arley.control.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.net.ConexionPc
import com.arley.control.net.EscritorioPc
import com.arley.control.net.EstadoConexion
import com.arley.control.net.ResultadoDesbloqueo
import com.arley.control.net.cmd
import com.arley.control.net.resolverDesbloqueo
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** FaseDesbloqueo de un intento de desbloqueo (solo en memoria de esta pantalla). */
private sealed interface FaseDesbloqueo {
    data object Libre : FaseDesbloqueo
    data object Enviando : FaseDesbloqueo
    /** El PC ya escribió la clave (a las [desde], reloj de arranque): se espera a ver si `escritorio` cambia. */
    data class Esperando(val desde: Long) : FaseDesbloqueo
    data class Fallo(val texto: String) : FaseDesbloqueo
}

/**
 * Aviso según el escritorio del PC (campo `escritorio` del estado):
 *  - "bloqueo"/"sin_sesion": "Tu PC está bloqueado" + botón Desbloquear (hoja con la clave).
 *  - "seguro" (UAC): "Windows está pidiendo permiso de administrador: míralo en la pestaña Pantalla".
 *  - normal: no se dibuja nada.
 * La clave NUNCA se guarda: vive solo en el campo de texto (sin rememberSaveable), se borra al enviar y no se registra.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AvisoEscritorio(con: ConexionPc, modifier: Modifier = Modifier, compacto: Boolean = false, mostrarSeguro: Boolean = true) {
    val estadoCon by con.estado.collectAsStateWithLifecycle()
    val pc by con.estadoPc.collectAsStateWithLifecycle()
    val esc = pc?.tipoEscritorio ?: EscritorioPc.NORMAL
    val escActual by rememberUpdatedState(esc)
    val conectado = estadoCon == EstadoConexion.Conectado
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var fase by remember { mutableStateOf<FaseDesbloqueo>(FaseDesbloqueo.Libre) }
    var hoja by remember { mutableStateOf(false) }
    var clave by remember { mutableStateOf("") } // sin rememberSaveable: nunca llega a un Bundle
    var esContrasena by remember { mutableStateOf(false) }

    // Tras enviar: si en ~5 s `escritorio` sigue pidiendo clave, no se desbloqueó.
    val f = fase
    LaunchedEffect(f) {
        if (f !is FaseDesbloqueo.Esperando) return@LaunchedEffect
        while (true) {
            when (resolverDesbloqueo(f.desde, SystemClock.elapsedRealtime(), escActual)) {
                ResultadoDesbloqueo.DESBLOQUEADO -> { Hap.ok(view); fase = FaseDesbloqueo.Libre }
                ResultadoDesbloqueo.NO_DESBLOQUEO -> { Hap.error(view); fase = FaseDesbloqueo.Fallo("No se desbloqueó. ¿PIN correcto?") }
                ResultadoDesbloqueo.ESPERANDO -> { delay(250); continue }
            }
            break
        }
    }
    // Si el PC ya no pide clave, se limpia cualquier mensaje viejo.
    LaunchedEffect(esc) { if (!esc.pideClave && fase is FaseDesbloqueo.Fallo) fase = FaseDesbloqueo.Libre }

    fun enviar() {
        val c = clave
        clave = ""
        hoja = false
        Hap.toque(view)
        fase = FaseDesbloqueo.Enviando
        scope.launch {
            val r = con.pedir(cmd("desbloquear", "pin" to c), timeoutMs = 12_000)
            fase = if (r.ok) FaseDesbloqueo.Esperando(SystemClock.elapsedRealtime()) else FaseDesbloqueo.Fallo(r.error ?: "No se pudo desbloquear.")
        }
    }

    when {
        !conectado -> {}
        esc == EscritorioPc.SEGURO -> if (mostrarSeguro) Surface(
            color = MaterialTheme.colorScheme.tertiaryContainer,
            shape = MaterialTheme.shapes.large,
            modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(Modifier.padding(if (compacto) 12.dp else 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Filled.AdminPanelSettings, null, Modifier.size(28.dp))
                Text(
                    "Windows está pidiendo permiso de administrador: míralo en la pestaña Pantalla",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        esc.pideClave -> Surface(
            color = MaterialTheme.colorScheme.secondaryContainer,
            shape = MaterialTheme.shapes.large,
            modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Column(Modifier.padding(if (compacto) 12.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Filled.Lock, null, Modifier.size(28.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (esc == EscritorioPc.SIN_SESION) "Tu PC espera que inicies sesión" else "Tu PC está bloqueado",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        when (val x = fase) {
                            FaseDesbloqueo.Enviando, is FaseDesbloqueo.Esperando -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Text("Desbloqueando…", style = MaterialTheme.typography.bodyMedium)
                            }
                            is FaseDesbloqueo.Fallo -> Text(x.texto, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                            FaseDesbloqueo.Libre -> {}
                        }
                    }
                }
                Button(
                    onClick = { Hap.toque(view); fase = FaseDesbloqueo.Libre; hoja = true },
                    enabled = fase == FaseDesbloqueo.Libre || fase is FaseDesbloqueo.Fallo,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Desbloquear") }
            }
        }
    }

    if (hoja) {
        ModalBottomSheet(onDismissRequest = { hoja = false; clave = "" }) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Desbloquear el PC", style = MaterialTheme.typography.titleLarge)
                Text(
                    "Escribe el PIN o la contraseña de Windows. Solo se manda al PC: no se guarda en el celular.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = clave,
                    onValueChange = { if (it.length <= 128) clave = it },
                    label = { Text(if (esContrasena) "Contraseña" else "PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (esContrasena) KeyboardType.Password else KeyboardType.NumberPassword,
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = esContrasena, onCheckedChange = { esContrasena = it })
                    Spacer(Modifier.width(10.dp))
                    Text("Es contraseña, no PIN", style = MaterialTheme.typography.bodyMedium)
                }
                Button(onClick = { enviar() }, enabled = clave.isNotEmpty() && conectado, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                    Text("Desbloquear")
                }
                TextButton(onClick = { hoja = false; clave = "" }, modifier = Modifier.fillMaxWidth()) { Text("Cancelar") }
            }
        }
    }
}
