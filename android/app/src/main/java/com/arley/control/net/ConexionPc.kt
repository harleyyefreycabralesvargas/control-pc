package com.arley.control.net

import android.content.Context
import android.os.SystemClock
import com.arley.control.data.RepoPcs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Conexión única (por proceso) con el agente del PC. Solo está conectada mientras la app está en primer plano
 * o hay algo en curso (envío de archivos, tile). Ver PROTOCOLO.md.
 */
class ConexionPc(private val ctx: Context, private val repo: RepoPcs) {
    /** Nombre del PC guardado al emparejar (se muestra antes de que llegue "bienvenido"). */
    fun nombreGuardado(): String = repo.estado.value.activo?.nombre ?: "Mi PC"

    /** true con datos móviles (red medida; con Tailscale la VPN hereda la red de abajo). */
    fun enDatosMoviles(): Boolean = try {
        (ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).isActiveNetworkMetered
    } catch (_: Exception) { false }

    /** true con el Ahorro de batería del sistema activado: la pantalla en Auto pide el nivel Ahorro. */
    fun ahorroBateria(): Boolean = try {
        (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isPowerSaveMode
    } catch (_: Exception) { false }

    // ---- cuánto "estado" pide la app al agente (estado_cfg): según la pestaña visible y si está en primer plano ----
    @Volatile private var pestanaActual = 0
    @Volatile private var modoEnviado: String? = null

    /** La app muestra esta pestaña (0 = Inicio): el agente solo manda el estado completo con Inicio a la vista. */
    fun pestanaVisible(p: Int) {
        pestanaActual = p
        sincronizarModoEstado()
    }

    private fun sincronizarModoEstado() {
        val modo = ModoEstado.para(pestanaActual, enPrimerPlano)
        if (modo == modoEnviado) return
        // Un agente viejo ignora el comando (sin "r" no responde) y sigue mandando el estado de siempre.
        if (enviar(cmd("estado_cfg", "modo" to modo))) modoEnviado = modo
    }


    private sealed interface Cierre {
        data object Remoto : Cierre
        data object SinBienvenida : Cierre
        data object Desplazado : Cierre   // 4001: se conectó otro celular
        data object LlaveNueva : Cierre   // 4002: el PC generó otra llave
        data class Otro(val texto: String) : Cierre
    }

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _estado = MutableStateFlow<EstadoConexion>(EstadoConexion.Buscando)
    val estado: StateFlow<EstadoConexion> = _estado

    private val _estadoPc = MutableStateFlow<EstadoPc?>(null)
    val estadoPc: StateFlow<EstadoPc?> = _estadoPc

    private val _nombrePc = MutableStateFlow<String?>(null)
    val nombrePc: StateFlow<String?> = _nombrePc

    private val _clipPc = MutableStateFlow<String?>(null)
    /** Último texto que copió el PC (se ofrece al usuario; nunca se copia solo). */
    val clipPc: StateFlow<String?> = _clipPc
    fun descartarClip() { _clipPc.value = null }

    private val _clipEventos = MutableStateFlow(0)
    /** Sube cada vez que el PC copia algo (evento `clip`): la hoja del portapapeles se refresca con esto. */
    val clipEventos: StateFlow<Int> = _clipEventos

    private val _apagadoProgramado = MutableStateFlow(false)
    val apagadoProgramado: StateFlow<Boolean> = _apagadoProgramado
    fun marcarApagadoProgramado(v: Boolean) { _apagadoProgramado.value = v }

    // ---- pantalla del PC (PROTOCOLO.md "Ver la pantalla") ----
    // Solo caben 2 cuadros: si el celular va lento se descarta el más viejo (el ack es acumulativo, así que no se atasca).
    private val _cuadros = Channel<CuadroPc>(2, BufferOverflow.DROP_OLDEST)
    /** Cuadros que llegan del PC. Un solo consumidor (la vista de Pantalla). */
    val cuadros: Channel<CuadroPc> get() = _cuadros

    private val _errorPantalla = MutableStateFlow(false)
    /** El agente avisó que la captura falló de verdad (con el servicio, bloqueo y UAC sí se capturan). Se apaga solo al llegar un cuadro. */
    val errorPantalla: StateFlow<Boolean> = _errorPantalla

    private val lock = Any()
    @Volatile private var ws: WebSocket? = null
    @Volatile private var sesion: Sesion? = null
    private val pendientes = ConcurrentHashMap<Int, CompletableDeferred<Respuesta>>()
    private val siguienteR = AtomicInteger(1)

    private var bucle: Job? = null
    @Volatile private var enPrimerPlano = false
    private val retenciones = AtomicInteger(0)
    @Volatile private var cierreActual: CompletableDeferred<Cierre>? = null

    @Volatile private var energiaHasta = 0L
    @Volatile private var energiaTexto = ""

    /** El PC confirmó apagar/reiniciar/suspender: que se corte la conexión enseguida es normal, no un error. */
    fun energiaOk(texto: String) {
        energiaTexto = texto
        energiaHasta = System.currentTimeMillis() + 20_000
    }

    // ---- ciclo de vida ----

    fun alPrimerPlano() {
        enPrimerPlano = true
        iniciar()
        sincronizarModoEstado()
    }

    fun alSegundoPlano() {
        enPrimerPlano = false
        if (retenciones.get() == 0) detener() else sincronizarModoEstado() // conexión retenida sin pantalla: estado "nada"
    }

    /** Mantiene la conexión viva aunque la app pase a segundo plano (envío de archivos, tile). */
    fun retener() {
        retenciones.incrementAndGet()
        iniciar()
    }

    fun soltar() {
        if (retenciones.decrementAndGet() <= 0) {
            retenciones.set(0)
            if (!enPrimerPlano) detener()
        }
    }

    @Synchronized
    private fun iniciar() {
        if (bucle?.isActive == true) return
        bucle = scope.launch { bucleConexion() }
    }

    @Synchronized
    private fun detener() {
        bucle?.cancel()
        bucle = null
        cerrarSocket()
        _estadoPc.value = null
    }

    /** Cierra y vuelve a buscar ya (después de emparejar, olvidar o cambiar de PC). */
    fun reconectar() {
        cerrarSocket()
        synchronized(this) {
            if (bucle?.isActive == true) { bucle?.cancel(); bucle = null }
        }
        _estadoPc.value = null
        if (enPrimerPlano || retenciones.get() > 0) iniciar()
    }

    private fun cerrarSocket() {
        val w = ws
        ws = null
        synchronized(lock) { sesion = null }
        try { w?.cancel() } catch (_: Exception) {}
        fallarPendientes("Se perdió la conexión con el PC.")
    }

    private fun fallarPendientes(msg: String) {
        val it = pendientes.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            e.value.complete(Respuesta(false, null, msg))
            it.remove()
        }
    }

    // ---- bucle de conexión con reintento y backoff ----

    private suspend fun bucleConexion() {
        val reintento = Reintento()
        while (scope.isActive) {
            val pc = repo.activo()
            if (pc == null) {
                _estado.value = if (repo.estado.value.pcs.isEmpty()) EstadoConexion.SinEmparejar
                else EstadoConexion.Error("No pude leer la llave guardada. Escanea el QR del PC otra vez.", reemparejar = true)
                repo.estado.first { it.pcs.isNotEmpty() && repo.activo() != null }
                continue
            }
            _estado.value = EstadoConexion.Buscando
            // Pasado el primer minuto sin PC se busca menos tiempo y con esperas de hasta 30 s (ver Reintento).
            val hallado = Descubrir.buscar(ctx, pc, if (reintento.largoPlazo) 2500 else 3500)
            if (hallado == null) {
                _estado.value = EstadoConexion.Error("No encuentro tu PC. ¿Está prendido y en la misma WiFi?")
                delay(reintento.siguiente())
                continue
            }
            val (ip, puerto) = hallado
            _estado.value = EstadoConexion.Conectando(ip)
            val resultado = sesionUnica(pc, ip, puerto)
            _estadoPc.value = null
            if (resultado.first is Cierre.Desplazado) {
                _estado.value = EstadoConexion.Error("Se conectó otro celular a tu PC y este quedó desconectado. Toca Reintentar para volver a tomar el control.")
                return // sin reintento en bucle: se reanuda con Reintentar o al volver a abrir la app
            }
            if (resultado.first is Cierre.LlaveNueva) {
                _estado.value = EstadoConexion.Error("Este celular ya no está emparejado (el PC generó un código nuevo). Escanea el QR otra vez.", reemparejar = true)
                return
            }
            if (resultado.second && System.currentTimeMillis() < energiaHasta) {
                _estado.value = EstadoConexion.PcApagandose(energiaTexto)
                energiaHasta = 0
                delay(6000)
                continue
            }
            when (resultado.first) {
                is Cierre.SinBienvenida -> _estado.value = EstadoConexion.Error(
                    "Este celular ya no está emparejado (el PC generó un código nuevo). Escanea el QR otra vez.",
                    reemparejar = true,
                )
                is Cierre.Otro -> _estado.value = EstadoConexion.Error((resultado.first as Cierre.Otro).texto)
                is Cierre.Desplazado, is Cierre.LlaveNueva -> {}
                is Cierre.Remoto -> if (!resultado.second) {
                    _estado.value = EstadoConexion.Error("Se cortó la conexión con el PC. Reintentando…")
                }
            }
            if (resultado.second) {
                reintento.reiniciar()
                delay(500)
            } else {
                delay(reintento.siguiente())
            }
        }
    }

    /** Devuelve (motivo del cierre, si llegó a conectarse). Suspende hasta que se cierra. */
    private suspend fun sesionUnica(pc: PcEmparejado, ip: String, puerto: Int): Pair<Cierre, Boolean> {
        val cierre = CompletableDeferred<Cierre>()
        cierreActual = cierre
        val bienvenido = CompletableDeferred<Unit>()
        val cn = Sesion.nuevoNonce16()
        var llego = false

        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val actual = synchronized(lock) { sesion }
                    if (actual == null) {
                        val o = json.parseToJsonElement(text).jsonObject
                        if (o["hola"] == null || o["id"]?.jsonPrimitive?.contentOrNull != pc.id) {
                            cierre.complete(Cierre.Otro("Ese equipo no es tu PC (otro id). Revisa la WiFi."))
                            webSocket.cancel(); return
                        }
                        val sn = java.util.Base64.getDecoder().decode(o["sn"]!!.jsonPrimitive.content)
                        val nueva = Sesion(pc.llave, sn, soyCelular = true)
                        synchronized(lock) { sesion = nueva }
                        enviar(cmd("auth", "cn" to cn, "disp" to dispositivo()))
                        return
                    }
                    val o = actual.descifrar(text)
                    procesar(o, cn, bienvenido, cierre, webSocket, pc.id)
                } catch (e: Exception) {
                    cierre.complete(if (bienvenido.isCompleted) Cierre.Otro("Mensaje inválido del PC; reconectando.") else Cierre.SinBienvenida)
                    webSocket.cancel()
                }
            }

            private fun porCodigo(code: Int): Cierre = when (code) {
                4001 -> Cierre.Desplazado
                4002 -> Cierre.LlaveNueva
                else -> if (bienvenido.isCompleted) Cierre.Remoto else Cierre.SinBienvenida
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                cierre.complete(porCodigo(code))
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                cierre.complete(porCodigo(code))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                cierre.complete(
                    if (bienvenido.isCompleted) Cierre.Remoto
                    else if (sesion != null) Cierre.SinBienvenida
                    else Cierre.Otro("No pude abrir la conexión con el PC. ¿Está prendido el agente?")
                )
            }
        }

        val red = try { RedLocal.red(ctx) } catch (_: Exception) { null }
        val cliente = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .apply { if (red != null) socketFactory(red.socketFactory) }
            .build()
        val host = if (ip.contains(':')) "[$ip]" else ip
        val socket = cliente.newWebSocket(Request.Builder().url("http://$host:$puerto/ws").build(), listener)
        ws = socket

        val vigilante = scope.launch {
            // Si no hay bienvenida en 5 s (el agente cierra igual), abandonar.
            if (withTimeoutOrNull(5000) { bienvenido.await() } == null) {
                cierre.complete(if (sesion != null) Cierre.SinBienvenida else Cierre.Otro("El PC no contestó."))
                socket.cancel()
            }
        }
        var keep: Job? = null
        var mouseJob: Job? = null
        var absJob: Job? = null
        try {
            val primero = withTimeoutOrNull(6000) { select(bienvenido, cierre) }
            if (primero == true) {
                llego = true
                _estado.value = EstadoConexion.Conectado
                modoEnviado = null
                sincronizarModoEstado() // el agente arranca en "completo": se le dice qué pestaña está a la vista
                keep = scope.launch {
                    while (isActive) { delay(10_000); enviar(cmd("ping")) }
                }
                mouseJob = scope.launch { bucleMouse(socket) }
                absJob = scope.launch { bucleAbs(socket) }
            }
            return cierre.await() to llego
        } finally {
            vigilante.cancel()
            keep?.cancel()
            mouseJob?.cancel()
            absJob?.cancel()
            try { socket.cancel() } catch (_: Exception) {}
            if (ws === socket) ws = null
            synchronized(lock) { sesion = null }
            cierreActual = null
            fallarPendientes("Se perdió la conexión con el PC.")
        }
    }

    /** true si llegó la bienvenida, false si se cerró antes. */
    private suspend fun select(b: CompletableDeferred<Unit>, c: CompletableDeferred<Cierre>): Boolean {
        val r = CompletableDeferred<Boolean>()
        val j1 = scope.launch { b.await(); r.complete(true) }
        val j2 = scope.launch { c.await(); r.complete(false) }
        try { return r.await() } finally { j1.cancel(); j2.cancel() }
    }

    private fun procesar(o: JsonObject, cn: String, bienvenido: CompletableDeferred<Unit>, cierre: CompletableDeferred<Cierre>, w: WebSocket, pcId: String) {
        val r = o["r"]?.jsonPrimitive?.intOrNull
        if (r != null) {
            val ok = o["ok"]?.jsonPrimitive?.booleanOrNull ?: false
            val d = o["d"] as? JsonObject
            val err = o["error"]?.jsonPrimitive?.contentOrNull
            pendientes.remove(r)?.complete(Respuesta(ok, d, err))
            return
        }
        when (o["e"]?.jsonPrimitive?.contentOrNull) {
            "bienvenido" -> {
                if (o["cn"]?.jsonPrimitive?.contentOrNull != cn) {
                    cierre.complete(Cierre.Otro("El PC no pasó la verificación de seguridad. Por seguridad no me conecto."))
                    w.cancel()
                    return
                }
                _nombrePc.value = o["nombre"]?.jsonPrimitive?.contentOrNull
                // El PC anuncia sus IPs actuales (incluida la de Tailscale): así funciona fuera de casa sin re-emparejar.
                (o["ips"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.let { runCatching { repo.agregarIps(pcId, it) } }
                bienvenido.complete(Unit)
            }
            "cuadro" -> {
                val n = o["n"]?.jsonPrimitive?.intOrNull
                val w = o["w"]?.jsonPrimitive?.intOrNull
                val h = o["h"]?.jsonPrimitive?.intOrNull
                val b = o["b"]?.jsonPrimitive?.contentOrNull
                if (n != null && w != null && h != null && b != null) {
                    _errorPantalla.value = false
                    _cuadros.trySend(CuadroPc(n, w, h, b, SystemClock.elapsedRealtime()))
                }
            }
            "pantalla_error" -> _errorPantalla.value = true
            "clip" -> o["t"]?.jsonPrimitive?.contentOrNull?.let {
                if (it.isNotEmpty()) { _clipPc.value = it; _clipEventos.value += 1 }
            }
            "estado" -> try {
                _estadoPc.value = json.decodeFromJsonElement(EstadoPc.serializer(), o)
            } catch (_: Exception) { }
        }
    }

    private fun dispositivo(): String = android.os.Build.MODEL ?: "Celular"

    // ---- envío ----

    /** Manda sin esperar respuesta. Cifrar y encolar van juntos para que `s` salga en orden. */
    fun enviar(c: JsonObject): Boolean = synchronized(lock) {
        val s = sesion ?: return false
        val w = ws ?: return false
        w.send(s.cifrar(c))
    }

    /** Encola el comando ya (en orden) y devuelve la respuesta pendiente, sin suspender. */
    fun pedirDiferido(c: JsonObject): CompletableDeferred<Respuesta> {
        val espera = CompletableDeferred<Respuesta>()
        if (_estado.value != EstadoConexion.Conectado) {
            espera.complete(Respuesta(false, null, "No hay conexión con el PC."))
            return espera
        }
        val r = siguienteR.getAndIncrement()
        pendientes[r] = espera
        if (!enviar(JsonObject(c + ("r" to JsonPrimitive(r))))) {
            pendientes.remove(r)
            espera.complete(Respuesta(false, null, "No hay conexión con el PC."))
        }
        return espera
    }

    /** Manda un comando y espera su respuesta (`r`). */
    suspend fun pedir(c: JsonObject, timeoutMs: Long = 8000): Respuesta {
        val espera = pedirDiferido(c)
        return withTimeoutOrNull(timeoutMs) { espera.await() } ?: run {
            Respuesta(false, null, "El PC no respondió a tiempo.")
        }
    }

    suspend fun pedir(c: String, vararg campos: Pair<String, Any?>, timeoutMs: Long = 8000): Respuesta =
        pedir(cmd(c, *campos), timeoutMs)

    /** Espera a estar conectado (para envíos desde el tile o compartir). */
    suspend fun esperarConectado(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { estado.first { it == EstadoConexion.Conectado } } != null

    // ---- mouse: sin esperar, ~1 envío cada 8 ms, sumando lo pendiente ----

    private val mouse = AcumuladorMouse(8)
    private val senalMouse = Channel<Unit>(Channel.CONFLATED)

    fun moverMouse(dx: Float, dy: Float) {
        mouse.agregar(dx, dy)
        senalMouse.trySend(Unit)
    }

    private suspend fun bucleMouse(socket: WebSocket) {
        mouse.limpiar()
        while (scope.isActive) {
            senalMouse.receive()
            while (mouse.hayPendiente()) {
                if (socket.queueSize() > 64 * 1024) { delay(8); continue } // socket ocupado: seguir acumulando
                val p = mouse.sacar(SystemClock.elapsedRealtime())
                if (p == null) { delay(2); continue }
                enviar(cmd("m", "x" to p.first, "y" to p.second))
            }
        }
    }

    // ---- cursor absoluto (vista de Pantalla): solo cuenta la última posición, ~1 envío cada 8 ms ----

    private val absLock = Any()
    private var absPend: Pair<Float, Float>? = null
    private val senalAbs = Channel<Unit>(Channel.CONFLATED)

    private fun enviarAbs(fx: Float, fy: Float) {
        enviar(cmd("m_abs", "x" to fx.coerceIn(0f, 1f), "y" to fy.coerceIn(0f, 1f)))
    }

    /** Mueve el cursor del PC a una fracción (0..1) de su monitor; si llegan muchas, solo sale la última. */
    fun moverAbs(fx: Float, fy: Float) {
        synchronized(absLock) { absPend = fx to fy }
        senalAbs.trySend(Unit)
    }

    /** Lo manda YA y descarta lo pendiente: úsalo justo antes de un clic para que lleguen en orden. */
    fun moverAbsYa(fx: Float, fy: Float) {
        synchronized(absLock) { absPend = null; enviarAbs(fx, fy) }
    }

    private suspend fun bucleAbs(socket: WebSocket) {
        synchronized(absLock) { absPend = null }
        while (scope.isActive) {
            senalAbs.receive()
            while (true) {
                if (socket.queueSize() > 64 * 1024) { delay(8); continue }
                val hubo = synchronized(absLock) {
                    val p = absPend
                    absPend = null
                    if (p != null) enviarAbs(p.first, p.second)
                    p != null
                }
                if (!hubo) break
                delay(8)
            }
        }
    }

    /** Uso puntual: conecta, ejecuta y suelta (tile de ajustes rápidos). */
    suspend fun <T> conConexion(timeoutMs: Long, bloque: suspend () -> T): T? {
        retener()
        try {
            if (!esperarConectado(timeoutMs)) return null
            return bloque()
        } finally {
            soltar()
        }
    }
}
