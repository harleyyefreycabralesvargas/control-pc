package com.arley.control.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Encuentra la red WiFi/Ethernet local aunque el celular tenga datos móviles como red por defecto. */
object RedLocal {
    fun red(ctx: Context): Network? {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        fun esLan(n: Network): Boolean {
            val c = cm.getNetworkCapabilities(n) ?: return false
            return c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        val activa = cm.activeNetwork
        if (activa != null && esLan(activa)) return activa
        return cm.allNetworks.firstOrNull { esLan(it) }
    }

    /** Direcciones de broadcast de la red actual (ip | ~máscara). */
    fun broadcasts(ctx: Context, red: Network?): List<InetAddress> {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val lp = cm.getLinkProperties(red ?: cm.activeNetwork) ?: return emptyList()
        return lp.linkAddresses.mapNotNull { la ->
            val a = la.address as? Inet4Address ?: return@mapNotNull null
            val bits = la.prefixLength
            if (bits !in 1..30) return@mapNotNull null
            val mask = (-1 shl (32 - bits))
            val ip = a.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }
            val bc = ip or mask.inv()
            InetAddress.getByAddress(byteArrayOf((bc ushr 24).toByte(), (bc ushr 16).toByte(), (bc ushr 8).toByte(), bc.toByte()))
        }
    }
}

object Descubrir {
    const val PUERTO_UDP = 8766

    /** Retraso antes de probar TCP: en una LAN normal el UDP contesta en pocos ms y el TCP ni se intenta. */
    const val RETRASO_TCP_MS = 600L

    /** Instantes (ms desde el inicio) en que se manda la ráfaga UDP: 3 ráfagas en vez de una cada 500 ms (menos radio). */
    fun instantesEnvio(timeoutMs: Long): List<Long> = listOf(0L, 500L, 1500L).filter { it < timeoutMs }

    /** Devuelve (ip, puerto) de la primera vía que responde: broadcast/unicast UDP o, si no contesta, TCP directo a las ips guardadas. */
    suspend fun buscar(ctx: Context, pc: PcEmparejado, timeoutMs: Long = 3500): Pair<String, Int>? {
        val red = try { RedLocal.red(ctx) } catch (_: Exception) { null }
        val gana = CompletableDeferred<Pair<String, Int>>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // 1) UDP: unicast a cada ip guardada + broadcasts. Respuesta "HCC!<id>:<puerto>" (autenticada por el id).
            scope.launch {
                val r = udp(ctx, pc, red, timeoutMs)
                if (r != null) gana.complete(r)
            }
            // 2) TCP directo a las ips guardadas (por si el UDP está bloqueado), SOLO si el UDP no contestó en RETRASO_TCP_MS
            //    y una sola vez por búsqueda: antes se lanzaban a la vez y gastaban radio sin necesidad.
            scope.launch {
                kotlinx.coroutines.delay(RETRASO_TCP_MS)
                if (gana.isCompleted) return@launch
                pc.ips.forEach { ip ->
                    launch { if (probarTcp(ip, pc.puerto, red)) gana.complete(ip to pc.puerto) }
                }
            }
            return withTimeoutOrNull(timeoutMs) { gana.await() }
        } finally {
            scope.cancel()
        }
    }

    private fun probarTcp(ip: String, puerto: Int, red: Network?): Boolean = try {
        Socket().use { s ->
            red?.bindSocket(s)
            s.connect(InetSocketAddress(ip, puerto), 700)
            true
        }
    } catch (_: Exception) {
        false
    }

    private suspend fun udp(ctx: Context, pc: PcEmparejado, red: Network?, timeoutMs: Long): Pair<String, Int>? {
        val socket = try { DatagramSocket() } catch (_: Exception) { return null }
        try {
            socket.broadcast = true
            red?.let { try { it.bindSocket(socket) } catch (_: Exception) {} }
            val msg = "HCC?${pc.id}".toByteArray()
            val destinos = buildList {
                runCatching { add(InetAddress.getByName("255.255.255.255")) }
                addAll(RedLocal.broadcasts(ctx, red))
                pc.ips.forEach { runCatching { add(InetAddress.getByName(it)) } }
            }.distinct()
            val inicio = System.currentTimeMillis()
            val fin = inicio + timeoutMs
            val envios = instantesEnvio(timeoutMs)
            var siguienteEnvio = 0
            val buf = ByteArray(128)
            while (currentCoroutineContext().isActive && System.currentTimeMillis() < fin) {
                val ahora = System.currentTimeMillis()
                if (siguienteEnvio < envios.size && ahora - inicio >= envios[siguienteEnvio]) {
                    siguienteEnvio++
                    for (d in destinos) {
                        try { socket.send(DatagramPacket(msg, msg.size, d, PUERTO_UDP)) } catch (_: Exception) {}
                    }
                }
                // Se duerme en receive() hasta la próxima ráfaga (máx. 500 ms para poder cancelar), sin sondear cada 200 ms.
                val hastaEnvio = if (siguienteEnvio < envios.size) inicio + envios[siguienteEnvio] - ahora else fin - ahora
                socket.soTimeout = hastaEnvio.coerceIn(20L, 500L).toInt()
                try {
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    val txt = String(p.data, 0, p.length).trim()
                    val m = Regex("^HCC!([0-9A-Za-z]+):(\\d+)$").matchEntire(txt) ?: continue
                    if (m.groupValues[1] != pc.id) continue
                    val puerto = m.groupValues[2].toIntOrNull() ?: pc.puerto
                    return (p.address.hostAddress ?: continue) to puerto
                } catch (_: java.net.SocketTimeoutException) {
                    kotlinx.coroutines.yield()
                } catch (_: Exception) {
                    return null
                }
            }
            return null
        } finally {
            socket.close()
        }
    }
}
