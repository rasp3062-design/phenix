using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using QRCoder;
using SPath = System.Windows.Shapes.Path;

namespace PhenixSetup
{
    static class Program
    {
        [STAThread]
        static void Main(string[] args)
        {
            var app = new Application { ShutdownMode = ShutdownMode.OnMainWindowClose };
            app.Run(new SetupWindow(args.Contains("--uninstall"), args.Contains("--update")));
        }
    }

    class SetupWindow : Window
    {
        readonly ContentControl host = new ContentControl();
        readonly Engine engine = new Engine();
        bool busy, update;
        EventHandler frame;   // покадровая анимация пламени

        public SetupWindow(bool uninstall, bool update = false)
        {
            this.update = update && !uninstall;
            Title = uninstall ? "Удаление Phenix" : "Установка Phenix";
            Width = 380; Height = 540; ResizeMode = ResizeMode.NoResize;
            WindowStyle = WindowStyle.None; AllowsTransparency = true; Background = Brushes.Transparent;
            WindowStartupLocation = WindowStartupLocation.CenterScreen;
            FontFamily = Ui.Font; UseLayoutRounding = true;

            var close = new TextBlock
            {
                Text = "✕", FontSize = 14, Foreground = Ui.Sub, Width = 32, Height = 32, TextAlignment = TextAlignment.Center,
                Padding = new Thickness(0, 7, 0, 0), Cursor = Cursors.Hand, Background = Brushes.Transparent, ToolTip = "Закрыть"
            };
            close.MouseEnter += (s, e) => close.Foreground = Ui.Text;
            close.MouseLeave += (s, e) => close.Foreground = Ui.Sub;
            close.MouseLeftButtonUp += (s, e) => { if (!busy) Close(); };

            var flameIcon = new Viewbox { Width = 16, Height = 16, Child = new Canvas { Width = 108, Height = 108, Children = { new SPath { Data = Ui.Flame, Fill = Ui.Green } } } };
            var top = new DockPanel { Height = 40, LastChildFill = false, Background = Brushes.Transparent };
            var name = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(16, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center };
            name.Children.Add(flameIcon);
            name.Children.Add(new TextBlock { Text = "Phenix", FontSize = 13, FontWeight = FontWeights.Bold, Foreground = Ui.Text, Margin = new Thickness(8, 0, 0, 0) });
            DockPanel.SetDock(name, Dock.Left); top.Children.Add(name);
            close.Margin = new Thickness(0, 0, 8, 0); DockPanel.SetDock(close, Dock.Right); top.Children.Add(close);
            top.MouseLeftButtonDown += (s, e) => { if (e.ButtonState == MouseButtonState.Pressed) DragMove(); };

            var grid = new Grid();
            grid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(40) });
            grid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1) });
            grid.RowDefinitions.Add(new RowDefinition());
            grid.Children.Add(top);
            var sep = new Border { Background = Ui.Line }; Grid.SetRow(sep, 1); grid.Children.Add(sep);
            Grid.SetRow(host, 2); grid.Children.Add(host);

            Content = new Border
            {
                Background = Ui.Bg, CornerRadius = new CornerRadius(14), BorderBrush = Ui.Line, BorderThickness = new Thickness(1),
                Child = grid, Margin = new Thickness(12),
                Effect = new System.Windows.Media.Effects.DropShadowEffect { BlurRadius = 24, ShadowDepth = 6, Opacity = .45, Color = Colors.Black }
            };
            Width += 24; Height += 24;

            if (uninstall) ShowUninstall();
            else if (this.update) { engine.KeepCurrent(); engine.MoveLocked = true; Loaded += (_, __) => StartInstall(); }   // облачное обновление: сразу ставим, с прежними настройками
            else ShowHello();
        }

        // ---------- каркас страницы: сверху содержимое, снизу кнопки ----------
        void Show(UIElement body, params UIElement[] bottom)
        {
            StopFrame();
            var dock = new DockPanel { Margin = new Thickness(22, 22, 22, 14) };
            var foot = new StackPanel();
            foreach (var b in bottom) foot.Children.Add(b);
            DockPanel.SetDock(foot, Dock.Bottom);
            dock.Children.Add(foot); dock.Children.Add(body);
            host.Content = dock;
            Ui.Appear(dock);
        }

        void StopFrame() { if (frame != null) { CompositionTarget.Rendering -= frame; frame = null; } }

        static Grid Meta(params (string k, string v)[] rows)
        {
            var g = new Grid { Margin = new Thickness(0, 18, 0, 0) };
            g.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            g.ColumnDefinitions.Add(new ColumnDefinition());
            for (int i = 0; i < rows.Length; i++)
            {
                g.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
                var k = Ui.T(rows[i].k, 12, Ui.Faint); k.Margin = new Thickness(0, 2, 14, 2); Grid.SetRow(k, i); g.Children.Add(k);
                var v = Ui.T(rows[i].v, 12, Ui.Text); v.Margin = new Thickness(0, 2, 0, 2); Grid.SetRow(v, i); Grid.SetColumn(v, 1); g.Children.Add(v);
            }
            return g;
        }

        // ---------- 1. Приветствие ----------
        void ShowHello()
        {
            var vessel = new Vessel(64); vessel.SetLevel(.32, 0);
            var s = new StackPanel();
            s.Children.Add(vessel);
            s.Children.Add(Ui.Title("Установка Phenix\nна этот компьютер", 22));
            s.Children.Add(Ui.T("Файлы, буфер обмена, управление компьютером, камера и микрофон — с вашего телефона.", 13, Ui.Sub, null, 10));
            var ver = System.Reflection.Assembly.GetExecutingAssembly().GetName().Version?.ToString(3) ?? "1.0.0";
            s.Children.Add(Meta(("Версия", ver), ("Папка", Engine.Dir)));
            Show(s, Ui.Button("Установить", StartInstall), Ui.Link("Выбрать компоненты", ShowComponents));
        }

        // ---------- 2. Компоненты ----------
        void ShowComponents()
        {
            var s = new StackPanel();
            s.Children.Add(Ui.Title("Компоненты"));
            s.Children.Add(Ui.T("Всё можно поменять позже, запустив установку ещё раз.", 13, Ui.Sub, null, 6));
            var list = new StackPanel { Margin = new Thickness(0, 14, 0, 0) };
            list.Children.Add(Option("Phenix Camera", "Телефон как веб-камера в Zoom, Discord и OBS", () => engine.Camera, v => engine.Camera = v));
            list.Children.Add(Option("Драйвер микрофона", "Скачается с сайта VB-Audio — согласен на загрузку", () => engine.Mic, v => engine.Mic = v));
            list.Children.Add(Option("Запускать вместе с Windows", "После перезагрузки связь вернётся сама", () => engine.AutoStart, v => engine.AutoStart = v));
            list.Children.Add(Option("Значок на рабочем столе", null, () => engine.DesktopIcon, v => engine.DesktopIcon = v));
            s.Children.Add(list);
            Show(s, Ui.Button("Установить", StartInstall), Ui.Link("Назад", ShowHello));
        }

        UIElement Option(string title, string sub, Func<bool> get, Action<bool> set)
        {
            var tick = Ui.TickIcon(Ui.Ink, 12);
            var tickScale = new ScaleTransform(get() ? 1 : 0, get() ? 1 : 0);
            tick.RenderTransform = tickScale; tick.RenderTransformOrigin = new Point(.5, .5);
            var box = new Border { Width = 20, Height = 20, CornerRadius = new CornerRadius(6), BorderThickness = new Thickness(1.5), Margin = new Thickness(0, 1, 12, 0), VerticalAlignment = VerticalAlignment.Top, Child = tick };
            void paint()
            {
                var on = get();
                box.Background = on ? Ui.Green : Brushes.Transparent; box.BorderBrush = on ? Ui.Green : Ui.Box;
                var a = new DoubleAnimation(on ? 1 : 0, TimeSpan.FromMilliseconds(260)) { EasingFunction = new BackEase { Amplitude = .5, EasingMode = EasingMode.EaseOut } };
                tickScale.BeginAnimation(ScaleTransform.ScaleXProperty, a); tickScale.BeginAnimation(ScaleTransform.ScaleYProperty, a);
            }
            paint();
            var text = new StackPanel();
            text.Children.Add(Ui.T(title, 14, Ui.Text, FontWeights.Bold));
            if (sub != null) text.Children.Add(Ui.T(sub, 12, Ui.Sub, null, 2));
            var row = new DockPanel { Background = Brushes.Transparent, Cursor = Cursors.Hand };
            DockPanel.SetDock(box, Dock.Left); row.Children.Add(box); row.Children.Add(text);
            var item = new Border { BorderBrush = Ui.Line, BorderThickness = new Thickness(0, 1, 0, 0), Padding = new Thickness(0, 12, 0, 12), Child = row, Background = Brushes.Transparent };
            void toggle() { set(!get()); paint(); System.Windows.Automation.AutomationProperties.SetName(item, title + (get() ? ": включено" : ": выключено")); }
            System.Windows.Automation.AutomationProperties.SetName(item, title + (get() ? ": включено" : ": выключено"));
            item.MouseLeftButtonUp += (s, e) => toggle(); Ui.Keys(item, toggle);
            return item;
        }

        // ---------- 3. Установка: пламя наполняется, шаги отмечаются ----------
        async void StartInstall()
        {
            busy = true;
            var steps = engine.Steps();
            var vessel = new Vessel(96);
            var pct = new TextBlock { Text = "0%", FontSize = 44, FontWeight = FontWeights.ExtraBold, Foreground = Ui.Text, Margin = new Thickness(16, 0, 0, 0) };
            var head = new StackPanel { Orientation = Orientation.Horizontal };
            head.Children.Add(vessel);
            var right = new StackPanel { VerticalAlignment = VerticalAlignment.Bottom, Margin = new Thickness(0, 0, 0, 6) };
            right.Children.Add(pct); right.Children.Add(new TextBlock { Text = "Устанавливаю Phenix", FontSize = 13, Foreground = Ui.Sub, Margin = new Thickness(16, 0, 0, 0) });
            head.Children.Add(right);

            var rows = new List<(Border dot, Viewbox tick, TextBlock text)>();
            var list = new StackPanel { Margin = new Thickness(0, 18, 0, 0) };
            foreach (var (label, _) in steps)
            {
                var tick = Ui.TickIcon(Ui.Ink, 10); tick.Visibility = Visibility.Hidden;
                var dot = new Border { Width = 16, Height = 16, CornerRadius = new CornerRadius(8), BorderThickness = new Thickness(1.5), BorderBrush = Ui.Faint, Margin = new Thickness(0, 0, 10, 0), Child = tick };
                var t = new TextBlock { Text = label, FontSize = 13, Foreground = Ui.Faint, VerticalAlignment = VerticalAlignment.Center };
                var r = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 5, 0, 5) };
                r.Children.Add(dot); r.Children.Add(t); list.Children.Add(r);
                rows.Add((dot, tick, t));
            }
            var body = new StackPanel(); body.Children.Add(head); body.Children.Add(list);
            Show(body);

            double target = 0, shown = 0; var start = DateTime.Now;
            frame = (s, e) =>
            {
                shown += (target - shown) * 0.06;
                vessel.SetLevel(shown, (DateTime.Now - start).TotalMilliseconds / 260);
                pct.Text = $"{Math.Round(shown * 100)}%";
            };
            CompositionTarget.Rendering += frame;

            for (int i = 0; i < steps.Count; i++)
            {
                rows[i].text.Foreground = Ui.Text; rows[i].dot.BorderBrush = Ui.Text;
                target = (i + 0.5) / steps.Count;
                try { await steps[i].run(); }
                catch (Exception ex)
                {
                    if (i == 0 && ex is LockedException le) { busy = false; ShowLocked(le); return; }
                    if (i == 0) { busy = false; ShowError("Не удалось скопировать файлы", ex.Message); return; }
                    engine.Warnings.Add($"{steps[i].label}: {ex.Message}");
                }
                rows[i].dot.Background = Ui.Green; rows[i].dot.BorderBrush = Ui.Green; rows[i].tick.Visibility = Visibility.Visible;
                rows[i].text.Foreground = Ui.Sub;
                target = (i + 1.0) / steps.Count;
            }
            target = 1;
            await Task.Delay(900);
            busy = false;
            var paired = Engine.PhoneAlreadyPaired();
            var launched = DateTime.Now.AddSeconds(-2);
            try { Engine.StartAgent(); } catch { }
            if (update && engine.Warnings.Count == 0) { ShowUpdated(); return; }
            ShowDone(paired, launched);
        }

        // ---------- 4. Готово ----------
        void ShowDone(bool paired, DateTime launched)
        {
            var vessel = new Vessel(96); vessel.SetLevel(1, 0);
            var badge = new Border
            {
                Width = 30, Height = 30, CornerRadius = new CornerRadius(15), Background = Ui.Green, BorderBrush = Ui.Bg, BorderThickness = new Thickness(3),
                Child = Ui.TickIcon(Ui.Ink, 14), HorizontalAlignment = HorizontalAlignment.Left, VerticalAlignment = VerticalAlignment.Bottom,
                Margin = new Thickness(72, 0, 0, 0), RenderTransformOrigin = new Point(.5, .5)
            };
            var sc = new ScaleTransform(0, 0); badge.RenderTransform = sc;
            var pop = new DoubleAnimation(1, TimeSpan.FromMilliseconds(450)) { BeginTime = TimeSpan.FromMilliseconds(200), EasingFunction = new BackEase { Amplitude = .6, EasingMode = EasingMode.EaseOut } };
            sc.BeginAnimation(ScaleTransform.ScaleXProperty, pop); sc.BeginAnimation(ScaleTransform.ScaleYProperty, pop);
            var icon = new Grid { HorizontalAlignment = HorizontalAlignment.Left }; icon.Children.Add(vessel); icon.Children.Add(badge);

            var s = new StackPanel();
            s.Children.Add(icon);
            s.Children.Add(Ui.Title("Готово", 22));
            s.Children.Add(Ui.T(paired ? "Phenix обновлён. Телефон уже подключён — ничего делать не нужно."
                                       : "Phenix работает — его значок у часов внизу справа. Осталось подключить телефон.", 13, Ui.Sub, null, 8));
            foreach (var w in engine.Warnings) s.Children.Add(Ui.T(w, 12, Ui.Br("#FFC56B"), null, 10));
            if (paired) Show(s, Ui.Button("Закрыть", Close));
            else Show(s, Ui.Button("Подключить телефон", () => ShowQr(launched)), Ui.Link("Закрыть", Close));
        }

        // ---------- обновление: короткое «готово» и окно закрывается само ----------
        void ShowUpdated()
        {
            var vessel = new Vessel(96); vessel.SetLevel(1, 0);
            var s = new StackPanel(); s.Children.Add(vessel);
            var ver = System.Reflection.Assembly.GetExecutingAssembly().GetName().Version?.ToString(3) ?? "";
            s.Children.Add(Ui.Title("Phenix обновлён до " + ver, 22));
            s.Children.Add(Ui.T("Phenix уже снова работает, телефон подключится сам.", 13, Ui.Sub, null, 8));
            Show(s, Ui.Button("Закрыть", Close));
            var t = new DispatcherTimer { Interval = TimeSpan.FromSeconds(4) };
            t.Tick += (_, __) => { t.Stop(); Close(); }; t.Start();
        }

        // ---------- 5. QR-код прямо в окне ----------
        void ShowQr(DateTime launched)
        {
            var s = new StackPanel();
            Height += 44;   // место для ссылки на приложение
            s.Children.Add(Ui.Title("Отсканируйте код"));
            s.Children.Add(Ui.T("В приложении Phenix на телефоне нажмите «Сканировать QR-код».", 13, Ui.Sub, null, 6));
            // приложения на телефоне ещё нет: та же рамка показывает QR на скачивание и обратно
            const string ApkUrl = "https://github.com/rasp3062-design/phenix/releases/latest/download/Phenix.apk";
            var img = new Image { Width = 168, Height = 168 };
            RenderOptions.SetBitmapScalingMode(img, BitmapScalingMode.NearestNeighbor);
            var frameBox = new Border { Background = Brushes.White, CornerRadius = new CornerRadius(14), Padding = new Thickness(10), HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 20, 0, 0), Child = img };
            var dot = new Border { Width = 8, Height = 8, CornerRadius = new CornerRadius(4), Background = Ui.Green, Margin = new Thickness(0, 0, 8, 0) };
            dot.BeginAnimation(OpacityProperty, new DoubleAnimation(1, .25, TimeSpan.FromMilliseconds(700)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever });
            var status = new TextBlock { Text = "Запускаю Phenix…", FontSize = 13, Foreground = Ui.Sub };
            var statusRow = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 18, 0, 0) };
            statusRow.Children.Add(dot); statusRow.Children.Add(status);
            var pin = new TextBlock { FontSize = 13, Foreground = Ui.Sub, HorizontalAlignment = HorizontalAlignment.Center, TextAlignment = TextAlignment.Center, Margin = new Thickness(0, 12, 0, 0), Visibility = Visibility.Collapsed };
            s.Children.Add(frameBox); s.Children.Add(pin); s.Children.Add(statusRow);
            var done = Ui.Button("Готово", Close); done.Visibility = Visibility.Collapsed;
            Show(s, done, Ui.Link("Подключу позже", Close));

            var title = (TextBlock)s.Children[0]; var hint = (TextBlock)s.Children[1]; string pairTitle = title.Text, pairHint = hint.Text;
            bool apk = false; TextBlock swap = null; string code = null;
            void Swap()
            {
                apk = !apk;
                title.Text = apk ? "Скачайте приложение" : pairTitle;
                hint.Text = apk ? "Наведите обычную камеру телефона, откройте ссылку и установите Phenix.apk. Нужен Android 13 или новее." : pairHint;
                img.Source = apk ? Qr(ApkUrl) : code != null ? Qr(code) : null;
                pin.Visibility = !apk && pin.Inlines.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
                statusRow.Visibility = apk ? Visibility.Collapsed : Visibility.Visible;
                swap.Text = apk ? "Приложение установлено, показать код" : "На телефоне ещё нет Phenix?";
            }
            swap = Ui.Link("На телефоне ещё нет Phenix?", Swap);
            s.Children.Add(swap);

            var waitStart = DateTime.Now;
            var timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };
            timer.Tick += (_, __) =>
            {
                if (code == null)
                {
                    code = Engine.PairCode(launched);
                    if (code != null)
                    {
                        if (!apk) img.Source = Qr(code); status.Text = "Жду телефон";
                        var p = Engine.PairPin(launched);
                        if (p != null)
                        {
                            pin.Inlines.Clear();
                            pin.Inlines.Add(new System.Windows.Documents.Run("Без камеры: «Ввести код» в приложении (в той же сети Wi‑Fi)\n"));
                            pin.Inlines.Add(new System.Windows.Documents.Run(p) { FontSize = 26, FontWeight = FontWeights.Bold, Foreground = Ui.Text });
                            if (!apk) pin.Visibility = Visibility.Visible;
                        }
                    }
                    else if ((DateTime.Now - waitStart).TotalSeconds > 30)
                    {
                        timer.Stop(); dot.BeginAnimation(OpacityProperty, null); dot.Background = Ui.Br("#FFC56B");
                        status.Text = "Phenix не запустился. Откройте его из меню «Пуск»";
                    }
                    return;
                }
                if (Engine.PhoneAlreadyPaired())
                {
                    timer.Stop(); if (apk) Swap(); swap.Visibility = Visibility.Collapsed; dot.BeginAnimation(OpacityProperty, null); dot.Opacity = 1;
                    status.Text = "Телефон подключён"; status.Foreground = Ui.Green; status.FontWeight = FontWeights.Bold;
                    done.Visibility = Visibility.Visible; Ui.Appear(done);
                }
            };
            timer.Start();
            Closed += (_, __) => timer.Stop();
        }

        static BitmapImage Qr(string text)
        {
            using var gen = new QRCodeGenerator();
            using var data = gen.CreateQrCode(text, QRCodeGenerator.ECCLevel.M);
            var png = new PngByteQRCode(data).GetGraphic(8, new byte[] { 11, 26, 19, 255 }, new byte[] { 255, 255, 255, 255 }, false);
            var bmp = new BitmapImage();
            using var ms = new MemoryStream(png);
            bmp.BeginInit(); bmp.CacheOption = BitmapCacheOption.OnLoad; bmp.StreamSource = ms; bmp.EndInit(); bmp.Freeze();
            return bmp;
        }

        // ---------- файлы заняты другими программами ----------
        void ShowLocked(LockedException le)
        {
            var who = Locks.Holders(le.Files);
            var names = who.Select(w => w.name).Distinct().ToList();
            var s = new StackPanel();
            s.Children.Add(Ui.Title("Файлы Phenix заняты"));
            if (names.Count > 0)
            {
                s.Children.Add(Ui.T("Их сейчас использует:", 13, Ui.Sub, null, 8));
                var box = new StackPanel();
                foreach (var n in names) box.Children.Add(Ui.T("•  " + n, 14, Ui.Text, FontWeights.SemiBold, 4));
                s.Children.Add(new Border { Background = Ui.Br("#10241A"), CornerRadius = new CornerRadius(10), Padding = new Thickness(12, 8, 12, 12), Margin = new Thickness(0, 10, 0, 0), Child = box });
                s.Children.Add(Ui.T("Phenix может закрыть эти программы и продолжить установку. Сохраните в них то, что не сохранено.", 13, Ui.Sub, null, 12));
                Show(s,
                    Ui.Button(names.Count == 1 ? "Закрыть её и продолжить" : "Закрыть их и продолжить", async () =>
                    {
                        busy = true; Show(new StackPanel { Children = { Ui.Title("Закрываю программы…"), Ui.T(string.Join(", ", names), 13, Ui.Sub, null, 8) } });
                        await Task.Run(() => Locks.Close(who.Select(w => w.pid)));
                        await Task.Delay(500);
                        StartInstall();
                    }),
                    Ui.Link("Продолжить, не закрывая", () => { engine.MoveLocked = true; StartInstall(); }),
                    Ui.Link("Отмена", Close));
            }
            else
            {
                // программа не нашлась (служба или уже закрылась): занятые файлы кладём рядом, они подхватятся после перезапуска
                s.Children.Add(Ui.T("Файлы держит служба Windows или программа, которую нельзя закрыть. Phenix положит новые файлы рядом — они заработают после перезапуска компьютера.", 13, Ui.Sub, null, 8));
                Show(s, Ui.Button("Продолжить установку", () => { engine.MoveLocked = true; StartInstall(); }), Ui.Link("Отмена", Close));
            }
        }

        // ---------- ошибки ----------
        void ShowError(string title, string details)
        {
            var s = new StackPanel();
            s.Children.Add(Ui.Title(title));
            s.Children.Add(Ui.T("Закройте другие программы и запустите установку ещё раз. Если не поможет — пришлите этот текст:", 13, Ui.Sub, null, 8));
            s.Children.Add(new Border { Background = Ui.Br("#10241A"), CornerRadius = new CornerRadius(10), Padding = new Thickness(12), Margin = new Thickness(0, 14, 0, 0), Child = Ui.T(details, 12, Ui.Red) });
            Show(s, Ui.Button("Попробовать снова", StartInstall), Ui.Link("Закрыть", Close));
        }

        // ---------- удаление ----------
        void ShowUninstall()
        {
            var vessel = new Vessel(64); vessel.SetLevel(1, 0);
            var s = new StackPanel();
            s.Children.Add(vessel);
            s.Children.Add(Ui.Title("Удалить Phenix?", 22));
            s.Children.Add(Ui.T("Удалятся программа, Phenix Camera, автозапуск, значки и запись в «Программах и компонентах».", 13, Ui.Sub, null, 10));
            bool data = true;
            var list = new StackPanel { Margin = new Thickness(0, 14, 0, 0) };
            list.Children.Add(Option("Удалить и мои данные", "Подключённые телефоны, настройки, звуки саундпада. Без этого при новой установке всё вернётся как было", () => data, v => data = v));
            s.Children.Add(list);
            s.Children.Add(Ui.T("Драйвер микрофона VB-CABLE — отдельная программа: она останется, её можно удалить в «Программах и компонентах».", 12, Ui.Faint, null, 12));
            Show(s, Ui.Button("Удалить", () => ConfirmUninstall(data), danger: true), Ui.Link("Отмена", Close));
        }

        void ConfirmUninstall(bool data)
        {
            var s = new StackPanel();
            s.Children.Add(Ui.Title("Точно удалить?", 22));
            s.Children.Add(Ui.T("Phenix полностью исчезнет с компьютера" + (data ? ", вместе с подключёнными телефонами и настройками" : "") + ". Отменить это нельзя.", 13, Ui.Sub, null, 10));
            Show(s, Ui.Button("Да, удалить", async () =>
            {
                busy = true;
                var v = new Vessel(64); v.SetLevel(1, 0);
                var p = new StackPanel(); p.Children.Add(v); p.Children.Add(Ui.Title("Удаляю…", 22));
                Show(p);
                var start = DateTime.Now;
                frame = (_, __) => v.SetLevel(Math.Max(0, 1 - (DateTime.Now - start).TotalMilliseconds / 1600), (DateTime.Now - start).TotalMilliseconds / 260);
                CompositionTarget.Rendering += frame;
                var work = Task.Run(() => Engine.Uninstall(data));
                await Task.WhenAll(work, Task.Delay(1600));
                busy = false;
                var d = new StackPanel(); d.Children.Add(Ui.Title("Phenix удалён"));
                d.Children.Add(Ui.T(work.Result ? "Некоторые файлы были заняты другими программами (например, камеру держал Discord или браузер) — они удалятся при перезагрузке компьютера."
                                                : "С компьютера удалено всё. Спасибо, что пользовались.", 13, Ui.Sub, null, 8));
                Show(d, Ui.Button("Закрыть", Close));
            }, danger: true), Ui.Link("Нет, оставить", ShowUninstall));
        }
    }
}
