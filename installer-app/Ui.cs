using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using SPath = System.Windows.Shapes.Path;

namespace PhenixSetup
{
    /// <summary>Цвета, шрифт и общие элементы оформления установщика.</summary>
    static class Ui
    {
        public static readonly Brush Bg = Br("#0B1A13");
        public static readonly Brush Line = Br("#12FFFFFF");
        public static readonly Brush Text = Br("#EAF3ED");
        public static readonly Brush Sub = Br("#93A99B");
        public static readonly Brush Faint = Br("#93A99B");
        public static readonly Brush Green = Br("#2BD96B");
        public static readonly Brush GreenHover = Br("#3BE57A");
        public static readonly Brush Ink = Br("#06170D");
        public static readonly Brush Red = Br("#FF6B6B");
        public static readonly Brush Box = Br("#3C5A49");
        public static readonly FontFamily Font = new FontFamily("Segoe UI Variable Display, Segoe UI");

        public static readonly Geometry Flame = Freeze(Geometry.Parse(
            "F0 M54,20 C66,34 78,45 78,61 C78,75 67,86 54,86 C41,86 30,75 30,61 C30,51 36,44 41,37 C42,46 46,51 51,52 C48,41 49,30 54,20 Z " +
            "M54,57 C61,63 63,68 63,72 C63,78 59,82 54,82 C49,82 45,78 45,72 C45,68 47,63 54,57 Z"));
        public static readonly Geometry Tick = Freeze(Geometry.Parse("M2.5,6.2 L5,8.6 L9.6,3.6"));

        public static SolidColorBrush Br(string hex)
        {
            var b = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex)); b.Freeze(); return b;
        }
        static Geometry Freeze(Geometry g) { g.Freeze(); return g; }

        public static TextBlock T(string text, double size, Brush color, FontWeight? weight = null, double top = 0)
            => new TextBlock
            {
                Text = text, FontSize = size, Foreground = color, FontFamily = Font, TextWrapping = TextWrapping.Wrap,
                FontWeight = weight ?? FontWeights.Normal, Margin = new Thickness(0, top, 0, 0), LineHeight = size * 1.45
            };

        public static TextBlock Title(string text, double top = 0)
        {
            var t = T(text, 24, Text, FontWeights.ExtraBold, top); t.LineHeight = 28; return t;
        }

        /// <summary>Рамка вокруг того, что выбрано клавишей Tab: стандартная чёрная на тёмном фоне не видна.</summary>
        static readonly Style FocusRing = MakeFocusRing();
        static Style MakeFocusRing()
        {
            var r = new FrameworkElementFactory(typeof(System.Windows.Shapes.Rectangle));
            r.SetValue(System.Windows.Shapes.Shape.StrokeProperty, Text); r.SetValue(System.Windows.Shapes.Shape.StrokeThicknessProperty, 2.0);
            r.SetValue(System.Windows.Shapes.Rectangle.RadiusXProperty, 10.0); r.SetValue(System.Windows.Shapes.Rectangle.RadiusYProperty, 10.0);
            r.SetValue(FrameworkElement.MarginProperty, new Thickness(-3));
            var s = new Style(); s.Setters.Add(new Setter(Control.TemplateProperty, new ControlTemplate { VisualTree = r })); return s;
        }

        /// <summary>Нажатие и мышью, и клавишами Enter или пробел.</summary>
        public static void Keys(FrameworkElement el, Action click)
        {
            el.Focusable = true; el.FocusVisualStyle = FocusRing;
            el.KeyDown += (s, e) => { if (e.Key == Key.Enter || e.Key == Key.Space) { e.Handled = true; click(); } };
        }

        /// <summary>Главная кнопка (зелёная) или опасная (красная).</summary>
        public static Border Button(string text, Action click, bool danger = false)
        {
            var normal = danger ? Br("#FF5A5F") : Green;
            var hover = danger ? Br("#FF7479") : GreenHover;
            var b = new Border
            {
                Height = 48, CornerRadius = new CornerRadius(10), Background = normal, Cursor = Cursors.Hand, Focusable = true,
                Child = new TextBlock
                {
                    Text = text, FontFamily = Font, FontSize = 15, FontWeight = FontWeights.Bold, Foreground = Ink,
                    HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center
                },
                RenderTransformOrigin = new Point(.5, .5), RenderTransform = new ScaleTransform(1, 1)
            };
            b.MouseEnter += (s, e) => b.Background = hover;
            b.MouseLeave += (s, e) => { b.Background = normal; Scale(b, 1); };
            b.MouseLeftButtonDown += (s, e) => Scale(b, .98);
            b.MouseLeftButtonUp += (s, e) => { Scale(b, 1); click(); };
            Keys(b, click);
            return b;
        }

        /// <summary>Второстепенное действие — подчёркнутый текст.</summary>
        public static TextBlock Link(string text, Action click)
        {
            var t = new TextBlock
            {
                Text = text, FontFamily = Font, FontSize = 13, FontWeight = FontWeights.SemiBold, Foreground = Br("#B9D3C1"),
                TextDecorations = TextDecorations.Underline, Cursor = Cursors.Hand, HorizontalAlignment = HorizontalAlignment.Center,
                Padding = new Thickness(12, 12, 12, 10), Background = Brushes.Transparent
            };
            t.MouseLeftButtonUp += (s, e) => click(); Keys(t, click);
            return t;
        }

        static void Scale(UIElement el, double to)
        {
            var st = (ScaleTransform)el.RenderTransform;
            var a = new DoubleAnimation(to, TimeSpan.FromMilliseconds(120));
            st.BeginAnimation(ScaleTransform.ScaleXProperty, a); st.BeginAnimation(ScaleTransform.ScaleYProperty, a);
        }

        /// <summary>Галочка в кружке/квадрате.</summary>
        public static Viewbox TickIcon(Brush stroke, double size) => new Viewbox
        {
            Width = size, Height = size,
            Child = new Canvas
            {
                Width = 12, Height = 12,
                Children = { new SPath { Data = Tick, Stroke = stroke, StrokeThickness = 2, StrokeStartLineCap = PenLineCap.Round, StrokeEndLineCap = PenLineCap.Round, StrokeLineJoin = PenLineJoin.Round } }
            }
        };

        /// <summary>Плавное появление страницы: снизу вверх с проявлением.</summary>
        public static void Appear(FrameworkElement el, double delayMs = 0)
        {
            el.Opacity = 0;
            var tt = new TranslateTransform(0, 10); el.RenderTransform = tt;
            var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
            var begin = TimeSpan.FromMilliseconds(delayMs);
            el.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(1, TimeSpan.FromMilliseconds(450)) { BeginTime = begin, EasingFunction = ease });
            tt.BeginAnimation(TranslateTransform.YProperty, new DoubleAnimation(0, TimeSpan.FromMilliseconds(450)) { BeginTime = begin, EasingFunction = ease });
        }
    }

    /// <summary>Логотип-пламя, которое наполняется зелёным снизу вверх (с волной).</summary>
    class Vessel : Viewbox
    {
        readonly SPath liquid;
        public Vessel(double size)
        {
            Width = size; Height = size * 78 / 72; HorizontalAlignment = HorizontalAlignment.Left;
            var inner = new Canvas { RenderTransform = new TranslateTransform(-18, -14) };
            inner.Children.Add(new SPath { Data = Ui.Flame, Fill = Ui.Br("#13291D"), Stroke = Ui.Br("#592BD96B"), StrokeThickness = 1 });
            liquid = new SPath { Fill = Ui.Green, Clip = Ui.Flame };
            inner.Children.Add(liquid);
            Child = new Canvas { Width = 72, Height = 78, Children = { inner } };
            SetLevel(0, 0);
        }

        public void SetLevel(double level, double phase)
        {
            level = Math.Max(0, Math.Min(1, level));
            double y = 86 - 66 * level, amp = level > 0 && level < 1 ? 2.2 : 0;
            var g = new StreamGeometry();
            using (var c = g.Open())
            {
                c.BeginFigure(new Point(18, y), true, true);
                for (double x = 18; x <= 90; x += 3) c.LineTo(new Point(x, y + Math.Sin(x / 7 + phase) * amp), false, false);
                c.LineTo(new Point(90, 92), false, false);
                c.LineTo(new Point(18, 92), false, false);
            }
            g.Freeze();
            liquid.Data = g;
        }
    }
}
