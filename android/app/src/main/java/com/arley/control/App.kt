package com.arley.control

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.arley.control.data.Ajustes
import com.arley.control.data.RepoPcs
import com.arley.control.net.ConexionPc
import com.arley.control.portapapeles.Fijados

class App : Application() {
    lateinit var repo: RepoPcs
        private set
    lateinit var ajustes: Ajustes
        private set
    lateinit var conexion: ConexionPc
        private set
    /** Textos fijados del portapapeles (se guardan en el celular). */
    lateinit var fijados: Fijados
        private set

    override fun onCreate() {
        super.onCreate()
        repo = RepoPcs(this)
        ajustes = Ajustes(this)
        conexion = ConexionPc(this, repo)
        val prefsFijados = getSharedPreferences("fijados", MODE_PRIVATE)
        fijados = Fijados({ prefsFijados.getString("lista", null) }, { prefsFijados.edit().putString("lista", it).apply() })

        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CANAL_ENVIO, getString(R.string.canal_envio), NotificationManager.IMPORTANCE_LOW)
        )

        // Conectado solo mientras la app está a la vista.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = conexion.alPrimerPlano()
            override fun onStop(owner: LifecycleOwner) = conexion.alSegundoPlano()
        })
    }

    companion object {
        const val CANAL_ENVIO = "envio"
    }
}
