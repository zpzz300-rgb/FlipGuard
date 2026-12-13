// «👑 الفروع» window: a dark, modern dashboard drawn by hand (GDI+), Fluent icons, filters,
// search and sorting; every button of every branch visible at once. Data comes from OwnerCloud.
// C# 5 (csc of .NET Framework 4): no string interpolation, no ?. operator.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Text;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace ShabhControl
{
    /// <summary>Colours, fonts and icon glyphs of the owner window.</summary>
    public static class UiKit
    {
        public static readonly Color Bg = Color.FromArgb(11, 17, 32);
        public static readonly Color Surface = Color.FromArgb(21, 30, 48);
        public static readonly Color Surface2 = Color.FromArgb(30, 41, 63);
        public static readonly Color Line = Color.FromArgb(44, 57, 82);
        public static readonly Color Text = Color.FromArgb(232, 237, 245);
        public static readonly Color Muted = Color.FromArgb(142, 156, 180);
        public static readonly Color Accent = Color.FromArgb(59, 130, 246);
        public static readonly Color Green = Color.FromArgb(34, 197, 94);
        public static readonly Color Amber = Color.FromArgb(245, 158, 11);
        public static readonly Color Red = Color.FromArgb(239, 68, 68);
        public static readonly Color Cyan = Color.FromArgb(6, 182, 212);

        public static readonly string IconFamily = PickIconFont();
        public static Font F(float size, FontStyle st) { return new Font("Segoe UI", size, st); }
        public static Font Semi(float size) { return new Font("Segoe UI Semibold", size); }
        public static Font Icon(float size) { return new Font(IconFamily, size); }

        // Segoe Fluent Icons / MDL2 code points.
        public const string IcCamera = "", IcVideo = "", IcPlay = "", IcPause = "",
            IcRefresh = "", IcInfo = "", IcWarn = "", IcMute = "", IcShop = "",
            IcLock = "", IcCal = "", IcHistory = "", IcLive = "", IcSearch = "",
            IcKey = "", IcPower = "", IcGrid = "", IcDrive = "", IcEye = "",
            IcClock = "", IcBolt = "", IcCheck = "", IcCancel = "", IcHour = "";

        private static string PickIconFont()
        {
            using (InstalledFontCollection fc = new InstalledFontCollection())
            {
                foreach (FontFamily f in fc.Families) if (f.Name == "Segoe Fluent Icons") return f.Name;
            }
            return "Segoe MDL2 Assets";
        }

        public static GraphicsPath Round(RectangleF r, float rad)
        {
            GraphicsPath p = new GraphicsPath();
            float d = rad * 2;
            if (d > r.Height) d = r.Height;
            if (d > r.Width) d = r.Width;
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }

        public static void FillRound(Graphics g, Color c, RectangleF r, float rad)
        {
            using (GraphicsPath p = Round(r, rad)) using (SolidBrush b = new SolidBrush(c)) g.FillPath(b, p);
        }

        public static void StrokeRound(Graphics g, Color c, RectangleF r, float rad, float w)
        {
            using (GraphicsPath p = Round(r, rad)) using (Pen pen = new Pen(c, w)) g.DrawPath(pen, p);
        }

        public static Color Mix(Color a, Color b, float t)
        {
            return Color.FromArgb(
                (int)(a.R + (b.R - a.R) * t), (int)(a.G + (b.G - a.G) * t), (int)(a.B + (b.B - a.B) * t));
        }

        /// <summary>Right-aligned Arabic text inside [r].</summary>
        public static void Rtl(Graphics g, string s, Font f, Color c, Rectangle r)
        {
            TextRenderer.DrawText(g, s, f, r, c,
                TextFormatFlags.Right | TextFormatFlags.RightToLeft | TextFormatFlags.VerticalCenter |
                TextFormatFlags.EndEllipsis | TextFormatFlags.SingleLine | TextFormatFlags.NoPadding);
        }

        public static void Center(Graphics g, string s, Font f, Color c, Rectangle r)
        {
            TextRenderer.DrawText(g, s, f, r, c,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.RightToLeft |
                TextFormatFlags.SingleLine | TextFormatFlags.NoPadding);
        }

        public static int W(Graphics g, string s, Font f)
        {
            return TextRenderer.MeasureText(g, s, f, new Size(2000, 100), TextFormatFlags.NoPadding | TextFormatFlags.SingleLine).Width;
        }

        public static void Smooth(Graphics g)
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
        }
    }

    /// <summary>Flat rounded button: Fluent icon + Arabic label, hover/press states, optional "selected" chip look.</summary>
    public class FlatBtn : Control
    {
        public string Glyph = "";
        public Color Fill = UiKit.Surface2;
        public Color Fore = UiKit.Text;
        public Color Border = Color.Empty;
        public bool Selected;
        public string Badge = "";
        public float Radius = 9;
        private bool _hover, _down;
        private static readonly Font IconFont = UiKit.Icon(12f);
        private static readonly Font LabelFont = UiKit.Semi(10f);

        public FlatBtn()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint |
                     ControlStyles.ResizeRedraw | ControlStyles.SupportsTransparentBackColor, true);
            Cursor = Cursors.Hand;
            Size = new Size(130, 38);
        }

        public void PerformClick() { if (Enabled) OnClick(EventArgs.Empty); }

        protected override void OnMouseEnter(EventArgs e) { _hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { _hover = false; _down = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnMouseDown(MouseEventArgs e) { _down = true; Invalidate(); base.OnMouseDown(e); }
        protected override void OnMouseUp(MouseEventArgs e) { _down = false; Invalidate(); base.OnMouseUp(e); }
        protected override void OnTextChanged(EventArgs e) { Invalidate(); base.OnTextChanged(e); }
        protected override void OnEnabledChanged(EventArgs e) { Invalidate(); base.OnEnabledChanged(e); }

        protected override void OnPaint(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            UiKit.Smooth(g);
            Color fill = Selected ? UiKit.Accent : Fill;
            if (!Enabled) fill = UiKit.Mix(fill, UiKit.Surface, 0.6f);
            else if (_down) fill = UiKit.Mix(fill, Color.Black, 0.18f);
            else if (_hover) fill = UiKit.Mix(fill, Color.White, 0.12f);
            RectangleF r = new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
            UiKit.FillRound(g, fill, r, Radius);
            if (Border != Color.Empty && !Selected) UiKit.StrokeRound(g, _hover ? UiKit.Mix(Border, Color.White, 0.25f) : Border, r, Radius, 1.2f);

            Color fg = Enabled ? Fore : UiKit.Muted;
            string label = Text + (Badge.Length > 0 ? "  " + Badge : "");
            int gw = Glyph.Length > 0 ? UiKit.W(g, Glyph, IconFont) : 0;
            int tw = UiKit.W(g, label, LabelFont);
            int gap = gw > 0 && tw > 0 ? 8 : 0;
            int total = gw + gap + tw;
            int right = (Width + total) / 2;
            if (gw > 0)
                TextRenderer.DrawText(g, Glyph, IconFont, new Rectangle(right - gw, 0, gw, Height), fg,
                    TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
            if (tw > 0)
                TextRenderer.DrawText(g, label, LabelFont, new Rectangle(right - gw - gap - tw - 2, 0, tw + 4, Height), fg,
                    TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.RightToLeft | TextFormatFlags.NoPadding);
        }
    }

    /// <summary>Scrolling card area without flicker.</summary>
    public class SmoothFlow : FlowLayoutPanel
    {
        public SmoothFlow()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer, true);
            DoubleBuffered = true;
        }
    }

    /// <summary>One branch: painted header, health pill, four metric tiles, activity, last order, 12 buttons.</summary>
    public class BranchCard : Control
    {
        public const int CardW = 468, CardH = 494;
        public Branch B;
        public Color State = UiKit.Green;
        public string StateText = "";
        public List<string> Notes = new List<string>();
        private readonly List<FlatBtn> _btns = new List<FlatBtn>();

        private static readonly Font NameFont = UiKit.F(17f, FontStyle.Bold);
        private static readonly Font PillFont = UiKit.Semi(9.5f);
        private static readonly Font SmallFont = UiKit.F(9f, FontStyle.Regular);
        private static readonly Font BodyFont = UiKit.F(10f, FontStyle.Regular);
        private static readonly Font TileLabel = UiKit.F(8.5f, FontStyle.Regular);
        private static readonly Font TileValue = UiKit.F(13f, FontStyle.Bold);
        private static readonly Font IconSmall = UiKit.Icon(11f);

        public BranchCard()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint |
                     ControlStyles.ResizeRedraw, true);
            Size = new Size(CardW, CardH);
            Margin = new Padding(10);
            BackColor = UiKit.Bg;
        }

        /// <summary>Adds a button in grid slot [i] (3 columns, from the right).</summary>
        public FlatBtn AddBtn(int i, string glyph, string text, Color fill, Color fore, Color border, EventHandler click)
        {
            const int pad = 18, gap = 8, h = 40, top = 290;
            int w = (CardW - pad * 2 - gap * 2) / 3;
            int col = i % 3, row = i / 3;
            FlatBtn b = new FlatBtn();
            b.Glyph = glyph;
            b.Text = text;
            b.Fill = fill;
            b.Fore = fore;
            b.Border = border;
            b.BackColor = UiKit.Surface;
            b.Size = new Size(w, h);
            b.Location = new Point(CardW - pad - w - col * (w + gap), top + row * (h + gap));
            b.Click += click;
            Controls.Add(b);
            _btns.Add(b);
            return b;
        }

        private static string Ago(DateTime t) { return OwnerForm.Ago(t); }

        protected override void OnPaint(PaintEventArgs e)
        {
            Graphics g = e.Graphics;
            UiKit.Smooth(g);
            g.Clear(UiKit.Bg);
            RectangleF card = new RectangleF(0.5f, 0.5f, Width - 1.5f, Height - 1.5f);
            UiKit.FillRound(g, UiKit.Surface, card, 16);
            UiKit.StrokeRound(g, UiKit.Line, card, 16, 1f);
            // Status strip along the top edge.
            using (GraphicsPath clip = UiKit.Round(card, 16))
            {
                g.SetClip(clip);
                using (SolidBrush sb = new SolidBrush(State)) g.FillRectangle(sb, 0, 0, Width, 5);
                g.ResetClip();
            }
            if (B == null) return;
            int pad = 18, right = Width - pad;

            // Name + live dot.
            int nameW = UiKit.W(g, B.Place, NameFont);
            using (SolidBrush sb = new SolidBrush(State)) g.FillEllipse(sb, right - 12, 30, 12, 12);
            using (SolidBrush sb = new SolidBrush(Color.FromArgb(60, State))) g.FillEllipse(sb, right - 16, 26, 20, 20);
            UiKit.Rtl(g, B.Place, NameFont, UiKit.Text, new Rectangle(right - 24 - nameW - 4, 18, nameW + 6, 36));

            // Health pill on the left.
            int pw = UiKit.W(g, StateText, PillFont) + 24;
            RectangleF pill = new RectangleF(pad, 22, pw, 28);
            UiKit.FillRound(g, Color.FromArgb(40, State), pill, 14);
            UiKit.StrokeRound(g, Color.FromArgb(120, State), pill, 14, 1f);
            UiKit.Center(g, StateText, PillFont, UiKit.Mix(State, Color.White, 0.35f), Rectangle.Round(pill));

            // Device line.
            List<string> dev = new List<string>();
            if (B.Model.Length > 0) dev.Add(B.Model);
            if (B.Version.Length > 0) dev.Add("نسخة " + B.Version);
            if (B.Updated != DateTime.MinValue) dev.Add("آخر نبضة من " + Ago(B.Updated));
            UiKit.Rtl(g, string.Join("  •  ", dev.ToArray()), SmallFont, UiKit.Muted, new Rectangle(pad, 58, Width - pad * 2, 20));

            // Notes (what needs attention), in the state colour.
            string notes = Notes.Count > 0 ? string.Join("  •  ", Notes.ToArray()) : "كل حاجة تمام";
            UiKit.Rtl(g, notes, BodyFont, Notes.Count > 0 ? UiKit.Mix(State, Color.White, 0.3f) : UiKit.Muted, new Rectangle(pad, 82, Width - pad * 2, 22));

            // Metric tiles.
            int tGap = 8, tTop = 114, tH = 74;
            int tW = (Width - pad * 2 - tGap * 3) / 4;
            string bat = B.Battery >= 0 ? B.Battery + "%" : "—";
            string temp = double.IsNaN(B.Temp) ? "—" : B.Temp.ToString("0.0") + "°";
            string disk = B.FreeMb < 0 ? "—" : B.FreeMb >= 100 * 1024 ? (B.FreeMb / 1024) + " GB" : (B.FreeMb / 1024.0).ToString("0.0") + " GB";
            string rec = !B.RecordingKnown ? "—" : (B.Recording ? "بيسجّل" : "متوقف");
            Color batC = B.Battery < 0 ? UiKit.Text : B.Battery <= 15 ? UiKit.Red : B.Battery <= 35 ? UiKit.Amber : UiKit.Green;
            Color tempC = double.IsNaN(B.Temp) ? UiKit.Text : B.Temp >= 45 ? UiKit.Red : B.Temp >= 42 ? UiKit.Amber : UiKit.Text;
            Color diskC = B.FreeMb >= 0 && B.FreeMb < 5 * 1024 ? UiKit.Amber : UiKit.Text;
            Color recC = !B.RecordingKnown ? UiKit.Text : B.Recording ? UiKit.Red : UiKit.Muted;
            Tile(g, new Rectangle(right - tW, tTop, tW, tH), "البطارية" + (B.Charging ? "  ⚡" : ""), bat, batC, B.Battery);
            Tile(g, new Rectangle(right - tW * 2 - tGap, tTop, tW, tH), "الحرارة", temp, tempC, -1);
            Tile(g, new Rectangle(right - tW * 3 - tGap * 2, tTop, tW, tH), "المساحة", disk, diskC, -1);
            Tile(g, new Rectangle(right - tW * 4 - tGap * 3, tTop, tW, tH), "التسجيل", rec, recC, -1);
            if (B.RecordingKnown && B.Recording)
            {
                Rectangle rt = new Rectangle(right - tW * 4 - tGap * 3, tTop, tW, tH);
                using (SolidBrush sb = new SolidBrush(UiKit.Red)) g.FillEllipse(sb, rt.X + 10, rt.Y + 12, 9, 9);
            }

            // Activity.
            int y = tTop + tH + 12;
            string act = B.Activity.Length > 0 ? B.Activity + (B.ActivityAt != DateTime.MinValue ? "  (من " + Ago(B.ActivityAt) + ")" : "") : "مفيش نشاط متسجل";
            TextRenderer.DrawText(g, UiKit.IcEye, IconSmall, new Rectangle(right - 18, y, 18, 24), UiKit.Muted,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
            UiKit.Rtl(g, "اللي شايفه: " + act, BodyFont, UiKit.Text, new Rectangle(pad, y, Width - pad * 2 - 26, 24));

            // Last order box.
            y += 32;
            Rectangle box = new Rectangle(pad, y, Width - pad * 2, 40);
            UiKit.FillRound(g, UiKit.Surface2, box, 10);
            string glyph = UiKit.IcHistory;
            Color oc = UiKit.Muted;
            string os = "مفيش أوامر لسه";
            if (B.LastCmd.Length > 0)
            {
                string st;
                string state = B.LastState;
                bool stale = (state == "pending" || state == "running") && (DateTime.Now - B.LastCmdAt).TotalSeconds > 130;
                if (state == "done") { st = B.LastResult; oc = UiKit.Green; glyph = UiKit.IcCheck; }
                else if (state == "failed") { st = B.LastResult; oc = UiKit.Red; glyph = UiKit.IcCancel; }
                else if (state == "expired" || stale) { st = "الفرع ما ردّش"; oc = UiKit.Amber; glyph = UiKit.IcHour; }
                else if (state == "running") { st = "بيتنفّذ دلوقتي..."; oc = UiKit.Accent; glyph = UiKit.IcRefresh; }
                else { st = "مستني الفرع يستلم..."; oc = UiKit.Accent; glyph = UiKit.IcHour; }
                os = "آخر أمر: " + B.LastCmd + " — " + st + "  (" + B.LastCmdAt.ToString("HH:mm") + ")";
            }
            TextRenderer.DrawText(g, glyph, IconSmall, new Rectangle(box.Right - 32, box.Y, 24, box.Height), oc,
                TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
            UiKit.Rtl(g, os, BodyFont, UiKit.Text, new Rectangle(box.X + 10, box.Y, box.Width - 46, box.Height));
        }

        private static void Tile(Graphics g, Rectangle r, string label, string value, Color vc, int percent)
        {
            UiKit.FillRound(g, UiKit.Surface2, r, 10);
            UiKit.Rtl(g, label, TileLabel, UiKit.Muted, new Rectangle(r.X + 6, r.Y + 8, r.Width - 16, 18));
            UiKit.Rtl(g, value, TileValue, vc, new Rectangle(r.X + 6, r.Y + 28, r.Width - 16, 28));
            if (percent >= 0)
            {
                Rectangle bar = new Rectangle(r.X + 10, r.Bottom - 12, r.Width - 20, 5);
                UiKit.FillRound(g, UiKit.Line, bar, 2.5f);
                int w = Math.Max(5, bar.Width * Math.Min(100, percent) / 100);
                UiKit.FillRound(g, vc, new Rectangle(bar.Right - w, bar.Y, w, bar.Height), 2.5f);
            }
        }
    }

    public class OwnerForm : Form
    {
        private readonly Action<string, string> _notify;
        private Panel _loginPanel, _homePanel, _header, _footer;
        private SmoothFlow _cards;
        private Label _status, _countdown, _subtitle, _empty;
        private TextBox _email, _pass, _search;
        private FlatBtn _sort; private int _sortMode; private static readonly string[] SortNames = { "ترتيب: المشاكل الأول", "ترتيب: بالاسم", "ترتيب: آخر نشاط" };
        private readonly List<FlatBtn> _chips = new List<FlatBtn>();
        private FlatBtn _btnRefresh, _btnAll, _btnLock, _btnOut;
        private int _filter; // 0 all, 1 ok, 2 attention, 3 silent
        private System.Windows.Forms.Timer _timer, _fast, _tick;
        private DateTime _fastUntil = DateTime.MinValue, _nextAt = DateTime.MinValue, _lastAt = DateTime.MinValue;
        private List<Branch> _branches = new List<Branch>();
        private readonly Dictionary<string, BranchCard> _cardById = new Dictionary<string, BranchCard>();
        private readonly Dictionary<string, string> _alerted = new Dictionary<string, string>();
        private bool _loading;
        public bool ReallyClose;

        public OwnerForm(Action<string, string> notify)
        {
            _notify = notify;
            Text = "الفروع — وضع المالك · الشبح كنترول";
            Font = UiKit.F(10f, FontStyle.Regular);
            BackColor = UiKit.Bg;
            ForeColor = UiKit.Text;
            Size = new Size(1520, 960);
            MinimumSize = new Size(760, 600);
            StartPosition = FormStartPosition.CenterScreen;
            KeyPreview = true;
            DoubleBuffered = true;
            BuildLogin();
            BuildHome();
            _timer = new System.Windows.Forms.Timer();
            _timer.Interval = 20000;
            _timer.Tick += delegate { Reload(); };
            _fast = new System.Windows.Forms.Timer();
            _fast.Interval = 4000;
            _fast.Tick += delegate { if (DateTime.Now < _fastUntil) Reload(); else _fast.Stop(); };
            _tick = new System.Windows.Forms.Timer();
            _tick.Interval = 1000;
            _tick.Tick += delegate { UpdateCountdown(); };
            _tick.Start();
            KeyDown += delegate (object s, KeyEventArgs e) { if (e.KeyCode == Keys.F5) Reload(); };
            ShowRightPanel();
            _timer.Start();
            FormClosing += delegate (object s, FormClosingEventArgs e)
            {
                // Keep watching in the background (tray alerts) unless the whole program exits.
                if (!ReallyClose && e.CloseReason == CloseReason.UserClosing) { e.Cancel = true; Hide(); }
            };
        }

        private void ShowRightPanel()
        {
            bool inn = OwnerCloud.SignedIn;
            _loginPanel.Visible = !inn;
            _homePanel.Visible = inn;
            if (inn)
            {
                _subtitle.Text = OwnerCloud.Email.Length > 0 ? "حساب المالك: " + OwnerCloud.Email : "حساب المالك";
                Reload();
            }
        }

        // ───────────── login ─────────────

        private void BuildLogin()
        {
            _loginPanel = new Panel();
            _loginPanel.Dock = DockStyle.Fill;
            _loginPanel.BackColor = UiKit.Bg;
            Panel box = new Panel();
            box.Size = new Size(480, 400);
            box.BackColor = UiKit.Surface;
            box.Paint += delegate (object s, PaintEventArgs e)
            {
                Graphics g = e.Graphics;
                UiKit.Smooth(g);
                UiKit.Rtl(g, "أهلاً بيك", UiKit.F(20f, FontStyle.Bold), UiKit.Text, new Rectangle(30, 26, 420, 40));
                UiKit.Rtl(g, "ادخل بحساب المالك (نفس اللي على الفولد)", UiKit.F(10.5f, FontStyle.Regular), UiKit.Muted, new Rectangle(30, 68, 420, 24));
                UiKit.Rtl(g, "الإيميل", UiKit.Semi(9.5f), UiKit.Muted, new Rectangle(30, 110, 420, 20));
                UiKit.Rtl(g, "الباسورد", UiKit.Semi(9.5f), UiKit.Muted, new Rectangle(30, 186, 420, 20));
            };
            _email = Input(false);
            _email.Location = new Point(30, 134);
            _pass = Input(true);
            _pass.Location = new Point(30, 210);
            FlatBtn go = new FlatBtn();
            go.Text = "دخول";
            go.Glyph = UiKit.IcPower;
            go.Fill = UiKit.Accent;
            go.BackColor = UiKit.Surface;
            go.Size = new Size(420, 46);
            go.Location = new Point(30, 270);
            Label msg = new Label();
            msg.ForeColor = UiKit.Red;
            msg.BackColor = UiKit.Surface;
            msg.Font = UiKit.F(10f, FontStyle.Regular);
            msg.RightToLeft = RightToLeft.Yes;
            msg.TextAlign = ContentAlignment.MiddleRight;
            msg.Size = new Size(420, 40);
            msg.Location = new Point(30, 326);
            go.Click += delegate
            {
                go.Enabled = false;
                msg.ForeColor = UiKit.Muted;
                msg.Text = "بيدخل...";
                string em = _email.Text, pw = _pass.Text;
                ThreadPool.QueueUserWorkItem(delegate
                {
                    string err = OwnerCloud.SignIn(em, pw);
                    BeginInvoke((Action)delegate
                    {
                        go.Enabled = true;
                        if (err != null) { msg.ForeColor = UiKit.Red; msg.Text = err; return; }
                        _pass.Text = "";
                        msg.Text = "";
                        ShowRightPanel();
                    });
                });
            };
            _pass.KeyDown += delegate (object s, KeyEventArgs e) { if (e.KeyCode == Keys.Enter) go.PerformClick(); };
            box.Controls.AddRange(new Control[] { _email, _pass, go, msg });
            _loginPanel.Controls.Add(box);
            _loginPanel.Resize += delegate { box.Location = new Point((_loginPanel.Width - box.Width) / 2, Math.Max(20, (_loginPanel.Height - box.Height) / 2 - 30)); };
            Controls.Add(_loginPanel);
        }

        private static TextBox Input(bool password)
        {
            TextBox t = new TextBox();
            t.Font = UiKit.F(13f, FontStyle.Regular);
            t.Width = 420;
            t.BorderStyle = BorderStyle.FixedSingle;
            t.BackColor = UiKit.Surface2;
            t.ForeColor = UiKit.Text;
            t.UseSystemPasswordChar = password;
            return t;
        }

        // ───────────── home ─────────────

        private FlatBtn HeadBtn(string glyph, string text, Color fill, EventHandler click)
        {
            FlatBtn b = new FlatBtn();
            b.Glyph = glyph;
            b.Text = text;
            b.Fill = fill;
            b.BackColor = UiKit.Surface;
            b.Click += click;
            using (Graphics g = CreateGraphics())
                b.Size = new Size(UiKit.W(g, text, UiKit.Semi(10f)) + 64, 40);
            _header.Controls.Add(b);
            return b;
        }

        private void BuildHome()
        {
            _homePanel = new Panel();
            _homePanel.Dock = DockStyle.Fill;
            _homePanel.BackColor = UiKit.Bg;

            _header = new Panel();
            _header.Dock = DockStyle.Top;
            _header.Height = 138;
            _header.BackColor = UiKit.Surface;
            _header.Paint += delegate (object s, PaintEventArgs e)
            {
                Graphics g = e.Graphics;
                UiKit.Smooth(g);
                int r = _header.Width - 28;
                TextRenderer.DrawText(g, UiKit.IcShop, UiKit.Icon(22f), new Rectangle(r - 40, 14, 40, 44), UiKit.Accent,
                    TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPadding);
                UiKit.Rtl(g, "الفروع", UiKit.F(20f, FontStyle.Bold), UiKit.Text, new Rectangle(r - 400, 12, 350, 34));
                using (Pen p = new Pen(UiKit.Line)) g.DrawLine(p, 0, _header.Height - 1, _header.Width, _header.Height - 1);
            };
            _subtitle = new Label();
            _subtitle.AutoSize = false;
            _subtitle.Size = new Size(420, 22);
            _subtitle.ForeColor = UiKit.Muted;
            _subtitle.BackColor = UiKit.Surface;
            _subtitle.Font = UiKit.F(9.5f, FontStyle.Regular);
            _subtitle.TextAlign = ContentAlignment.MiddleRight;
            _subtitle.RightToLeft = RightToLeft.Yes;
            _header.Controls.Add(_subtitle);

            _btnRefresh = HeadBtn(UiKit.IcRefresh, "تحديث  (F5)", UiKit.Surface2, delegate { Reload(); });
            _btnAll = HeadBtn(UiKit.IcGrid, "كل الكاميرات لايف", UiKit.Red, delegate { OpenAllLive(); });
            _btnLock = HeadBtn(UiKit.IcKey, "باسورد قفل الفروع", UiKit.Surface2, delegate { SetLockPassword(); });
            _btnOut = HeadBtn(UiKit.IcPower, "خروج من الحساب", UiKit.Surface2, delegate
            {
                if (MessageBox.Show(this, "تخرج من حساب المالك على الكمبيوتر ده؟", "خروج", MessageBoxButtons.YesNo) != DialogResult.Yes) return;
                OwnerCloud.SignOut();
                _branches.Clear();
                ShowRightPanel();
            });

            string[] chipNames = { "الكل", "تمام", "محتاج نظرة", "ساكت" };
            Color[] chipDots = { UiKit.Accent, UiKit.Green, UiKit.Amber, UiKit.Red };
            for (int i = 0; i < chipNames.Length; i++)
            {
                int idx = i;
                FlatBtn c = new FlatBtn();
                c.Text = chipNames[i];
                c.Glyph = i == 0 ? UiKit.IcGrid : "●";
                c.Fore = i == 0 ? UiKit.Text : chipDots[i];
                c.Fill = UiKit.Surface2;
                c.Border = UiKit.Line;
                c.BackColor = UiKit.Surface;
                c.Radius = 17;
                c.Size = new Size(140, 36);
                c.Selected = i == 0;
                c.Click += delegate
                {
                    _filter = idx;
                    foreach (FlatBtn x in _chips) { x.Selected = false; x.Invalidate(); }
                    _chips[idx].Selected = true;
                    _chips[idx].Invalidate();
                    ApplyView();
                };
                _chips.Add(c);
                _header.Controls.Add(c);
            }

            _search = new TextBox();
            _search.Font = UiKit.F(11f, FontStyle.Regular);
            _search.Width = 240;
            _search.BorderStyle = BorderStyle.FixedSingle;
            _search.BackColor = UiKit.Surface2;
            _search.ForeColor = UiKit.Text;
            _search.RightToLeft = RightToLeft.Yes;
            _search.TextChanged += delegate { ApplyView(); };
            _header.Controls.Add(_search);
            Label searchLbl = new Label();
            searchLbl.Text = UiKit.IcSearch;
            searchLbl.Font = UiKit.Icon(12f);
            searchLbl.ForeColor = UiKit.Muted;
            searchLbl.BackColor = UiKit.Surface;
            searchLbl.Size = new Size(26, 28);
            searchLbl.TextAlign = ContentAlignment.MiddleCenter;
            _header.Controls.Add(searchLbl);

            _sort = new FlatBtn();
            _sort.Glyph = "\uE8CB";
            _sort.Text = SortNames[0];
            _sort.Fill = UiKit.Surface2;
            _sort.Border = UiKit.Line;
            _sort.BackColor = UiKit.Surface;
            _sort.Radius = 17;
            _sort.Size = new Size(210, 36);
            _sort.Click += delegate { _sortMode = (_sortMode + 1) % 3; _sort.Text = SortNames[_sortMode]; ApplyView(); };
            _header.Controls.Add(_sort);

            _header.Resize += delegate
            {
                int r = _header.Width - 28;
                _subtitle.Location = new Point(r - 470, 48);
                // Actions on the left of row 1.
                int x = 24;
                foreach (FlatBtn b in new FlatBtn[] { _btnOut, _btnLock, _btnAll, _btnRefresh })
                {
                    b.Location = new Point(x, 18);
                    x += b.Width + 10;
                }
                // Filter chips on the right of row 2, search + sort on the left.
                int cx = r;
                foreach (FlatBtn c in _chips)
                {
                    c.Location = new Point(cx - c.Width, 88);
                    cx -= c.Width + 10;
                }
                _sort.Location = new Point(24, 88);
                _search.Location = new Point(24 + _sort.Width + 14, 92);
                searchLbl.Location = new Point(_search.Right + 4, 91);
            };

            _footer = new Panel();
            _footer.Dock = DockStyle.Bottom;
            _footer.Height = 34;
            _footer.BackColor = UiKit.Surface;
            _status = new Label();
            _status.Dock = DockStyle.Fill;
            _status.ForeColor = UiKit.Text;
            _status.Font = UiKit.F(10f, FontStyle.Regular);
            _status.TextAlign = ContentAlignment.MiddleRight;
            _status.RightToLeft = RightToLeft.Yes;
            _status.Padding = new Padding(16, 0, 16, 0);
            _countdown = new Label();
            _countdown.Dock = DockStyle.Left;
            _countdown.Width = 360;
            _countdown.ForeColor = UiKit.Muted;
            _countdown.Font = UiKit.F(9.5f, FontStyle.Regular);
            _countdown.TextAlign = ContentAlignment.MiddleLeft;
            _countdown.Padding = new Padding(16, 0, 0, 0);
            _footer.Controls.Add(_status);
            _footer.Controls.Add(_countdown);

            _cards = new SmoothFlow();
            _cards.Dock = DockStyle.Fill;
            _cards.AutoScroll = true;
            _cards.FlowDirection = FlowDirection.RightToLeft;
            _cards.WrapContents = true;
            _cards.Padding = new Padding(14);
            _cards.BackColor = UiKit.Bg;

            _empty = new Label();
            _empty.AutoSize = false;
            _empty.Size = new Size(700, 60);
            _empty.Font = UiKit.F(13f, FontStyle.Regular);
            _empty.ForeColor = UiKit.Muted;
            _empty.TextAlign = ContentAlignment.MiddleRight;
            _empty.RightToLeft = RightToLeft.Yes;

            _homePanel.Controls.Add(_cards);
            _homePanel.Controls.Add(_footer);
            _homePanel.Controls.Add(_header);
            Controls.Add(_homePanel);
        }

        private void UpdateCountdown()
        {
            if (_countdown == null || !_homePanel.Visible) return;
            if (_loading) { _countdown.Text = "بيحدّث..."; return; }
            if (_lastAt == DateTime.MinValue) { _countdown.Text = ""; return; }
            int left = Math.Max(0, (int)(_nextAt - DateTime.Now).TotalSeconds);
            _countdown.Text = "اتحدّث " + _lastAt.ToString("HH:mm:ss") + "   •   التحديث الجاي بعد " + left + " ث";
        }

        private static DateTime ParseTime(string s)
        {
            DateTimeOffset o;
            if (s != null && s.Length > 0 && DateTimeOffset.TryParse(s, out o)) return o.LocalDateTime;
            return DateTime.MinValue;
        }

        /// <summary>Fetches the branches (+ the last order of each) on a worker thread, then redraws.</summary>
        public void Reload()
        {
            if (_loading || !OwnerCloud.SignedIn) return;
            _loading = true;
            ThreadPool.QueueUserWorkItem(delegate
            {
                string err;
                List<Branch> list = new List<Branch>();
                object[] arr = OwnerCloud.GetArray("/rest/v1/nodes?select=id,place_name,device_model,node_status(*)&order=created_at.asc", out err);
                if (arr != null)
                {
                    foreach (object o in arr)
                    {
                        Dictionary<string, object> n = o as Dictionary<string, object>;
                        if (n == null) continue;
                        Branch b = new Branch();
                        b.Id = OwnerCloud.Str(n, "id");
                        b.Place = OwnerCloud.Str(n, "place_name");
                        b.Model = OwnerCloud.Str(n, "device_model");
                        Dictionary<string, object> st = null;
                        if (n.ContainsKey("node_status"))
                        {
                            st = n["node_status"] as Dictionary<string, object>;
                            object[] sa = n["node_status"] as object[];
                            if (st == null && sa != null && sa.Length > 0) st = sa[0] as Dictionary<string, object>;
                        }
                        if (st != null)
                        {
                            b.HasStatus = true;
                            int.TryParse(OwnerCloud.Str(st, "battery"), out b.Battery);
                            double t;
                            if (double.TryParse(OwnerCloud.Str(st, "temp_c"), System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out t)) b.Temp = t;
                            b.ChargingKnown = OwnerCloud.Str(st, "charging").Length > 0;
                            b.Charging = OwnerCloud.Str(st, "charging") == "True";
                            b.RecordingKnown = OwnerCloud.Str(st, "recording").Length > 0;
                            b.Recording = OwnerCloud.Str(st, "recording") == "True";
                            if (!int.TryParse(OwnerCloud.Str(st, "free_mb"), out b.FreeMb)) b.FreeMb = -1;
                            b.Activity = OwnerCloud.Str(st, "last_activity");
                            b.ActivityAt = ParseTime(OwnerCloud.Str(st, "last_activity_at"));
                            b.Updated = ParseTime(OwnerCloud.Str(st, "updated_at"));
                            b.Version = OwnerCloud.Str(st, "app_version");
                            b.Live = OwnerCloud.Str(st, "live_url");
                        }
                        list.Add(b);
                    }
                    string e2;
                    object[] cmds = OwnerCloud.GetArray("/rest/v1/node_commands?select=node_id,cmd,arg,status,result,created_at&order=id.desc&limit=60", out e2);
                    if (cmds != null)
                    {
                        foreach (Branch b in list)
                        {
                            foreach (object co in cmds)
                            {
                                Dictionary<string, object> c = co as Dictionary<string, object>;
                                if (c == null || OwnerCloud.Str(c, "node_id") != b.Id) continue;
                                b.LastCmd = CmdName(OwnerCloud.Str(c, "cmd"), OwnerCloud.Str(c, "arg"));
                                b.LastState = OwnerCloud.Str(c, "status");
                                b.LastResult = OwnerCloud.Str(c, "result");
                                b.LastCmdAt = ParseTime(OwnerCloud.Str(c, "created_at"));
                                break;
                            }
                        }
                    }
                }
                try
                {
                    BeginInvoke((Action)delegate
                    {
                        _loading = false;
                        _lastAt = DateTime.Now;
                        _nextAt = DateTime.Now.AddMilliseconds(_fast.Enabled ? _fast.Interval : _timer.Interval);
                        if (err == "login") { OwnerCloud.SignOut(); ShowRightPanel(); return; }
                        if (err != null) { Say("تعذّر التحديث: " + err, UiKit.Amber); return; }
                        _branches = list;
                        ApplyView();
                        CheckAlerts();
                    });
                }
                catch { _loading = false; }
            });
        }

        private void Say(string text, Color c)
        {
            _status.ForeColor = c;
            _status.Text = text;
        }

        public static string CmdName(string cmd, string arg)
        {
            switch (cmd)
            {
                case "snap": return "صورة";
                case "clip": return "فيديو " + (arg.Length > 0 ? arg + " ث" : "");
                case "rec_off": return "وقّف التسجيل";
                case "rec_on": return "شغّل التسجيل";
                case "siren": return "سرينة";
                case "siren_off": return "وقّف السرينة";
                case "status": return "حدّث الحالة";
                case "preset": return arg == "open" ? "فتحنا الشغل" : "قفلنا المحلات";
            }
            return cmd;
        }

        public static string Ago(DateTime t)
        {
            if (t == DateTime.MinValue) return "";
            int sec = (int)Math.Abs((DateTime.Now - t).TotalSeconds);
            if (sec < 90) return sec + " ثانية";
            int m = sec / 60;
            if (m < 90) return m + " دقيقة";
            int h = m / 60;
            if (h < 48) return h + " ساعة";
            return (h / 24) + " يوم";
        }

        /// <summary>Same rules as the phone: red = silent over 3 minutes, amber = heat/charger/space/not recording.</summary>
        private static int Health(Branch b, out string title, out List<string> notes)
        {
            notes = new List<string>();
            if (!b.HasStatus || b.Updated == DateTime.MinValue)
            {
                title = "لسه ما بعتش حالته";
                notes.Add("افتح المراقبة على الموبايل ده");
                return 3;
            }
            double age = (DateTime.Now - b.Updated).TotalSeconds;
            if (age > 180)
            {
                title = "ساكت من " + Ago(b.Updated);
                notes.Add("يا النت فاصل، يا الموبايل طفى، يا المراقبة وقفت");
                if (b.Battery >= 0 && b.Battery <= 10) notes.Add("آخر بطارية " + b.Battery + "%");
                return 3;
            }
            if (!double.IsNaN(b.Temp) && b.Temp >= 42) notes.Add("سخن " + b.Temp.ToString("0.0") + "°");
            if (b.ChargingKnown && !b.Charging) notes.Add("الشاحن مش متوصل");
            if (b.Battery >= 0 && b.Battery <= 20 && !b.Charging) notes.Add("البطارية قليلة");
            if (b.FreeMb >= 0 && b.FreeMb < 5 * 1024) notes.Add("المساحة قليلة");
            if (b.RecordingKnown && !b.Recording && b.Activity != "مستني حركة") notes.Add("مش بيسجّل دلوقتي");
            if (notes.Count > 0) { title = "محتاج نظرة"; return 2; }
            title = "شغال تمام";
            return 1;
        }

        private static Color HealthColor(int h) { return h == 1 ? UiKit.Green : h == 2 ? UiKit.Amber : UiKit.Red; }

        /// <summary>Filter + search + sort, then reuse the existing cards (no flicker, scroll kept).</summary>
        private void ApplyView()
        {
            int[] counts = new int[4];
            Dictionary<string, int> health = new Dictionary<string, int>();
            foreach (Branch b in _branches)
            {
                string t; List<string> n;
                int h = Health(b, out t, out n);
                health[b.Id] = h;
                counts[0]++;
                counts[h]++;
            }
            for (int i = 0; i < _chips.Count; i++) { _chips[i].Badge = counts[i].ToString(); _chips[i].Invalidate(); }

            string q = _search.Text.Trim();
            List<Branch> shown = new List<Branch>();
            foreach (Branch b in _branches)
            {
                if (_filter != 0 && health[b.Id] != _filter) continue;
                if (q.Length > 0 && b.Place.IndexOf(q, StringComparison.OrdinalIgnoreCase) < 0 && b.Model.IndexOf(q, StringComparison.OrdinalIgnoreCase) < 0) continue;
                shown.Add(b);
            }
            int mode = _sortMode;
            shown.Sort(delegate (Branch a, Branch c)
            {
                if (mode == 1) return string.Compare(a.Place, c.Place, StringComparison.CurrentCulture);
                if (mode == 2) return c.ActivityAt.CompareTo(a.ActivityAt);
                int d = health[c.Id].CompareTo(health[a.Id]);
                return d != 0 ? d : string.Compare(a.Place, c.Place, StringComparison.CurrentCulture);
            });

            _cards.SuspendLayout();
            HashSet<string> keep = new HashSet<string>();
            foreach (Branch b in shown) keep.Add(b.Id);
            foreach (string id in new List<string>(_cardById.Keys))
            {
                bool exists = false;
                foreach (Branch b in _branches) if (b.Id == id) exists = true;
                if (!exists) { _cardById[id].Dispose(); _cardById.Remove(id); }
            }
            _cards.Controls.Clear();
            foreach (Branch b in shown)
            {
                BranchCard card;
                if (!_cardById.TryGetValue(b.Id, out card)) { card = NewCard(); _cardById[b.Id] = card; }
                string title; List<string> notes;
                int h = Health(b, out title, out notes);
                card.B = b;
                card.State = HealthColor(h);
                card.StateText = title;
                card.Notes = notes;
                card.Invalidate();
                _cards.Controls.Add(card);
            }
            if (shown.Count == 0)
            {
                _empty.Text = _branches.Count == 0 ? "مفيش فروع لسه. ضيف فرع من موبايل المالك (الفروع ← ضيف فرع)." : "مفيش فروع بالفلتر ده.";
                _cards.Controls.Add(_empty);
            }
            _cards.ResumeLayout();
            Say(counts[0] + " فرع   •   " + counts[1] + " تمام   •   " + counts[2] + " محتاج نظرة   •   " + counts[3] + " ساكت",
                counts[3] > 0 ? UiKit.Mix(UiKit.Red, Color.White, 0.3f) : UiKit.Text);
        }

        /// <summary>A card whose buttons always act on the branch it shows now (card.B).</summary>
        private BranchCard NewCard()
        {
            BranchCard c = new BranchCard();
            Color s2 = UiKit.Surface2, txt = UiKit.Text, line = UiKit.Line;
            c.AddBtn(0, UiKit.IcLive, "لايف", UiKit.Red, Color.White, Color.Empty, delegate { OpenLive(c.B); });
            c.AddBtn(1, UiKit.IcCamera, "صورة", s2, txt, line, delegate { Send(c, "snap", ""); });
            c.AddBtn(2, UiKit.IcVideo, "فيديو 20 ث", s2, txt, line, delegate { Send(c, "clip", "20"); });
            c.AddBtn(3, UiKit.IcInfo, "حدّث الحالة", s2, txt, line, delegate { Send(c, "status", ""); });
            c.AddBtn(4, UiKit.IcPause, "وقّف التسجيل", s2, txt, line, delegate { Send(c, "rec_off", ""); });
            c.AddBtn(5, UiKit.IcPlay, "شغّل التسجيل", s2, txt, line, delegate { Send(c, "rec_on", ""); });
            c.AddBtn(6, UiKit.IcWarn, "سرينة", Color.FromArgb(70, 24, 32), Color.FromArgb(252, 165, 165), Color.FromArgb(127, 29, 29), delegate
            {
                if (MessageBox.Show(this, "السرينة هتضرب في «" + c.B.Place + "» 15 ثانية. متأكد؟", "سرينة", MessageBoxButtons.YesNo, MessageBoxIcon.Warning) == DialogResult.Yes) Send(c, "siren", "15");
            });
            c.AddBtn(7, UiKit.IcMute, "وقّف السرينة", s2, txt, line, delegate { Send(c, "siren_off", ""); });
            c.AddBtn(8, UiKit.IcCal, "الجدول", s2, txt, line, delegate { EditSchedule(c.B); });
            c.AddBtn(9, UiKit.IcShop, "فتحنا الشغل", Color.FromArgb(8, 72, 92), Color.FromArgb(165, 243, 252), Color.FromArgb(14, 116, 144), delegate { Send(c, "preset", "open"); });
            c.AddBtn(10, UiKit.IcLock, "قفلنا المحلات", Color.FromArgb(40, 36, 80), Color.FromArgb(199, 210, 254), Color.FromArgb(67, 56, 202), delegate { Send(c, "preset", "closed"); });
            c.AddBtn(11, UiKit.IcHistory, "سجل الأوامر", s2, txt, line, delegate { ShowHistory(c.B); });
            return c;
        }

        private void Send(BranchCard card, string cmd, string arg)
        {
            Branch b = card.B;
            Say("بيبعت «" + CmdName(cmd, arg) + "» لـ " + b.Place + "...", UiKit.Muted);
            ThreadPool.QueueUserWorkItem(delegate
            {
                Dictionary<string, object> a = new Dictionary<string, object>();
                a["p_node"] = b.Id;
                a["p_cmd"] = cmd;
                a["p_arg"] = arg;
                string err = OwnerCloud.Rpc("send_command", a);
                BeginInvoke((Action)delegate
                {
                    if (err != null) { Say("ما اتبعتش: " + err, UiKit.Red); return; }
                    b.LastCmd = CmdName(cmd, arg);
                    b.LastState = "pending";
                    b.LastResult = "";
                    b.LastCmdAt = DateTime.Now;
                    card.Invalidate();
                    Say("اتبعت «" + CmdName(cmd, arg) + "» لـ " + b.Place + ". النتيجة هتظهر على الكارت خلال ثواني", UiKit.Green);
                    _fastUntil = DateTime.Now.AddSeconds(60);
                    _fast.Start();
                    _nextAt = DateTime.Now.AddMilliseconds(_fast.Interval);
                });
            });
        }

        // ───────────── live ─────────────

        private void OpenLive(Branch b)
        {
            if (b == null) return;
            if (b.Live.Length == 0)
            {
                MessageBox.Show(this, "البث المباشر مقفول على «" + b.Place + "».\nعلى موبايل الفرع: الإعدادات ← المشاهدة من موبايل تاني ← شغّلها.\nبعد دقيقة الزرار هيشتغل.", "لايف");
                return;
            }
            try { Process.Start(b.Live); } catch (Exception ex) { MessageBox.Show(this, ex.Message); }
        }

        private void OpenAllLive()
        {
            JavaScriptSerializer js = new JavaScriptSerializer();
            List<Dictionary<string, object>> list = new List<Dictionary<string, object>>();
            foreach (Branch b in _branches)
            {
                int i = b.Live.IndexOf('#');
                if (i < 0) continue;
                Dictionary<string, object> d = new Dictionary<string, object>();
                d["h"] = b.Live.Substring(i + 1);
                d["n"] = b.Place;
                list.Add(d);
            }
            if (list.Count == 0)
            {
                MessageBox.Show(this, "مفيش فرع البث المباشر شغال عليه لسه.\nعلى موبايل الفرع: الإعدادات ← المشاهدة من موبايل تاني ← شغّلها.", "لايف");
                return;
            }
            string b64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(js.Serialize(list))).TrimEnd('=').Replace('+', '-').Replace('/', '_');
            try { Process.Start(OwnerCloud.LiveViewer + "multi.html#c=" + b64); } catch (Exception ex) { MessageBox.Show(this, ex.Message); }
        }

        // ───────────── dialogs ─────────────

        private static Form Dialog(string title, int w, int h)
        {
            Form f = new Form();
            f.Text = title;
            f.Font = UiKit.F(11f, FontStyle.Regular);
            f.BackColor = UiKit.Surface;
            f.ForeColor = UiKit.Text;
            f.ClientSize = new Size(w, h);
            f.StartPosition = FormStartPosition.CenterParent;
            f.FormBorderStyle = FormBorderStyle.FixedDialog;
            f.MaximizeBox = false;
            f.MinimizeBox = false;
            f.ShowInTaskbar = false;
            return f;
        }

        private static Label DLabel(string text, int x, int y, int w, Color c)
        {
            Label l = new Label();
            l.Text = text;
            l.AutoSize = false;
            l.Size = new Size(w, 26);
            l.Location = new Point(x, y);
            l.ForeColor = c;
            l.BackColor = UiKit.Surface;
            l.TextAlign = ContentAlignment.MiddleRight;
            l.RightToLeft = RightToLeft.Yes;
            return l;
        }

        private static FlatBtn DButton(string glyph, string text, Color fill, int x, int y, int w)
        {
            FlatBtn b = new FlatBtn();
            b.Glyph = glyph;
            b.Text = text;
            b.Fill = fill;
            b.BackColor = UiKit.Surface;
            b.Size = new Size(w, 42);
            b.Location = new Point(x, y);
            return b;
        }

        private void EditSchedule(Branch b)
        {
            if (b == null) return;
            Form f = Dialog("الجدول — " + b.Place, 480, 300);
            CheckBox on = new CheckBox();
            on.Text = "الجدول شغال (بيتحفظ على الفرع ويشتغل حتى لو النت فصل)";
            on.RightToLeft = RightToLeft.Yes;
            on.AutoSize = false;
            on.Size = new Size(440, 28);
            on.Location = new Point(20, 18);
            on.ForeColor = UiKit.Text;
            DateTimePicker t1 = new DateTimePicker(); t1.Format = DateTimePickerFormat.Custom; t1.CustomFormat = "HH:mm"; t1.ShowUpDown = true; t1.Width = 110; t1.Location = new Point(20, 70);
            DateTimePicker t2 = new DateTimePicker(); t2.Format = DateTimePickerFormat.Custom; t2.CustomFormat = "HH:mm"; t2.ShowUpDown = true; t2.Width = 110; t2.Location = new Point(20, 118);
            t1.Value = DateTime.Today.AddHours(10);
            t2.Value = DateTime.Today.AddHours(23);
            Label l1 = DLabel("فتحنا الشغل الساعة (الإنذار يقف):", 150, 70, 310, UiKit.Text);
            Label l2 = DLabel("قفلنا المحلات الساعة (الإنذار يشتغل):", 150, 118, 310, UiKit.Text);
            Label note = DLabel("بيجيب الجدول الحالي...", 20, 166, 440, UiKit.Muted);
            FlatBtn save = DButton(UiKit.IcCheck, "احفظ", UiKit.Accent, 20, 226, 160);
            f.Controls.AddRange(new Control[] { on, l1, t1, l2, t2, note, save });

            ThreadPool.QueueUserWorkItem(delegate
            {
                string err;
                object[] arr = OwnerCloud.GetArray("/rest/v1/node_schedules?select=plan&node_id=eq." + b.Id, out err);
                try
                {
                    f.BeginInvoke((Action)delegate
                    {
                        note.Text = err != null ? "تعذّر: " + err : "";
                        if (arr == null || arr.Length == 0) return;
                        Dictionary<string, object> row = arr[0] as Dictionary<string, object>;
                        Dictionary<string, object> plan = row == null ? null : row["plan"] as Dictionary<string, object>;
                        if (plan == null) return;
                        on.Checked = OwnerCloud.Str(plan, "on") == "True";
                        object[] items = plan.ContainsKey("items") ? plan["items"] as object[] : null;
                        if (items == null) return;
                        foreach (object io in items)
                        {
                            Dictionary<string, object> it = io as Dictionary<string, object>;
                            if (it == null) continue;
                            DateTime tv;
                            if (!DateTime.TryParseExact(OwnerCloud.Str(it, "t"), "HH:mm", System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.None, out tv)) continue;
                            if (OwnerCloud.Str(it, "p") == "open") t1.Value = DateTime.Today.Add(tv.TimeOfDay);
                            if (OwnerCloud.Str(it, "p") == "closed") t2.Value = DateTime.Today.Add(tv.TimeOfDay);
                        }
                    });
                }
                catch { }
            });

            save.Click += delegate
            {
                Dictionary<string, object> i1 = new Dictionary<string, object>(); i1["t"] = t1.Value.ToString("HH:mm"); i1["p"] = "open";
                Dictionary<string, object> i2 = new Dictionary<string, object>(); i2["t"] = t2.Value.ToString("HH:mm"); i2["p"] = "closed";
                Dictionary<string, object> plan = new Dictionary<string, object>();
                plan["on"] = on.Checked;
                plan["items"] = new object[] { i1, i2 };
                Dictionary<string, object> a = new Dictionary<string, object>();
                a["p_node"] = b.Id;
                a["p_plan"] = plan;
                save.Enabled = false;
                ThreadPool.QueueUserWorkItem(delegate
                {
                    string err = OwnerCloud.Rpc("set_schedule", a);
                    f.BeginInvoke((Action)delegate
                    {
                        save.Enabled = true;
                        if (err != null) { note.ForeColor = UiKit.Red; note.Text = err; return; }
                        f.Close();
                        Say("جدول «" + b.Place + "» اتحفظ، والفرع هيشيله عنده خلال ثواني", UiKit.Green);
                    });
                });
            };
            f.ShowDialog(this);
        }

        private void ShowHistory(Branch b)
        {
            if (b == null) return;
            Form f = Dialog("سجل الأوامر — " + b.Place, 640, 480);
            Panel list = new Panel();
            list.Location = new Point(16, 16);
            list.Size = new Size(608, 448);
            list.AutoScroll = true;
            list.BackColor = UiKit.Surface;
            Label wait = DLabel("بيجيب السجل...", 0, 0, 580, UiKit.Muted);
            list.Controls.Add(wait);
            f.Controls.Add(list);
            ThreadPool.QueueUserWorkItem(delegate
            {
                string err;
                object[] arr = OwnerCloud.GetArray("/rest/v1/node_commands?select=cmd,arg,status,result,created_at&node_id=eq." + b.Id + "&order=id.desc&limit=25", out err);
                try
                {
                    f.BeginInvoke((Action)delegate
                    {
                        list.Controls.Clear();
                        if (arr == null) { list.Controls.Add(DLabel("تعذّر: " + err, 0, 0, 580, UiKit.Red)); return; }
                        if (arr.Length == 0) { list.Controls.Add(DLabel("مفيش أوامر اتبعتت للفرع ده لسه", 0, 0, 580, UiKit.Muted)); return; }
                        int y = 0;
                        foreach (object o in arr)
                        {
                            Dictionary<string, object> c = o as Dictionary<string, object>;
                            if (c == null) continue;
                            string st = OwnerCloud.Str(c, "status");
                            DateTime at = ParseTime(OwnerCloud.Str(c, "created_at"));
                            bool stale = (st == "pending" || st == "running") && (DateTime.Now - at).TotalSeconds > 130;
                            Color col = st == "done" ? UiKit.Green : st == "failed" ? UiKit.Red : (st == "expired" || stale) ? UiKit.Amber : UiKit.Accent;
                            string res = st == "done" || st == "failed" ? OwnerCloud.Str(c, "result")
                                : (st == "expired" || stale) ? "الفرع ما ردّش" : st == "running" ? "بيتنفّذ" : "مستني الفرع";
                            Label l = DLabel(at.ToString("dd/MM HH:mm") + "   •   " + CmdName(OwnerCloud.Str(c, "cmd"), OwnerCloud.Str(c, "arg")) + "   —   " + res, 0, y, 580, col);
                            l.Height = 30;
                            list.Controls.Add(l);
                            y += 32;
                        }
                    });
                }
                catch { }
            });
            f.ShowDialog(this);
        }

        private void SetLockPassword()
        {
            Form f = Dialog("باسورد قفل الفروع", 440, 210);
            Label l = DLabel("بيه بس يتفتح موبايل الفرع المقفول (4 حروف أو أكتر):", 16, 16, 408, UiKit.Text);
            TextBox t = Input(true);
            t.Width = 408;
            t.Location = new Point(16, 56);
            FlatBtn ok = DButton(UiKit.IcCheck, "احفظ", UiKit.Accent, 16, 116, 140);
            Label m = DLabel("", 170, 124, 254, UiKit.Red);
            f.Controls.AddRange(new Control[] { l, t, ok, m });
            ok.Click += delegate
            {
                if (t.Text.Length < 4) { m.Text = "الباسورد قصير"; return; }
                Dictionary<string, object> a = new Dictionary<string, object>();
                a["p_pass"] = t.Text;
                string err = OwnerCloud.Rpc("set_lock_password", a);
                if (err != null) { m.Text = err; return; }
                f.Close();
                Say("باسورد القفل اتحفظ", UiKit.Green);
            };
            f.ShowDialog(this);
        }

        // ───────────── tray alerts ─────────────

        private void CheckAlerts()
        {
            foreach (Branch b in _branches)
            {
                string title;
                List<string> notes;
                int h = Health(b, out title, out notes);
                string key = h == 3 ? "red" : (!double.IsNaN(b.Temp) && b.Temp >= 45 ? "hot" : "");
                string prev;
                _alerted.TryGetValue(b.Id, out prev);
                if (key == (prev ?? "")) continue;
                _alerted[b.Id] = key;
                if (prev == null && key == "") continue; // first look, all fine
                if (_notify == null) continue;
                if (key == "red") _notify("🔴 " + b.Place + " ساكت", title + " — " + string.Join(" • ", notes.ToArray()));
                else if (key == "hot") _notify("🌡️ " + b.Place + " سخن", b.Temp.ToString("0.0") + "°");
                else if (prev == "red") _notify("🟢 " + b.Place + " رجع", "الفرع رجع يبعت حالته");
            }
        }
    }
}
