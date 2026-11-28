// hc-control.exe: helper persistente de HC Control (mouse, teclado, volumen, brillo, portapapeles, energía, estado…).
// Atiende comandos por stdin (una línea = un comando) y responde por stdout (una línea JSON). MISMO protocolo que tenía control.ps1:
//   - "M dx dy"            -> mover el mouse (sin respuesta, camino rápido sin JSON)
//   - "A fx fy"            -> cursor a una fracción 0..1 del monitor principal (SetCursorPos, sin respuesta)
//   - {"id":n,"op":"..."}  -> comando JSON; responde {"id":n,"ok":true,"d":{...}} o {"id":n,"ok":false,"error":"..."}
// Todo lo que entra y sale es ASCII puro (lo no-ASCII va como \uXXXX).
//
// Escritorios: antes de cada operación el hilo principal pasa al escritorio que recibe la entrada (Default / Winlogon / UAC).
// Por eso el hilo principal NO usa Windows.Forms ni crea ventanas ni hooks (SetThreadDesktop fallaría). El portapapeles
// (que sí necesita Windows.Forms) vive en su propio hilo STA, que se queda siempre en el escritorio Default.
// Compilar: ver compilar.ps1 (junto con hc-comun.cs).
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace HC {

  // ---------- Core Audio (volumen) por COM interop ----------
  [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
  class MMDeviceEnumeratorCom { }

  [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IMMDeviceEnumerator {
    int EnumAudioEndpoints(int dataFlow, int stateMask, out IntPtr devices);
    int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
  }

  [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IMMDevice {
    int Activate(ref Guid iid, int clsCtx, IntPtr activationParams, [MarshalAs(UnmanagedType.IUnknown)] out object iface);
  }

  [ComImport, Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IAudioEndpointVolume {
    int RegisterControlChangeNotify(IntPtr notify);
    int UnregisterControlChangeNotify(IntPtr notify);
    int GetChannelCount(out uint count);
    int SetMasterVolumeLevel(float levelDb, ref Guid ctx);
    int SetMasterVolumeLevelScalar(float level, ref Guid ctx);
    int GetMasterVolumeLevel(out float levelDb);
    int GetMasterVolumeLevelScalar(out float level);
    int SetChannelVolumeLevel(uint channel, float levelDb, ref Guid ctx);
    int SetChannelVolumeLevelScalar(uint channel, float level, ref Guid ctx);
    int GetChannelVolumeLevel(uint channel, out float levelDb);
    int GetChannelVolumeLevelScalar(uint channel, out float level);
    int SetMute([MarshalAs(UnmanagedType.Bool)] bool mute, ref Guid ctx);
    int GetMute([MarshalAs(UnmanagedType.Bool)] out bool mute);
  }

  public static class Programa {
    static TextWriter salida;
    static readonly object cerrojoSalida = new object();

    /// <summary>Escribe una línea de respuesta (con cerrojo: las operaciones lentas responden desde otro hilo).</summary>
    public static void Escribir(string linea) {
      lock (cerrojoSalida) {
        salida.Write(linea);
        salida.Write('\n');
        salida.Flush();
      }
    }

    public static int Main(string[] args) {
      try {
        salida = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false), 1 << 16);
        TextReader entrada = new StreamReader(Console.OpenStandardInput(), new UTF8Encoding(false), false, 1 << 16);
        Ctl.Iniciar();
        Escribir("{\"listo\":true}");
        string linea;
        while ((linea = entrada.ReadLine()) != null) { // stdin cerrado: el agente terminó
          string resp = null;
          // Un movimiento que Windows rechaza no debe tumbar el helper.
          try { resp = Ctl.Handle(linea); } catch (Exception) { resp = null; }
          if (resp != null) Escribir(resp);
        }
        return 0;
      } catch (IOException) {
        return 1; // el agente cerró la salida
      }
    }
  }

  public static class Ctl {
    // ---------- P/Invoke ----------
    [StructLayout(LayoutKind.Sequential)]
    struct MOUSEINPUT { public int dx, dy; public uint mouseData, dwFlags, time; public IntPtr dwExtraInfo; }
    [StructLayout(LayoutKind.Sequential)]
    struct KEYBDINPUT { public ushort wVk, wScan; public uint dwFlags, time; public IntPtr dwExtraInfo; }
    [StructLayout(LayoutKind.Sequential)]
    struct HARDWAREINPUT { public uint uMsg; public ushort wParamL, wParamH; }
    [StructLayout(LayoutKind.Explicit)]
    struct INPUTUNION {
      [FieldOffset(0)] public MOUSEINPUT mi;
      [FieldOffset(0)] public KEYBDINPUT ki;
      [FieldOffset(0)] public HARDWAREINPUT hi;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct INPUT { public uint type; public INPUTUNION u; }
    [StructLayout(LayoutKind.Sequential)]
    struct LASTINPUTINFO { public uint cbSize; public uint dwTime; }
    [StructLayout(LayoutKind.Sequential)]
    struct POINT { public int X, Y; }
    [StructLayout(LayoutKind.Sequential)]
    struct SYSTEM_POWER_STATUS { public byte ACLineStatus, BatteryFlag, BatteryLifePercent, SystemStatusFlag; public uint BatteryLifeTime, BatteryFullLifeTime; }

    [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr h, StringBuilder sb, int max);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
    [DllImport("user32.dll")] static extern bool GetLastInputInfo(ref LASTINPUTINFO info);
    [DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
    [DllImport("user32.dll")] static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr ctx);
    [DllImport("user32.dll")] static extern bool SetCursorPos(int x, int y);
    [DllImport("user32.dll")] static extern bool GetCursorPos(out POINT p);
    [DllImport("user32.dll")] static extern uint GetClipboardSequenceNumber();
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern uint RegisterClipboardFormat(string nombre);
    [DllImport("user32.dll")] static extern bool IsClipboardFormatAvailable(uint formato);
    [DllImport("user32.dll", SetLastError = true)] static extern bool OpenClipboard(IntPtr dueno);
    [DllImport("user32.dll")] static extern bool CloseClipboard();
    [DllImport("user32.dll")] static extern IntPtr GetClipboardData(uint formato);
    [DllImport("kernel32.dll")] static extern IntPtr GlobalLock(IntPtr h);
    [DllImport("kernel32.dll")] static extern bool GlobalUnlock(IntPtr h);
    [DllImport("kernel32.dll")] static extern UIntPtr GlobalSize(IntPtr h);
    [DllImport("user32.dll", SetLastError = true)]
    static extern IntPtr SendMessageTimeout(IntPtr h, uint msg, IntPtr wp, IntPtr lp, uint flags, uint timeout, out IntPtr result);
    [DllImport("powrprof.dll", SetLastError = true)]
    static extern bool SetSuspendState(bool hibernate, bool force, bool disableWakeEvent);
    [DllImport("kernel32.dll")] static extern bool GetSystemPowerStatus(out SYSTEM_POWER_STATUS s);
    [DllImport("wtsapi32.dll", SetLastError = true)] static extern bool WTSLogoffSession(IntPtr server, int sesion, bool esperar);
    [DllImport("user32.dll", SetLastError = true)] static extern bool AddClipboardFormatListener(IntPtr h);
    [DllImport("user32.dll", SetLastError = true)] static extern bool PostMessage(IntPtr h, uint msg, IntPtr wp, IntPtr lp);
    [DllImport("kernel32.dll")] static extern IntPtr GetCurrentProcess();

    const uint INPUT_MOUSE = 0, INPUT_KEYBOARD = 1;
    const uint MOUSEEVENTF_MOVE = 0x0001, MOUSEEVENTF_LEFTDOWN = 0x0002, MOUSEEVENTF_LEFTUP = 0x0004,
               MOUSEEVENTF_RIGHTDOWN = 0x0008, MOUSEEVENTF_RIGHTUP = 0x0010, MOUSEEVENTF_MIDDLEDOWN = 0x0020,
               MOUSEEVENTF_MIDDLEUP = 0x0040, MOUSEEVENTF_WHEEL = 0x0800, MOUSEEVENTF_HWHEEL = 0x1000;
    const uint KEYEVENTF_EXTENDEDKEY = 0x0001, KEYEVENTF_KEYUP = 0x0002, KEYEVENTF_UNICODE = 0x0004;

    static readonly JavaScriptSerializer Json = new JavaScriptSerializer();

    /// <summary>DPI per-monitor v2 y el hilo que refresca el brillo (WMI es lento; así no bloquea el ratón).</summary>
    public static void Iniciar() {
      bool dpiOk = false;
      try { dpiOk = SetProcessDpiAwarenessContext((IntPtr)(-4)); } catch (Exception) { } // PER_MONITOR_AWARE_V2
      if (!dpiOk) { try { SetProcessDPIAware(); } catch (Exception) { } }
      Json.MaxJsonLength = 8 * 1024 * 1024;
      // Ya no hay hilo permanente de brillo: WMI se consulta solo cuando el estado lo pide y la caché venció (ver BrilloActual).
    }

    // ---------- Entrada de comandos ----------
    /// <summary>Atiende una línea. Devuelve la línea de respuesta o null si no hay que responder (o si se responde después).</summary>
    public static string Handle(string line) {
      if (line == null) return null;
      line = line.Trim();
      if (line.Length == 0) return null;
      if (line[0] == 'M' && line.Length > 2 && line[1] == ' ') {
        string[] p = line.Split(' ');
        int dx, dy;
        if (p.Length == 3 && int.TryParse(p[1], out dx) && int.TryParse(p[2], out dy)) { Win.SincronizarEscritorio(); MoveRel(dx, dy); }
        return null;
      }
      if (line[0] == 'A' && line.Length > 2 && line[1] == ' ') {
        // "A fx fy": cursor a una fracción (0..1) del monitor principal (el agente manda una sola línea por lote).
        string[] p = line.Split(' ');
        double fx, fy;
        if (p.Length == 3 && double.TryParse(p[1], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out fx) &&
            double.TryParse(p[2], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out fy)) { Win.SincronizarEscritorio(); MoveAbs(fx, fy); }
        return null;
      }
      object id = null;
      try {
        Dictionary<string, object> d = Json.DeserializeObject(line) as Dictionary<string, object>;
        if (d == null) return null;
        if (d.ContainsKey("id")) id = d["id"];
        string op = Str(d, "op");
        if (op == "entregar") { EntregarAsync(id, d); return null; } // lenta: responde desde otro hilo, sin frenar el ratón
        Win.SincronizarEscritorio();
        Dictionary<string, object> res = Ejecutar(op, d);
        if (id == null) return null;
        return Responder(id, res);
      } catch (Exception ex) {
        if (id == null) return null;
        return Fallo(id, ex);
      }
    }

    static string Responder(object id, Dictionary<string, object> res) {
      Dictionary<string, object> r = new Dictionary<string, object>();
      r["id"] = id; r["ok"] = true; r["d"] = res;
      return Ascii(Json.Serialize(r));
    }
    static string Fallo(object id, Exception ex) {
      Dictionary<string, object> r = new Dictionary<string, object>();
      r["id"] = id; r["ok"] = false; r["error"] = ex.Message;
      return Ascii(Json.Serialize(r));
    }

    static Dictionary<string, object> Ejecutar(string op, Dictionary<string, object> d) {
      Dictionary<string, object> o = new Dictionary<string, object>();
      switch (op) {
        case "ping": break;
        case "boton": Boton(Str(d, "b"), Str(d, "a")); break;
        case "rueda": Rueda(Int(d, "x", 0), Int(d, "y", 0)); break;
        case "texto": Texto(Str(d, "t")); break;
        case "tecla": Tecla(Str(d, "k"), d.ContainsKey("mods") ? d["mods"] as object[] : null); break;
        case "media": Media(Str(d, "k")); break;
        case "volumen": return Volumen(d);
        case "brillo": SetBrillo(Int(d, "n", 0)); o["brillo"] = BrilloActual(); break;
        case "estado": return Estado();
        case "escritorio": o["escritorio"] = Win.Clasificar(); break;
        case "desbloquear": Desbloquear(Str(d, "pin")); break;
        case "pantalla":
          o["ancho"] = GetSystemMetrics(0); o["alto"] = GetSystemMetrics(1); break;
        case "pantalla_off": PantallaOff(); break;
        case "cerrar_sesion": CerrarSesion(); break;
        case "suspender": Suspender(false); break;
        case "hibernar": Suspender(true); break;
        case "clip_get": o["t"] = Clip.Get(); o["seq"] = (long)GetClipboardSequenceNumber(); break;
        case "clip_set": o["seq"] = Clip.Set(Str(d, "t")); break;
        case "clip_poll": return Clip.Poll(Long(d, "seq", -1));
        case "clip_escuchar": Clip.Escuchar(); break; // desde aquí el helper avisa solo: {"ev":"clip","seq":n,"t":"..."} (sin sondeo)
        case "eco": Win.Eco(GetCurrentProcess(), Bool(d, "on")); o["eco"] = Win.EcoActivo(GetCurrentProcess()); break;
        case "cursor": { POINT p; GetCursorPos(out p); o["x"] = p.X; o["y"] = p.Y; break; }
        default: throw new Exception("Operacion desconocida");
      }
      return o;
    }

    // ---------- Utilidades ----------
    static string Str(Dictionary<string, object> d, string k) {
      object v; return d.TryGetValue(k, out v) && v != null ? Convert.ToString(v) : "";
    }
    static int Int(Dictionary<string, object> d, string k, int def) {
      object v; if (!d.TryGetValue(k, out v) || v == null) return def;
      try { return Convert.ToInt32(Math.Round(Convert.ToDouble(v))); } catch (Exception) { return def; }
    }
    static bool Bool(Dictionary<string, object> d, string k) { object v; return d.TryGetValue(k, out v) && v is bool && (bool)v; }
    static long Long(Dictionary<string, object> d, string k, long def) {
      object v; if (!d.TryGetValue(k, out v) || v == null) return def;
      try { return Convert.ToInt64(Math.Round(Convert.ToDouble(v))); } catch (Exception) { return def; }
    }
    /// <summary>Escapa todo lo no-ASCII como \uXXXX (solo aparece dentro de strings JSON).</summary>
    static string Ascii(string s) {
      StringBuilder sb = new StringBuilder(s.Length + 16);
      foreach (char c in s) {
        if (c < 127) sb.Append(c);
        else sb.Append("\\u").Append(((int)c).ToString("x4"));
      }
      return sb.ToString();
    }

    // ---------- Mouse ----------
    static INPUT Mouse(int dx, int dy, uint data, uint flags) {
      INPUT i = new INPUT(); i.type = INPUT_MOUSE;
      i.u.mi.dx = dx; i.u.mi.dy = dy; i.u.mi.mouseData = data; i.u.mi.dwFlags = flags;
      return i;
    }
    static void Enviar(INPUT[] inputs) {
      if (inputs.Length == 0) return;
      uint n = SendInput((uint)inputs.Length, inputs, Marshal.SizeOf(typeof(INPUT)));
      if (n == 0) throw new Exception("Windows rechazo la entrada");
    }
    static void MoveRel(int dx, int dy) {
      Enviar(new INPUT[] { Mouse(dx, dy, 0, MOUSEEVENTF_MOVE) });
    }
    static void MoveAbs(double fx, double fy) {
      int W = GetSystemMetrics(0), H = GetSystemMetrics(1);
      fx = Math.Max(0.0, Math.Min(1.0, fx)); fy = Math.Max(0.0, Math.Min(1.0, fy));
      SetCursorPos((int)Math.Round(fx * (W - 1)), (int)Math.Round(fy * (H - 1)));
    }
    static void Boton(string b, string a) {
      uint down, up;
      switch (b) {
        case "izq": down = MOUSEEVENTF_LEFTDOWN; up = MOUSEEVENTF_LEFTUP; break;
        case "der": down = MOUSEEVENTF_RIGHTDOWN; up = MOUSEEVENTF_RIGHTUP; break;
        case "medio": down = MOUSEEVENTF_MIDDLEDOWN; up = MOUSEEVENTF_MIDDLEUP; break;
        default: throw new Exception("Boton invalido");
      }
      switch (a) {
        case "click": Enviar(new INPUT[] { Mouse(0, 0, 0, down), Mouse(0, 0, 0, up) }); break;
        case "doble": Enviar(new INPUT[] { Mouse(0, 0, 0, down), Mouse(0, 0, 0, up), Mouse(0, 0, 0, down), Mouse(0, 0, 0, up) }); break;
        case "abajo": Enviar(new INPUT[] { Mouse(0, 0, 0, down) }); break;
        case "arriba": Enviar(new INPUT[] { Mouse(0, 0, 0, up) }); break;
        default: throw new Exception("Accion de boton invalida");
      }
    }
    static void Rueda(int x, int y) {
      List<INPUT> l = new List<INPUT>();
      if (y != 0) l.Add(Mouse(0, 0, unchecked((uint)y), MOUSEEVENTF_WHEEL));
      if (x != 0) l.Add(Mouse(0, 0, unchecked((uint)x), MOUSEEVENTF_HWHEEL));
      Enviar(l.ToArray());
    }

    // ---------- Teclado ----------
    static INPUT Tec(ushort vk, ushort scan, uint flags) {
      INPUT i = new INPUT(); i.type = INPUT_KEYBOARD;
      i.u.ki.wVk = vk; i.u.ki.wScan = scan; i.u.ki.dwFlags = flags;
      return i;
    }
    static void Texto(string t) {
      List<INPUT> l = new List<INPUT>();
      foreach (char c in t) {
        if (c == '\r') continue;
        if (c == '\n') { l.Add(Tec(0x0D, 0, 0)); l.Add(Tec(0x0D, 0, KEYEVENTF_KEYUP)); continue; }
        if (c == '\t') { l.Add(Tec(0x09, 0, 0)); l.Add(Tec(0x09, 0, KEYEVENTF_KEYUP)); continue; }
        l.Add(Tec(0, c, KEYEVENTF_UNICODE));
        l.Add(Tec(0, c, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
      }
      // En lotes para no pasar de un tamano razonable por llamada.
      for (int i = 0; i < l.Count; i += 400) {
        int n = Math.Min(400, l.Count - i);
        INPUT[] lote = new INPUT[n];
        l.CopyTo(i, lote, 0, n);
        Enviar(lote);
      }
    }
    static readonly Dictionary<string, ushort> Teclas = CrearTeclas();
    static Dictionary<string, ushort> CrearTeclas() {
      Dictionary<string, ushort> m = new Dictionary<string, ushort>();
      for (char c = 'a'; c <= 'z'; c++) m[c.ToString()] = (ushort)(0x41 + (c - 'a'));
      for (char c = '0'; c <= '9'; c++) m[c.ToString()] = (ushort)(0x30 + (c - '0'));
      for (int i = 1; i <= 12; i++) m["f" + i] = (ushort)(0x70 + i - 1);
      m["enter"] = 0x0D; m["esc"] = 0x1B; m["tab"] = 0x09; m["backspace"] = 0x08; m["suprimir"] = 0x2E;
      m["espacio"] = 0x20; m["arriba"] = 0x26; m["abajo"] = 0x28; m["izquierda"] = 0x25; m["derecha"] = 0x27;
      m["inicio"] = 0x24; m["fin"] = 0x23; m["repag"] = 0x21; m["avpag"] = 0x22; m["imprpant"] = 0x2C;
      m["menu"] = 0x5D; m["win"] = 0x5B; m["insertar"] = 0x2D;
      return m;
    }
    static bool Extendida(ushort vk) {
      return (vk >= 0x21 && vk <= 0x28) || vk == 0x2C || vk == 0x2D || vk == 0x2E || vk == 0x5B || vk == 0x5D;
    }
    static ushort Modificador(string m) {
      switch (m) {
        case "ctrl": return 0x11;
        case "alt": return 0x12;
        case "shift": return 0x10;
        case "win": return 0x5B;
        default: throw new Exception("Modificador invalido");
      }
    }
    static void Tecla(string k, object[] mods) {
      ushort vk;
      if (!Teclas.TryGetValue((k ?? "").ToLowerInvariant(), out vk)) throw new Exception("Tecla desconocida");
      List<ushort> ms = new List<ushort>();
      if (mods != null) foreach (object o in mods) { ushort mv = Modificador(Convert.ToString(o)); if (!ms.Contains(mv)) ms.Add(mv); }
      List<INPUT> l = new List<INPUT>();
      foreach (ushort mv in ms) l.Add(Tec(mv, 0, mv == 0x5B ? KEYEVENTF_EXTENDEDKEY : 0));
      uint ext = Extendida(vk) ? KEYEVENTF_EXTENDEDKEY : 0;
      l.Add(Tec(vk, 0, ext));
      l.Add(Tec(vk, 0, ext | KEYEVENTF_KEYUP));
      for (int i = ms.Count - 1; i >= 0; i--) l.Add(Tec(ms[i], 0, KEYEVENTF_KEYUP | (ms[i] == 0x5B ? KEYEVENTF_EXTENDEDKEY : 0)));
      Enviar(l.ToArray());
    }
    static void Media(string k) {
      ushort vk;
      switch (k) {
        case "play": vk = 0xB3; break;
        case "siguiente": vk = 0xB0; break;
        case "anterior": vk = 0xB1; break;
        case "stop": vk = 0xB2; break;
        default: throw new Exception("Tecla multimedia invalida");
      }
      Enviar(new INPUT[] { Tec(vk, 0, KEYEVENTF_EXTENDEDKEY), Tec(vk, 0, KEYEVENTF_EXTENDEDKEY | KEYEVENTF_KEYUP) });
    }

    // ---------- Desbloquear (pantalla de bloqueo / inicio de sesión) ----------
    /// <summary>
    /// Espacio (despierta la pantalla de bloqueo) → espera → Retroceso (borra el espacio si ya había un campo de contraseña
    /// enfocado; en un campo vacío no hace nada) → escribe la clave → Enter. Solo si el escritorio es "bloqueo" o "sin_sesion".
    /// Las cifras 0-9 se mandan como teclas reales (el campo de PIN las espera así); el resto, como texto unicode.
    /// La clave nunca se registra y el arreglo de caracteres se borra al terminar.
    /// </summary>
    static void Desbloquear(string pin) {
      string esc = Win.Clasificar();
      if (esc != "bloqueo" && esc != "sin_sesion") throw new Exception("El PC no esta bloqueado");
      if (pin == null || pin.Length < 1 || pin.Length > 128) throw new Exception("Clave invalida");
      char[] cs = pin.ToCharArray();
      try {
        Pulsar(0x20);
        Thread.Sleep(1200);
        Pulsar(0x08);
        Thread.Sleep(80);
        foreach (char c in cs) {
          if (c >= '0' && c <= '9') Pulsar((ushort)c); // VK_0..VK_9 coinciden con el código ASCII
          else Enviar(new INPUT[] { Tec(0, c, KEYEVENTF_UNICODE), Tec(0, c, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP) });
          Thread.Sleep(15);
        }
        Thread.Sleep(80);
        Pulsar(0x0D);
      } finally { Array.Clear(cs, 0, cs.Length); }
    }
    static void Pulsar(ushort vk) {
      Enviar(new INPUT[] { Tec(vk, 0, 0), Tec(vk, 0, KEYEVENTF_KEYUP) });
    }

    // ---------- Volumen ----------
    static IAudioEndpointVolume AbrirVolumen() {
      IMMDeviceEnumerator en = (IMMDeviceEnumerator)(new MMDeviceEnumeratorCom());
      IMMDevice dev;
      Marshal.ThrowExceptionForHR(en.GetDefaultAudioEndpoint(0, 1, out dev)); // eRender, eMultimedia
      Guid iid = typeof(IAudioEndpointVolume).GUID;
      object o;
      Marshal.ThrowExceptionForHR(dev.Activate(ref iid, 23, IntPtr.Zero, out o)); // CLSCTX_ALL
      Marshal.ReleaseComObject(dev);
      Marshal.ReleaseComObject(en);
      return (IAudioEndpointVolume)o;
    }
    // La interfaz de volumen se reutiliza 30 s (crear el enumerador COM en cada estado era lo más caro); si falla se suelta y se reabre.
    static IAudioEndpointVolume volCache;
    static int volTs;
    static void SoltarVolumen() {
      if (volCache != null) { try { Marshal.ReleaseComObject(volCache); } catch (Exception) { } volCache = null; }
    }
    static Dictionary<string, object> Volumen(Dictionary<string, object> d) {
      // Como SYSTEM se suplanta al usuario para que Core Audio use SU dispositivo predeterminado (mejor esfuerzo).
      using (Win.Suplantacion s = new Win.Suplantacion(Win.SesionPropia(), false)) {
        if (volCache != null && unchecked(Environment.TickCount - volTs) > 30000) SoltarVolumen();
        if (volCache == null) { volCache = AbrirVolumen(); volTs = Environment.TickCount; }
        IAudioEndpointVolume v = volCache;
        try {
          Guid ctx = Guid.Empty;
          float cur; v.GetMasterVolumeLevelScalar(out cur);
          bool mute; v.GetMute(out mute);
          if (d.ContainsKey("n") && d["n"] != null) {
            int n = Math.Max(0, Math.Min(100, Int(d, "n", 0)));
            Marshal.ThrowExceptionForHR(v.SetMasterVolumeLevelScalar(n / 100f, ref ctx));
            if (n > 0 && mute) { v.SetMute(false, ref ctx); }
          } else if (d.ContainsKey("delta") && d["delta"] != null) {
            int n = Math.Max(0, Math.Min(100, (int)Math.Round(cur * 100) + Int(d, "delta", 0)));
            Marshal.ThrowExceptionForHR(v.SetMasterVolumeLevelScalar(n / 100f, ref ctx));
            if (n > 0 && mute) { v.SetMute(false, ref ctx); }
          }
          if (d.ContainsKey("mute") && d["mute"] != null) {
            object m = d["mute"];
            bool nuevo = (m is bool) ? (bool)m : !mute;
            // En el protocolo "mute: true" alterna; "toggle" tambien.
            if (m is bool && (bool)m) nuevo = !mute;
            Marshal.ThrowExceptionForHR(v.SetMute(nuevo, ref ctx));
          }
          v.GetMasterVolumeLevelScalar(out cur);
          v.GetMute(out mute);
          Dictionary<string, object> o = new Dictionary<string, object>();
          o["volumen"] = (int)Math.Round(cur * 100);
          o["mute"] = mute;
          return o;
        } catch (Exception) { SoltarVolumen(); throw; }
      }
    }

    // ---------- Brillo (WMI, con cache refrescada en segundo plano) ----------
    // Sin hilo permanente: la caché vale 15 s (5 min si el equipo no tiene brillo por WMI); al vencer, UNA consulta en segundo plano
    // y mientras tanto se devuelve el valor anterior. Cambiar el brillo desde aquí actualiza la caché al instante.
    static volatile int brilloCache = -1;
    static volatile bool brilloCargado = false;
    static int brilloTs, brilloTtl = 15000, brilloEnCurso = 0;
    static void BrilloRefrescar() {
      if (Interlocked.CompareExchange(ref brilloEnCurso, 1, 0) != 0) return;
      Thread t = new Thread(delegate() {
        int val = -1;
        try {
          using (System.Management.ManagementObjectSearcher s = new System.Management.ManagementObjectSearcher("root\\wmi", "SELECT CurrentBrightness FROM WmiMonitorBrightness"))
          using (System.Management.ManagementObjectCollection c = s.Get()) {
            foreach (System.Management.ManagementBaseObject b in c) { val = Convert.ToInt32(b["CurrentBrightness"]); break; }
          }
        } catch (Exception) { val = -1; }
        brilloCache = val;
        brilloTtl = val < 0 ? 300000 : 15000;
        brilloTs = Environment.TickCount;
        brilloCargado = true;
        brilloEnCurso = 0;
      });
      t.IsBackground = true;
      t.Start();
    }
    static object BrilloActual() {
      bool primera = !brilloCargado;
      if (primera || unchecked(Environment.TickCount - brilloTs) > brilloTtl) {
        BrilloRefrescar();
        if (primera) for (int i = 0; i < 16 && !brilloCargado; i++) Thread.Sleep(50); // la primera lectura sí se espera (hasta 0,8 s)
      }
      return brilloCache < 0 ? null : (object)brilloCache;
    }
    static void SetBrillo(int n) {
      n = Math.Max(0, Math.Min(100, n));
      bool hecho = false;
      using (System.Management.ManagementObjectSearcher s = new System.Management.ManagementObjectSearcher("root\\wmi", "SELECT * FROM WmiMonitorBrightnessMethods"))
      using (System.Management.ManagementObjectCollection c = s.Get()) {
        foreach (System.Management.ManagementObject m in c) {
          m.InvokeMethod("WmiSetBrightness", new object[] { (uint)1, (byte)n });
          hecho = true;
        }
      }
      if (!hecho) throw new Exception("Este equipo no permite cambiar el brillo");
      brilloCache = n;
      brilloTtl = 15000;
      brilloTs = Environment.TickCount;
      brilloCargado = true;
    }

    // ---------- Estado ----------
    [DllImport("kernel32.dll", SetLastError = true)] static extern IntPtr OpenProcess(uint acceso, bool heredar, uint pid);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    static extern bool QueryFullProcessImageName(IntPtr h, uint flags, StringBuilder sb, ref int tam);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr h);
    static uint appPid; static string appNombre = "";
    /// <summary>Nombre del programa de un pid sin Process.ProcessName (que lee la lista completa de procesos: ~6 ms). Cachea el último.</summary>
    static string NombreApp(uint pid) {
      if (pid == appPid && appNombre.Length > 0) return appNombre;
      string n = "";
      IntPtr h = OpenProcess(0x1000 /*PROCESS_QUERY_LIMITED_INFORMATION*/, false, pid);
      if (h != IntPtr.Zero) {
        try {
          StringBuilder sb = new StringBuilder(520); int tam = sb.Capacity;
          if (QueryFullProcessImageName(h, 0, sb, ref tam)) n = Path.GetFileNameWithoutExtension(sb.ToString());
        } catch (Exception) { } finally { CloseHandle(h); }
      }
      if (n.Length == 0) { try { using (Process p = Process.GetProcessById((int)pid)) n = p.ProcessName; } catch (Exception) { } }
      appPid = pid; appNombre = n;
      return n;
    }
    static Dictionary<string, object> Estado() {
      Dictionary<string, object> o = new Dictionary<string, object>();
      try {
        Dictionary<string, object> v = Volumen(new Dictionary<string, object>());
        o["volumen"] = v["volumen"]; o["mute"] = v["mute"];
      } catch (Exception) { o["volumen"] = null; o["mute"] = null; }
      o["brillo"] = BrilloActual();
      o["escritorio"] = Win.Clasificar();
      // Ventana activa
      Dictionary<string, object> w = new Dictionary<string, object>();
      w["titulo"] = ""; w["app"] = "";
      try {
        IntPtr h = GetForegroundWindow();
        if (h != IntPtr.Zero) {
          StringBuilder sb = new StringBuilder(512);
          GetWindowText(h, sb, 512);
          w["titulo"] = sb.ToString();
          uint pid; GetWindowThreadProcessId(h, out pid);
          w["app"] = NombreApp(pid);
        }
      } catch (Exception) { }
      o["ventana"] = w;
      // Inactividad
      try {
        LASTINPUTINFO li = new LASTINPUTINFO(); li.cbSize = (uint)Marshal.SizeOf(typeof(LASTINPUTINFO));
        if (GetLastInputInfo(ref li)) o["activo"] = (int)(unchecked((uint)Environment.TickCount - li.dwTime) / 1000);
        else o["activo"] = 0;
      } catch (Exception) { o["activo"] = 0; }
      // Bateria (sin Windows.Forms: este hilo no puede tener ventanas). Caché de 30 s.
      if (unchecked(Environment.TickCount - batTs) > 30000 || !batLeida) {
        object bat = null;
        try {
          SYSTEM_POWER_STATUS ps;
          if (GetSystemPowerStatus(out ps) && (ps.BatteryFlag & 128) == 0 && ps.BatteryLifePercent <= 100) {
            Dictionary<string, object> b = new Dictionary<string, object>();
            b["n"] = (int)ps.BatteryLifePercent;
            b["cargando"] = (ps.BatteryFlag & 8) != 0 || (ps.ACLineStatus == 1 && ps.BatteryLifePercent < 100);
            bat = b;
          }
        } catch (Exception) { }
        batCache = bat; batTs = Environment.TickCount; batLeida = true;
      }
      o["bateria"] = batCache;
      return o;
    }
    static object batCache; static int batTs; static bool batLeida;

    // ---------- Pantalla / energia ----------
    static void PantallaOff() {
      IntPtr r;
      // HWND_BROADCAST, WM_SYSCOMMAND, SC_MONITORPOWER, 2 = apagar; con timeout para no colgarse.
      SendMessageTimeout((IntPtr)0xFFFF, 0x0112, (IntPtr)0xF170, (IntPtr)2, 2 /*SMTO_ABORTIFHUNG*/, 1000, out r);
    }
    static void Suspender(bool hibernar) {
      // Se hace en otro hilo para poder responder antes de que el equipo se duerma.
      Thread t = new Thread(delegate() { Thread.Sleep(300); SetSuspendState(hibernar, true, false); });
      t.IsBackground = true;
      t.Start();
    }
    /// <summary>Cierra la sesión del usuario (WTSLogoffSession). Si nadie ha iniciado sesión, error.</summary>
    static void CerrarSesion() {
      uint sesion = Win.SesionPropia();
      if (sesion == Win.SinSesion || Win.UsuarioDeSesion(sesion).Length == 0) throw new Exception("Primero inicia sesion en el PC");
      if (!WTSLogoffSession(IntPtr.Zero, (int)sesion, false)) throw new Exception("No se pudo cerrar la sesion");
    }

    // ---------- Entrega de archivos al usuario ----------
    /// <summary>
    /// Mueve un archivo ya recibido (carpeta de recepción protegida, solo SYSTEM/Administradores) a "Descargas\HC Control" del usuario
    /// con sesión. La carpeta y el archivo se crean SUPLANTANDO al usuario: el dueño es él, y si él puso un enlace/junction en esa carpeta
    /// solo consigue escribir donde ya podía. Corre en otro hilo (puede tardar con archivos grandes) y responde al terminar.
    /// </summary>
    static void EntregarAsync(object id, Dictionary<string, object> d) {
      string origen = Str(d, "origen"), nombre = Str(d, "nombre");
      Thread t = new Thread(delegate() {
        string resp;
        try { resp = Responder(id, Entregar(origen, nombre)); }
        catch (Exception ex) { resp = Fallo(id, ex); }
        if (id != null) Programa.Escribir(resp);
      });
      t.IsBackground = true;
      t.Start();
    }
    static Dictionary<string, object> Entregar(string origen, string nombre) {
      if (string.IsNullOrEmpty(origen) || string.IsNullOrEmpty(nombre) || nombre.Length > 200 ||
          nombre.IndexOfAny(new char[] { '\\', '/', ':', '*', '?', '"', '<', '>', '|', '\0' }) >= 0 || nombre == "." || nombre == "..")
        throw new Exception("Nombre de archivo invalido");
      string raiz = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "HCControl", "recibidos");
      string src = Path.GetFullPath(origen);
      if (!string.Equals(Path.GetDirectoryName(src), raiz, StringComparison.OrdinalIgnoreCase)) throw new Exception("Origen no permitido");
      long tam;
      string destino = null;
      using (FileStream fin = new FileStream(src, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16)) { // se abre como SYSTEM
        tam = fin.Length;
        using (Win.Suplantacion s = new Win.Suplantacion(Win.SesionPropia(), true)) {
          string carpeta = Path.Combine(Win.CarpetaDescargas(s.Token), "HC Control");
          Directory.CreateDirectory(carpeta);
          FileStream fout = null;
          for (int i = 1; i < 1000 && fout == null; i++) {
            string cand = Path.Combine(carpeta, i == 1 ? nombre : ConSufijo(nombre, i));
            try { fout = new FileStream(cand, FileMode.CreateNew, FileAccess.Write, FileShare.None, 1 << 16); destino = cand; }
            catch (IOException) { if (!File.Exists(cand)) throw; } // ya existe: se prueba el siguiente sufijo
          }
          if (fout == null) throw new Exception("No se pudo crear el archivo");
          using (fout) {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = fin.Read(buf, 0, buf.Length)) > 0) fout.Write(buf, 0, n);
          }
        }
      }
      try { File.Delete(src); } catch (Exception) { }
      Dictionary<string, object> o = new Dictionary<string, object>();
      o["ruta"] = destino; o["tam"] = tam;
      return o;
    }
    static string ConSufijo(string nombre, int i) {
      string ext = Path.GetExtension(nombre);
      string baseN = nombre.Substring(0, nombre.Length - ext.Length);
      return baseN + " (" + i + ")" + ext;
    }

    // ---------- Portapapeles: hilo STA propio, siempre en el escritorio Default ----------
    static class Clip {
      // El hilo STA tiene una ventana "solo mensajes" y un bucle de mensajes: recibe WM_CLIPBOARDUPDATE (AddClipboardFormatListener)
      // y también las tareas (En<T>), que se avisan con un PostMessage. Sin sondeo: en reposo no consume nada.
      const uint WM_CLIPBOARDUPDATE = 0x031D, WM_APP = 0x8000;
      static readonly BlockingCollection<Action> cola = new BlockingCollection<Action>();
      static Thread hilo;
      static readonly object c = new object();
      static IntPtr hwnd = IntPtr.Zero;
      static readonly ManualResetEvent hiloListo = new ManualResetEvent(false);
      static bool ocupado, cambioPendiente, escuchando;
      static long ultimoSeq = -1, seqPropio = -1;
      static int intentos, ultimoTextoTs;
      static string ultimoTexto;
      static System.Threading.Timer reintento;

      class Ventana : System.Windows.Forms.NativeWindow {
        protected override void WndProc(ref System.Windows.Forms.Message m) {
          uint msg = (uint)m.Msg;
          if (msg == WM_CLIPBOARDUPDATE || msg == WM_APP + 1) { cambioPendiente = true; Servir(); return; }
          if (msg == WM_APP) { Servir(); return; }
          base.WndProc(ref m);
        }
      }

      static void Bucle() {
        Ventana v = new Ventana();
        System.Windows.Forms.CreateParams cp = new System.Windows.Forms.CreateParams();
        cp.Parent = (IntPtr)(-3); // HWND_MESSAGE
        v.CreateHandle(cp);
        hwnd = v.Handle;
        hiloListo.Set();
        System.Windows.Forms.Application.Run();
      }

      static void Asegurar() {
        lock (c) {
          if (hilo != null) return;
          hilo = new Thread(Bucle);
          hilo.SetApartmentState(ApartmentState.STA);
          hilo.IsBackground = true;
          hilo.Start();
          if (!hiloListo.WaitOne(5000)) throw new Exception("El portapapeles no arranco");
        }
      }

      /// <summary>Atiende tareas y cambios pendientes. Sin reentrada: los mensajes que llegan mientras se sirve solo dejan una marca.</summary>
      static void Servir() {
        if (ocupado) return;
        ocupado = true;
        try {
          while (true) {
            Action a;
            if (cola.TryTake(out a)) { a(); continue; }
            if (cambioPendiente) { cambioPendiente = false; ProcesarCambio(); continue; }
            break;
          }
        } finally { ocupado = false; }
      }

      static T En<T>(Func<T> f) {
        Asegurar();
        T res = default(T);
        Exception err = null;
        ManualResetEventSlim listo = new ManualResetEventSlim(false);
        cola.Add(delegate() {
          try { res = f(); } catch (Exception ex) { err = ex; }
          listo.Set();
        });
        PostMessage(hwnd, WM_APP, IntPtr.Zero, IntPtr.Zero);
        if (!listo.Wait(8000)) throw new Exception("El portapapeles no respondio");
        if (err != null) throw new Exception(err.Message);
        return res;
      }

      /// <summary>Empieza a avisar de los cambios por stdout: {"ev":"clip","seq":n,"t":"texto"} (solo con escritorio normal y contenido no excluido).</summary>
      public static void Escuchar() {
        En<bool>(delegate() {
          if (!escuchando) {
            ultimoSeq = (long)GetClipboardSequenceNumber(); // la notificacion inicial (si la hay) no cuenta como cambio
            if (!AddClipboardFormatListener(hwnd)) throw new Exception("No se pudo escuchar el portapapeles");
            escuchando = true;
          }
          return true;
        });
      }

      static void ProcesarCambio() {
        long seq = (long)GetClipboardSequenceNumber();
        if (seq == ultimoSeq && intentos == 0) return;           // aviso repetido del mismo cambio
        if (seq <= seqPropio) { ultimoSeq = seq; return; }        // lo puso el propio agente (clip_set / clip_pegar)
        if (Win.Clasificar() != "normal") { ultimoSeq = seq; return; } // bloqueo / UAC: no se guarda nada
        string t = null; bool fallo = false;
        try {
          if (!Excluido() && System.Windows.Forms.Clipboard.ContainsText()) t = System.Windows.Forms.Clipboard.GetText();
        } catch (Exception) { fallo = true; }
        if (fallo) { // el portapapeles estaba ocupado por quien acaba de copiar: se reintenta en 150 ms (máx. 4 veces)
          if (++intentos <= 4) {
            reintento = new System.Threading.Timer(delegate(object o) { PostMessage(hwnd, WM_APP + 1, IntPtr.Zero, IntPtr.Zero); }, null, 150, Timeout.Infinite);
            return;
          }
          intentos = 0; ultimoSeq = seq; return;
        }
        intentos = 0; ultimoSeq = seq;
        if (t == null || t.Length == 0 || t.Length > 102400) return; // vacío o pasa de 100 KB: el agente tampoco lo guardaría
        // Algunos programas (PowerShell, Office…) actualizan el portapapeles dos veces con el mismo texto: un solo aviso.
        if (ultimoTexto != null && ultimoTexto == t && unchecked(Environment.TickCount - ultimoTextoTs) < 1500) return;
        ultimoTexto = t; ultimoTextoTs = Environment.TickCount;
        Dictionary<string, object> ev = new Dictionary<string, object>();
        ev["ev"] = "clip"; ev["seq"] = seq; ev["t"] = t;
        Programa.Escribir(Ascii(Json.Serialize(ev)));
      }

      public static string Get() {
        return En<string>(delegate() {
          for (int i = 0; i < 5; i++) {
            try { return System.Windows.Forms.Clipboard.ContainsText() ? System.Windows.Forms.Clipboard.GetText() : ""; }
            catch (Exception) { Thread.Sleep(40); }
          }
          return "";
        });
      }
      public static long Set(string t) {
        return En<long>(delegate() {
          for (int i = 0; i < 5; i++) {
            try {
              if (t.Length == 0) System.Windows.Forms.Clipboard.Clear();
              else System.Windows.Forms.Clipboard.SetText(t, System.Windows.Forms.TextDataFormat.UnicodeText);
              long s = (long)GetClipboardSequenceNumber();
              seqPropio = s; // los avisos de este cambio (y anteriores) se ignoran: lo escribió el agente, no se copió en el PC
              return s;
            } catch (Exception) { Thread.Sleep(40); }
          }
          throw new Exception("No se pudo escribir el portapapeles");
        });
      }
      static uint fmtExcluir, fmtHistorial;

      /// <summary>
      /// true si lo copiado no debe guardarse en el historial: lo marcó un gestor de contraseñas con
      /// ExcludeClipboardContentFromMonitorProcessing (basta con que exista el formato) o con CanIncludeInClipboardHistory = 0.
      /// Corre en el hilo STA. Si el portapapeles está ocupado lanza (el agente reintenta en el siguiente sondeo).
      /// </summary>
      static bool Excluido() {
        if (fmtExcluir == 0) {
          fmtExcluir = RegisterClipboardFormat("ExcludeClipboardContentFromMonitorProcessing");
          fmtHistorial = RegisterClipboardFormat("CanIncludeInClipboardHistory");
        }
        if (fmtExcluir != 0 && IsClipboardFormatAvailable(fmtExcluir)) return true;
        if (fmtHistorial == 0 || !IsClipboardFormatAvailable(fmtHistorial)) return false;
        for (int i = 0; i < 5; i++) {
          if (!OpenClipboard(IntPtr.Zero)) { Thread.Sleep(30); continue; }
          try {
            IntPtr h = GetClipboardData(fmtHistorial);
            if (h == IntPtr.Zero) return true; // existe pero no se puede leer: por prudencia no se guarda
            IntPtr p = GlobalLock(h);
            if (p == IntPtr.Zero) return true;
            try {
              if (GlobalSize(h).ToUInt64() < 4) return true;
              return Marshal.ReadInt32(p) == 0;
            } finally { GlobalUnlock(h); }
          } finally { CloseClipboard(); }
        }
        throw new Exception("Portapapeles ocupado");
      }

      /// <summary>
      /// Sondeo: siempre devuelve seq. Si cambió y se puede guardar, agrega t (texto). Con el escritorio que no es "normal"
      /// (bloqueo, UAC, sin sesión) o con el contenido excluido solo devuelve el nuevo seq, sin texto.
      /// </summary>
      public static Dictionary<string, object> Poll(long ultimo) {
        Dictionary<string, object> o = new Dictionary<string, object>();
        long seq = (long)GetClipboardSequenceNumber();
        o["seq"] = seq;
        if (seq != ultimo && ultimo >= 0) {
          if (Win.Clasificar() != "normal") return o;
          try {
            string t = En<string>(delegate() {
              if (Excluido()) return null;
              return System.Windows.Forms.Clipboard.ContainsText() ? System.Windows.Forms.Clipboard.GetText() : null;
            });
            if (t != null) o["t"] = t;
          } catch (Exception) { o["seq"] = ultimo; }
        }
        return o;
      }
    }
  }
}
