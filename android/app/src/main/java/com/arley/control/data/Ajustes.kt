package com.arley.control.data

import android.content.Context
import com.arley.control.net.Calidad
import com.arley.control.net.ModoPantalla
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class TemaApp { OSCURO, CLARO, SISTEMA }

/** Preferencias de la app (sensibilidad del touchpad, tema…). */
class Ajustes(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ajustes", Context.MODE_PRIVATE)

    private val _sensibilidad = MutableStateFlow(prefs.getFloat("sens", 1.3f))
    val sensibilidad: StateFlow<Float> = _sensibilidad
    fun sensibilidad(v: Float) { _sensibilidad.value = v; prefs.edit().putFloat("sens", v).apply() }

    private val _scrollNatural = MutableStateFlow(prefs.getBoolean("scrollNatural", false))
    val scrollNatural: StateFlow<Boolean> = _scrollNatural
    fun scrollNatural(v: Boolean) { _scrollNatural.value = v; prefs.edit().putBoolean("scrollNatural", v).apply() }

    private val _botones = MutableStateFlow(prefs.getBoolean("botonesTouchpad", true))
    val botonesTouchpad: StateFlow<Boolean> = _botones
    fun botonesTouchpad(v: Boolean) { _botones.value = v; prefs.edit().putBoolean("botonesTouchpad", v).apply() }

    private val _barraTeclas = MutableStateFlow(prefs.getBoolean("barraTeclas", true))
    val barraTeclas: StateFlow<Boolean> = _barraTeclas
    fun barraTeclas(v: Boolean) { _barraTeclas.value = v; prefs.edit().putBoolean("barraTeclas", v).apply() }

    private val _calidadPantalla = MutableStateFlow(
        runCatching { Calidad.valueOf(prefs.getString("calidadPantalla", "AUTO")!!) }.getOrDefault(Calidad.AUTO)
    )
    val calidadPantalla: StateFlow<Calidad> = _calidadPantalla
    fun calidadPantalla(v: Calidad) { _calidadPantalla.value = v; prefs.edit().putString("calidadPantalla", v.name).apply() }

    private val _modoPantalla = MutableStateFlow(
        runCatching { ModoPantalla.valueOf(prefs.getString("modoPantalla", "DIRECTO")!!) }.getOrDefault(ModoPantalla.DIRECTO)
    )
    val modoPantalla: StateFlow<ModoPantalla> = _modoPantalla
    fun modoPantalla(v: ModoPantalla) { _modoPantalla.value = v; prefs.edit().putString("modoPantalla", v.name).apply() }

    private val _indicadores = MutableStateFlow(prefs.getBoolean("indicadoresPantalla", true))
    val indicadoresPantalla: StateFlow<Boolean> = _indicadores
    fun indicadoresPantalla(v: Boolean) { _indicadores.value = v; prefs.edit().putBoolean("indicadoresPantalla", v).apply() }

    private val _tema = MutableStateFlow(
        runCatching { TemaApp.valueOf(prefs.getString("tema", "OSCURO")!!) }.getOrDefault(TemaApp.OSCURO)
    )
    val tema: StateFlow<TemaApp> = _tema
    fun tema(v: TemaApp) { _tema.value = v; prefs.edit().putString("tema", v.name).apply() }
}
