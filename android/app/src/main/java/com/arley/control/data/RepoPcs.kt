package com.arley.control.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.arley.control.net.PcEmparejado
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Lo que se guarda en disco por PC: la llave va cifrada con una llave del Android Keystore. */
@Serializable
private class PcGuardado(
    val id: String,
    val nombre: String,
    val llaveCifrada: String, // base64(iv | cifrado)
    val puerto: Int,
    val ips: List<String>,
)

data class PcInfo(val id: String, val nombre: String, val puerto: Int, val ips: List<String>)

data class ListaPcs(val pcs: List<PcInfo> = emptyList(), val activoId: String? = null) {
    val activo: PcInfo? get() = pcs.firstOrNull { it.id == activoId } ?: pcs.firstOrNull()
}

class RepoPcs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("pcs", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val _estado = MutableStateFlow(ListaPcs())
    val estado: StateFlow<ListaPcs> = _estado

    init {
        _estado.value = cargar()
    }

    private fun leer(): List<PcGuardado> = try {
        json.decodeFromString(prefs.getString("lista", "[]") ?: "[]")
    } catch (_: Exception) {
        emptyList()
    }

    private fun escribir(lista: List<PcGuardado>, activo: String?) {
        prefs.edit().putString("lista", json.encodeToString(lista)).putString("activo", activo).apply()
        _estado.value = ListaPcs(lista.map { PcInfo(it.id, it.nombre, it.puerto, it.ips) }, activo)
    }

    private fun cargar(): ListaPcs {
        val l = leer()
        return ListaPcs(l.map { PcInfo(it.id, it.nombre, it.puerto, it.ips) }, prefs.getString("activo", null))
    }

    /** Guarda (o reemplaza, si es el mismo id) un PC y lo deja como activo. */
    fun guardar(pc: PcEmparejado) = synchronized(lock) {
        val nuevo = PcGuardado(pc.id, pc.nombre, cifrarLlave(pc.llave), pc.puerto, pc.ips)
        escribir(leer().filter { it.id != pc.id } + nuevo, pc.id)
    }

    fun olvidar(id: String) = synchronized(lock) {
        val resto = leer().filter { it.id != id }
        val activo = prefs.getString("activo", null)
        escribir(resto, if (activo == id) resto.firstOrNull()?.id else activo)
    }

    fun elegir(id: String) = synchronized(lock) { escribir(leer(), id) }

    /** El PC activo con su llave descifrada, o null si no hay (o la llave del Keystore se perdió). */
    fun activo(): PcEmparejado? = synchronized(lock) {
        val l = leer()
        val id = prefs.getString("activo", null)
        val g = l.firstOrNull { it.id == id } ?: l.firstOrNull() ?: return null
        val llave = try { descifrarLlave(g.llaveCifrada) } catch (_: Exception) { return null }
        PcEmparejado(g.id, g.nombre, llave, g.puerto, g.ips)
    }

    /** Agrega IPs que el PC anunció (p. ej. la de Tailscale) sin cambiar el orden de las que ya funcionaron. */
    fun agregarIps(id: String, nuevas: List<String>) = synchronized(lock) {
        val validas = nuevas.filter { Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(it) && !it.startsWith("169.254.") }
        val l = leer()
        val pc = l.firstOrNull { it.id == id } ?: return@synchronized
        val todas = (pc.ips + validas).distinct().take(10)
        if (todas == pc.ips) return@synchronized
        escribir(l.map { if (it.id == id) PcGuardado(it.id, it.nombre, it.llaveCifrada, it.puerto, todas) else it }, prefs.getString("activo", null))
    }

    /** Pone la última IP buena de primera. */
    fun recordarIp(id: String, ip: String) = synchronized(lock) {
        val l = leer().map {
            if (it.id == id) PcGuardado(it.id, it.nombre, it.llaveCifrada, it.puerto, listOf(ip) + it.ips.filter { x -> x != ip }) else it
        }
        escribir(l, prefs.getString("activo", null))
    }

    // --- Android Keystore (AES-GCM, llave que nunca sale del chip) ---

    private fun llaveKeystore(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return g.generateKey()
    }

    private fun cifrarLlave(llave: ByteArray): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, llaveKeystore())
        val cif = c.doFinal(llave)
        return Base64.encodeToString(c.iv + cif, Base64.NO_WRAP)
    }

    private fun descifrarLlave(b64: String): ByteArray {
        val b = Base64.decode(b64, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, llaveKeystore(), GCMParameterSpec(128, b, 0, 12))
        return c.doFinal(b, 12, b.size - 12)
    }

    private companion object {
        const val ALIAS = "hccontrol_llaves"
    }
}
