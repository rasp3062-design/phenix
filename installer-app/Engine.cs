using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net.Http;
using System.Reflection;
using System.Text.Json;
using System.Threading.Tasks;
using Microsoft.Win32;

namespace PhenixSetup
{
    /// <summary>Что и как ставим. Каждый шаг — отдельное действие, чтобы окно показывало прогресс по шагам.</summary>
    class Engine
    {
        public const string MicUrl = "https://download.vb-audio.com/Download_CABLE/VBCABLE_Driver_Pack45.zip";
        const string UninstallKey = @"Software\Microsoft\Windows\CurrentVersion\Uninstall\Phenix";
        public static readonly string Dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Phenix");
        public static readonly string Exe = Path.Combine(Dir, "Phenix-PC.exe");
        public static readonly string UserData = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".phenix");
        static readonly string StartMenu = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonPrograms), "Phenix");
        static string Desktop => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), "Phenix.lnk");

        public bool Camera = true, Mic = true, AutoStart = true, DesktopIcon = true;
        public readonly List<string> Warnings = new List<string>();

        public List<(string label, Func<Task> run)> Steps()
        {
            var s = new List<(string, Func<Task>)> { ("Копирую файлы", CopyFiles) };
            if (Camera) s.Add(("Регистрирую Phenix Camera", RegisterCamera));
            if (Mic) { s.Add(("Скачиваю драйвер микрофона", DownloadMic)); s.Add(("Устанавливаю драйвер микрофона", InstallMic)); }
            if (AutoStart) s.Add(("Настраиваю запуск с Windows", () => Task.Run(() => Run(Exe, "--install"))));
            s.Add((DesktopIcon ? "Создаю значки" : "Добавляю в меню «Пуск»", Shortcuts));
            s.Add(("Завершаю установку", Register));
            return s;
        }

        // ---------- шаги ----------
        Task CopyFiles() => Task.Run(() =>
        {
            foreach (var p in Process.GetProcessesByName("Phenix-PC")) { try { p.Kill(true); p.WaitForExit(3000); } catch { } }
            Directory.CreateDirectory(Path.Combine(Dir, "drivers"));
            var asm = Assembly.GetExecutingAssembly();
            foreach (var name in asm.GetManifestResourceNames().Where(n => n.StartsWith("payload/")))
            {
                var target = Path.Combine(Dir, name.Substring("payload/".Length).Replace('/', Path.DirectorySeparatorChar));
                using var src = asm.GetManifestResourceStream(name);
                using var dst = File.Create(target);
                src.CopyTo(dst);
            }
            File.Copy(Environment.ProcessPath, Path.Combine(Dir, "Uninstall Phenix.exe"), true);   // он же — удаление
        });

        Task RegisterCamera() => Task.Run(() =>
        {
            var x64 = Run(Path.Combine(Environment.SystemDirectory, "regsvr32.exe"), $"/s \"{Path.Combine(Dir, "drivers", "PhenixCamera64.dll")}\"");
            var wow = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "SysWOW64", "regsvr32.exe");
            if (File.Exists(wow)) Run(wow, $"/s \"{Path.Combine(Dir, "drivers", "PhenixCamera32.dll")}\"");
            if (x64 != 0) Warnings.Add("Phenix Camera не зарегистрировалась. Переустановите Phenix.");
        });

        string micZip;
        async Task DownloadMic()
        {
            try
            {
                using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(90) };
                micZip = Path.Combine(Path.GetTempPath(), "phenix-vbcable.zip");
                await File.WriteAllBytesAsync(micZip, await http.GetByteArrayAsync(MicUrl));
            }
            catch { micZip = null; Warnings.Add("Драйвер микрофона не скачался — нет интернета. Камера и всё остальное работают."); }
        }

        Task InstallMic() => Task.Run(() =>
        {
            if (micZip == null) return;
            var dir = Path.Combine(Path.GetTempPath(), "phenix-vbcable");
            try { if (Directory.Exists(dir)) Directory.Delete(dir, true); } catch { }
            ZipFile.ExtractToDirectory(micZip, dir, true);
            var setup = Path.Combine(dir, "VBCABLE_Setup_x64.exe");
            if (!File.Exists(setup) || Run(setup, "-i -h", 180_000) != 0)
                Warnings.Add("Драйвер микрофона не установился. Его можно поставить позже с сайта vb-audio.com.");
        });

        Task Shortcuts() => Task.Run(() =>
        {
            Directory.CreateDirectory(StartMenu);
            Link(Path.Combine(StartMenu, "Phenix.lnk"), "");
            Link(Path.Combine(StartMenu, "Подключить телефон (QR).lnk"), "--pair");
            if (DesktopIcon) Link(Desktop, "");
        });

        Task Register() => Task.Run(() =>
        {
            using var k = Registry.LocalMachine.CreateSubKey(UninstallKey);
            var size = new DirectoryInfo(Dir).EnumerateFiles("*", SearchOption.AllDirectories).Sum(f => f.Length) / 1024;
            k.SetValue("DisplayName", "Phenix");
            k.SetValue("DisplayVersion", Assembly.GetExecutingAssembly().GetName().Version?.ToString(3) ?? "1.0.0");
            k.SetValue("Publisher", "Phenix");
            k.SetValue("DisplayIcon", Exe);
            k.SetValue("InstallLocation", Dir);
            k.SetValue("UninstallString", $"\"{Path.Combine(Dir, "Uninstall Phenix.exe")}\" --uninstall");
            k.SetValue("EstimatedSize", (int)size, RegistryValueKind.DWord);
            k.SetValue("NoModify", 1, RegistryValueKind.DWord); k.SetValue("NoRepair", 1, RegistryValueKind.DWord);
        });

        // ---------- после установки ----------
        /// <summary>Запуск Phenix без прав администратора (как обычная программа пользователя).</summary>
        public static void StartAgent() => Process.Start(new ProcessStartInfo("explorer.exe", $"\"{Exe}\"") { UseShellExecute = false });

        public static bool PhoneAlreadyPaired() => ReadState()?.TryGetProperty("peer", out var p) == true && p.ValueKind == JsonValueKind.String;

        /// <summary>Текст для QR из файла, который пишет Phenix при запуске. null — пока нет.</summary>
        public static string PairCode(DateTime notBefore)
        {
            var f = Path.Combine(UserData, "pair-code.txt");
            try { return File.Exists(f) && File.GetLastWriteTime(f) >= notBefore ? File.ReadAllText(f).Trim() : null; } catch { return null; }
        }

        /// <summary>Код из 6 цифр для входа без камеры (pair-pin.txt рядом с pair-code.txt). null — пока нет.</summary>
        public static string PairPin(DateTime notBefore)
        {
            var f = Path.Combine(UserData, "pair-pin.txt");
            try { var t = File.Exists(f) && File.GetLastWriteTime(f) >= notBefore ? File.ReadAllText(f).Trim() : null; return t?.Length == 6 ? t[..3] + " " + t[3..] : null; } catch { return null; }
        }

        static JsonElement? ReadState()
        {
            try { return JsonDocument.Parse(File.ReadAllText(Path.Combine(UserData, "state.json"))).RootElement.Clone(); } catch { return null; }
        }

        // ---------- удаление ----------
        public static void Uninstall()
        {
            foreach (var p in Process.GetProcessesByName("Phenix-PC")) { try { p.Kill(true); p.WaitForExit(3000); } catch { } }
            if (File.Exists(Exe)) Run(Exe, "--uninstall");
            var cam = Path.Combine(Dir, "drivers", "PhenixCamera64.dll");
            if (File.Exists(cam)) Run(Path.Combine(Environment.SystemDirectory, "regsvr32.exe"), $"/u /s \"{cam}\"");
            var wow = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "SysWOW64", "regsvr32.exe");
            var cam32 = Path.Combine(Dir, "drivers", "PhenixCamera32.dll");
            if (File.Exists(wow) && File.Exists(cam32)) Run(wow, $"/u /s \"{cam32}\"");
            try { Directory.Delete(StartMenu, true); } catch { }
            try { File.Delete(Desktop); } catch { }
            try { Registry.LocalMachine.DeleteSubKeyTree(UninstallKey, false); } catch { }
            // Удалить папку, в которой лежит сам удалитель, можно только после выхода из него
            Process.Start(new ProcessStartInfo("cmd.exe", $"/c timeout /t 2 /nobreak >nul & rmdir /s /q \"{Dir}\"") { CreateNoWindow = true, UseShellExecute = false });
        }

        static int Run(string file, string args, int timeoutMs = 60_000)
        {
            try
            {
                using var p = Process.Start(new ProcessStartInfo(file, args) { CreateNoWindow = true, UseShellExecute = false, WindowStyle = ProcessWindowStyle.Hidden });
                return p.WaitForExit(timeoutMs) ? p.ExitCode : -1;
            }
            catch { return -1; }
        }

        static void Link(string path, string args)
        {
            var shell = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell"));
            dynamic sh = shell;
            dynamic lnk = sh.CreateShortcut(path);
            lnk.TargetPath = Exe; lnk.Arguments = args; lnk.WorkingDirectory = Dir; lnk.IconLocation = Exe + ",0";
            lnk.Save();
        }
    }
}
