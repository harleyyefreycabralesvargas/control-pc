// hc-captura.exe: helper de CAPTURA de pantalla de HC Control (proceso aparte del de mouse/teclado: capturar no mete latencia al control).
// Atiende una línea JSON por comando por stdin y responde una línea JSON por stdout (todo ASCII). Protocolo:
//   {"id":n,"op":"tam"}                                    -> d {ancho, alto}  (monitor principal, píxeles reales)
//   {"id":n,"op":"cuadro","ancho":1280,"calidad":60,"maxb":500000,"forzar":false,"espera":0,"gdi":false}
//        -> d {w, h, igual:true, modo}                      si no cambió nada (ni la imagen ni el cursor) y forzar=false
//        -> d {w, h, igual:false, nuevo, modo, q, ms, b:"<jpeg base64>"}   nuevo=false: se manda solo porque forzar=true
//      espera (ms, 0 = no esperar): con >0 el helper ESPERA hasta ese tiempo a que cambie la imagen o el cursor y responde en cuanto
//      pase algo (si no pasa nada: igual:true). Mientras espera no gasta CPU: con Desktop Duplication (DXGI) bloquea en el driver; con
//      GDI solo vigila el cursor con GetCursorInfo (barato) y captura una vez al final.
//      gdi:true fuerza el camino GDI (CopyFromScreen) aunque DXGI esté disponible.
//   {"op":"despertar"}   (sin id, sin respuesta) corta la espera en curso: el agente lo manda cuando llega entrada del celular.
//   {"id":n,"op":"eco","on":true}  -> d {eco}  modo eficiencia de Windows 11 (EcoQoS) para este proceso.
// Dos caminos de captura:
//  - DXGI (Desktop Duplication, solo con el escritorio "Default"): Windows avisa cuándo cambia la pantalla, así que una pantalla quieta
//    no cuesta nada; va en un hilo PROPIO (nunca el que llama a SincronizarEscritorio: SetThreadDesktop falla si el hilo tiene ventanas).
//  - GDI (CopyFromScreen): lo de siempre; se usa en Winlogon/UAC (bloqueo, escritorio seguro), si DXGI no está disponible o falla.
//    Antes de cada captura el hilo principal pasa al escritorio que recibe la entrada (Default / Winlogon / UAC) con Win.SincronizarEscritorio().
// Con GDI se hace un hash de los píxeles sobre el bitmap capturado ANTES de escalar: si no cambió no se escala ni se codifica.
// Si la captura falla responde ok:false con el motivo.
// Compilar: ver compilar.ps1 (junto con hc-comun.cs, con /unsafe).
using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace HC {

  /// <summary>
  /// Desktop Duplication (DXGI 1.2) llamada a mano por la vtable de COM (C# 5, sin SharpDX). Todo corre en un hilo propio.
  /// Siguiente() devuelve: 1 = la imagen cambió (ya está en el buffer), 2 = solo se movió/cambió el puntero, 0 = nada (se agotó la espera),
  /// -1 = no disponible ahora (no se pudo crear, se perdió la duplicación, otro formato…): el que llama usa GDI.
  /// </summary>
  public static class Dx {
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate uint DRelease(IntPtr self);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DQueryInterface(IntPtr self, ref Guid iid, out IntPtr obj);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DEnum(IntPtr self, uint i, out IntPtr obj);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DOutputGetDesc(IntPtr self, IntPtr desc);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DDuplicateOutput(IntPtr self, IntPtr device, out IntPtr dup);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void DDupGetDesc(IntPtr self, out DUPL_DESC d);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DAcquire(IntPtr self, uint timeout, out FRAME_INFO info, out IntPtr res);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DReleaseFrame(IntPtr self);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void DTexGetDesc(IntPtr self, out TEX_DESC d);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DCreateTexture2D(IntPtr self, ref TEX_DESC d, IntPtr init, out IntPtr tex);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void DCopyResource(IntPtr self, IntPtr dst, IntPtr src);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate int DMap(IntPtr self, IntPtr res, uint sub, uint tipo, uint flags, out MAPPED m);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)] delegate void DUnmap(IntPtr self, IntPtr res, uint sub);

    [StructLayout(LayoutKind.Sequential)] struct DUPL_DESC { public uint Width, Height, Num, Den, Format, Scan, Scaling, Rotation; public int EnMemoria; }
    [StructLayout(LayoutKind.Sequential)]
    struct FRAME_INFO { public long LastPresent, LastMouse; public uint Accumulated; public int RectsCoalesced, ProtectedMasked, PX, PY, PVisible; public uint TotalMeta, PointerShapeSize; }
    [StructLayout(LayoutKind.Sequential)] struct TEX_DESC { public uint Width, Height, Mip, ArraySize, Format, SampleCount, SampleQuality, Usage, Bind, CpuAccess, Misc; }
    [StructLayout(LayoutKind.Sequential)] struct MAPPED { public IntPtr Data; public uint RowPitch, DepthPitch; }

    [DllImport("dxgi.dll")] static extern int CreateDXGIFactory1(ref Guid riid, out IntPtr factory);
    [DllImport("d3d11.dll")]
    static extern int D3D11CreateDevice(IntPtr adapter, int driverType, IntPtr software, uint flags, IntPtr niveles, uint nNiveles, uint sdk, out IntPtr device, out int nivel, out IntPtr contexto);
    [DllImport("kernel32.dll", EntryPoint = "RtlMoveMemory")] static extern void CopiarMem(IntPtr dst, IntPtr src, UIntPtr n);

    static readonly Guid IidFactory1 = new Guid("770aae78-f26f-4dba-a829-253c83d1b387");
    static readonly Guid IidOutput1 = new Guid("00cddea8-939b-4b83-a340-a685226666cc");
    static readonly Guid IidTexture2D = new Guid("6f15aaf2-d208-4e89-9ab4-489535d34f9c");
    const int ERR_TIMEOUT = unchecked((int)0x887A0027);
    const int ERR_ACCESO_PERDIDO = unchecked((int)0x887A0026);

    static T Fn<T>(IntPtr obj, int ranura) where T : class {
      IntPtr f = Marshal.ReadIntPtr(Marshal.ReadIntPtr(obj), ranura * IntPtr.Size);
      return (T)(object)Marshal.GetDelegateForFunctionPointer(f, typeof(T));
    }
    static void Soltar(ref IntPtr p) {
      if (p == IntPtr.Zero) return;
      try { Fn<DRelease>(p, 2)(p); } catch (Exception) { }
      p = IntPtr.Zero;
    }

    // Estado (solo lo toca el hilo de DXGI)
    static IntPtr dev, ctx, dup, staging;
    static DAcquire acquire; static DReleaseFrame releaseFrame; static DCopyResource copiar; static DMap map; static DUnmap unmap;
    static int proximoIntento;
    static volatile bool noSoportado;
    static volatile bool muerto;

    // Pedido / respuesta entre el hilo principal y el de DXGI
    static Thread hilo;
    static readonly AutoResetEvent pedido = new AutoResetEvent(false), hecho = new AutoResetEvent(false);
    static int pEspera, pW, pH; static IntPtr pBuf; static int respuesta;
    public static string UltimoError = "";

    public static bool Disponible { get { return !noSoportado && !muerto; } }

    public static int Siguiente(int esperaMs, IntPtr buf, int W, int H) {
      if (!Disponible) return -1;
      if (hilo == null) {
        hilo = new Thread(Bucle);
        hilo.IsBackground = true;
        hilo.Start();
      }
      pEspera = esperaMs; pBuf = buf; pW = W; pH = H;
      pedido.Set();
      if (!hecho.WaitOne(esperaMs + 5000)) { muerto = true; UltimoError = "DXGI no respondio"; return -1; } // un driver colgado: se queda con GDI para siempre
      return respuesta;
    }

    static void Bucle() {
      while (true) {
        pedido.WaitOne();
        int r = -1;
        try { r = Paso(); } catch (Exception ex) { UltimoError = ex.Message; Cerrar(); proximoIntento = Environment.TickCount + 3000; }
        respuesta = r;
        hecho.Set();
      }
    }

    static int Paso() {
      if (dup == IntPtr.Zero) {
        if (unchecked(Environment.TickCount - proximoIntento) < 0) return -1;
        if (!Crear()) { Cerrar(); proximoIntento = Environment.TickCount + 3000; return -1; }
      }
      FRAME_INFO fi; IntPtr res;
      int hr = acquire(dup, (uint)Math.Max(0, pEspera), out fi, out res);
      if (hr == ERR_TIMEOUT) return 0;
      if (hr < 0) {
        UltimoError = "AcquireNextFrame 0x" + hr.ToString("x8");
        Cerrar();
        proximoIntento = Environment.TickCount + (hr == ERR_ACCESO_PERDIDO ? 300 : 3000); // cambio de escritorio/resolucion: se recrea enseguida
        return -1;
      }
      int r = 0;
      bool ok = true;
      try {
        if (fi.LastPresent != 0 && fi.Accumulated > 0) { ok = CopiarCuadro(res); r = 1; }
        else if (fi.LastMouse != 0) r = 2;
      } catch (Exception ex) { ok = false; UltimoError = ex.Message; }
      finally { Soltar(ref res); try { releaseFrame(dup); } catch (Exception) { } }
      if (!ok) { Cerrar(); proximoIntento = Environment.TickCount + 3000; return -1; }
      return r;
    }

    /// <summary>Copia la imagen (textura del driver) al buffer del llamador (BGRA, W*4 bytes por fila).</summary>
    static bool CopiarCuadro(IntPtr res) {
      IntPtr tex; Guid iid = IidTexture2D;
      if (Fn<DQueryInterface>(res, 0)(res, ref iid, out tex) < 0 || tex == IntPtr.Zero) { UltimoError = "sin ID3D11Texture2D"; return false; }
      try {
        if (staging == IntPtr.Zero) {
          TEX_DESC d; Fn<DTexGetDesc>(tex, 10)(tex, out d);
          if (d.Width != (uint)pW || d.Height != (uint)pH || d.Format != 87) { UltimoError = "textura " + d.Width + "x" + d.Height + " fmt " + d.Format; noSoportado = true; return false; }
          d.Usage = 3; d.Bind = 0; d.CpuAccess = 0x20000; d.Misc = 0; d.Mip = 1; d.ArraySize = 1; // STAGING + lectura de CPU
          IntPtr st;
          int hc = Fn<DCreateTexture2D>(dev, 5)(dev, ref d, IntPtr.Zero, out st);
          if (hc < 0) { UltimoError = "CreateTexture2D 0x" + hc.ToString("x8"); return false; }
          staging = st;
        }
        copiar(ctx, staging, tex);
      } finally { IntPtr t = tex; Soltar(ref t); }
      MAPPED m;
      if (map(ctx, staging, 0, 1 /*D3D11_MAP_READ*/, 0, out m) < 0) { UltimoError = "Map"; return false; }
      try {
        int fila = pW * 4;
        if (m.RowPitch == (uint)fila) CopiarMem(pBuf, m.Data, (UIntPtr)((ulong)fila * (ulong)pH));
        else for (int y = 0; y < pH; y++) CopiarMem(IntPtr.Add(pBuf, y * fila), IntPtr.Add(m.Data, (int)(y * m.RowPitch)), (UIntPtr)(uint)fila);
      } finally { unmap(ctx, staging, 0); }
      return true;
    }

    static bool Crear() {
      Cerrar();
      IntPtr fabrica = IntPtr.Zero, adaptador = IntPtr.Zero, salida = IntPtr.Zero, salida1 = IntPtr.Zero;
      IntPtr desc = Marshal.AllocHGlobal(96);
      try {
        Guid iidF = IidFactory1;
        int hr = CreateDXGIFactory1(ref iidF, out fabrica);
        if (hr < 0) { UltimoError = "CreateDXGIFactory1 0x" + hr.ToString("x8"); return false; }
        // El monitor principal (esquina 0,0 del escritorio virtual) y su adaptador.
        bool hallado = false;
        for (uint a = 0; !hallado; a++) {
          IntPtr ad;
          if (Fn<DEnum>(fabrica, 12)(fabrica, a, out ad) < 0) break; // IDXGIFactory1::EnumAdapters1
          for (uint o = 0; !hallado; o++) {
            IntPtr sa;
            if (Fn<DEnum>(ad, 7)(ad, o, out sa) < 0) break;           // IDXGIAdapter::EnumOutputs
            Fn<DOutputGetDesc>(sa, 7)(sa, desc);                      // IDXGIOutput::GetDesc: nombre[32 WCHAR], RECT, Attached...
            int izq = Marshal.ReadInt32(desc, 64), arr = Marshal.ReadInt32(desc, 68), der = Marshal.ReadInt32(desc, 72), aba = Marshal.ReadInt32(desc, 76);
            int rot = Marshal.ReadInt32(desc, 84);
            if (izq == 0 && arr == 0 && Marshal.ReadInt32(desc, 80) != 0 && (rot == 0 || rot == 1) && der - izq == pW && aba - arr == pH) {
              hallado = true; adaptador = ad; salida = sa;
            } else Soltar(ref sa);
          }
          if (!hallado) Soltar(ref ad);
        }
        if (!hallado) { UltimoError = "sin salida principal compatible"; return false; }
        int nivel;
        hr = D3D11CreateDevice(adaptador, 0 /*UNKNOWN: se da el adaptador*/, IntPtr.Zero, 0x20 /*BGRA*/, IntPtr.Zero, 0, 7, out dev, out nivel, out ctx);
        if (hr < 0) { UltimoError = "D3D11CreateDevice 0x" + hr.ToString("x8"); return false; }
        Guid iidO = IidOutput1;
        hr = Fn<DQueryInterface>(salida, 0)(salida, ref iidO, out salida1);
        if (hr < 0) { UltimoError = "IDXGIOutput1 0x" + hr.ToString("x8"); return false; }
        hr = Fn<DDuplicateOutput>(salida1, 22)(salida1, dev, out dup);
        if (hr < 0) { UltimoError = "DuplicateOutput 0x" + hr.ToString("x8"); dup = IntPtr.Zero; return false; }
        DUPL_DESC dd; Fn<DDupGetDesc>(dup, 7)(dup, out dd);
        if (dd.Width != (uint)pW || dd.Height != (uint)pH || (dd.Rotation != 0 && dd.Rotation != 1)) { UltimoError = "duplicacion " + dd.Width + "x" + dd.Height; noSoportado = true; return false; }
        if (dd.Format != 87) { UltimoError = "formato " + dd.Format; noSoportado = true; return false; } // HDR (FP16) y otros: se queda con GDI
        acquire = Fn<DAcquire>(dup, 8); releaseFrame = Fn<DReleaseFrame>(dup, 14);
        copiar = Fn<DCopyResource>(ctx, 47); map = Fn<DMap>(ctx, 14); unmap = Fn<DUnmap>(ctx, 15);
        UltimoError = "";
        return true;
      } finally {
        Soltar(ref salida1); Soltar(ref salida); Soltar(ref adaptador); Soltar(ref fabrica);
        Marshal.FreeHGlobal(desc);
      }
    }

    static void Cerrar() {
      Soltar(ref staging); Soltar(ref dup); Soltar(ref ctx); Soltar(ref dev);
    }
  }

  public static class Cap {
    [StructLayout(LayoutKind.Sequential)] struct POINT { public int X, Y; }
    [StructLayout(LayoutKind.Sequential)] struct CURSORINFO { public int cbSize; public int flags; public IntPtr hCursor; public POINT pt; }
    [StructLayout(LayoutKind.Sequential)] struct ICONINFO { public bool fIcon; public int xHotspot, yHotspot; public IntPtr hbmMask, hbmColor; }

    [DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
    [DllImport("user32.dll")] static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr ctx);
    [DllImport("user32.dll")] static extern bool GetCursorInfo(ref CURSORINFO ci);
    [DllImport("user32.dll")] static extern bool GetIconInfo(IntPtr h, out ICONINFO ii);
    [DllImport("user32.dll")] static extern bool DrawIconEx(IntPtr hdc, int x, int y, IntPtr hIcon, int cx, int cy, int step, IntPtr brush, int flags);
    [DllImport("gdi32.dll")] static extern bool DeleteObject(IntPtr o);
    [DllImport("kernel32.dll")] static extern IntPtr GetCurrentProcess();

    static readonly JavaScriptSerializer Json = new JavaScriptSerializer();
    static IntPtr buf = IntPtr.Zero;   // pixeles BGRA del escritorio (lo escriben GDI o DXGI); `full` es un Bitmap SOBRE este buffer
    static int bufW, bufH;
    static Bitmap full, small;
    static Graphics gFull, gSmall;
    static bool hayImagen;             // `buf` ya tiene una captura valida
    static ulong ultimoHash;
    static int ultimoCx = int.MinValue, ultimoCy = int.MinValue; static IntPtr ultimoCur;
    static bool hayUltimo;
    static readonly MemoryStream ms = new MemoryStream(1 << 20);
    static readonly ImageCodecInfo codecJpeg = BuscarJpeg();
    static readonly ManualResetEvent despertar = new ManualResetEvent(false);
    static readonly BlockingCollection<string> cola = new BlockingCollection<string>();

    public static int Main(string[] args) {
      try {
        Json.MaxJsonLength = 1 * 1024 * 1024;
        // DPI-aware: sin esto, con escala 125/150 % se captura una pantalla "virtual" recortada.
        bool ok = false;
        try { ok = SetProcessDpiAwarenessContext((IntPtr)(-4)); } catch (Exception) { } // PER_MONITOR_AWARE_V2
        if (!ok) { try { SetProcessDPIAware(); } catch (Exception) { } }

        TextWriter salida = new StreamWriter(Console.OpenStandardOutput(), new UTF8Encoding(false), 1 << 16);
        TextReader entrada = new StreamReader(Console.OpenStandardInput(), new UTF8Encoding(false), false, 1 << 16);
        // Un hilo lee stdin: asi "despertar" llega aunque el hilo principal este esperando dentro de un cuadro.
        Thread lector = new Thread(delegate() {
          try {
            string l;
            while ((l = entrada.ReadLine()) != null) {
              if (l.IndexOf("\"despertar\"", StringComparison.Ordinal) >= 0 && l.IndexOf("\"id\"", StringComparison.Ordinal) < 0) despertar.Set();
              else cola.Add(l);
            }
          } catch (Exception) { }
          finally { try { cola.CompleteAdding(); } catch (Exception) { } }
        });
        lector.IsBackground = true;
        lector.Start();
        salida.Write("{\"listo\":true}\n");
        salida.Flush();
        foreach (string linea in cola.GetConsumingEnumerable()) { // stdin cerrado: el agente terminó
          string resp = Handle(linea);
          if (resp != null) { salida.Write(resp); salida.Write('\n'); salida.Flush(); }
        }
        return 0;
      } catch (IOException) {
        return 1;
      }
    }

    static ImageCodecInfo BuscarJpeg() {
      foreach (ImageCodecInfo c in ImageCodecInfo.GetImageEncoders()) if (c.FormatID == ImageFormat.Jpeg.Guid) return c;
      return null;
    }

    public static string Handle(string line) {
      if (line == null) return null;
      line = line.Trim();
      if (line.Length == 0) return null;
      object id = null;
      try {
        Dictionary<string, object> d = Json.DeserializeObject(line) as Dictionary<string, object>;
        if (d == null) return null;
        if (d.ContainsKey("id")) id = d["id"];
        string op = Str(d, "op");
        string idTxt = id == null ? "null" : Convert.ToString(id);
        if (op == "tam") {
          Win.SincronizarEscritorio();
          return "{\"id\":" + idTxt + ",\"ok\":true,\"d\":{\"ancho\":" + GetSystemMetrics(0) + ",\"alto\":" + GetSystemMetrics(1) + "}}";
        }
        if (op == "cuadro") {
          return Cuadro(idTxt, Int(d, "ancho", 1280), Int(d, "calidad", 60), Int(d, "maxb", 500000), Bool(d, "forzar"), Math.Max(0, Math.Min(5000, Int(d, "espera", 0))), Bool(d, "gdi"));
        }
        if (op == "eco") {
          Win.Eco(GetCurrentProcess(), Bool(d, "on"));
          return "{\"id\":" + idTxt + ",\"ok\":true,\"d\":{\"eco\":" + (Win.EcoActivo(GetCurrentProcess()) ? "true" : "false") + "}}";
        }
        throw new Exception("Operacion desconocida");
      } catch (Exception ex) {
        string msg = Ascii(ex.Message).Replace("\\", "\\\\").Replace("\"", "'");
        return "{\"id\":" + (id == null ? "null" : Convert.ToString(id)) + ",\"ok\":false,\"error\":\"" + msg + "\"}";
      }
    }

    static string Str(Dictionary<string, object> d, string k) { object v; return d.TryGetValue(k, out v) && v != null ? Convert.ToString(v) : ""; }
    static bool Bool(Dictionary<string, object> d, string k) { object v; return d.TryGetValue(k, out v) && v is bool && (bool)v; }
    static int Int(Dictionary<string, object> d, string k, int def) {
      object v; if (!d.TryGetValue(k, out v) || v == null) return def;
      try { return Convert.ToInt32(Math.Round(Convert.ToDouble(v))); } catch (Exception) { return def; }
    }
    static string Ascii(string s) {
      StringBuilder sb = new StringBuilder(s.Length + 8);
      foreach (char c in s) { if (c >= 32 && c < 127) sb.Append(c); else if (c >= 127) sb.Append("?"); }
      return sb.ToString();
    }

    // ---------- cursor ----------
    static bool LeerCursor(out CURSORINFO ci) {
      ci = new CURSORINFO(); ci.cbSize = Marshal.SizeOf(typeof(CURSORINFO));
      try { return GetCursorInfo(ref ci) && (ci.flags & 1) != 0 && ci.hCursor != IntPtr.Zero; } catch (Exception) { return false; }
    }
    static bool CursorDistinto(bool cursor, CURSORINFO ci) {
      int cx = cursor ? ci.pt.X : -1, cy = cursor ? ci.pt.Y : -1;
      IntPtr cur = cursor ? ci.hCursor : IntPtr.Zero;
      return cx != ultimoCx || cy != ultimoCy || cur != ultimoCur;
    }

    /// <summary>Espera barata (sin capturar) hasta que el cursor cambie, llegue "despertar" o pase el plazo.</summary>
    static void EsperarCursor(int fin) {
      while (true) {
        if (despertar.WaitOne(30)) { despertar.Reset(); return; }
        CURSORINFO ci; bool c = LeerCursor(out ci);
        if (CursorDistinto(c, ci)) return;
        if (unchecked(Environment.TickCount - fin) >= 0) return;
      }
    }

    // ---------- buffers ----------
    static void AsegurarBuffers(int W, int H, int w, int h) {
      if (buf == IntPtr.Zero || bufW != W || bufH != H) {
        if (gFull != null) { gFull.Dispose(); gFull = null; }
        if (full != null) { full.Dispose(); full = null; }
        if (buf != IntPtr.Zero) Marshal.FreeHGlobal(buf);
        buf = Marshal.AllocHGlobal(W * H * 4);
        bufW = W; bufH = H;
        full = new Bitmap(W, H, W * 4, PixelFormat.Format32bppRgb, buf);
        gFull = Graphics.FromImage(full);
        hayImagen = false; hayUltimo = false;
      }
      if (small == null || small.Width != w || small.Height != h) {
        if (gSmall != null) gSmall.Dispose();
        if (small != null) small.Dispose();
        small = new Bitmap(w, h, PixelFormat.Format32bppRgb);
        gSmall = Graphics.FromImage(small);
        gSmall.InterpolationMode = InterpolationMode.Bilinear;
        gSmall.CompositingMode = CompositingMode.SourceCopy;
        gSmall.CompositingQuality = CompositingQuality.HighSpeed;
        gSmall.SmoothingMode = SmoothingMode.None;
        gSmall.PixelOffsetMode = PixelOffsetMode.HighSpeed;
        hayUltimo = false;
      }
    }

    /// <summary>Hash de los pixeles (sin el byte alto) sobre el buffer YA capturado, antes de escalar. 4 hilos de mezcla para que la
    /// multiplicacion no sea una cadena serie: ~0,3 ms para 1080p.</summary>
    static unsafe ulong Hash(IntPtr p, int w, int h) {
      const ulong P = 1099511628211UL, M = 0x00FFFFFF00FFFFFFUL;
      ulong h0 = 1469598103934665603UL, h1 = h0 + 1, h2 = h0 + 2, h3 = h0 + 3;
      int n = (w * 4) / 8; // palabras de 8 bytes (2 pixeles) por fila
      for (int y = 0; y < h; y++) {
        ulong* q = (ulong*)((byte*)p + (long)y * w * 4);
        int i = 0;
        for (; i + 3 < n; i += 4) {
          h0 = (h0 ^ (q[i] & M)) * P; h1 = (h1 ^ (q[i + 1] & M)) * P; h2 = (h2 ^ (q[i + 2] & M)) * P; h3 = (h3 ^ (q[i + 3] & M)) * P;
        }
        for (; i < n; i++) h0 = (h0 ^ (q[i] & M)) * P;
        if ((w & 1) != 0) h1 = (h1 ^ (((uint*)(q + n))[0] & 0x00FFFFFFu)) * P;
      }
      return ((h0 * 31 + h1) * 31 + h2) * 31 + h3;
    }

    static bool EscritorioDefault() {
      string n = Win.NombreEscritorioEntrada();
      return n != null && n.Equals("Default", StringComparison.OrdinalIgnoreCase);
    }

    static void CapturarGdi(int W, int H) {
      try {
        gFull.CopyFromScreen(0, 0, 0, 0, new Size(W, H), CopyPixelOperation.SourceCopy);
      } catch (Exception ex) {
        hayUltimo = false; hayImagen = false;
        throw new Exception("No se pudo capturar la pantalla: " + ex.Message);
      }
      hayImagen = true;
    }

    static string Cuadro(string idTxt, int ancho, int calidad, int maxb, bool forzar, int espera, bool soloGdi) {
      Stopwatch sw = Stopwatch.StartNew();
      Win.SincronizarEscritorio(); // Default / Winlogon / UAC: la captura sigue a donde va la entrada
      int W = GetSystemMetrics(0), H = GetSystemMetrics(1);
      if (W <= 0 || H <= 0) throw new Exception("Sin pantalla");
      ancho = Math.Max(160, Math.Min(ancho, 4096));
      int w = Math.Min(ancho, W);
      int h = Math.Max(1, (int)Math.Round((double)H * w / W));
      AsegurarBuffers(W, H, w, h);

      if (despertar.WaitOne(0)) { despertar.Reset(); espera = 0; } // ya llego entrada: no se espera
      bool usarDx = !soloGdi && Dx.Disponible && EscritorioDefault();
      int fin = unchecked(Environment.TickCount + espera);
      bool pantallaCambio = false, cursor = false;
      CURSORINFO ci = new CURSORINFO();
      string modo = "gdi";

      while (true) {
        int r = -1;
        if (usarDx) {
          int t = espera > 0 ? Math.Min(Math.Max(unchecked(fin - Environment.TickCount), 0), 250) : 0;
          r = Dx.Siguiente(t, buf, W, H);
          if (r < 0) usarDx = false; // DXGI no disponible (o se perdio): este cuadro va por GDI
        }
        if (r >= 0) {
          modo = "dxgi";
          if (r == 1) { hayImagen = true; pantallaCambio = true; }
          if (!hayImagen) { CapturarGdi(W, H); pantallaCambio = true; } // aun no hay ninguna imagen (duplicacion recien creada y sin cambios)
          cursor = LeerCursor(out ci);
          bool cursorCambio = CursorDistinto(cursor, ci);
          if (pantallaCambio || cursorCambio || forzar || !hayUltimo) break;
          if (despertar.WaitOne(0)) { despertar.Reset(); break; } // entrada del celular: se responde ya (igual:true o cuadro)
          if (unchecked(Environment.TickCount - fin) >= 0 || espera == 0) {
            return "{\"id\":" + idTxt + ",\"ok\":true,\"d\":{\"w\":" + w + ",\"h\":" + h + ",\"igual\":true,\"modo\":\"dxgi\"}}";
          }
          continue; // DXGI sin novedades y aun queda tiempo
        }
        // ---- GDI ----
        modo = "gdi";
        Win.SincronizarEscritorio();
        cursor = LeerCursor(out ci);
        if (espera > 0 && !forzar && hayUltimo) { EsperarCursor(fin); cursor = LeerCursor(out ci); }
        CapturarGdi(W, H);
        ulong hash = Hash(buf, W, H);
        pantallaCambio = !hayUltimo || hash != ultimoHash;
        ultimoHash = hash;
        bool cc = CursorDistinto(cursor, ci);
        if (!(pantallaCambio || cc || forzar || !hayUltimo)) {
          return "{\"id\":" + idTxt + ",\"ok\":true,\"d\":{\"w\":" + w + ",\"h\":" + h + ",\"igual\":true,\"modo\":\"gdi\"}}";
        }
        break;
      }
      bool nuevo = pantallaCambio || !hayUltimo;
      if (!nuevo) { CURSORINFO c2 = ci; nuevo = CursorDistinto(cursor, c2); }
      ultimoCx = cursor ? ci.pt.X : -1; ultimoCy = cursor ? ci.pt.Y : -1; ultimoCur = cursor ? ci.hCursor : IntPtr.Zero;
      hayUltimo = true;

      gSmall.DrawImage(full, new Rectangle(0, 0, w, h), 0, 0, W, H, GraphicsUnit.Pixel);
      if (cursor) DibujarCursor(ci, W, w, h);

      int q = Math.Max(20, Math.Min(90, calidad));
      byte[] bytes; int largo;
      while (true) {
        ms.SetLength(0); ms.Position = 0;
        using (EncoderParameters ep = new EncoderParameters(1)) {
          ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)q);
          small.Save(ms, codecJpeg, ep);
        }
        largo = (int)ms.Length;
        if (largo <= maxb || q <= 20) break;
        q = Math.Max(20, q - 15); // el cuadro cifrado en base64 no cabria en el maximo del WebSocket
      }
      bytes = ms.GetBuffer();
      string b64 = Convert.ToBase64String(bytes, 0, largo);
      long tms = sw.ElapsedMilliseconds;
      return "{\"id\":" + idTxt + ",\"ok\":true,\"d\":{\"w\":" + w + ",\"h\":" + h + ",\"igual\":false,\"nuevo\":" + (nuevo ? "true" : "false") + ",\"modo\":\"" + modo + "\"" + (modo == "gdi" && Dx.UltimoError.Length > 0 ? ",\"dx\":\"" + Ascii(Dx.UltimoError).Replace("\"", "'") + "\"" : "") + ",\"q\":" + q + ",\"ms\":" + tms + ",\"b\":\"" + b64 + "\"}}";
    }

    static void DibujarCursor(CURSORINFO ci, int W, int w, int h) {
      try {
        double esc = (double)w / W;
        int hx = 0, hy = 0;
        ICONINFO ii;
        if (GetIconInfo(ci.hCursor, out ii)) {
          hx = ii.xHotspot; hy = ii.yHotspot;
          if (ii.hbmMask != IntPtr.Zero) DeleteObject(ii.hbmMask);
          if (ii.hbmColor != IntPtr.Zero) DeleteObject(ii.hbmColor);
        }
        int tam = Math.Max(14, (int)Math.Round(GetSystemMetrics(13) * esc * 1.25)); // SM_CXCURSOR; algo mas grande para que se vea
        double k = (double)tam / Math.Max(1, GetSystemMetrics(13));
        int px = (int)Math.Round(ci.pt.X * esc - hx * k), py = (int)Math.Round(ci.pt.Y * esc - hy * k);
        IntPtr hdc = gSmall.GetHdc();
        try { DrawIconEx(hdc, px, py, ci.hCursor, tam, tam, 0, IntPtr.Zero, 3); } // DI_NORMAL
        finally { gSmall.ReleaseHdc(hdc); }
      } catch (Exception) { }
    }
  }
}
