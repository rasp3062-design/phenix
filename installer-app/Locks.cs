using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;

namespace PhenixSetup
{
    /// <summary>Файлы Phenix заняты другими программами (например, Discord или браузер держат Phenix Camera).</summary>
    class LockedException : Exception
    {
        public readonly List<string> Files;
        public LockedException(List<string> files, string message) : base(message) { Files = files; }
    }

    /// <summary>Кто держит файлы: Restart Manager Windows — тот же, что показывает «Файл открыт в другой программе».</summary>
    static class Locks
    {
        [StructLayout(LayoutKind.Sequential)]
        struct RM_UNIQUE_PROCESS { public int dwProcessId; public System.Runtime.InteropServices.ComTypes.FILETIME ProcessStartTime; }

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        struct RM_PROCESS_INFO
        {
            public RM_UNIQUE_PROCESS Process;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)] public string strAppName;
            [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)] public string strServiceShortName;
            public int ApplicationType;
            public uint AppStatus;
            public uint TSSessionId;
            [MarshalAs(UnmanagedType.Bool)] public bool bRestartable;
        }

        [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)] static extern int RmStartSession(out uint handle, int flags, StringBuilder key);
        [DllImport("rstrtmgr.dll")] static extern int RmEndSession(uint handle);
        [DllImport("rstrtmgr.dll", CharSet = CharSet.Unicode)]
        static extern int RmRegisterResources(uint handle, uint nFiles, string[] files, uint nApps, RM_UNIQUE_PROCESS[] apps, uint nServices, string[] services);
        [DllImport("rstrtmgr.dll")]
        static extern int RmGetList(uint handle, out uint needed, ref uint count, [In, Out] RM_PROCESS_INFO[] info, ref uint rebootReasons);

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern bool MoveFileEx(string from, string to, int flags);

        /// <summary>Программы, которые можно закрыть: (pid, имя). Службы, Проводник и системные процессы не трогаем.</summary>
        public static List<(int pid, string name)> Holders(IEnumerable<string> files)
        {
            var res = new List<(int, string)>();
            if (RmStartSession(out var h, 0, new StringBuilder(64)) != 0) return res;
            try
            {
                var arr = files.ToArray();
                if (RmRegisterResources(h, (uint)arr.Length, arr, 0, null, 0, null) != 0) return res;
                uint needed, count = 0, reasons = 0;
                int r = RmGetList(h, out needed, ref count, null, ref reasons);
                if (r == 234 && needed > 0)   // ERROR_MORE_DATA — теперь знаем, сколько
                {
                    var info = new RM_PROCESS_INFO[needed]; count = needed;
                    if (RmGetList(h, out needed, ref count, info, ref reasons) == 0)
                        foreach (var p in info.Take((int)count))
                        {
                            if (p.ApplicationType == 3 || p.ApplicationType == 4 || p.ApplicationType == 1000) continue;   // служба, Проводник, системный
                            if (p.Process.dwProcessId == Environment.ProcessId) continue;
                            res.Add((p.Process.dwProcessId, string.IsNullOrWhiteSpace(p.strAppName) ? Name(p.Process.dwProcessId) : p.strAppName));
                        }
                }
            }
            finally { RmEndSession(h); }
            return res;
        }

        static string Name(int pid) { try { return Process.GetProcessById(pid).ProcessName; } catch { return "программа " + pid; } }

        /// <summary>Закрыть программы: сначала вежливо, через 3 секунды — принудительно.</summary>
        public static void Close(IEnumerable<int> pids)
        {
            var ps = new List<Process>();
            foreach (var id in pids.Distinct()) { try { var p = Process.GetProcessById(id); p.CloseMainWindow(); ps.Add(p); } catch { } }
            foreach (var p in ps) { try { if (!p.WaitForExit(3000)) { p.Kill(true); p.WaitForExit(3000); } } catch { } }
        }

        /// <summary>Занятый файл можно переименовать (Windows это разрешает даже для загруженной DLL) и положить новый рядом.
        /// Старый удалится при следующей перезагрузке, а программы подхватят новый, когда их перезапустят.</summary>
        public static void DeleteOnReboot(string path) => MoveFileEx(path, null, 4);

        public static void MoveAside(string path)
        {
            var old = path + ".old-" + DateTime.Now.Ticks;
            File.Move(path, old);
            MoveFileEx(old, null, 4);   // MOVEFILE_DELAY_UNTIL_REBOOT
        }
    }
}
