package com.arley.control.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arley.control.App
import com.arley.control.net.EstadoConexion
import com.arley.control.net.cmd
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val avisos = MutableStateFlow<String?>(null)

    private val pedirNotificaciones = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as App
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) pedirNotificaciones.launch(Manifest.permission.POST_NOTIFICATIONS)

        manejarEnlace(intent)
        setContent {
            val tema by app.ajustes.tema.collectAsStateWithLifecycle()
            HcTheme(tema) {
                Surface(Modifier.fillMaxSize(), color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                    Raiz(app)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        manejarEnlace(intent)
    }

    /** Enlace hccontrol://emparejar?d=… (escaneado con la cámara del sistema). */
    private fun manejarEnlace(i: Intent?) {
        val data = i?.dataString ?: return
        if (!data.startsWith("hccontrol://", ignoreCase = true)) return
        i.data = null
        avisos.value = emparejarDesdeTexto(data)?.let { it } ?: "Listo, PC emparejado."
    }

    /** Teclas de volumen del celular = volumen del PC, solo en las pestañas Pantalla y Touchpad. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (TeclasVolumen.activo && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            val con = (application as App).conexion
            if (con.estado.value == EstadoConexion.Conectado) {
                con.enviar(cmd("volumen", "delta" to if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) 4 else -4))
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (TeclasVolumen.activo && (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            (application as App).conexion.estado.value == EstadoConexion.Conectado
        ) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onPause() {
        TeclasVolumen.activo = false
        super.onPause()
    }

    @Composable
    private fun Raiz(app: App) {
        val con = app.conexion
        val estado by con.estado.collectAsStateWithLifecycle()
        val clipPc by con.clipPc.collectAsStateWithLifecycle()
        val aviso by avisos.collectAsStateWithLifecycle()
        var pestana by rememberSaveable { mutableIntStateOf(0) }
        var pegar by remember { mutableStateOf(false) }
        var completa by remember { mutableStateOf(false) } // Pantalla en horizontal sin barras
        val snack = remember { SnackbarHostState() }
        val view = LocalView.current

        SideEffect { TeclasVolumen.activo = pestana == 1 || pestana == 2 }
        // El agente solo manda el estado completo (CPU, RAM, volumen…) con Inicio a la vista; en las demás pestañas, solo el escritorio.
        LaunchedEffect(pestana) { con.pestanaVisible(pestana) }
        LaunchedEffect(aviso) { aviso?.let { snack.showSnackbar(it); avisos.value = null } }

        val mensaje: (String) -> Unit = { avisos.value = it }
        val escanear: () -> Unit = {
            escanearQr(
                this,
                onTexto = { t -> avisos.value = emparejarDesdeTexto(t) ?: "Listo, PC emparejado." },
                onError = { avisos.value = it },
            )
        }
        val banner: @Composable () -> Unit = {
            BannerConexion(estado, onReintentar = { con.reconectar() }, onEscanear = escanear, onPegar = { pegar = true })
        }

        Scaffold(
            containerColor = androidx.compose.material3.MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                if (!completa) NavigationBar {
                    NavigationBarItem(pestana == 0, { Hap.tic(view); pestana = 0 }, { Icon(Icons.Filled.Home, null) }, label = { Text("Inicio") })
                    NavigationBarItem(pestana == 1, { Hap.tic(view); pestana = 1 }, { Icon(Icons.Filled.DesktopWindows, null) }, label = { Text("Pantalla") })
                    NavigationBarItem(pestana == 2, { Hap.tic(view); pestana = 2 }, { Icon(Icons.Filled.TouchApp, null) }, label = { Text("Touchpad") })
                    NavigationBarItem(
                        pestana == 3, { Hap.tic(view); pestana = 3 },
                        { BadgedBox(badge = { if (clipPc != null) Badge(Modifier.semantics { contentDescription = "Hay algo copiado en el PC" }) }) { Icon(Icons.Filled.Send, null) } },
                        label = { Text("Enviar") },
                    )
                    NavigationBarItem(pestana == 4, { Hap.tic(view); pestana = 4 }, { Icon(Icons.Filled.MoreHoriz, null) }, label = { Text("Más") })
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
                when (pestana) {
                    0 -> InicioScreen(con, mensaje, banner)
                    1 -> PantallaScreen(con, app.ajustes, app.fijados, completa, { completa = it }, mensaje, banner)
                    2 -> TouchpadScreen(con, app.ajustes, app.fijados, mensaje, banner)
                    3 -> EnviarScreen(con, app.fijados, mensaje, banner)
                    else -> MasScreen(app, mensaje, escanear, { pegar = true }, banner)
                }
            }
        }

        if (pegar) {
            DialogoPegarEnlace(onCerrar = { pegar = false }) { t ->
                pegar = false
                avisos.value = emparejarDesdeTexto(t) ?: "Listo, PC emparejado."
            }
        }
    }
}
