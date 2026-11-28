package com.arley.control.envio

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.arley.control.App
import com.arley.control.R
import com.arley.control.ui.MainActivity
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Servicio corto (dataSync) que manda los archivos y muestra el progreso en una notificación. */
class EnvioService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cola = ConcurrentLinkedQueue<Uri>()
    private var trabajo: Job? = null
    private var enviadosOk = 0
    private var fallos = 0
    private var ultimoError: String? = null
    private var totalLote = 0
    private var hechos = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val uris = mutableListOf<Uri>()
        intent?.clipData?.let { cd -> for (i in 0 until cd.itemCount) cd.getItemAt(i).uri?.let { uris += it } }
        if (uris.isEmpty()) { if (trabajo == null) stopSelf(); return START_NOT_STICKY }
        totalLote += uris.size
        cola.addAll(uris)
        ServiceCompat.startForeground(
            this, ID_NOTIF, notificacion("Preparando envío…", 0, 0, true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (trabajo == null) trabajo = scope.launch { procesar() }
        return START_NOT_STICKY
    }

    private suspend fun procesar() {
        val app = application as App
        val con = app.conexion
        con.retener()
        try {
            if (!con.esperarConectado(20_000)) {
                ultimoError = "No encuentro tu PC. ¿Está prendido y en la misma WiFi?"
                fallos += cola.size; cola.clear()
                return
            }
            while (true) {
                val uri = cola.poll() ?: break
                val a = try { Envios.describir(contentResolver, uri) } catch (e: Exception) {
                    fallos++; ultimoError = "No pude leer un archivo."; hechos++; continue
                }
                hechos++
                val num = hechos
                Envios.publicar(ProgresoEnvio(a.nombre, num, totalLote, 0, a.tam))
                var ultimoNotif = 0L
                try {
                    Envios.enviarArchivo(con, contentResolver, cacheDir, a) { bytes ->
                        Envios.publicar(ProgresoEnvio(a.nombre, num, totalLote, bytes, a.tam))
                        val t = System.currentTimeMillis()
                        if (t - ultimoNotif > 400) {
                            ultimoNotif = t
                            val pct = if (a.tam > 0) (bytes * 100 / a.tam).toInt() else 0
                            notificar(notificacion("$num de $totalLote · ${a.nombre}", pct, 100, false))
                        }
                    }
                    enviadosOk++
                } catch (e: Exception) {
                    fallos++; ultimoError = e.message ?: "Falló el envío."
                }
            }
        } finally {
            con.soltar()
            val msg = when {
                fallos == 0 -> "Enviado${if (enviadosOk > 1) "s $enviadosOk archivos" else ""} al PC (carpeta Descargas\\HC Control)."
                enviadosOk == 0 -> "No se pudo enviar: ${ultimoError ?: "error"}"
                else -> "Enviados $enviadosOk, fallaron $fallos: ${ultimoError ?: ""}"
            }
            Envios.publicar(ProgresoEnvio("", totalLote, totalLote, 1, 1, terminado = true, error = if (fallos > 0) msg else null))
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(ID_FIN, notificacionFinal(msg, fallos > 0))
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    /** Android 15: los servicios dataSync tienen límite de tiempo; si se acaba, se detiene limpio. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun abrirApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notificacion(texto: String, prog: Int, max: Int, indeterminado: Boolean): Notification =
        NotificationCompat.Builder(this, App.CANAL_ENVIO)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Enviando al PC")
            .setContentText(texto)
            .setProgress(max, prog, indeterminado)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(abrirApp())
            .build()

    private fun notificacionFinal(texto: String, error: Boolean): Notification =
        NotificationCompat.Builder(this, App.CANAL_ENVIO)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (error) "HC Control: hubo un problema" else "HC Control")
            .setContentText(texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
            .setAutoCancel(true)
            .setContentIntent(abrirApp())
            .build()

    private fun notificar(n: Notification) {
        getSystemService(NotificationManager::class.java).notify(ID_NOTIF, n)
    }

    companion object {
        private const val ID_NOTIF = 4101
        private const val ID_FIN = 4102

        /** Debe llamarse con la app (o la pantalla de compartir) visible: Android 15 no deja arrancarlo desde segundo plano. */
        fun enviar(ctx: Context, uris: List<Uri>) {
            if (uris.isEmpty()) return
            val i = Intent(ctx, EnvioService::class.java)
            val cd = android.content.ClipData.newRawUri("archivos", uris.first())
            uris.drop(1).forEach { cd.addItem(android.content.ClipData.Item(it)) }
            i.clipData = cd
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ContextCompat.startForegroundService(ctx, i)
        }
    }
}
