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
        /// <summary>Не закрывать программы, а положить новые файлы рядом с занятыми (подхватятся после перезапуска программ).</summary>
        public bool MoveLocked;
        bool updating;
        public readonly List<string> Warnings = new List<string>();

        /// <summary>Обновление: те же компоненты, что уже стоят. Драйвер микрофона не трогаем — он ставится один раз.</summary>
        public void KeepCurrent()
        {
            updating = true;
            Camera = File.Exists(Path.Combine(Dir, "drivers", "PhenixCamera64.dll")) || !File.Exists(Exe);
            Mic = false;
            AutoStart = Run(Path.Combine(Environment.SystemDirectory, "schtasks.exe"), "/Query /TN Phenix") == 0;
            DesktopIcon = File.Exists(Desktop);
        }

        public List<(string label, Func<Task> run)> Steps()
        {
            var s = new List<(string, Func<Task>)> { ("Копирую файлы", CopyFiles) };
            if (Camera) s.Add(("Регистрирую Phenix Camera", RegisterCamera));
            if (Mic) { s.Add(("Скачиваю драйвер микрофона", DownloadMic)); s.Add(("Устанавливаю драйвер микрофона", InstallMic)); }
            if (AutoStart) s.Add(("Настраиваю запуск с Windows", () => Task.Run(() => Run(Exe, "--install"))));
            s.Add(("Разрешаю связь в брандмауэре", Firewall));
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
            var locked = new List<string>(); string why = null;
            void Put(string target, Func<Stream> open)
            {
                try { Write(target, open); }
                catch (IOException ex) when (File.Exists(target))
                {
                    if (!MoveLocked) { locked.Add(target); why ??= ex.Message; return; }
                    Locks.MoveAside(target); Write(target, open);   // занят — старый в сторону, новый на его место
                }
            }
            foreach (var name in asm.GetManifestResourceNames().Where(n => n.StartsWith("payload/")))
                Put(Path.Combine(Dir, name.Substring("payload/".Length).Replace('/', Path.DirectorySeparatorChar)), () => asm.GetManifestResourceStream(name));
            Put(Path.Combine(Dir, "Uninstall Phenix.exe"), () => File.OpenRead(Environment.ProcessPath));   // он же — удаление
            if (locked.Count > 0) throw new LockedException(locked, why);
        });

        static void Write(string target, Func<Stream> open)
        {
            using var src = open();
            using var dst = new FileStream(target, FileMode.Create, FileAccess.Write, FileShare.None);
            src.CopyTo(dst);
        }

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

        /// <summary>Брандмауэр Windows: телефону нужны порт связи (47800) и поиск компьютера в сети (5353). Правила только для Phenix.
        /// При установке прежние правила для Phenix убираем: если когда-то нажали «Отмена» в окне Windows, запрет сильнее разрешения.
        /// При обновлении меняем только своё правило — чужие запреты молча не снимаем.</summary>
        Task Firewall() => Task.Run(() =>
        {
            if (updating) Netsh($"delete rule name=\"Phenix\" dir=in program=\"{Exe}\""); else RemoveFirewall();
            var tcp = Netsh($"add rule name=\"Phenix\" dir=in action=allow program=\"{Exe}\" protocol=TCP localport=47800 profile=any");
            var udp = Netsh($"add rule name=\"Phenix\" dir=in action=allow program=\"{Exe}\" protocol=UDP localport=5353 profile=any");
            if (tcp != 0 || udp != 0) Warnings.Add("Не удалось настроить брандмауэр. Если телефон не найдёт компьютер, разрешите Phenix доступ к сети, когда Windows спросит.");
        });
        static void RemoveFirewall() => Netsh($"delete rule name=all dir=in program=\"{Exe}\"");
        static int Netsh(string args) => Run(Path.Combine(Environment.SystemDirectory, "netsh.exe"), "advfirewall firewall " + args);

        Task Shortcuts() => Task.Run(() =>
        {
            Directory.CreateDirectory(StartMenu);
            Link(Path.Combine(StartMenu, "Phenix.lnk"), "");
            Link(Path.Combine(StartMenu, "Подключить телефон (QR).lnk"), "--pair");
            Link(Path.Combine(StartMenu, "Удалить Phenix.lnk"), "--uninstall", Path.Combine(Dir, "Uninstall Phenix.exe"));
            if (DesktopIcon) Link(Desktop, "");
        });

        /// <summary>Задача PhenixUpdate с повышенными правами: Phenix запускает её кнопкой «Обновить», и Windows не спрашивает разрешения.
        /// Сам скрипт лежит в Program Files (менять его может только администратор) и ставит только официальный релиз.</summary>
        void UpdateTask()
        {
            var ps1 = Path.Combine(Dir, "update.ps1");
            File.WriteAllText(ps1, UpdateScript, new System.Text.UTF8Encoding(true));
            var tr = $"powershell.exe -NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File \\\"{ps1}\\\"";
            Run(Path.Combine(Environment.SystemDirectory, "schtasks.exe"), $"/Create /TN PhenixUpdate /SC ONCE /ST 00:00 /RL HIGHEST /F /TR \"{tr}\"");
            // иначе на ноутбуке без зарядки кнопка «Обновить» ничего не запустит
            Run(Path.Combine(Environment.SystemDirectory, "WindowsPowerShell", "v1.0", "powershell.exe"),
                "-NoProfile -NonInteractive -Command \"Set-ScheduledTask -TaskName PhenixUpdate -Settings (New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries)\"");
        }

        const string UpdateScript = @"# Phenix: установка обновления без окна «Разрешить изменения?» — задачу PhenixUpdate создал установщик.
# Берёт только официальный релиз с GitHub и сверяет размер и SHA-256 из latest.json.
$ErrorActionPreference = 'Stop'
$repo = 'rasp3062-design/phenix'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$wc = New-Object Net.WebClient; $wc.Headers['User-Agent'] = 'Phenix-updater'
$j = $wc.DownloadString(""https://github.com/$repo/releases/latest/download/latest.json"") | ConvertFrom-Json
$a = $j.setup
if (-not $a.url.StartsWith(""https://github.com/$repo/releases/download/"")) { exit 2 }
$dir = Join-Path $PSScriptRoot 'update'; New-Item -ItemType Directory -Force $dir | Out-Null
$dst = Join-Path $dir 'Phenix-Setup.exe'
function Test-Good($f) { (Test-Path $f) -and ((Get-Item $f).Length -eq [int64]$a.size) -and ((Get-FileHash $f -Algorithm SHA256).Hash -eq $a.sha256.ToUpper()) }
$src = Join-Path $env:TEMP 'Phenix-Setup.exe'   # Phenix уже скачал его (с прогрессом в окне) — копируем в защищённую папку и проверяем там
if (Test-Path $src) { Copy-Item $src $dst -Force }
if (-not (Test-Good $dst)) { $wc.DownloadFile($a.url, $dst); if (-not (Test-Good $dst)) { Remove-Item $dst -Force; exit 3 } }
Start-Process $dst -ArgumentList '--update'
";

        Task Register() => Task.Run(() =>
        {
            try { UpdateTask(); } catch { }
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
        /// <summary>Полное удаление. data — вместе с настройками и подключёнными телефонами. true — часть файлов была занята
        /// другими программами и удалится при перезагрузке.</summary>
        public static bool Uninstall(bool data)
        {
            foreach (var p in Process.GetProcessesByName("Phenix-PC")) { try { p.Kill(true); p.WaitForExit(3000); } catch { } }
            if (File.Exists(Exe)) Run(Exe, "--uninstall");   // автозапуск и прежний микрофон Windows
            Run(Path.Combine(Environment.SystemDirectory, "schtasks.exe"), "/Delete /TN Phenix /F");   // на случай, если программы уже нет
            Run(Path.Combine(Environment.SystemDirectory, "schtasks.exe"), "/Delete /TN PhenixUpdate /F");
            RemoveFirewall();
            var cam = Path.Combine(Dir, "drivers", "PhenixCamera64.dll");
            if (File.Exists(cam)) Run(Path.Combine(Environment.SystemDirectory, "regsvr32.exe"), $"/u /s \"{cam}\"");
            var wow = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "SysWOW64", "regsvr32.exe");
            var cam32 = Path.Combine(Dir, "drivers", "PhenixCamera32.dll");
            if (File.Exists(wow) && File.Exists(cam32)) Run(wow, $"/u /s \"{cam32}\"");
            try { Directory.Delete(StartMenu, true); } catch { }
            try { File.Delete(Desktop); } catch { }
            try { Registry.LocalMachine.DeleteSubKeyTree(UninstallKey, false); } catch { }
            try { Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true)?.DeleteValue("Phenix", false); } catch { }
            if (data) { try { Directory.Delete(UserData, true); } catch { } }   // ключи, подключённые телефоны, настройки, звуки саундпада
            try { Directory.Delete(Path.Combine(Path.GetTempPath(), "phenix-vbcable"), true); } catch { }
            try { File.Delete(Path.Combine(Path.GetTempPath(), "phenix-vbcable.zip")); } catch { }

            // Файлы программы. Занятые (например, камеру держит Discord) Windows удалит при перезагрузке.
            bool later = false; var self = Environment.ProcessPath;
            if (Directory.Exists(Dir))
            {
                foreach (var f in Directory.EnumerateFiles(Dir, "*", SearchOption.AllDirectories).ToList())
                {
                    if (string.Equals(f, self, StringComparison.OrdinalIgnoreCase)) continue;
                    try { File.Delete(f); } catch { later = true; Locks.DeleteOnReboot(f); }
                }
                foreach (var d in Directory.EnumerateDirectories(Dir, "*", SearchOption.AllDirectories).OrderByDescending(x => x.Length).ToList())
                    try { Directory.Delete(d); } catch { Locks.DeleteOnReboot(d); }
                if (later) Locks.DeleteOnReboot(Dir);
            }
            // Удалить папку, в которой лежит сам удалитель, можно только после выхода из него
            Process.Start(new ProcessStartInfo("cmd.exe", $"/c timeout /t 2 /nobreak >nul & rmdir /s /q \"{Dir}\"") { CreateNoWindow = true, UseShellExecute = false });
            return later;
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

        static void Link(string path, string args, string target = null)
        {
            var shell = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell"));
            dynamic sh = shell;
            dynamic lnk = sh.CreateShortcut(path);
            lnk.TargetPath = target ?? Exe; lnk.Arguments = args; lnk.WorkingDirectory = Dir; lnk.IconLocation = (target ?? Exe) + ",0";
            lnk.Save();
        }
    }
}
