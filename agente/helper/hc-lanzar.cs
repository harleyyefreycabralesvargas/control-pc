// hc-lanzar.exe: lo ejecuta el agente (Node, como SYSTEM en la sesión 0) para llegar a la sesión de escritorio. Dos modos:
//
//   hc-lanzar.exe sesion <helper.exe>
//       Lanza <helper.exe> (hc-control.exe / hc-captura.exe, SOLO de esta misma carpeta) en la sesión de consola ACTIVA con token
//       SYSTEM (copia del token propio con TokenSessionId = sesión de consola), escritorio winsta0\default, y le pasa SUS PROPIOS
//       stdin/stdout/stderr: los pipes de Node llegan directo al helper (el puente de stdio es el propio kernel; no se copia nada).
//       Espera al helper y sale con su código. Si cambia la sesión de consola (cerrar sesión, cambio rápido de usuario, reinicio)
//       mata al helper y sale con 10: el agente lo vuelve a lanzar y toma la sesión nueva. Si no hay sesión de consola todavía,
//       espera hasta 60 s y sale con 11.
//
//   hc-lanzar.exe usuario <timeoutMs> <programa> [args...]
//       Ejecuta <programa> como el USUARIO con sesión iniciada (WTSQueryUserToken + CreateProcessAsUser, con su entorno), nunca como
//       SYSTEM; si ese usuario es administrador con UAC, con su token limitado (no elevado). Espera hasta timeoutMs y sale con el
//       código del programa. Códigos propios: 100 = nadie ha iniciado sesión, 101 = no se pudo obtener el token del usuario,
//       102 = no se pudo crear el proceso, 124 = tiempo agotado (el proceso se mata).
//
// Compilar: ver compilar.ps1 (junto con hc-comun.cs).
using System;
using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

namespace HC {
  public static class Lanzador {
    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    struct STARTUPINFO {
      public int cb; public string lpReserved, lpDesktop, lpTitle;
      public int dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
      public short wShowWindow, cbReserved2; public IntPtr lpReserved2, hStdInput, hStdOutput, hStdError;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct PROCESS_INFORMATION { public IntPtr hProcess, hThread; public int dwProcessId, dwThreadId; }

    [DllImport("advapi32.dll", SetLastError = true)] static extern bool OpenProcessToken(IntPtr proceso, uint acceso, out IntPtr token);
    [DllImport("advapi32.dll", SetLastError = true)]
    static extern bool DuplicateTokenEx(IntPtr token, uint acceso, IntPtr attrs, int impLevel, int tokenType, out IntPtr nuevo);
    [DllImport("advapi32.dll", SetLastError = true)]
    static extern bool SetTokenInformation(IntPtr token, int clase, ref uint info, int largo);
    [DllImport("advapi32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool CreateProcessAsUser(IntPtr token, string app, StringBuilder cmd, IntPtr attrsP, IntPtr attrsT, bool heredar,
      uint flags, IntPtr env, string cwd, ref STARTUPINFO si, out PROCESS_INFORMATION pi);
    [DllImport("kernel32.dll")] static extern IntPtr GetCurrentProcess();
    [DllImport("kernel32.dll")] static extern IntPtr GetStdHandle(int n);
    [DllImport("kernel32.dll", SetLastError = true)] static extern bool SetHandleInformation(IntPtr h, uint mascara, uint valor);
    [DllImport("kernel32.dll")] static extern uint WaitForSingleObject(IntPtr h, uint ms);
    [DllImport("kernel32.dll")] static extern bool GetExitCodeProcess(IntPtr h, out uint codigo);
    [DllImport("kernel32.dll")] static extern bool TerminateProcess(IntPtr h, uint codigo);

    const uint TOKEN_ALL_ACCESS = 0xF01FF, MAXIMUM_ALLOWED = 0x02000000;
    const uint CREATE_UNICODE_ENVIRONMENT = 0x400, CREATE_NO_WINDOW = 0x08000000;
    const int STARTF_USESTDHANDLES = 0x100;
    const uint WAIT_OBJECT_0 = 0;

    public static int Main(string[] args) {
      try {
        if (args.Length >= 2 && args[0] == "sesion") return ModoSesion(args[1]);
        if (args.Length >= 3 && args[0] == "usuario") return ModoUsuario(args);
        if (args.Length >= 3 && args[0] == "eco") return ModoEco(args); // eco <pid> on|off : EcoQoS de otro proceso (lo usa el agente consigo mismo)
        Console.Error.WriteLine("Uso: hc-lanzar sesion <helper.exe> | hc-lanzar usuario <timeoutMs> <programa> [args]");
        return 2;
      } catch (Exception ex) {
        Console.Error.WriteLine("hc-lanzar: " + ex.Message);
        return 1;
      }
    }

    static int ModoEco(string[] args) {
      int pid;
      if (!int.TryParse(args[1], out pid) || pid <= 4) return 2;
      return Win.EcoPid(pid, args[2] == "on") ? 0 : 1;
    }

    // ---------- modo "sesion" ----------
    static int ModoSesion(string helper) {
      Win.Eco(GetCurrentProcess(), true); // este proceso solo espera: siempre en modo eficiencia
      // Solo se lanza un helper de esta misma carpeta (protegida): este programa no sirve para ejecutar cualquier cosa como SYSTEM.
      string mia = Path.GetDirectoryName(Path.GetFullPath(System.Reflection.Assembly.GetExecutingAssembly().Location));
      string exe = Path.GetFullPath(helper);
      string nombre = Path.GetFileName(exe);
      if (!string.Equals(Path.GetDirectoryName(exe), mia, StringComparison.OrdinalIgnoreCase) ||
          !nombre.StartsWith("hc-", StringComparison.OrdinalIgnoreCase) || !nombre.EndsWith(".exe", StringComparison.OrdinalIgnoreCase) ||
          nombre.Equals("hc-lanzar.exe", StringComparison.OrdinalIgnoreCase) || !File.Exists(exe)) {
        Console.Error.WriteLine("hc-lanzar: helper no permitido");
        return 2;
      }

      uint sesion = Win.WTSGetActiveConsoleSessionId();
      for (int i = 0; sesion == Win.SinSesion && i < 120; i++) { Thread.Sleep(500); sesion = Win.WTSGetActiveConsoleSessionId(); }
      if (sesion == Win.SinSesion) { Console.Error.WriteLine("hc-lanzar: no hay sesion de consola"); return 11; }

      IntPtr propio, token;
      if (!OpenProcessToken(GetCurrentProcess(), TOKEN_ALL_ACCESS, out propio)) throw new Win32Exception(Marshal.GetLastWin32Error());
      if (!DuplicateTokenEx(propio, MAXIMUM_ALLOWED, IntPtr.Zero, 2 /*SecurityImpersonation*/, 1 /*TokenPrimary*/, out token)) throw new Win32Exception(Marshal.GetLastWin32Error());
      Win.CloseHandle(propio);
      if (!SetTokenInformation(token, 12 /*TokenSessionId*/, ref sesion, 4)) throw new Win32Exception(Marshal.GetLastWin32Error()); // pide SeTcbPrivilege: SYSTEM la tiene

      // stdin/stdout/stderr de este proceso (los pipes de Node) pasan tal cual al helper.
      IntPtr hi = GetStdHandle(-10), ho = GetStdHandle(-11), he = GetStdHandle(-12);
      foreach (IntPtr h in new IntPtr[] { hi, ho, he }) if (h != IntPtr.Zero && h != (IntPtr)(-1)) SetHandleInformation(h, 1, 1); // HANDLE_FLAG_INHERIT

      IntPtr env;
      if (!Win.CreateEnvironmentBlock(out env, token, false)) env = IntPtr.Zero;
      STARTUPINFO si = new STARTUPINFO();
      si.cb = Marshal.SizeOf(typeof(STARTUPINFO));
      si.lpDesktop = "winsta0\\default";
      si.dwFlags = STARTF_USESTDHANDLES;
      si.hStdInput = hi; si.hStdOutput = ho; si.hStdError = he;
      PROCESS_INFORMATION pi;
      StringBuilder cmd = new StringBuilder("\"" + exe + "\"");
      bool ok = CreateProcessAsUser(token, null, cmd, IntPtr.Zero, IntPtr.Zero, true,
        CREATE_NO_WINDOW | (env != IntPtr.Zero ? CREATE_UNICODE_ENVIRONMENT : 0), env, mia, ref si, out pi);
      int err = Marshal.GetLastWin32Error();
      if (env != IntPtr.Zero) Win.DestroyEnvironmentBlock(env);
      Win.CloseHandle(token);
      if (!ok) throw new Win32Exception(err);
      Win.CloseHandle(pi.hThread);

      // Esperar al helper; si cambia la sesión de consola, se mata y se sale (el agente lo relanza en la nueva).
      while (true) {
        if (WaitForSingleObject(pi.hProcess, 5000) == WAIT_OBJECT_0) { // sondeo de la sesión cada 5 s (antes 1 s): menos despertares
          uint cod; GetExitCodeProcess(pi.hProcess, out cod);
          Win.CloseHandle(pi.hProcess);
          return (int)cod;
        }
        if (Win.WTSGetActiveConsoleSessionId() != sesion) {
          TerminateProcess(pi.hProcess, 10);
          Win.CloseHandle(pi.hProcess);
          return 10;
        }
      }
    }

    // ---------- modo "usuario" ----------
    static int ModoUsuario(string[] args) {
      uint timeout;
      if (!uint.TryParse(args[1], out timeout) || timeout < 100) timeout = 30000;
      if (timeout > 3600000) timeout = 3600000;
      uint sesion = Win.WTSGetActiveConsoleSessionId();
      if (sesion == Win.SinSesion) return 100;
      int e;
      IntPtr token = Win.TokenUsuario(sesion, out e);
      if (token == IntPtr.Zero) return e == 1008 /*ERROR_NO_TOKEN: nadie con sesion*/ ? 100 : 101;
      try {
        StringBuilder cmd = new StringBuilder();
        for (int i = 2; i < args.Length; i++) { if (i > 2) cmd.Append(' '); cmd.Append(Citar(args[i])); }
        IntPtr env;
        if (!Win.CreateEnvironmentBlock(out env, token, false)) env = IntPtr.Zero;
        STARTUPINFO si = new STARTUPINFO();
        si.cb = Marshal.SizeOf(typeof(STARTUPINFO));
        si.lpDesktop = "winsta0\\default";
        PROCESS_INFORMATION pi;
        string cwd = Win.PerfilDe(token);
        bool ok = CreateProcessAsUser(token, null, cmd, IntPtr.Zero, IntPtr.Zero, false,
          CREATE_NO_WINDOW | (env != IntPtr.Zero ? CREATE_UNICODE_ENVIRONMENT : 0), env, cwd, ref si, out pi);
        if (env != IntPtr.Zero) Win.DestroyEnvironmentBlock(env);
        if (!ok) return 102;
        Win.CloseHandle(pi.hThread);
        int salida;
        if (WaitForSingleObject(pi.hProcess, timeout) == WAIT_OBJECT_0) {
          uint cod; GetExitCodeProcess(pi.hProcess, out cod);
          salida = (cod == 100 || cod == 101 || cod == 102 || cod == 124) ? 1 : (int)cod; // no confundir con los códigos propios
        } else {
          TerminateProcess(pi.hProcess, 124);
          salida = 124;
        }
        Win.CloseHandle(pi.hProcess);
        return salida;
      } finally { Win.CloseHandle(token); }
    }

    /// <summary>Cita un argumento para la línea de comandos de CreateProcess (inversa de CommandLineToArgvW).</summary>
    static string Citar(string a) {
      if (a.Length > 0 && a.IndexOfAny(new char[] { ' ', '\t', '\n', '\v', '"' }) < 0) return a;
      StringBuilder sb = new StringBuilder("\"");
      int barras = 0;
      foreach (char c in a) {
        if (c == '\\') { barras++; continue; }
        if (c == '"') { sb.Append('\\', barras * 2 + 1); sb.Append('"'); }
        else { sb.Append('\\', barras); sb.Append(c); }
        barras = 0;
      }
      sb.Append('\\', barras * 2);
      sb.Append('"');
      return sb.ToString();
    }
  }
}
