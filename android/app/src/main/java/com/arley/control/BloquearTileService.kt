package com.arley.control

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.arley.control.net.cmd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Tile de ajustes rápidos "Bloquear PC": conecta, manda `energia bloquear` y suelta la conexión. */
class BloquearTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartListening() {
        qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
    }

    override fun onClick() {
        val con = (application as App).conexion
        if (con.estado.value == com.arley.control.net.EstadoConexion.SinEmparejar) {
            Toast.makeText(this, "Primero empareja tu PC en HC Control.", Toast.LENGTH_LONG).show()
            return
        }
        qsTile?.apply { state = Tile.STATE_ACTIVE; updateTile() }
        scope.launch {
            val r = withContext(Dispatchers.Default) {
                con.conConexion(8000) { con.pedir(cmd("energia", "a" to "bloquear")) }
            }
            val msg = when {
                r == null -> "No encuentro tu PC. ¿Está prendido y en la misma WiFi?"
                r.ok -> "PC bloqueado"
                else -> r.error ?: "No se pudo bloquear el PC"
            }
            Toast.makeText(this@BloquearTileService, msg, Toast.LENGTH_SHORT).show()
            qsTile?.apply { state = Tile.STATE_INACTIVE; updateTile() }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
