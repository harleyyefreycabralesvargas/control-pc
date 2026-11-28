// HCControlServicio.exe: servicio de Windows (LocalSystem, inicio automático) que SOLO supervisa al agente Node.
//   HCControlServicio.exe "<ruta de node.exe>"      (la ruta va en el binPath del servicio, que solo un administrador puede cambiar)
// Lanza `node.exe <raíz>\agente.js` como hijo, con HCCONTROL_DIR=C:\ProgramData\HCControl y HCCONTROL_SERVICIO=1, y lo reinicia si muere
// (con espera creciente: 1 s, 2 s, 4 s… hasta 30 s; se reinicia a 1 s si aguantó más de 60 s). NO abre puertos: la red es de Node.
// <raíz> es la carpeta que contiene bin\ (donde está este .exe). Se niega a arrancar si <raíz> o node.exe no están bajo "Program Files":
// un servicio SYSTEM nunca debe ejecutar archivos que un usuario normal pueda modificar.
// Compilar: ver compilar.ps1.
using System;
using System.Diagnostics;
using System.IO;
using System.ServiceProcess;
using System.Text;
using System.Threading;

namespace HC {
  public class Servicio : ServiceBase {
    readonly string nodeExe, raiz, datos, agenteJs;
    Thread hilo;
    volatile bool parar;
    readonly ManualResetEvent evParar = new ManualResetEvent(false);
    readonly object cerrojo = new object();
    Process hijo;

    public Servicio(string node, string raizInstalacion, string carpetaDatos) {
      ServiceName = "HCControl";
      CanStop = true;
      CanShutdown = true;
      AutoLog = false;
      nodeExe = node; raiz = raizInstalacion; datos = carpetaDatos;
      agenteJs = Path.Combine(raiz, "agente.js");
    }

    void Anotar(string texto) {
      try {
        Directory.CreateDirectory(datos);
        string f = Path.Combine(datos, "servicio.log");
        if (File.Exists(f) && new FileInfo(f).Length > 512 * 1024) { try { File.Copy(f, f + ".1", true); File.Delete(f); } catch (Exception) { } }
        File.AppendAllText(f, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + " " + texto + "\r\n", Encoding.UTF8);
      } catch (Exception) { }
    }

    protected override void OnStart(string[] args) {
      hilo = new Thread(Supervisar);
      hilo.IsBackground = true;
      hilo.Start();
    }
    protected override void OnStop() { Detener(); }
    protected override void OnShutdown() { Detener(); }

    void Detener() {
      parar = true;
      evParar.Set();
      Process p;
      lock (cerrojo) { p = hijo; }
      if (p != null) Matar(p);
      if (hilo != null) hilo.Join(10000);
      Anotar("Servicio detenido");
    }

    /// <summary>Mata a node y a todo lo que lanzó (hc-lanzar, helpers) con taskkill /T.</summary>
    static void Matar(Process p) {
      try {
        ProcessStartInfo psi = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory, "taskkill.exe"), "/PID " + p.Id + " /T /F");
        psi.UseShellExecute = false; psi.CreateNoWindow = true;
        using (Process t = Process.Start(psi)) { t.WaitForExit(8000); }
      } catch (Exception) { }
      try { if (!p.HasExited) p.Kill(); } catch (Exception) { }
    }

    void Supervisar() {
      int espera = 1000;
      Anotar("Servicio iniciado");
      while (!parar) {
        DateTime inicio = DateTime.UtcNow;
        try {
          // Banderas de memoria de V8 (medido: ~2 MB menos de RSS y un techo de heap de 96 MB: el agente real usa ~10 MB de heap).
          ProcessStartInfo psi = new ProcessStartInfo(nodeExe, "--max-old-space-size=96 --max-semi-space-size=1 \"" + agenteJs + "\"");
          psi.UseShellExecute = false;
          psi.CreateNoWindow = true;
          psi.WorkingDirectory = raiz;
          psi.EnvironmentVariables["HCCONTROL_DIR"] = datos;
          psi.EnvironmentVariables["HCCONTROL_SERVICIO"] = "1";
          psi.EnvironmentVariables.Remove("NODE_OPTIONS"); // nada heredado que cambie lo que ejecuta Node
          psi.EnvironmentVariables.Remove("NODE_PATH");
          Process p = Process.Start(psi);
          lock (cerrojo) { hijo = p; }
          if (parar) { Matar(p); break; }
          p.WaitForExit();
          int codigo = -1;
          try { codigo = p.ExitCode; } catch (Exception) { }
          Anotar("El agente termino (codigo " + codigo + ")");
          lock (cerrojo) { hijo = null; }
          p.Dispose();
        } catch (Exception ex) {
          Anotar("No se pudo lanzar el agente: " + ex.Message);
        }
        if (parar) break;
        if ((DateTime.UtcNow - inicio).TotalSeconds > 60) espera = 1000;
        Anotar("Reiniciando el agente en " + espera + " ms");
        if (evParar.WaitOne(espera)) break;
        espera = Math.Min(espera * 2, 30000);
      }
    }

    static bool BajoProgramFiles(string ruta) {
      string full = Path.GetFullPath(ruta);
      foreach (Environment.SpecialFolder sf in new Environment.SpecialFolder[] { Environment.SpecialFolder.ProgramFiles, Environment.SpecialFolder.ProgramFilesX86 }) {
        string pf = Environment.GetFolderPath(sf);
        if (pf.Length > 0 && full.StartsWith(pf.TrimEnd('\\') + "\\", StringComparison.OrdinalIgnoreCase)) return true;
      }
      return false;
    }

    public static int Main(string[] args) {
      string datos = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "HCControl");
      if (args.Length < 1) { Console.Error.WriteLine("Uso: HCControlServicio.exe <ruta de node.exe> (lo arranca el Administrador de servicios)"); return 1; }
      string node = Path.GetFullPath(args[0]);
      string bin = Path.GetDirectoryName(Path.GetFullPath(System.Reflection.Assembly.GetExecutingAssembly().Location));
      string raiz = Path.GetDirectoryName(bin);
      if (!BajoProgramFiles(raiz) || !BajoProgramFiles(node) || !File.Exists(node) || !File.Exists(Path.Combine(raiz, "agente.js"))) {
        try {
          if (Directory.Exists(datos)) File.AppendAllText(Path.Combine(datos, "servicio.log"), DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") +
            " Rechazado: el servicio solo corre codigo que este bajo Program Files (raiz=" + raiz + ", node=" + node + ")\r\n");
        } catch (Exception) { }
        return 1;
      }
      ServiceBase.Run(new Servicio(node, raiz, datos));
      return 0;
    }
  }
}
