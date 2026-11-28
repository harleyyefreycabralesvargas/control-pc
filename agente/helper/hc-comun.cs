// Código compartido por hc-control.exe, hc-captura.exe y hc-lanzar.exe (se compila junto con cada uno).
// C# 5 (csc de .NET Framework 4.x): sin ?., sin interpolación de cadenas, sin out var.
using System;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;

namespace HC {
  /// <summary>Escritorios (Default / Winlogon / UAC), sesiones y tokens de Windows.</summary>
  public static class Win {
    public const uint SinSesion = 0xFFFFFFFF;

    // ---------- P/Invoke ----------
    [DllImport("user32.dll", SetLastError = true)] static extern IntPtr OpenInputDesktop(uint flags, bool inherit, uint access);
    [DllImport("user32.dll", SetLastError = true)] static extern bool SetThreadDesktop(IntPtr h);
    [DllImport("user32.dll", SetLastError = true)] static extern bool CloseDesktop(IntPtr h);
    [DllImport("user32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool GetUserObjectInformation(IntPtr h, int index, StringBuilder info, int len, out int needed);
    [DllImport("kernel32.dll")] public static extern uint WTSGetActiveConsoleSessionId();
    [DllImport("kernel32.dll")] static extern bool ProcessIdToSessionId(uint pid, out uint session);
    [DllImport("kernel32.dll", SetLastError = true)] public static extern bool CloseHandle(IntPtr h);
    [DllImport("wtsapi32.dll", SetLastError = true)] static extern bool WTSQueryUserToken(uint session, out IntPtr token);
    [DllImport("wtsapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool WTSQuerySessionInformation(IntPtr server, uint session, int cls, out IntPtr buf, out uint bytes);
    [DllImport("wtsapi32.dll")] static extern void WTSFreeMemory(IntPtr p);
    [DllImport("advapi32.dll", SetLastError = true)]
    static extern bool GetTokenInformation(IntPtr token, int cls, IntPtr info, int len, out int needed);
    [DllImport("advapi32.dll", SetLastError = true)]
    static extern bool DuplicateTokenEx(IntPtr token, uint access, IntPtr attrs, int impLevel, int tokenType, out IntPtr nuevo);
    [DllImport("userenv.dll", SetLastError = true)]
    public static extern bool CreateEnvironmentBlock(out IntPtr env, IntPtr token, bool heredar);
    [DllImport("userenv.dll", SetLastError = true)] public static extern bool DestroyEnvironmentBlock(IntPtr env);
    [DllImport("userenv.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool GetUserProfileDirectory(IntPtr token, StringBuilder sb, ref int len);
    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    static extern int SHGetKnownFolderPath(ref Guid id, uint flags, IntPtr token, out IntPtr path);
    [DllImport("ole32.dll")] static extern void CoTaskMemFree(IntPtr p);

    const uint GENERIC_ALL = 0x10000000;
    const uint MAXIMUM_ALLOWED = 0x02000000;
    const int WTSUserName = 5;

    // ---------- Modo eficiencia (EcoQoS, Windows 10 1709+/11) ----------
    [StructLayout(LayoutKind.Sequential)] struct PROCESS_POWER_THROTTLING_STATE { public uint Version, ControlMask, StateMask; }
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool SetProcessInformation(IntPtr h, int clase, ref PROCESS_POWER_THROTTLING_STATE info, int size);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool GetProcessInformation(IntPtr h, int clase, ref PROCESS_POWER_THROTTLING_STATE info, int size);
    [DllImport("kernel32.dll", SetLastError = true)] static extern IntPtr OpenProcess(uint acceso, bool heredar, int pid);

    /// <summary>
    /// activar=true: el proceso pasa a EcoQoS (ProcessPowerThrottling / EXECUTION_SPEED: núcleos eficientes, menos frecuencia).
    /// activar=false: se pide EXPLÍCITAMENTE que no se limite (responde rápido aunque Windows lo considere de fondo).
    /// </summary>
    public static bool Eco(IntPtr proceso, bool activar) {
      PROCESS_POWER_THROTTLING_STATE s = new PROCESS_POWER_THROTTLING_STATE();
      s.Version = 1; s.ControlMask = 1; s.StateMask = activar ? 1u : 0u;
      try { return SetProcessInformation(proceso, 4 /*ProcessPowerThrottling*/, ref s, 12); } catch (Exception) { return false; }
    }
    public static bool EcoActivo(IntPtr proceso) {
      PROCESS_POWER_THROTTLING_STATE s = new PROCESS_POWER_THROTTLING_STATE();
      s.Version = 1;
      try { return GetProcessInformation(proceso, 4, ref s, 12) && (s.ControlMask & 1) != 0 && (s.StateMask & 1) != 0; } catch (Exception) { return false; }
    }
    /// <summary>Lo mismo sobre otro proceso por pid (necesita PROCESS_SET_INFORMATION: SYSTEM o el mismo usuario).</summary>
    public static bool EcoPid(int pid, bool activar) {
      IntPtr h = OpenProcess(0x0200 | 0x1000, false, pid);
      if (h == IntPtr.Zero) return false;
      try { return Eco(h, activar); } finally { CloseHandle(h); }
    }

    // ---------- Escritorio de entrada ----------
    /// <summary>
    /// Pone el hilo que llama en el escritorio que recibe la entrada ahora (Default, Winlogon = bloqueo/inicio de sesión/UAC…).
    /// Hay que llamarla ANTES de capturar o inyectar. El hilo no debe tener ventanas ni hooks (si no, SetThreadDesktop falla).
    /// Devuelve false si no se pudo abrir el escritorio de entrada (p. ej. sin permiso: no somos SYSTEM); el hilo se queda donde estaba.
    /// </summary>
    [ThreadStatic] static IntPtr hActual;
    public static bool SincronizarEscritorio() {
      IntPtr h = OpenInputDesktop(0, false, GENERIC_ALL);
      if (h == IntPtr.Zero) h = OpenInputDesktop(0, false, MAXIMUM_ALLOWED);
      if (h == IntPtr.Zero) return false;
      if (!SetThreadDesktop(h)) { CloseDesktop(h); return false; }
      IntPtr viejo = hActual;
      hActual = h;
      if (viejo != IntPtr.Zero) CloseDesktop(viejo);
      return true;
    }

    /// <summary>Nombre del escritorio de entrada ("Default", "Winlogon"…) o null si no se puede abrir.</summary>
    public static string NombreEscritorioEntrada() {
      IntPtr h = OpenInputDesktop(0, false, GENERIC_ALL);
      if (h == IntPtr.Zero) h = OpenInputDesktop(0, false, MAXIMUM_ALLOWED);
      if (h == IntPtr.Zero) return null;
      try {
        StringBuilder sb = new StringBuilder(256);
        int n;
        if (!GetUserObjectInformation(h, 2 /*UOI_NAME*/, sb, sb.Capacity * 2, out n)) return null;
        return sb.ToString();
      } finally { CloseDesktop(h); }
    }

    // ---------- Sesión ----------
    public static uint SesionPropia() {
      uint s;
      if (!ProcessIdToSessionId((uint)Process.GetCurrentProcess().Id, out s)) return SinSesion;
      return s;
    }

    /// <summary>Nombre del usuario con sesión iniciada en esa sesión ("" si nadie: pantalla de inicio de sesión).</summary>
    public static string UsuarioDeSesion(uint sesion) {
      IntPtr buf; uint bytes;
      if (!WTSQuerySessionInformation(IntPtr.Zero, sesion, WTSUserName, out buf, out bytes)) return "";
      try { return Marshal.PtrToStringUni(buf) ?? ""; } finally { WTSFreeMemory(buf); }
    }

    /// <summary>
    /// "normal" | "bloqueo" | "seguro" | "sin_sesion" para la sesión en la que corre este proceso.
    /// Winlogon = pantalla de bloqueo / inicio de sesión / UAC (el aviso de UAC vive en el escritorio seguro, que es el Winlogon).
    /// Se distingue UAC por consent.exe corriendo en esta sesión (solo existe mientras el aviso está en pantalla).
    /// </summary>
    public static string Clasificar() {
      string n = NombreEscritorioEntrada();
      if (n != null && (n.Equals("Default", StringComparison.OrdinalIgnoreCase) || n.Equals("Screen-saver", StringComparison.OrdinalIgnoreCase))) return "normal";
      // Winlogon, o un escritorio al que no tenemos acceso (por ejemplo el seguro, si no somos SYSTEM).
      uint sesion = SesionPropia();
      if (sesion == SinSesion) return "bloqueo";
      if (UsuarioDeSesion(sesion).Length == 0) return "sin_sesion";
      try {
        foreach (Process p in Process.GetProcessesByName("consent")) {
          try { if ((uint)p.SessionId == sesion) return "seguro"; } finally { p.Dispose(); }
        }
      } catch (Exception) { }
      return "bloqueo";
    }

    // ---------- Tokens ----------
    public static bool EsSystem() {
      using (WindowsIdentity id = WindowsIdentity.GetCurrent()) return id.IsSystem;
    }

    /// <summary>
    /// Token primario del usuario con sesión en `sesion` (para lanzar procesos como él). Si es administrador con UAC y WTSQueryUserToken
    /// devolvió el token elevado, se usa el limitado enlazado: lo que se abre "como el usuario" no queda elevado.
    /// Devuelve IntPtr.Zero si no hay usuario; `error` trae el código de Win32 del fallo. El que llama cierra el handle.
    /// </summary>
    public static IntPtr TokenUsuario(uint sesion, out int error) {
      error = 0;
      IntPtr t;
      if (sesion == SinSesion || !WTSQueryUserToken(sesion, out t)) { error = sesion == SinSesion ? 1008 : Marshal.GetLastWin32Error(); return IntPtr.Zero; }
      IntPtr buf = Marshal.AllocHGlobal(8);
      try {
        int n;
        if (GetTokenInformation(t, 18 /*TokenElevationType*/, buf, 4, out n) && Marshal.ReadInt32(buf) == 2 /*Full*/) {
          if (GetTokenInformation(t, 19 /*TokenLinkedToken*/, buf, IntPtr.Size, out n)) {
            IntPtr enlazado = Marshal.ReadIntPtr(buf);
            IntPtr dup;
            bool ok = DuplicateTokenEx(enlazado, MAXIMUM_ALLOWED, IntPtr.Zero, 2 /*SecurityImpersonation*/, 1 /*TokenPrimary*/, out dup);
            CloseHandle(enlazado);
            if (ok) { CloseHandle(t); return dup; }
          }
        }
      } finally { Marshal.FreeHGlobal(buf); }
      return t;
    }

    /// <summary>Carpeta "Descargas" real del usuario de ese token (respeta redirecciones).</summary>
    public static string CarpetaDescargas(IntPtr token) {
      try {
        Guid id = new Guid("374DE290-123F-4565-9164-39C4925E467B"); // FOLDERID_Downloads
        IntPtr p;
        if (SHGetKnownFolderPath(ref id, 0, token, out p) == 0 && p != IntPtr.Zero) {
          try { string s = Marshal.PtrToStringUni(p); if (!string.IsNullOrEmpty(s)) return s; } finally { CoTaskMemFree(p); }
        }
      } catch (Exception) { }
      return System.IO.Path.Combine(PerfilDe(token), "Downloads");
    }

    public static string PerfilDe(IntPtr token) {
      StringBuilder sb = new StringBuilder(520);
      int len = sb.Capacity;
      if (!GetUserProfileDirectory(token, sb, ref len)) return null;
      return sb.ToString();
    }

    /// <summary>
    /// Suplanta al usuario con sesión (solo si somos SYSTEM y hay usuario). Úsalo con using; si no aplica, no hace nada.
    /// Sirve para que COM de audio elija el dispositivo predeterminado del usuario y para crear archivos con él como dueño.
    /// </summary>
    public sealed class Suplantacion : IDisposable {
      WindowsImpersonationContext ctx;
      IntPtr token;
      public Suplantacion(uint sesion, bool obligatorio) {
        if (!obligatorio && !EsSystem()) return;
        int err;
        token = TokenUsuario(sesion, out err);
        if (token == IntPtr.Zero) { if (obligatorio) throw new Exception("Primero inicia sesion en el PC"); return; }
        try { ctx = WindowsIdentity.Impersonate(token); }
        catch (Exception) { CloseHandle(token); token = IntPtr.Zero; if (obligatorio) throw; }
      }
      public IntPtr Token { get { return token; } }
      public void Dispose() {
        if (ctx != null) { try { ctx.Undo(); } catch (Exception) { } ctx = null; }
        if (token != IntPtr.Zero) { CloseHandle(token); token = IntPtr.Zero; }
      }
    }
  }
}
