// ShabhControl Pro — Unified DVR & Device Command Center (Design #5: Notion Crisp Light UI)
// Supports: Cloud Profile Sync (Supabase), Built-in Gemini Assistant, Workshop Help + Interactive Explain Mode,
// Full USB Auto-Provisioning (all permissions + Telegram/Gemini + persistent Wireless ADB),
// Auto-Pull Videos (copy-only), My Cloud Home browser, Smart View / Big Screen, and 1-file Setup Packager.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Windows.Forms;

namespace ShabhControl
{
    static class Program
    {
        [STAThread]
        static void Main(string[] args)
        {
            if (args != null && args.Length > 0 && args[0] == "--make-setup")
            {
                string err = SetupPackager.BuildSingleFileInstaller(MainForm.FindAdbStatic(), MainForm.FindScrcpyStatic(), null);
                if (err != null) { Console.Error.WriteLine(err); Environment.Exit(1); }
                Console.WriteLine("SETUP_OK");
                return;
            }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
            Action<Exception> saveCrash = delegate(Exception ex)
            {
                try
                {
                    string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "ShabhControl");
                    Directory.CreateDirectory(dir);
                    File.WriteAllText(Path.Combine(dir, "crash.log"), DateTime.Now + "\r\n" + ex);
                }
                catch { }
            };
            Application.ThreadException += delegate(object s, ThreadExceptionEventArgs e) { saveCrash(e.Exception); };
            AppDomain.CurrentDomain.UnhandledException += delegate(object s, UnhandledExceptionEventArgs e) { saveCrash(e.ExceptionObject as Exception); };
            try
            {
                Application.Run(new MainForm());
            }
            catch (Exception ex)
            {
                saveCrash(ex);
            }
        }
    }

    public class DeviceInfo
    {
        public string Serial = "";
        public string Model = "";
        public string FriendlyName = "";
        public string Battery = "--";
        public string Temp = "--";
        public string Sdk = "33";
        public string Ip = "";
        public bool IsWifi = false;
        public bool HasFlipGuard = false;
        public bool CctvRunning = false;
        public bool RemoteReady = false;
        public string AppVersion = "";
        public bool Charging = false;
        public int BatteryNum = -1;
        public double TempNum = 0;
    }

    public class ThemePalette
    {
        public string Name;
        public Color Bg;
        public Color SidebarBg;
        public Color Card;
        public Color HeaderBg;
        public Color HeaderFg;
        public Color Primary;
        public Color Secondary;
        public Color GreenBtn;
        public Color AmberBtn;
        public Color RedBtn;
        public Color TextMain;
        public Color TextMuted;
        public Color BorderColor;
        public bool IsDark;
    }

    public class MainForm : Form
    {
        public static readonly string AdbExe = FindAdb();
        public static readonly string ScrcpyExe = FindScrcpy();
        public static string FindAdbStatic() { return FindAdb(); }
        public static string FindScrcpyStatic() { return FindScrcpy(); }
        public static readonly string DefaultApk = @"D:\filp\build\app\outputs\flutter-apk\app-release.apk";

        public static string ArchiveDir
        {
            get
            {
                string d = CloudProfile.Current.ArchiveDir;
                return string.IsNullOrEmpty(d) ? @"D:\FlipGuard_Archive" : d;
            }
        }

        private static readonly ThemePalette[] Palettes = new ThemePalette[] {
            new ThemePalette {
                Name = "Notion Crisp (أبيض ناصع - عالمي)",
                Bg = Color.FromArgb(255, 255, 255),
                SidebarBg = Color.FromArgb(248, 250, 252),
                Card = Color.FromArgb(255, 255, 255),
                HeaderBg = Color.FromArgb(248, 250, 252),
                HeaderFg = Color.FromArgb(15, 23, 42),
                Primary = Color.FromArgb(2, 132, 199),
                Secondary = Color.FromArgb(99, 102, 241),
                GreenBtn = Color.FromArgb(16, 185, 129),
                AmberBtn = Color.FromArgb(217, 119, 6),
                RedBtn = Color.FromArgb(220, 38, 38),
                TextMain = Color.FromArgb(15, 23, 42),
                TextMuted = Color.FromArgb(100, 116, 139),
                BorderColor = Color.FromArgb(226, 232, 240),
                IsDark = false
            },
            new ThemePalette {
                Name = "UniFi Protect Light",
                Bg = Color.FromArgb(245, 247, 250),
                SidebarBg = Color.FromArgb(238, 242, 248),
                Card = Color.White,
                HeaderBg = Color.White,
                HeaderFg = Color.FromArgb(15, 23, 42),
                Primary = Color.FromArgb(37, 99, 235),
                Secondary = Color.FromArgb(71, 85, 105),
                GreenBtn = Color.FromArgb(22, 163, 74),
                AmberBtn = Color.FromArgb(217, 119, 6),
                RedBtn = Color.FromArgb(220, 38, 38),
                TextMain = Color.FromArgb(15, 23, 42),
                TextMuted = Color.FromArgb(93, 107, 126),
                BorderColor = Color.FromArgb(220, 227, 236),
                IsDark = false
            },
            new ThemePalette {
                Name = "Soft Pastel (متوافق مع الموبايل)",
                Bg = Color.FromArgb(250, 247, 252),
                SidebarBg = Color.FromArgb(243, 236, 250),
                Card = Color.White,
                HeaderBg = Color.White,
                HeaderFg = Color.FromArgb(46, 16, 101),
                Primary = Color.FromArgb(219, 39, 119),
                Secondary = Color.FromArgb(124, 58, 237),
                GreenBtn = Color.FromArgb(16, 185, 129),
                AmberBtn = Color.FromArgb(217, 119, 6),
                RedBtn = Color.FromArgb(220, 38, 38),
                TextMain = Color.FromArgb(46, 16, 101),
                TextMuted = Color.FromArgb(109, 40, 217),
                BorderColor = Color.FromArgb(233, 213, 255),
                IsDark = false
            },
            new ThemePalette {
                Name = "داكن احترافي",
                Bg = Color.FromArgb(14, 18, 26),
                SidebarBg = Color.FromArgb(20, 26, 38),
                Card = Color.FromArgb(24, 31, 44),
                HeaderBg = Color.FromArgb(20, 26, 38),
                HeaderFg = Color.White,
                Primary = Color.FromArgb(56, 189, 248),
                Secondary = Color.FromArgb(129, 140, 248),
                GreenBtn = Color.FromArgb(16, 185, 129),
                AmberBtn = Color.FromArgb(217, 119, 6),
                RedBtn = Color.FromArgb(239, 68, 68),
                TextMain = Color.FromArgb(241, 245, 249),
                TextMuted = Color.FromArgb(148, 163, 184),
                BorderColor = Color.FromArgb(45, 58, 82),
                IsDark = true
            }
        };

        private int _palIdx = 0;
        private string _viewMode = "cards"; // "cards" | "rows"
        private string _filterKind = "all"; // all | wifi | usb | rec | chg | warn
        private string _searchQuery = "";
        private bool _helpInspectMode = false;

        private SidebarPanel _sidebar;
        private Panel _topHeader;
        private Panel _filterBar;
        private Panel _botPanel;
        private BrandedCanvas _cardsPanel;

        private Label _titleLbl;
        private Label _kpiLbl;
        private Label _syncBadge;
        private Label _logHdr;
        private TextBox _logBox;
        private TextBox _searchBox;
        private TextBox _ipConnectBox;
        private ComboBox _styleCombo;
        private Gloss3DButton _refreshBtn;
        private Gloss3DButton _helpToggleBtn;
        private Gloss3DButton _viewToggleBtn;
        private Gloss3DButton _autoPullBtn;
        private Gloss3DButton _mirrorBtn;
        private Gloss3DButton _backupBtn;
        private Gloss3DButton _selfUpdateBtn;

        private readonly List<KeyValuePair<Gloss3DButton, string>> _filterChips = new List<KeyValuePair<Gloss3DButton, string>>();
        private readonly List<Gloss3DButton> _sideBtns = new List<Gloss3DButton>();

        private System.Windows.Forms.Timer _autoTimer;
        private System.Windows.Forms.Timer _notifTimer;
        private NotifyIcon _tray;

        private List<DeviceInfo> _devices = new List<DeviceInfo>();
        private bool _refreshing = false;
        private bool _mirrorBusy = false;
        private DateTime _lastBackup = DateTime.MinValue;
        private DateTime _lastServerRestart = DateTime.MinValue;
        private readonly Dictionary<string, DateTime> _lastAlert = new Dictionary<string, DateTime>();
        private readonly HashSet<string> _seenNotifs = new HashSet<string>();
        private readonly HashSet<string> _seededDevices = new HashSet<string>();
        private readonly HashSet<string> _pulledOnConnect = new HashSet<string>();
        private readonly Dictionary<string, DateTime> _lastVideoPull = new Dictionary<string, DateTime>();

        private OwnerForm _owner;
        private MyCloudForm _myCloud;
        private GeminiChatForm _geminiForm;

        private static readonly string KnownWirelessFile = @"D:\ShabhControl\known_wireless.txt";
        private readonly HashSet<string> _knownWireless = LoadKnownWireless();

        private ThemePalette Pal { get { return Palettes[_palIdx]; } }

        public MainForm()
        {
            CloudProfile.LoadLocal();
            CloudProfile.RestoreAdbKeyIfMissing();
            CloudProfile.CaptureLocalAdbKey();
            MergeKnownWirelessFromProfile();

            if (CloudProfile.Current.ThemeIdx >= 0 && CloudProfile.Current.ThemeIdx < Palettes.Length)
                _palIdx = CloudProfile.Current.ThemeIdx;
            _viewMode = CloudProfile.Current.ViewMode == "rows" ? "rows" : "cards";

            Text = "الشبح كنترول Pro — 3D Royal DVR";
            Size = new Size(1280, 820);
            MinimumSize = new Size(980, 660);
            StartPosition = FormStartPosition.CenterScreen;
            RightToLeft = RightToLeft.Yes;
            RightToLeftLayout = true;
            Font = new Font("Segoe UI", 9.5f, FontStyle.Regular);
            Icon = BuildAppIcon();

            BuildLayout();
            ApplyPalette();

            _tray = new NotifyIcon { Icon = Icon, Text = "الشبح كنترول Pro", Visible = true };

            _autoTimer = new System.Windows.Forms.Timer { Interval = 30000 };
            _autoTimer.Tick += delegate { RefreshDevicesAsync(); };
            _autoTimer.Start();

            _notifTimer = new System.Windows.Forms.Timer { Interval = 20000 };
            _notifTimer.Tick += delegate { MirrorNotifications(); AutoBackupTick(); CheckSelfUpdate(); };
            _notifTimer.Start();

            FormClosing += delegate
            {
                SaveLocalSnapshot();
                _autoTimer.Stop();
                _notifTimer.Stop();
                if (_owner != null) { _owner.ReallyClose = true; _owner.Close(); }
                _tray.Visible = false;
                _tray.Dispose();
            };

            Load += delegate
            {
                RefreshDevicesAsync();
                if (OwnerCloud.SignedIn)
                {
                    EnsureOwner();
                    _owner.Reload();
                    ThreadPool.QueueUserWorkItem(delegate
                    {
                        CloudProfile.PullFromCloud();
                        BeginInvoke((Action)delegate { SyncUiFromProfile(); });
                    });
                }
            };
        }

        private void MergeKnownWirelessFromProfile()
        {
            try
            {
                if (CloudProfile.Current.KnownWireless == null) return;
                lock (_knownWireless)
                {
                    foreach (string s in CloudProfile.Current.KnownWireless)
                        if (!string.IsNullOrEmpty(s)) _knownWireless.Add(s);
                }
            }
            catch { }
        }

        private void SaveLocalSnapshot()
        {
            CloudProfile.Current.ThemeIdx = _palIdx;
            CloudProfile.Current.ViewMode = _viewMode;
            lock (_knownWireless)
            {
                CloudProfile.Current.KnownWireless = new List<string>(_knownWireless);
            }
            CloudProfile.SaveLocal();
        }

        private void SyncUiFromProfile()
        {
            if (CloudProfile.Current.ThemeIdx >= 0 && CloudProfile.Current.ThemeIdx < Palettes.Length)
            {
                _palIdx = CloudProfile.Current.ThemeIdx;
                if (_styleCombo.SelectedIndex != _palIdx) _styleCombo.SelectedIndex = _palIdx;
            }
            _viewMode = CloudProfile.Current.ViewMode == "rows" ? "rows" : "cards";
            _viewToggleBtn.Text = _viewMode == "cards" ? "☰ عرض صفوف" : "⊞ عرض كروت";
            _autoPullBtn.Text = "📥 سحب الفيديو: " + (CloudProfile.Current.AutoPullVideos ? "شغال" : "مقفول");
            _mirrorBtn.Text = "🔔 الإشعارات: " + (CloudProfile.Current.MirrorNotif ? "شغالة" : "مقفولة");
            _backupBtn.Text = "🕒 نسخ الصور: " + (CloudProfile.Current.AutoBackup ? "شغال" : "مقفول");
            _syncBadge.Text = OwnerCloud.SignedIn ? ("☁️ " + OwnerCloud.Email) : "🔑 سجل بحسابك";
            MergeKnownWirelessFromProfile();
            ApplyPalette();
        }

        private static HashSet<string> LoadKnownWireless()
        {
            try { return new HashSet<string>(File.ReadAllLines(KnownWirelessFile)); } catch { return new HashSet<string>(); }
        }

        private void RememberWireless(string addr)
        {
            try
            {
                lock (_knownWireless) { if (!_knownWireless.Add(addr)) return; }
                string[] copy;
                lock (_knownWireless) { copy = new string[_knownWireless.Count]; _knownWireless.CopyTo(copy); }
                Directory.CreateDirectory(Path.GetDirectoryName(KnownWirelessFile));
                File.WriteAllLines(KnownWirelessFile, copy);
                SaveLocalSnapshot();
            }
            catch { }
        }

        private static string FindAdb()
        {
            string baseDir = AppDomain.CurrentDomain.BaseDirectory;
            string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            string profile = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
            string[] cands = new string[] {
                Path.Combine(baseDir, @"tools\adb.exe"),
                Path.Combine(baseDir, "adb.exe"),
                Path.Combine(local, @"AlshabhSharedAdb\adb.exe"),
                Path.Combine(local, @"Programs\Alshabh POS\adb\adb.exe"),
                Path.Combine(local, @"Programs\AlshabhPOS\adb\adb.exe"),
                Path.Combine(local, @"Programs\BaqatManager\adb\adb.exe"),
                Path.Combine(local, @"ShabhControl\tools\adb.exe"),
                Path.Combine(profile, @".gemini\antigravity\bin\adb.exe"),
                @"C:\Users\zpzz3\AppData\Local\Microsoft\WinGet\Packages\Genymobile.scrcpy_Microsoft.Winget.Source_8wekyb3d8bbwe\scrcpy-win64-v5.0.1\adb.exe",
                "adb.exe"
            };
            foreach (string p in cands)
            {
                if (File.Exists(p))
                {
                    MirrorSharedAdb(p);
                    return p;
                }
            }
            return "adb.exe";
        }

        private static void MirrorSharedAdb(string adbExe)
        {
            try
            {
                string srcDir = Path.GetDirectoryName(adbExe);
                if (string.IsNullOrEmpty(srcDir) || !Directory.Exists(srcDir)) return;
                string shared = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "AlshabhSharedAdb");
                string dstAdb = Path.Combine(shared, "adb.exe");
                if (File.Exists(dstAdb) && new FileInfo(dstAdb).Length > 500000) return;
                Directory.CreateDirectory(shared);
                foreach (string fn in new string[] { "adb.exe", "AdbWinApi.dll", "AdbWinUsbApi.dll" })
                {
                    string sf = Path.Combine(srcDir, fn);
                    if (File.Exists(sf)) File.Copy(sf, Path.Combine(shared, fn), true);
                }
            }
            catch { }
        }

        private static string FindScrcpy()
        {
            string baseDir = AppDomain.CurrentDomain.BaseDirectory;
            string local = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                @"Microsoft\WinGet\Packages\Genymobile.scrcpy_Microsoft.Winget.Source_8wekyb3d8bbwe\scrcpy-win64-v5.0.1\scrcpy.exe"
            );
            string[] cands = new string[] {
                Path.Combine(baseDir, @"tools\scrcpy.exe"),
                Path.Combine(baseDir, "scrcpy.exe"),
                local,
                @"C:\scrcpy\scrcpy.exe",
                "scrcpy.exe"
            };
            foreach (string p in cands) { if (File.Exists(p)) return p; }
            return "scrcpy.exe";
        }

        private static Icon BuildAppIcon()
        {
            Bitmap bmp = new Bitmap(64, 64);
            using (Graphics g = Graphics.FromImage(bmp))
            {
                g.SmoothingMode = SmoothingMode.AntiAlias;
                g.Clear(Color.Transparent);
                using (LinearGradientBrush br = new LinearGradientBrush(new Rectangle(4, 4, 56, 56), Color.FromArgb(2, 132, 199), Color.FromArgb(99, 102, 241), 45f))
                {
                    FillRoundRect(g, br, 4, 4, 56, 56, 16);
                }
                using (SolidBrush w = new SolidBrush(Color.White))
                {
                    g.FillEllipse(w, 18, 15, 28, 28);
                    g.FillRectangle(w, 18, 28, 28, 17);
                    g.FillPie(w, 18, 38, 10, 10, 0, 180);
                    g.FillPie(w, 27, 38, 10, 10, 0, 180);
                    g.FillPie(w, 36, 38, 10, 10, 0, 180);
                }
                using (SolidBrush eye = new SolidBrush(Color.FromArgb(15, 23, 42)))
                {
                    g.FillEllipse(eye, 24, 24, 6, 7);
                    g.FillEllipse(eye, 34, 24, 6, 7);
                }
            }
            return Icon.FromHandle(bmp.GetHicon());
        }

        private static void FillRoundRect(Graphics g, Brush br, int x, int y, int w, int h, int r)
        {
            using (GraphicsPath gp = new GraphicsPath())
            {
                gp.AddArc(x, y, r * 2, r * 2, 180, 90);
                gp.AddArc(x + w - r * 2, y, r * 2, r * 2, 270, 90);
                gp.AddArc(x + w - r * 2, y + h - r * 2, r * 2, r * 2, 0, 90);
                gp.AddArc(x, y + h - r * 2, r * 2, r * 2, 90, 90);
                gp.CloseFigure();
                g.FillPath(br, gp);
            }
        }

        private void BuildLayout()
        {
            // Right Sidebar (Royal Navy 3D)
            _sidebar = new SidebarPanel { Dock = DockStyle.Right, Width = 222, Padding = new Padding(12, 16, 12, 14) };

            Label brand = new Label
            {
                Text = "👻 الشبح كنترول Pro",
                Dock = DockStyle.Top,
                Height = 32,
                BackColor = Color.Transparent,
                ForeColor = Color.White,
                Font = new Font("Segoe UI", 12.5f, FontStyle.Bold)
            };
            _syncBadge = new Label
            {
                Text = OwnerCloud.SignedIn ? ("☁️ " + OwnerCloud.Email) : "🔑 سجل بحسابك",
                Dock = DockStyle.Top,
                Height = 26,
                BackColor = Color.Transparent,
                ForeColor = Color.FromArgb(147, 197, 253),
                Font = new Font("Segoe UI", 8.8f, FontStyle.Bold),
                Cursor = Cursors.Hand
            };
            _syncBadge.Click += delegate { RunOrExplain("settings_sync", OpenSettingsSync); };

            Panel sideList = new Panel { Dock = DockStyle.Fill, BackColor = Color.Transparent, Padding = new Padding(0, 12, 0, 0) };
            int sy = 4;
            AddSideBtn(sideList, ref sy, "🖥️ الأجهزة (DVR)", true, delegate { RunOrExplain("dvr_all", OpenAllScreensTiled); });
            AddSideBtn(sideList, ref sy, "👑 الفروع (المالك)", false, delegate { RunOrExplain("owner", OpenOwner); });
            AddSideBtn(sideList, ref sy, "☁️ My Cloud Home", false, delegate { RunOrExplain("mycloud", OpenMyCloud); });
            AddSideBtn(sideList, ref sy, "🤖 اسأل Gemini", false, delegate { RunOrExplain("gemini", OpenGemini); });
            AddSideBtn(sideList, ref sy, "📥 الأرشيف والملفات", false, delegate { RunOrExplain("archive", OpenArchiveFolder); });
            AddSideBtn(sideList, ref sy, "⚙️ الضبط والسحابة", false, delegate { RunOrExplain("settings_sync", OpenSettingsSync); });
            AddSideBtn(sideList, ref sy, "📦 ملف التسطيب (Setup)", false, delegate { RunOrExplain("setup_pkg", BuildInstallerPackage); });
            AddSideBtn(sideList, ref sy, "📖 الدليل الشامل", false, delegate { RunOrExplain("help_guide", OpenWorkshopGuide); });

            _sidebar.Controls.Add(sideList);
            _sidebar.Controls.Add(_syncBadge);
            _sidebar.Controls.Add(brand);

            // Top Command Header (AutoSize + WrapContents so NOTHING clips or gets scrollbars!)
            _topHeader = new Panel { Dock = DockStyle.Top, AutoSize = true, Padding = new Padding(16, 10, 16, 10), BackColor = Color.FromArgb(245, 249, 255) };
            _topHeader.Paint += delegate(object s, PaintEventArgs e)
            {
                using (Pen p = new Pen(Color.FromArgb(203, 219, 240), 1))
                    e.Graphics.DrawLine(p, 0, _topHeader.Height - 1, _topHeader.Width, _topHeader.Height - 1);
            };

            Panel hdrRow1 = new Panel { Dock = DockStyle.Top, Height = 34 };
            _titleLbl = new Label { Text = "لوحة الأجهزة والمراقبة الاحترافية (DVR)", Font = new Font("Segoe UI", 13.5f, FontStyle.Bold), Dock = DockStyle.Right, AutoSize = true };
            _kpiLbl = new Label { Text = "⏳ جاري فحص الأجهزة المتصلة...", Font = new Font("Segoe UI", 9.5f, FontStyle.Bold), Dock = DockStyle.Fill, TextAlign = ContentAlignment.MiddleLeft };
            hdrRow1.Controls.Add(_kpiLbl);
            hdrRow1.Controls.Add(_titleLbl);

            FlowLayoutPanel hdrRow2 = new FlowLayoutPanel
            {
                Dock = DockStyle.Top,
                WrapContents = true,
                AutoSize = true,
                Padding = new Padding(0, 6, 0, 2)
            };
            _refreshBtn = Make3DBtn("🔄 تحديث الأجهزة", Btn3DStyle.RoyalBlue, delegate { RunOrExplain("refresh", RefreshDevicesAsync); });
            Gloss3DButton dvrBtn = Make3DBtn("📺 فتح الكل DVR", Btn3DStyle.Emerald, delegate { RunOrExplain("dvr_all", OpenAllScreensTiled); });
            Gloss3DButton gemBtn = Make3DBtn("🤖 اسأل Gemini", Btn3DStyle.Indigo, delegate { RunOrExplain("gemini", OpenGemini); });
            _helpToggleBtn = Make3DBtn("👆 اسألني عن أي زرار: مقفول", Btn3DStyle.SkyLight, delegate
            {
                _helpInspectMode = !_helpInspectMode;
                _helpToggleBtn.Text = _helpInspectMode ? "👆 اسألني: شغال (دوس على أي زرار)" : "👆 اسألني عن أي زرار: مقفول";
                _helpToggleBtn.Kind = _helpInspectMode ? Btn3DStyle.Amber : Btn3DStyle.SkyLight;
                _helpToggleBtn.Size = _helpToggleBtn.GetPreferredSize(Size.Empty);
                _helpToggleBtn.Invalidate();
            });
            _selfUpdateBtn = Make3DBtn("🔄 تحديث الشبح متاح", Btn3DStyle.Amber, delegate { ApplySelfUpdate(); });
            _selfUpdateBtn.Visible = false;

            _ipConnectBox = new TextBox { Width = 142, Text = "192.168.1.:5555", RightToLeft = RightToLeft.No, TextAlign = HorizontalAlignment.Center, BorderStyle = BorderStyle.FixedSingle, Font = new Font("Consolas", 10f), Margin = new Padding(6, 8, 2, 2) };
            Gloss3DButton ipBtn = Make3DBtn("ربط IP", Btn3DStyle.RoyalBlue, delegate { ConnectManualIp(); });

            _styleCombo = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Width = 215, Margin = new Padding(6, 7, 2, 2) };
            foreach (ThemePalette tp in Palettes) _styleCombo.Items.Add(tp.Name);
            _styleCombo.SelectedIndex = _palIdx;
            _styleCombo.SelectedIndexChanged += delegate
            {
                _palIdx = _styleCombo.SelectedIndex;
                SaveLocalSnapshot();
                ApplyPalette();
            };

            hdrRow2.Controls.AddRange(new Control[] { _refreshBtn, dvrBtn, gemBtn, _helpToggleBtn, _selfUpdateBtn, _ipConnectBox, ipBtn, _styleCombo });
            _topHeader.Controls.Add(hdrRow2);
            _topHeader.Controls.Add(hdrRow1);

            // Smart Filter & View Bar (AutoSize + WrapContents = zero clipping)
            _filterBar = new Panel { Dock = DockStyle.Top, AutoSize = true, Padding = new Padding(14, 6, 14, 8), BackColor = Color.FromArgb(238, 245, 255) };
            _filterBar.Paint += delegate(object s, PaintEventArgs e)
            {
                using (Pen p = new Pen(Color.FromArgb(203, 219, 240), 1))
                    e.Graphics.DrawLine(p, 0, _filterBar.Height - 1, _filterBar.Width, _filterBar.Height - 1);
            };
            FlowLayoutPanel fFlow = new FlowLayoutPanel { Dock = DockStyle.Top, WrapContents = true, AutoSize = true };
            Label sLbl = new Label { Text = "🔍 بحث:", AutoSize = true, Padding = new Padding(2, 9, 2, 0), Font = new Font("Segoe UI", 9.2f, FontStyle.Bold) };
            _searchBox = new TextBox { Width = 175, BorderStyle = BorderStyle.FixedSingle, Font = new Font("Segoe UI", 9.8f), Margin = new Padding(4, 7, 8, 2) };
            _searchBox.TextChanged += delegate
            {
                _searchQuery = _searchBox.Text.Trim();
                RenderDeviceCards();
            };

            fFlow.Controls.Add(sLbl);
            fFlow.Controls.Add(_searchBox);
            AddFilterChip(fFlow, "all", "الكل");
            AddFilterChip(fFlow, "wifi", "📶 Wi-Fi");
            AddFilterChip(fFlow, "usb", "🔌 USB");
            AddFilterChip(fFlow, "rec", "🎥 بتسجل");
            AddFilterChip(fFlow, "chg", "⚡ بيشحن");
            AddFilterChip(fFlow, "warn", "⚠️ تحذير");

            _viewToggleBtn = Make3DBtn(_viewMode == "cards" ? "☰ عرض صفوف" : "⊞ عرض كروت", Btn3DStyle.SkyLight, delegate
            {
                _viewMode = _viewMode == "cards" ? "rows" : "cards";
                _viewToggleBtn.Text = _viewMode == "cards" ? "☰ عرض صفوف" : "⊞ عرض كروت";
                _viewToggleBtn.Size = _viewToggleBtn.GetPreferredSize(Size.Empty);
                SaveLocalSnapshot();
                RenderDeviceCards();
            });
            _autoPullBtn = Make3DBtn("📥 سحب الفيديو: " + (CloudProfile.Current.AutoPullVideos ? "شغال" : "مقفول"),
                CloudProfile.Current.AutoPullVideos ? Btn3DStyle.Emerald : Btn3DStyle.SkyLight, delegate
            {
                CloudProfile.Current.AutoPullVideos = !CloudProfile.Current.AutoPullVideos;
                _autoPullBtn.Text = "📥 سحب الفيديو: " + (CloudProfile.Current.AutoPullVideos ? "شغال" : "مقفول");
                _autoPullBtn.Kind = CloudProfile.Current.AutoPullVideos ? Btn3DStyle.Emerald : Btn3DStyle.SkyLight;
                _autoPullBtn.Size = _autoPullBtn.GetPreferredSize(Size.Empty);
                _autoPullBtn.Invalidate();
                SaveLocalSnapshot();
            });
            _mirrorBtn = Make3DBtn("🔔 الإشعارات: " + (CloudProfile.Current.MirrorNotif ? "شغالة" : "مقفولة"),
                CloudProfile.Current.MirrorNotif ? Btn3DStyle.RoyalBlue : Btn3DStyle.SkyLight, delegate
            {
                CloudProfile.Current.MirrorNotif = !CloudProfile.Current.MirrorNotif;
                _mirrorBtn.Text = "🔔 الإشعارات: " + (CloudProfile.Current.MirrorNotif ? "شغالة" : "مقفولة");
                _mirrorBtn.Kind = CloudProfile.Current.MirrorNotif ? Btn3DStyle.RoyalBlue : Btn3DStyle.SkyLight;
                _mirrorBtn.Size = _mirrorBtn.GetPreferredSize(Size.Empty);
                _mirrorBtn.Invalidate();
                SaveLocalSnapshot();
            });
            _backupBtn = Make3DBtn("🕒 نسخ الصور: " + (CloudProfile.Current.AutoBackup ? "شغال" : "مقفول"),
                CloudProfile.Current.AutoBackup ? Btn3DStyle.Indigo : Btn3DStyle.SkyLight, delegate
            {
                CloudProfile.Current.AutoBackup = !CloudProfile.Current.AutoBackup;
                _backupBtn.Text = "🕒 نسخ الصور: " + (CloudProfile.Current.AutoBackup ? "شغال" : "مقفول");
                _backupBtn.Kind = CloudProfile.Current.AutoBackup ? Btn3DStyle.Indigo : Btn3DStyle.SkyLight;
                _backupBtn.Size = _backupBtn.GetPreferredSize(Size.Empty);
                _backupBtn.Invalidate();
                if (CloudProfile.Current.AutoBackup) _lastBackup = DateTime.MinValue;
                SaveLocalSnapshot();
            });

            fFlow.Controls.Add(_viewToggleBtn);
            fFlow.Controls.Add(_autoPullBtn);
            fFlow.Controls.Add(_mirrorBtn);
            fFlow.Controls.Add(_backupBtn);
            _filterBar.Controls.Add(fFlow);

            // Bottom Log Drawer (Spacious 126px with 40px button header!)
            _botPanel = new Panel { Dock = DockStyle.Bottom, Height = 126, Padding = new Padding(14, 6, 14, 8), BackColor = Color.FromArgb(245, 249, 255) };
            _botPanel.Paint += delegate(object s, PaintEventArgs e)
            {
                using (Pen p = new Pen(Color.FromArgb(203, 219, 240), 1))
                    e.Graphics.DrawLine(p, 0, 0, _botPanel.Width, 0);
            };
            Panel logTop = new Panel { Dock = DockStyle.Top, Height = 40, Padding = new Padding(0, 2, 0, 4) };
            _logHdr = new Label { Text = "سجل العمليات المباشر:", Dock = DockStyle.Right, AutoSize = true, Padding = new Padding(0, 7, 0, 0), Font = new Font("Segoe UI", 9f, FontStyle.Bold) };
            Gloss3DButton expLog = Make3DBtn("تصدير السجل", Btn3DStyle.SkyLight, delegate { ExportLog(); });
            expLog.Dock = DockStyle.Left;
            expLog.Margin = new Padding(4, 0, 4, 0);
            Gloss3DButton clipBtn = Make3DBtn("📋 حافظة ← الموبايلات", Btn3DStyle.RoyalBlue, delegate { SendClipboardToAll(); });
            clipBtn.Dock = DockStyle.Left;
            logTop.Controls.Add(_logHdr);
            logTop.Controls.Add(clipBtn);
            logTop.Controls.Add(expLog);

            _logBox = new TextBox
            {
                Multiline = true,
                ReadOnly = true,
                ScrollBars = ScrollBars.Vertical,
                Dock = DockStyle.Fill,
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Consolas", 9f)
            };
            _botPanel.Controls.Add(_logBox);
            _botPanel.Controls.Add(logTop);

            // Branded 3D Workspace Canvas
            _cardsPanel = new BrandedCanvas { Dock = DockStyle.Fill, AutoScroll = true, Padding = new Padding(16) };

            Controls.Add(_cardsPanel);
            Controls.Add(_filterBar);
            Controls.Add(_topHeader);
            Controls.Add(_botPanel);
            Controls.Add(_sidebar);
        }

        private void AddSideBtn(Panel parent, ref int y, string text, bool active, EventHandler click)
        {
            Gloss3DButton b = new Gloss3DButton
            {
                Text = text,
                Kind = active ? Btn3DStyle.RoyalBlue : Btn3DStyle.SkyLight,
                Radius = 11,
                Location = new Point(2, y),
                Size = new Size(194, 40),
                Font = new Font("Segoe UI", 9.4f, FontStyle.Bold),
                Tag = active ? "1" : "0"
            };
            b.Click += click;
            _sideBtns.Add(b);
            parent.Controls.Add(b);
            y += 46;
        }

        private Gloss3DButton Make3DBtn(string text, Btn3DStyle kind, EventHandler click)
        {
            Gloss3DButton b = new Gloss3DButton
            {
                Text = text,
                Kind = kind,
                AutoSize = true,
                Height = 36,
                Margin = new Padding(4, 3, 4, 3)
            };
            b.Size = b.GetPreferredSize(Size.Empty);
            b.Click += click;
            return b;
        }

        private void AddFilterChip(FlowLayoutPanel parent, string key, string label)
        {
            Gloss3DButton b = Make3DBtn(label, key == _filterKind ? Btn3DStyle.RoyalBlue : Btn3DStyle.SkyLight, delegate
            {
                _filterKind = key;
                UpdateFilterChipsStyle();
                RenderDeviceCards();
            });
            b.Tag = key;
            _filterChips.Add(new KeyValuePair<Gloss3DButton, string>(b, key));
            parent.Controls.Add(b);
        }

        private void UpdateFilterChipsStyle()
        {
            foreach (KeyValuePair<Gloss3DButton, string> kv in _filterChips)
            {
                kv.Key.Kind = kv.Value == _filterKind ? Btn3DStyle.RoyalBlue : Btn3DStyle.SkyLight;
                kv.Key.Invalidate();
            }
        }

        private void ApplyPalette()
        {
            if (_cardsPanel == null || _sidebar == null || _botPanel == null) return;
            BackColor = Pal.Bg;
            ForeColor = Pal.TextMain;
            _sidebar.DarkTheme = Pal.IsDark;
            _sidebar.Invalidate();
            _topHeader.BackColor = Pal.IsDark ? Pal.HeaderBg : Color.FromArgb(245, 249, 255);
            _filterBar.BackColor = Pal.IsDark ? Pal.Bg : Color.FromArgb(236, 244, 255);
            _cardsPanel.DarkBg = Pal.IsDark;
            _cardsPanel.Invalidate();
            _botPanel.BackColor = Pal.IsDark ? Pal.SidebarBg : Color.FromArgb(245, 249, 255);
            _titleLbl.ForeColor = Pal.HeaderFg;
            _kpiLbl.ForeColor = Pal.Primary;
            _syncBadge.ForeColor = OwnerCloud.SignedIn ? Color.FromArgb(110, 231, 183) : Color.FromArgb(253, 224, 71);
            _logHdr.ForeColor = Pal.TextMuted;
            _logBox.BackColor = Pal.Card;
            _logBox.ForeColor = Pal.TextMain;
            _searchBox.BackColor = Pal.Card;
            _searchBox.ForeColor = Pal.TextMain;
            _ipConnectBox.BackColor = Pal.Card;
            _ipConnectBox.ForeColor = Pal.TextMain;

            UpdateFilterChipsStyle();
            RenderDeviceCards();
        }

        private void RunOrExplain(string helpKey, Action act)
        {
            if (_helpInspectMode)
            {
                ButtonHelpCatalog.ShowFor(this, helpKey, act);
                return;
            }
            if (act != null) act();
        }

        // ───────────── Child Windows ─────────────

        private void EnsureOwner()
        {
            if (_owner == null || _owner.IsDisposed)
                _owner = new OwnerForm(delegate(string bt, string bx) { _tray.ShowBalloonTip(7000, bt, bx, ToolTipIcon.Warning); });
        }

        private void OpenOwner()
        {
            EnsureOwner();
            _owner.Show();
            _owner.WindowState = FormWindowState.Normal;
            _owner.BringToFront();
            _owner.Activate();
            _owner.Reload();
        }

        private void OpenMyCloud()
        {
            if (_myCloud == null || _myCloud.IsDisposed) _myCloud = new MyCloudForm(ArchiveDir);
            _myCloud.Show();
            _myCloud.WindowState = FormWindowState.Normal;
            _myCloud.BringToFront();
            _myCloud.Activate();
        }

        private void OpenGemini()
        {
            if (_geminiForm == null || _geminiForm.IsDisposed)
                _geminiForm = new GeminiChatForm(BuildLiveContextText, PushGeminiKeyToAll);
            _geminiForm.Show();
            _geminiForm.WindowState = FormWindowState.Normal;
            _geminiForm.BringToFront();
            _geminiForm.Activate();
        }

        private void OpenSettingsSync()
        {
            using (SettingsSyncForm f = new SettingsSyncForm(SyncUiFromProfile, PushAllConfigToConnectedPhones, BuildInstallerPackage))
            {
                f.ShowDialog(this);
            }
        }

        private void OpenWorkshopGuide()
        {
            using (WorkshopGuideForm g = new WorkshopGuideForm())
            {
                g.ShowDialog(this);
            }
        }

        private void BuildInstallerPackage()
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                string err = SetupPackager.BuildSingleFileInstaller(AdbExe, ScrcpyExe, Log);
                BeginInvoke((Action)delegate
                {
                    if (err == null)
                    {
                        string outExe = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "ShabhControl_Setup.exe");
                        MessageBox.Show(this,
                            "تم إنشاء ملف التسطيب الواحد بنجاح:\r\n" + outExe + "\r\n\r\nانقل الملف ده لوحده لأي كمبيوتر تاني وشغله، وبعدين سجّل دخول بحسابك من «⚙️ الضبط والسحابة» هيسحب كل ضبطك وموبايلاتك تلقائياً.",
                            "ملف النقل جاهز ✓", MessageBoxButtons.OK, MessageBoxIcon.Information);
                        try { Process.Start("explorer.exe", "/select,\"" + outExe + "\""); } catch { }
                    }
                    else
                    {
                        MessageBox.Show(this, err, "تعذر إنشاء الملف", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                    }
                });
            });
        }

        private string BuildLiveContextText()
        {
            if (_devices == null || _devices.Count == 0) return "لا توجد موبايلات متصلة حالياً بـ ADB.";
            StringBuilder sb = new StringBuilder();
            foreach (DeviceInfo d in _devices)
            {
                sb.AppendLine("- " + d.FriendlyName + " (" + d.Model + "): " +
                    "بطارية " + d.Battery + (d.Charging ? " [يشحن]" : "") +
                    " | حرارة " + d.Temp +
                    " | IP " + (string.IsNullOrEmpty(d.Ip) ? "-" : d.Ip) +
                    " | اتصال " + (d.IsWifi ? "Wi-Fi" : "USB") +
                    " | FlipGuard " + (d.HasFlipGuard ? ("v" + d.AppVersion + (d.CctvRunning ? " [المراقبة شغالة]" : " [متوقفة]")) : "غير مثبّت"));
            }
            return sb.ToString();
        }

        // ───────────── Device Discovery ─────────────

        private void Log(string msg)
        {
            string line = "[" + DateTime.Now.ToString("HH:mm:ss") + "] " + msg + Environment.NewLine;
            if (InvokeRequired) BeginInvoke((Action)delegate { AppendLog(line); });
            else AppendLog(line);
        }

        private void AppendLog(string line)
        {
            if (_logBox.TextLength > 12000) _logBox.Clear();
            _logBox.AppendText(line);
        }

        public void RefreshDevicesAsync()
        {
            if (_refreshing) return;
            _refreshing = true;
            _refreshBtn.Enabled = false;
            _kpiLbl.Text = "⏳ جاري فحص الأجهزة...";

            ThreadPool.QueueUserWorkItem(delegate
            {
                List<DeviceInfo> found = DiscoverDevices();
                BeginInvoke((Action)delegate
                {
                    _devices = found;
                    int recCount = 0;
                    int warnCount = 0;
                    foreach (DeviceInfo x in found)
                    {
                        if (x.CctvRunning) recCount++;
                        if (x.TempNum >= 42 || (x.BatteryNum >= 0 && x.BatteryNum <= 15 && !x.Charging)) warnCount++;
                    }
                    _kpiLbl.Text = "متصل: " + found.Count + "  •  بتسجل: " + recCount +
                        (warnCount > 0 ? ("  •  ⚠️ تحذير: " + warnCount) : "") + "  •  " + DateTime.Now.ToString("HH:mm:ss");
                    RenderDeviceCards();
                    _refreshBtn.Enabled = true;
                    _refreshing = false;
                });
            });
        }

        private List<DeviceInfo> DiscoverDevices()
        {
            List<DeviceInfo> list = new List<DeviceInfo>();
            AutoConnectMdns();
            string raw = RunCommand(AdbExe, "devices -l", 6000);
            if (string.IsNullOrEmpty(raw)) return list;

            string[] known;
            lock (_knownWireless) { known = new string[_knownWireless.Count]; _knownWireless.CopyTo(known); }
            foreach (string addr in known)
            {
                if (raw.Contains(addr + "\t") && Regex.IsMatch(raw, Regex.Escape(addr) + @"\s+device\b")) continue;
                RunCommand(AdbExe, "connect " + addr, 3500);
            }
            if (known.Length > 0) raw = RunCommand(AdbExe, "devices -l", 6000);

            if (!Regex.IsMatch(raw, @"\sdevice\s") && Regex.IsMatch(raw, @"\soffline\b") && (DateTime.Now - _lastServerRestart).TotalMinutes > 5)
            {
                _lastServerRestart = DateTime.Now;
                Log("الأجهزة offline: إعادة تشغيل خادم adb...");
                RunCommand(AdbExe, "kill-server", 5000);
                RunCommand(AdbExe, "start-server", 8000);
                Thread.Sleep(4000);
                raw = RunCommand(AdbExe, "devices -l", 6000);
            }

            string[] lines = raw.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
            HashSet<string> seenHw = new HashSet<string>();
            foreach (string ln in lines)
            {
                if (ln.StartsWith("List of") || ln.Trim().Length == 0) continue;
                string[] tok = ln.Trim().Split(new char[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
                if (tok.Length < 2 || tok[1] != "device") continue;
                if (tok[0].IndexOf(':') < 0 && !tok[0].StartsWith("adb-")) AutoProvisionUsb(tok[0]);

                string hw = RunCommand(AdbExe, "-s \"" + tok[0] + "\" shell getprop ro.serialno", 3000).Trim();
                if (hw.Length == 0 || hw.IndexOf(' ') >= 0 || hw.IndexOf(':') >= 0) continue;
                if (!seenHw.Add(hw)) continue;

                DeviceInfo d = new DeviceInfo();
                d.Serial = tok[0];
                d.IsWifi = d.Serial.Contains(":") || d.Serial.Contains("_adb-tls-connect");
                Match mm = Regex.Match(ln, @"model:([^\s]+)");
                d.Model = mm.Success ? mm.Groups[1].Value : "Android";
                d.FriendlyName = MapFriendlyName(d.Model, d.Serial);

                d.Sdk = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell getprop ro.build.version.sdk", 3000).Trim();
                if (string.IsNullOrEmpty(d.Sdk)) d.Sdk = "33";

                string batDump = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell dumpsys battery", 3000);
                Match bm = Regex.Match(batDump, @"level:\s*(\d+)");
                if (bm.Success) { d.Battery = bm.Groups[1].Value + "%"; int bn; if (int.TryParse(bm.Groups[1].Value, out bn)) d.BatteryNum = bn; }
                d.Charging = Regex.IsMatch(batDump, @"(AC|USB|Wireless) powered:\s*true");
                Match tm = Regex.Match(batDump, @"temperature:\s*(\d+)");
                if (tm.Success) { int tr; if (int.TryParse(tm.Groups[1].Value, out tr)) { d.TempNum = tr / 10.0; d.Temp = d.TempNum.ToString("0.0") + "°C"; } }

                string ipOut = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell ip route", 3000);
                Match ipm = Regex.Match(ipOut, @"src\s+(\d+\.\d+\.\d+\.\d+)");
                if (ipm.Success) d.Ip = ipm.Groups[1].Value;

                string pkg = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell pm list packages com.flipcover.flip_cover_hub", 3000);
                d.HasFlipGuard = pkg.Contains("com.flipcover.flip_cover_hub");
                if (d.HasFlipGuard)
                {
                    string svc = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell dumpsys activity services com.flipcover.flip_cover_hub/.SurveillanceForegroundService", 3000);
                    d.CctvRunning = svc.Contains("ServiceRecord");
                    string pk = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell dumpsys package com.flipcover.flip_cover_hub", 4000);
                    Match vm = Regex.Match(pk, @"versionName=([^\s]+)");
                    if (vm.Success) d.AppVersion = vm.Groups[1].Value;
                    string a11y = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell settings get secure enabled_accessibility_services", 3000);
                    d.RemoteReady = a11y.Contains("FlipRemoteAccessibility");
                }
                list.Add(d);
                CheckAlerts(d);
                MaybeAutoPullVideos(d, hw);
            }
            return list;
        }

        private void AutoConnectMdns()
        {
            try
            {
                string mdns = RunCommand(AdbExe, "mdns services", 5000);
                string known = RunCommand(AdbExe, "devices", 4000);
                foreach (Match m in Regex.Matches(mdns, @"_adb-tls-connect\._tcp\.?\s+(\d+\.\d+\.\d+\.\d+:\d+)"))
                {
                    string addr = m.Groups[1].Value;
                    if (known.Contains(addr)) continue;
                    string r = RunCommand(AdbExe, "connect " + addr, 5000);
                    Log("اكتشاف تلقائي " + addr + ": " + r.Trim());
                }
            }
            catch { }
        }

        private void CheckAlerts(DeviceInfo d)
        {
            string why = null;
            if (d.TempNum >= 42) why = "الحرارة عالية " + d.Temp;
            else if (d.BatteryNum >= 0 && d.BatteryNum <= 15 && !d.Charging) why = "البطارية " + d.Battery + " وهو مش على الشاحن";
            if (why == null) return;
            DateTime last;
            if (_lastAlert.TryGetValue(d.Serial, out last) && (DateTime.Now - last).TotalMinutes < 10) return;
            _lastAlert[d.Serial] = DateTime.Now;
            Log("تنبيه " + d.FriendlyName + ": " + why);
            string txt = d.FriendlyName + ": " + why;
            BeginInvoke((Action)delegate { _tray.ShowBalloonTip(8000, "تنبيه الشبح كنترول", txt, ToolTipIcon.Warning); });
        }

        private static string MapFriendlyName(string model, string serial)
        {
            string m = model.ToUpperInvariant();
            if (m.Contains("F956")) return "Galaxy Z Fold6 (الأساسي)";
            if (m.Contains("F731")) return "Galaxy Z Flip5 (المحل)";
            if (m.Contains("G975")) return "Galaxy S10+ (البيت)";
            if (m.Contains("G935")) return "Galaxy S7 Edge (تجربة)";
            if (m.Contains("X216")) return "Galaxy Tab A9+ (التابلت)";
            if (serial.Contains("RFCX817MY9P")) return "Galaxy Z Fold6";
            if (serial.Contains("R5CW7235E9N")) return "Galaxy Z Flip5";
            if (serial.Contains("R58M65NTY7J")) return "Galaxy S10+";
            if (serial.Contains("R9KXA005VXE")) return "Galaxy Tab A9+";
            return model;
        }

        // ───────────── Cards & Compact Rows Rendering ─────────────

        private List<DeviceInfo> FilteredDevices()
        {
            List<DeviceInfo> res = new List<DeviceInfo>();
            string q = _searchQuery.ToLowerInvariant();
            foreach (DeviceInfo d in _devices)
            {
                if (_filterKind == "wifi" && !d.IsWifi) continue;
                if (_filterKind == "usb" && d.IsWifi) continue;
                if (_filterKind == "rec" && !d.CctvRunning) continue;
                if (_filterKind == "chg" && !d.Charging) continue;
                if (_filterKind == "warn" && d.TempNum < 42 && (d.BatteryNum < 0 || d.BatteryNum > 15 || d.Charging)) continue;
                if (q.Length > 0)
                {
                    string hay = (d.FriendlyName + " " + d.Model + " " + d.Ip + " " + d.Serial).ToLowerInvariant();
                    if (!hay.Contains(q)) continue;
                }
                res.Add(d);
            }
            return res;
        }

        private void RenderDeviceCards()
        {
            _cardsPanel.Controls.Clear();
            List<DeviceInfo> shown = FilteredDevices();
            if (shown.Count == 0)
            {
                Card3DPanel emptyCard = new Card3DPanel
                {
                    Size = new Size(560, 118),
                    FaceColor = Pal.Card,
                    AccentColor = Pal.Primary,
                    Margin = new Padding(16)
                };
                Label empty = new Label
                {
                    Text = _devices.Count == 0
                        ? (_refreshing
                            ? "⏳ جاري البحث عن الموبايلات المتصلة بالشبكة والكابل..."
                            : "مفيش أجهزة متصلة دلوقتي.\nوصّل الموبايل بكابل USB مرة واحدة (أو تأكد من الواي فاي) واضغط «🔄 تحديث الأجهزة».")
                        : "مفيش أجهزة مطابقة للفلتر أو البحث ده.",
                    ForeColor = Pal.TextMain,
                    Font = new Font("Segoe UI", 10.5f, FontStyle.Bold),
                    Location = new Point(20, 22),
                    Size = new Size(515, 76)
                };
                emptyCard.Controls.Add(empty);
                _cardsPanel.Controls.Add(emptyCard);
                return;
            }

            foreach (DeviceInfo dev in shown)
            {
                _cardsPanel.Controls.Add(_viewMode == "rows" ? BuildDeviceRow(dev) : BuildDeviceCard(dev));
            }
        }

        private Panel BuildDeviceCard(DeviceInfo d)
        {
            DeviceInfo cap = d;
            Card3DPanel card = new Card3DPanel
            {
                Size = new Size(504, 236),
                FaceColor = Pal.Card,
                AccentColor = cap.CctvRunning ? Pal.GreenBtn : (cap.HasFlipGuard ? Pal.Primary : Pal.AmberBtn),
                AllowDrop = true,
                Margin = new Padding(8)
            };
            AttachDropAndMenu(card, cap);

            Label nameLbl = new Label { Text = d.FriendlyName, Font = new Font("Segoe UI", 11.5f, FontStyle.Bold), ForeColor = Pal.TextMain, Location = new Point(16, 14), Size = new Size(305, 24) };

            Label connBadge = new Label
            {
                Text = (d.IsWifi ? "📶 Wi-Fi" : "🔌 USB") + (d.CctvRunning ? " • ● يسجل" : ""),
                BackColor = d.CctvRunning ? Pal.GreenBtn : Color.FromArgb(224, 237, 255),
                ForeColor = d.CctvRunning ? Color.White : Color.FromArgb(29, 78, 216),
                TextAlign = ContentAlignment.MiddleCenter,
                Font = new Font("Segoe UI", 8.5f, FontStyle.Bold),
                Location = new Point(330, 14),
                Size = new Size(128, 24)
            };

            bool warn = d.TempNum >= 42 || (d.BatteryNum >= 0 && d.BatteryNum <= 15 && !d.Charging);
            Label meta = new Label
            {
                Text = "🔋 " + d.Battery + (d.Charging ? "⚡" : "") + "   •   🌡️ " + d.Temp +
                       "   •   SDK " + d.Sdk + (string.IsNullOrEmpty(d.Ip) ? "" : "   •   " + d.Ip),
                ForeColor = warn ? Pal.RedBtn : Pal.TextMuted,
                Location = new Point(16, 44),
                Size = new Size(442, 20),
                Font = new Font("Segoe UI", 9.2f)
            };

            Label fgState = new Label
            {
                Text = (d.HasFlipGuard ? ("FlipGuard v" + d.AppVersion + (d.CctvRunning ? " — المراقبة شغالة" : " — جاهز")) : "FlipGuard غير مثبّت") +
                       (d.HasFlipGuard ? (d.RemoteReady ? "  •  ✔ التحكم عن بُعد" : "  •  ✖ التحكم مقفول") : ""),
                ForeColor = d.CctvRunning ? Pal.GreenBtn : Pal.Primary,
                Location = new Point(16, 67),
                Size = new Size(442, 20),
                Font = new Font("Segoe UI", 9.2f, FontStyle.Bold)
            };

            // Row 1: 3 raised 3D primary buttons (Royal Blue / Emerald / Rose-Indigo)
            Gloss3DButton bScreen = MakeCard3DBtn("📺 الشاشة (تحكم)", Btn3DStyle.RoyalBlue, 16, 98, 152, 38, delegate { RunOrExplain("card_screen", delegate { LaunchScrcpy(cap, -1, -1, -1, -1); }); });
            Gloss3DButton bLive = MakeCard3DBtn("🎥 البث المباشر", Btn3DStyle.Emerald, 174, 98, 152, 38, delegate { RunOrExplain("card_live", delegate { LaunchCameraLive(cap); }); });
            Gloss3DButton bSurv = MakeCard3DBtn(cap.CctvRunning ? "⏹ إيقاف المراقبة" : "▶ تشغيل المراقبة",
                cap.CctvRunning ? Btn3DStyle.Rose : Btn3DStyle.Indigo, 332, 98, 152, 38, delegate { RunOrExplain("card_surv", delegate { ToggleSurveillance(cap); }); });

            // Row 2: 3D SkyLight secondary buttons
            Gloss3DButton bVid = MakeCard3DBtn("📥 الفيديو", Btn3DStyle.SkyLight, 16, 146, 106, 35, delegate { RunOrExplain("card_pull_vid", delegate { PullVideos(cap, false); }); });
            Gloss3DButton bBig = null;
            bBig = MakeCard3DBtn("📺 عرض كبير", Btn3DStyle.SkyLight, 128, 146, 124, 35, delegate { RunOrExplain("card_bigscreen", delegate { LaunchSmartView(cap, bBig); }); });
            Gloss3DButton bApp = MakeCard3DBtn("📱 التطبيق", Btn3DStyle.SkyLight, 258, 146, 114, 35, delegate { LaunchFlipGuard(cap); });
            Gloss3DButton bMore = null;
            bMore = MakeCard3DBtn("••• المزيد", Btn3DStyle.SkyLight, 378, 146, 106, 35, delegate
            {
                RunOrExplain("card_more", delegate { BuildDeviceMenu(cap).Show(bMore, new Point(0, bMore.Height)); });
            });

            Label dropHint = new Label
            {
                Text = "اسحب أي ملف أو صورة وأفلته فوق الكارت لإرساله للموبايل مباشرة",
                ForeColor = Pal.TextMuted,
                Location = new Point(16, 194),
                Size = new Size(442, 20),
                Font = new Font("Segoe UI", 8.4f)
            };

            card.Controls.AddRange(new Control[] { nameLbl, connBadge, meta, fgState, bScreen, bLive, bSurv, bVid, bBig, bApp, bMore, dropHint });
            return card;
        }

        private Panel BuildDeviceRow(DeviceInfo d)
        {
            DeviceInfo cap = d;
            Card3DPanel row = new Card3DPanel
            {
                Size = new Size(948, 60),
                FaceColor = Pal.Card,
                AccentColor = cap.CctvRunning ? Pal.GreenBtn : Pal.Primary,
                AllowDrop = true,
                Margin = new Padding(6, 4, 6, 4)
            };
            AttachDropAndMenu(row, cap);

            Label nm = new Label { Text = (cap.CctvRunning ? "🟢 " : "🔵 ") + cap.FriendlyName, Font = new Font("Segoe UI", 9.6f, FontStyle.Bold), ForeColor = Pal.TextMain, Location = new Point(12, 18), Size = new Size(212, 22) };
            Label info = new Label { Text = "🔋" + cap.Battery + (cap.Charging ? "⚡" : "") + " • 🌡️" + cap.Temp + " • " + (string.IsNullOrEmpty(cap.Ip) ? cap.Serial : cap.Ip) + " • v" + cap.AppVersion, ForeColor = Pal.TextMuted, Location = new Point(228, 19), Size = new Size(288, 20), Font = new Font("Segoe UI", 8.8f) };

            Gloss3DButton bScr = MakeCard3DBtn("📺 الشاشة", Btn3DStyle.RoyalBlue, 522, 12, 90, 36, delegate { RunOrExplain("card_screen", delegate { LaunchScrcpy(cap, -1, -1, -1, -1); }); });
            Gloss3DButton bLive = MakeCard3DBtn("🎥 بث", Btn3DStyle.Emerald, 618, 12, 74, 36, delegate { RunOrExplain("card_live", delegate { LaunchCameraLive(cap); }); });
            Gloss3DButton bSrv = MakeCard3DBtn(cap.CctvRunning ? "⏹ أوقف" : "▶ راقب", cap.CctvRunning ? Btn3DStyle.Rose : Btn3DStyle.Indigo, 698, 12, 82, 36, delegate { RunOrExplain("card_surv", delegate { ToggleSurveillance(cap); }); });
            Gloss3DButton bVid = MakeCard3DBtn("📥 فيديو", Btn3DStyle.SkyLight, 786, 12, 80, 36, delegate { RunOrExplain("card_pull_vid", delegate { PullVideos(cap, false); }); });
            Gloss3DButton bMore = null;
            bMore = MakeCard3DBtn("•••", Btn3DStyle.SkyLight, 872, 12, 60, 36, delegate { BuildDeviceMenu(cap).Show(bMore, new Point(0, bMore.Height)); });

            row.Controls.AddRange(new Control[] { nm, info, bScr, bLive, bSrv, bVid, bMore });
            return row;
        }

        private void AttachDropAndMenu(Panel p, DeviceInfo cap)
        {
            p.DragEnter += delegate(object s0, DragEventArgs e0)
            {
                e0.Effect = e0.Data.GetDataPresent(DataFormats.FileDrop) ? DragDropEffects.Copy : DragDropEffects.None;
            };
            p.DragDrop += delegate(object sndr, DragEventArgs e1)
            {
                string[] files = e1.Data.GetData(DataFormats.FileDrop) as string[];
                if (files != null) PushFiles(cap, files);
            };
            p.ContextMenuStrip = BuildDeviceMenu(cap);
        }

        private Gloss3DButton MakeCard3DBtn(string txt, Btn3DStyle kind, int x, int y, int w, int h, EventHandler act)
        {
            Gloss3DButton b = new Gloss3DButton
            {
                Text = txt,
                Kind = kind,
                Font = new Font("Segoe UI", 8.8f, FontStyle.Bold),
                Location = new Point(x, y),
                Size = new Size(w, h)
            };
            b.Click += act;
            return b;
        }

        // ───────────── Device Commands & Provisioning ─────────────

        private ContextMenuStrip BuildDeviceMenu(DeviceInfo d)
        {
            DeviceInfo cap = d;
            ContextMenuStrip m = new ContextMenuStrip { RightToLeft = RightToLeft.Yes };
            m.Items.Add("تحديث/تثبيت APK + فتح كل الأذونات", null, delegate { UpdateApkAndGrant(cap); });
            m.Items.Add("📲 دفع إعدادات تليجرام وGemini للجهاز", null, delegate { PushConfigToDevice(cap.Serial, cap.FriendlyName); });
            m.Items.Add("سحب الوشوش والأرشيف", null, delegate { PullFacesAndArchive(cap); });
            m.Items.Add("سحب الصور الجديدة (استوديو)", null, delegate { PullStudio(cap, false); });
            m.Items.Add(new ToolStripSeparator());
            m.Items.Add("لقطة شاشة", null, delegate { Screenshot(cap); });
            m.Items.Add("تسجيل الشاشة 30 ثانية", null, delegate { RecordScreen(cap); });
            m.Items.Add("فحص الصحة", null, delegate { HealthCheck(cap, true); });
            m.Items.Add("إرسال ملف للموبايل", null, delegate { PushFileToDevice(cap); });
            m.Items.Add("منح كل الأذونات وإمكانية الوصول", null, delegate
            {
                ThreadPool.QueueUserWorkItem(delegate { GrantAllPermissionsAndAccessibility(cap.Serial); RefreshDevicesAsync(); });
            });
            m.Items.Add("نسخ IP", null, delegate { if (!string.IsNullOrEmpty(cap.Ip)) { Clipboard.SetText(cap.Ip); Log("اتنسخ IP: " + cap.Ip); } });
            return m;
        }

        private void LaunchScrcpy(DeviceInfo d, int x, int y, int w, int h)
        {
            int sdkNum = 33; int.TryParse(d.Sdk, out sdkNum);
            string extra = sdkNum < 33 ? " --no-audio" : "";
            string geom = (w > 0 && h > 0) ? (" --window-x=" + x + " --window-y=" + y + " --window-width=" + w + " --window-height=" + h) : "";
            string args = "-s \"" + d.Serial + "\" --window-title \"" + d.FriendlyName + "\" --max-size=1080" + extra + geom;
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo(ScrcpyExe, args) { UseShellExecute = false, CreateNoWindow = true };
                psi.EnvironmentVariables["ADB"] = AdbExe;
                Process.Start(psi);
                Log("تم فتح شاشة: " + d.FriendlyName);
            }
            catch (Exception ex) { Log("فشل تشغيل scrcpy: " + ex.Message); }
        }

        private void OpenAllScreensTiled()
        {
            if (_devices.Count == 0) { Log("لا توجد أجهزة متصلة لفتحها."); return; }
            Rectangle area = Screen.PrimaryScreen.WorkingArea;
            int count = _devices.Count;
            int cols = count <= 2 ? count : (count <= 4 ? 2 : 3);
            int rows = (int)Math.Ceiling(count / (double)cols);
            int cellW = area.Width / cols;
            int cellH = area.Height / rows;
            for (int i = 0; i < count; i++)
            {
                int r = i / cols; int c = i % cols;
                LaunchScrcpy(_devices[i], area.Left + c * cellW, area.Top + r * cellH, cellW, cellH);
                Thread.Sleep(250);
            }
        }

        private void LaunchFlipGuard(DeviceInfo d)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                string outp = RunCommandWithReconnect(d, "shell am start -n com.flipcover.flip_cover_hub/.MainActivity", 5000);
                Log("فتح FlipGuard على " + d.FriendlyName + ": " + outp.Trim());
            });
        }

        private void LaunchCameraLive(DeviceInfo d)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                RunCommandWithReconnect(d, "shell am start -n com.flipcover.flip_cover_hub/.MainActivity", 4000);
                Thread.Sleep(700);
                BeginInvoke((Action)delegate { LaunchScrcpy(d, -1, -1, -1, -1); });
                Log("تم فتح بث الكاميرا المباشر على " + d.FriendlyName);
            });
        }

        private void LaunchSmartView(DeviceInfo d, Control anchor)
        {
            ContextMenuStrip cm = new ContextMenuStrip { RightToLeft = RightToLeft.Yes };
            cm.Items.Add("📺 عرض شاشة الموبايل ملء الشاشة هنا (PC/TV)", null, delegate
            {
                int sdkNum = 33; int.TryParse(d.Sdk, out sdkNum);
                string extra = sdkNum < 33 ? " --no-audio" : "";
                string args = "-s \"" + d.Serial + "\" --fullscreen --window-title \"" + d.FriendlyName + " - Big Screen\" --max-size=1920" + extra;
                try
                {
                    ProcessStartInfo psi = new ProcessStartInfo(ScrcpyExe, args) { UseShellExecute = false, CreateNoWindow = true };
                    psi.EnvironmentVariables["ADB"] = AdbExe;
                    Process.Start(psi);
                    Log("تم فتح " + d.FriendlyName + " بملء الشاشة على الشاشة الكبيرة");
                }
                catch (Exception ex) { Log("فشل ملء الشاشة: " + ex.Message); }
            });
            cm.Items.Add("📡 فتح Smart View على الموبايل (بث للتلفزيون)", null, delegate
            {
                ThreadPool.QueueUserWorkItem(delegate
                {
                    string outp = RunCommandWithReconnect(d, "shell am start -n com.samsung.android.smartmirroring/.MainActivity", 5000);
                    if (outp.Contains("Error") || outp.Contains("Exception")) RunCommandWithReconnect(d, "shell am start -a android.settings.CAST_SETTINGS", 5000);
                    Log("تم فتح Smart View على " + d.FriendlyName);
                });
            });
            cm.Show(anchor, new Point(0, anchor.Height));
        }

        private void ToggleSurveillance(DeviceInfo d)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                if (d.CctvRunning)
                {
                    RunCommandWithReconnect(d, "shell am startservice -n com.flipcover.flip_cover_hub/.SurveillanceForegroundService -a com.flipcover.flip_cover_hub.ACTION_STOP", 5000);
                    Log("تم إرسال أمر إيقاف المراقبة على " + d.FriendlyName);
                }
                else
                {
                    RunCommandWithReconnect(d, "shell am start -n com.flipcover.flip_cover_hub/.MainActivity", 4000);
                    Thread.Sleep(900);
                    RunCommandWithReconnect(d, "shell am start-foreground-service -n com.flipcover.flip_cover_hub/.SurveillanceForegroundService", 5000);
                    Log("تم تشغيل المراقبة الخلفية على " + d.FriendlyName);
                }
                Thread.Sleep(700);
                RefreshDevicesAsync();
            });
        }

        private static string RunCommandWithReconnect(DeviceInfo d, string shellArgs, int timeoutMs)
        {
            string outp = RunCommand(AdbExe, "-s \"" + d.Serial + "\" " + shellArgs, timeoutMs);
            bool dropped = outp.Contains("error: closed") || outp.Contains("error: device '") || outp.Contains("error: device offline");
            bool isWifi = d.Serial.Contains(":") || d.Serial.Contains("_adb-tls-connect");
            if (dropped && isWifi) { RunCommand(AdbExe, "connect " + d.Serial, 4000); outp = RunCommand(AdbExe, "-s \"" + d.Serial + "\" " + shellArgs, timeoutMs); }
            return outp;
        }

        private void PushAllConfigToConnectedPhones()
        {
            foreach (DeviceInfo d in _devices)
            {
                if (d.HasFlipGuard) PushConfigToDevice(d.Serial, d.FriendlyName);
            }
        }

        private void PushGeminiKeyToAll(string key)
        {
            CloudProfile.Current.GeminiKey = key;
            CloudProfile.SaveLocal();
            PushAllConfigToConnectedPhones();
        }

        private void PushConfigToDevice(string serial, string label)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                SyncedPrefs p = CloudProfile.Current;
                StringBuilder cmd = new StringBuilder("shell am broadcast -n com.flipcover.flip_cover_hub/.ProvisionReceiver -a com.flipcover.flip_cover_hub.ACTION_PROVISION --ez keepAdb true --ez onboardingDone true");
                if (!string.IsNullOrEmpty(p.TgToken)) cmd.Append(" --es tgToken \"").Append(p.TgToken.Replace("\"", "")).Append("\"");
                if (!string.IsNullOrEmpty(p.TgChatId)) cmd.Append(" --es tgChatId \"").Append(p.TgChatId.Replace("\"", "")).Append("\"");
                if (!string.IsNullOrEmpty(p.GeminiKey)) cmd.Append(" --es geminiKey \"").Append(p.GeminiKey.Replace("\"", "")).Append("\"");
                RunCommand(AdbExe, "-s \"" + serial + "\" " + cmd.ToString(), 5000);
                Log("تم دفع الإعدادات (تليجرام + Gemini + ADB) إلى " + (string.IsNullOrEmpty(label) ? serial : label));
            });
        }

        private void UpdateApkAndGrant(DeviceInfo d)
        {
            string apk = File.Exists(DefaultApk) ? DefaultApk : "";
            if (string.IsNullOrEmpty(apk))
            {
                using (OpenFileDialog ofd = new OpenFileDialog { Filter = "Android APK|*.apk", Title = "اختر ملف FlipGuard.apk للتثبيت" })
                {
                    if (ofd.ShowDialog() != DialogResult.OK) return;
                    apk = ofd.FileName;
                }
            }
            ThreadPool.QueueUserWorkItem(delegate
            {
                Log("تثبيت وتحديث FlipGuard على " + d.FriendlyName + " ...");
                string res = RunCommand(AdbExe, "-s \"" + d.Serial + "\" install -r -g \"" + apk + "\"", 90000);
                Log("تثبيت " + d.FriendlyName + ": " + res.Trim());
                GrantAllPermissionsAndAccessibility(d.Serial);
                PushConfigToDevice(d.Serial, d.FriendlyName);
                RefreshDevicesAsync();
            });
        }

        private void GrantAllPermissionsAndAccessibility(string serial)
        {
            string[] perms = new string[] {
                "android.permission.CAMERA",
                "android.permission.RECORD_AUDIO",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.READ_MEDIA_IMAGES",
                "android.permission.READ_MEDIA_VIDEO",
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.WRITE_EXTERNAL_STORAGE",
                "android.permission.WRITE_SECURE_SETTINGS"
            };
            foreach (string p in perms) RunCommand(AdbExe, "-s \"" + serial + "\" shell pm grant com.flipcover.flip_cover_hub " + p, 3000);

            RunCommand(AdbExe, "-s \"" + serial + "\" shell appops set com.flipcover.flip_cover_hub WRITE_SETTINGS allow", 3000);
            RunCommand(AdbExe, "-s \"" + serial + "\" shell appops set com.flipcover.flip_cover_hub SYSTEM_ALERT_WINDOW allow", 3000);
            RunCommand(AdbExe, "-s \"" + serial + "\" shell appops set com.flipcover.flip_cover_hub REQUEST_INSTALL_PACKAGES allow", 3000);
            RunCommand(AdbExe, "-s \"" + serial + "\" shell appops set com.flipcover.flip_cover_hub RUN_IN_BACKGROUND allow", 3000);
            RunCommand(AdbExe, "-s \"" + serial + "\" shell settings put global adb_wifi_enabled 1", 3000);
            RunCommand(AdbExe, "-s \"" + serial + "\" shell cmd deviceidle whitelist +com.flipcover.flip_cover_hub", 3000);

            string cur = RunCommand(AdbExe, "-s \"" + serial + "\" shell settings get secure enabled_accessibility_services", 3000).Trim();
            string svcName = "com.flipcover.flip_cover_hub/.FlipRemoteAccessibility";
            if (!cur.Contains("FlipRemoteAccessibility"))
            {
                string next = (string.IsNullOrEmpty(cur) || cur == "null") ? svcName : (cur + ":" + svcName);
                RunCommand(AdbExe, "-s \"" + serial + "\" shell settings put secure enabled_accessibility_services \"" + next + "\"", 3000);
                RunCommand(AdbExe, "-s \"" + serial + "\" shell settings put secure accessibility_enabled 1", 3000);
                Log("تم تفعيل إمكانية الوصول والأذونات الكاملة تلقائياً.");
            }
        }

        private readonly HashSet<string> _provisioned = new HashSet<string>();
        private readonly HashSet<string> _wirelessDone = new HashSet<string>();
        private readonly Dictionary<string, DateTime> _wirelessLastTry = new Dictionary<string, DateTime>();

        private void AutoProvisionUsb(string serial)
        {
            bool firstTime;
            lock (_provisioned) { firstTime = _provisioned.Add(serial); }
            try
            {
                if (firstTime)
                {
                    Log("موبايل جديد بالكابل (" + serial + "): تجهيز كامل تلقائي...");
                    string pkg = RunCommand(AdbExe, "-s \"" + serial + "\" shell pm list packages com.flipcover.flip_cover_hub", 4000);
                    if (!pkg.Contains("com.flipcover.flip_cover_hub") && File.Exists(DefaultApk))
                    {
                        string res = RunCommand(AdbExe, "-s \"" + serial + "\" install -r -g \"" + DefaultApk + "\"", 120000);
                        Log("تثبيت FlipGuard على " + serial + ": " + res.Trim());
                    }
                    GrantAllPermissionsAndAccessibility(serial);
                    PushConfigToDevice(serial, serial);
                }
                if (_wirelessDone.Contains(serial)) return;
                DateTime last;
                if (_wirelessLastTry.TryGetValue(serial, out last) && (DateTime.Now - last).TotalSeconds < 25) return;
                _wirelessLastTry[serial] = DateTime.Now;
                string route = RunCommand(AdbExe, "-s \"" + serial + "\" shell ip route", 3000);
                Match m = Regex.Match(route, @"dev wlan0[^\r\n]*src\s+(\d+\.\d+\.\d+\.\d+)");
                RunCommand(AdbExe, "-s \"" + serial + "\" shell settings put global wifi_sleep_policy 2", 3000);
                RunCommand(AdbExe, "-s \"" + serial + "\" shell settings put global adb_enabled 1", 3000);
                RunCommand(AdbExe, "-s \"" + serial + "\" tcpip 5555", 5000);
                if (m.Success)
                {
                    Thread.Sleep(2500);
                    Log("اتصال لاسلكي " + m.Groups[1].Value + ": " + RunCommand(AdbExe, "connect " + m.Groups[1].Value + ":5555", 6000).Trim());
                    RememberWireless(m.Groups[1].Value + ":5555");
                    _wirelessDone.Add(serial);
                    Log("التجهيز خلص: تقدر تشيل الكابل.");
                }
            }
            catch { }
        }

        private void OpenArchiveFolder()
        {
            Directory.CreateDirectory(ArchiveDir);
            Process.Start("explorer.exe", ArchiveDir);
        }

        private void ConnectManualIp()
        {
            string target = _ipConnectBox.Text.Trim();
            if (target.Length < 7) return;
            ThreadPool.QueueUserWorkItem(delegate
            {
                string outp = RunCommand(AdbExe, "connect " + target, 6000);
                Log("ADB Connect (" + target + "): " + outp.Trim());
                if (outp.Contains("connected")) RememberWireless(target);
                RefreshDevicesAsync();
            });
        }

        private static string Safe(string s) { return Regex.Replace(s, @"[^a-zA-Z0-9_\-\u0600-\u06FF ]", "_").Trim(); }
        private static string Sh(DeviceInfo d, string cmd, int ms) { return RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell " + cmd, ms); }

        private void PullFacesAndArchive(DeviceInfo d)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                string dest = Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Faces");
                Directory.CreateDirectory(dest);
                string outp = RunCommand(AdbExe, "-s \"" + d.Serial + "\" pull \"/sdcard/Pictures/FlipGuard/Faces/.\" \"" + dest + "\"", 25000);
                Log("أرشيف الوشوش " + d.FriendlyName + ": " + outp.Replace("\r", " ").Replace("\n", " ").Trim());
                try { Process.Start("explorer.exe", dest); } catch { }
            });
        }

        private void PushFileToDevice(DeviceInfo d)
        {
            using (OpenFileDialog ofd = new OpenFileDialog { Title = "اختر ملفاً لإرساله إلى " + d.FriendlyName })
            {
                if (ofd.ShowDialog() != DialogResult.OK) return;
                PushFiles(d, new string[] { ofd.FileName });
            }
        }

        private void PushFiles(DeviceInfo d, string[] files)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                foreach (string f in files)
                {
                    if (!File.Exists(f)) continue;
                    string res = RunCommand(AdbExe, "-s \"" + d.Serial + "\" push \"" + f + "\" \"/sdcard/Download/" + Path.GetFileName(f) + "\"", 120000);
                    Log("إرسال " + Path.GetFileName(f) + " ← " + d.FriendlyName + ": " + res.Trim());
                }
            });
        }

        private void Screenshot(DeviceInfo d)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                string dir = Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Screens");
                Directory.CreateDirectory(dir);
                string local = Path.Combine(dir, DateTime.Now.ToString("yyyyMMdd_HHmmss") + ".png");
                Sh(d, "screencap -p /sdcard/shabh_shot.png", 8000);
                string r = RunCommand(AdbExe, "-s \"" + d.Serial + "\" pull /sdcard/shabh_shot.png \"" + local + "\"", 15000);
                Sh(d, "rm /sdcard/shabh_shot.png", 3000);
                if (File.Exists(local)) { Log("لقطة شاشة " + d.FriendlyName + ": " + local); try { Process.Start(local); } catch { } }
                else Log("فشلت اللقطة: " + r.Trim());
            });
        }

        private void RecordScreen(DeviceInfo d)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                string dir = Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Screens");
                Directory.CreateDirectory(dir);
                string local = Path.Combine(dir, DateTime.Now.ToString("yyyyMMdd_HHmmss") + ".mp4");
                Log("بيسجل شاشة " + d.FriendlyName + " 30 ثانية...");
                Sh(d, "screenrecord --time-limit 30 /sdcard/shabh_rec.mp4", 45000);
                RunCommand(AdbExe, "-s \"" + d.Serial + "\" pull /sdcard/shabh_rec.mp4 \"" + local + "\"", 60000);
                Sh(d, "rm /sdcard/shabh_rec.mp4", 3000);
                Log(File.Exists(local) ? ("تم حفظ تسجيل الشاشة: " + local) : "فشل تسجيل الشاشة");
            });
        }

        private void HealthCheck(DeviceInfo d, bool show)
        {
            StringBuilder sb = new StringBuilder();
            sb.AppendLine(d.FriendlyName + " (" + d.Serial + ")");
            Action<bool, string> row = delegate(bool ok, string label) { sb.AppendLine((ok ? "  ✔ " : "  ✖ ") + label); };
            row(true, "ADB متصل " + (d.IsWifi ? "(واي فاي)" : "(كابل)"));
            row(d.TempNum < 42, "الحرارة " + d.Temp);
            row(d.BatteryNum < 0 || d.BatteryNum > 15 || d.Charging, "البطارية " + d.Battery + (d.Charging ? " (بتشحن)" : ""));
            string ping = Sh(d, "ping -c 1 -W 2 8.8.8.8", 6000);
            row(ping.Contains("1 received") || ping.Contains("1 packets received"), "الإنترنت شغال");
            row(d.HasFlipGuard, d.HasFlipGuard ? ("FlipGuard v" + d.AppVersion) : "FlipGuard غير مثبّت");
            if (d.HasFlipGuard)
            {
                row(d.RemoteReady, "التحكم عن بُعد");
                row(d.CctvRunning, "المراقبة الخلفية");
            }
            string text = sb.ToString();
            Log(text.Replace("\r\n", " | "));
            if (show) BeginInvoke((Action)delegate { MessageBox.Show(this, text, "فحص الصحة", MessageBoxButtons.OK, MessageBoxIcon.Information); });
        }

        private void ExportLog()
        {
            using (SaveFileDialog sfd = new SaveFileDialog { Filter = "Text|*.txt", FileName = "ShabhControl_log_" + DateTime.Now.ToString("yyyyMMdd_HHmm") + ".txt" })
            {
                if (sfd.ShowDialog() != DialogResult.OK) return;
                File.WriteAllText(sfd.FileName, _logBox.Text, Encoding.UTF8);
                Log("اتصدّر السجل: " + sfd.FileName);
            }
        }

        private void PullStudio(DeviceInfo d, bool silent)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                int got = 0;
                string[] roots = new string[] { "/sdcard/DCIM/Camera", "/sdcard/Pictures/FlipGuard" };
                foreach (string root in roots)
                {
                    string[] names = Sh(d, "ls -1 " + root, 8000).Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
                    foreach (string nm in names)
                    {
                        string n = nm.Trim();
                        if (n.Length < 5 || n.IndexOf('.') < 0 || n.StartsWith("ls:")) continue;
                        Match dm = Regex.Match(n, @"(20\d{2})(\d{2})(\d{2})");
                        string day = dm.Success ? (dm.Groups[1].Value + "-" + dm.Groups[2].Value + "-" + dm.Groups[3].Value) : "other";
                        string dir = Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Media", day);
                        string local = Path.Combine(dir, n);
                        if (File.Exists(local)) continue;
                        Directory.CreateDirectory(dir);
                        RunCommand(AdbExe, "-s \"" + d.Serial + "\" pull -a \"" + root + "/" + n + "\" \"" + local + "\"", 60000);
                        got++;
                        if (got >= 300) break;
                    }
                    if (got >= 300) break;
                }
                Log("استوديو " + d.FriendlyName + ": اتسحب " + got + " ملف جديد");
                if (!silent) { try { Process.Start("explorer.exe", Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Media")); } catch { } }
            });
        }

        private void MaybeAutoPullVideos(DeviceInfo d, string hwSerial)
        {
            if (!CloudProfile.Current.AutoPullVideos || !d.HasFlipGuard) return;
            bool firstConnect;
            lock (_pulledOnConnect) { firstConnect = _pulledOnConnect.Add(hwSerial); }
            DateTime last;
            bool due;
            lock (_lastVideoPull)
            {
                due = firstConnect || !_lastVideoPull.TryGetValue(hwSerial, out last) || (DateTime.Now - last).TotalMinutes >= 15;
                if (due) _lastVideoPull[hwSerial] = DateTime.Now;
            }
            if (due) PullVideos(d, true);
        }

        private void PullVideos(DeviceInfo d, bool silent)
        {
            ThreadPool.QueueUserWorkItem(delegate
            {
                int got = 0;
                long nowEpoch = 0;
                long.TryParse(Sh(d, "date +%s", 3000).Trim(), out nowEpoch);
                string listing = Sh(d, "find /sdcard/Movies/FlipSurveillance /sdcard/FlipSurveillance -type f -name '*.mp4' 2>/dev/null", 10000);
                string[] paths = listing.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries);
                foreach (string rawPath in paths)
                {
                    string remote = rawPath.Trim();
                    if (!remote.StartsWith("/") || !remote.EndsWith(".mp4", StringComparison.OrdinalIgnoreCase)) continue;
                    string n = Path.GetFileName(remote);
                    if (nowEpoch > 0)
                    {
                        long mtime = 0;
                        if (long.TryParse(Sh(d, "stat -c %Y \"" + remote + "\"", 3000).Trim(), out mtime) && (nowEpoch - mtime) < 60) continue;
                    }
                    Match dm = Regex.Match(n, @"(20\d{2})(\d{2})(\d{2})");
                    string day = dm.Success ? (dm.Groups[1].Value + "-" + dm.Groups[2].Value + "-" + dm.Groups[3].Value) : "other";
                    string dir = Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Videos", day);
                    string local = Path.Combine(dir, n);
                    if (File.Exists(local)) continue;
                    Directory.CreateDirectory(dir);
                    RunCommand(AdbExe, "-s \"" + d.Serial + "\" pull -a \"" + remote + "\" \"" + local + "\"", 180000);
                    if (File.Exists(local)) got++;
                    if (got >= 30) break;
                }
                if (got > 0 || !silent) Log("فيديوهات " + d.FriendlyName + ": اتنسخ " + got + " فيديو جديد (بدون حذف)");
                // Auto-pull face shots into Faces\<date>\ alongside Videos.
                try
                {
                    int faceGot = 0;
                    string faceList = Sh(d, "find /sdcard/Pictures/FlipGuard/Faces -type f -name '*.jpg' 2>/dev/null", 10000);
                    foreach (string rawF in faceList.Split(new char[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries))
                    {
                        string rf = rawF.Trim();
                        if (!rf.StartsWith("/") || !rf.EndsWith(".jpg", StringComparison.OrdinalIgnoreCase)) continue;
                        string fn = Path.GetFileName(rf);
                        Match fm = Regex.Match(fn, @"(20\d{2})(\d{2})(\d{2})");
                        string fday = fm.Success ? (fm.Groups[1].Value + "-" + fm.Groups[2].Value + "-" + fm.Groups[3].Value) : "other";
                        string fdir = Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Faces", fday);
                        string flocal = Path.Combine(fdir, fn);
                        if (File.Exists(flocal)) continue;
                        Directory.CreateDirectory(fdir);
                        RunCommand(AdbExe, "-s \"" + d.Serial + "\" pull -a \"" + rf + "\" \"" + flocal + "\"", 30000);
                        if (File.Exists(flocal)) faceGot++;
                        if (faceGot >= 100) break;
                    }
                    if (faceGot > 0) Log("وشوش " + d.FriendlyName + ": اتنسخ " + faceGot + " صورة وش جديدة");
                }
                catch { }
                if (!silent) { try { Process.Start("explorer.exe", Path.Combine(ArchiveDir, Safe(d.FriendlyName), "Videos")); } catch { } }
            });
        }

        private void CheckSelfUpdate()
        {
            try
            {
                string src = @"D:\ShabhControl\Program.cs";
                string exe = Assembly.GetExecutingAssembly().Location;
                if (!File.Exists(src) || !File.Exists(exe)) return;
                bool available = File.GetLastWriteTimeUtc(src) > File.GetLastWriteTimeUtc(exe);
                if (available == _selfUpdateBtn.Visible) return;
                _selfUpdateBtn.Visible = available;
            }
            catch { }
        }

        private void ApplySelfUpdate()
        {
            try
            {
                int pid = Process.GetCurrentProcess().Id;
                string helper = Path.Combine(Path.GetTempPath(), "ShabhControl_Update_" + pid + ".bat");
                string script = "@echo off\r\n:wait\r\ntasklist /fi \"PID eq " + pid + "\" | find \"" + pid + "\" >nul\r\nif not errorlevel 1 (timeout /t 1 >nul & goto wait)\r\ncall \"D:\\ShabhControl\\build.bat\"\r\nstart \"\" \"D:\\ShabhControl\\ShabhControl.exe\"\r\ndel \"%~f0\"\r\n";
                File.WriteAllText(helper, script, Encoding.ASCII);
                Process.Start(new ProcessStartInfo("cmd.exe", "/c \"" + helper + "\"") { WindowStyle = ProcessWindowStyle.Hidden, UseShellExecute = true });
                Application.Exit();
            }
            catch (Exception ex) { Log("فشل التحديث: " + ex.Message); }
        }

        private void MirrorNotifications()
        {
            if (!CloudProfile.Current.MirrorNotif || _mirrorBusy || _devices == null || _devices.Count == 0) return;
            _mirrorBusy = true;
            List<DeviceInfo> devs = new List<DeviceInfo>(_devices);
            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    foreach (DeviceInfo d in devs)
                    {
                        string dump = RunCommand(AdbExe, "-s \"" + d.Serial + "\" shell dumpsys notification --noredact", 12000);
                        bool first = _seededDevices.Add(d.Serial);
                        string[] recs = dump.Split(new string[] { "NotificationRecord(" }, StringSplitOptions.None);
                        for (int i = 1; i < recs.Length; i++)
                        {
                            string r = recs[i];
                            Match km = Regex.Match(r, @"key=([^\s:]+)");
                            Match pm = Regex.Match(r, @"pkg=([\w\.]+)");
                            if (!km.Success || !pm.Success) continue;
                            string pkg = pm.Groups[1].Value;
                            if (pkg == "android" || pkg.StartsWith("com.android.systemui") || pkg == "com.flipcover.flip_cover_hub") continue;
                            if (Regex.IsMatch(r, @"FOREGROUND_SERVICE|ONGOING_EVENT")) continue;
                            string id = d.Serial + "|" + km.Groups[1].Value + "|" + Regex.Match(r, @"when=(\d+)").Groups[1].Value;
                            if (!_seenNotifs.Add(id) || first) continue;
                            string title = ExtractField(r, "android.title");
                            string text = ExtractField(r, "android.text");
                            if (title.Length == 0 && text.Length == 0) continue;
                            Log("إشعار " + d.FriendlyName + ": " + title + " - " + text);
                            try { BeginInvoke((Action)delegate { _tray.ShowBalloonTip(5000, title.Length > 0 ? title : pkg, text + " [" + d.FriendlyName + "]", ToolTipIcon.Info); }); } catch { }
                        }
                        if (_seenNotifs.Count > 5000) _seenNotifs.Clear();
                    }
                }
                catch { }
                finally { _mirrorBusy = false; }
            });
        }

        private static string ExtractField(string rec, string name)
        {
            Match m = Regex.Match(rec, Regex.Escape(name) + @"=(?:\w+ \()?([^\r\n]*)");
            if (!m.Success) return "";
            string v = m.Groups[1].Value.Trim();
            if (v.EndsWith(")")) v = v.Substring(0, v.Length - 1);
            if (v == "null") return "";
            return v.Length > 120 ? v.Substring(0, 120) : v;
        }

        private void AutoBackupTick()
        {
            if (!CloudProfile.Current.AutoBackup || (DateTime.Now - _lastBackup).TotalMinutes < 60) return;
            if (_devices == null || _devices.Count == 0) return;
            _lastBackup = DateTime.Now;
            foreach (DeviceInfo d in _devices) PullStudio(d, true);
        }

        private void SendClipboardToAll()
        {
            string t = Clipboard.ContainsText() ? Clipboard.GetText() : "";
            if (t.Length == 0) { Log("حافظة الكمبيوتر فاضية."); return; }
            string tmp = Path.Combine(Path.GetTempPath(), "PC_Clipboard.txt");
            File.WriteAllText(tmp, t, new UTF8Encoding(false));
            ThreadPool.QueueUserWorkItem(delegate
            {
                foreach (DeviceInfo d in _devices)
                {
                    RunCommand(AdbExe, "-s \"" + d.Serial + "\" push \"" + tmp + "\" /sdcard/Download/PC_Clipboard.txt", 15000);
                    Log("اتنسخ للحافظة في " + d.FriendlyName);
                }
            });
        }

        private static string RunCommand(string exe, string args, int timeoutMs)
        {
            try
            {
                ProcessStartInfo psi = new ProcessStartInfo(exe, args)
                {
                    UseShellExecute = false,
                    RedirectStandardOutput = true,
                    RedirectStandardError = true,
                    CreateNoWindow = true,
                    StandardOutputEncoding = Encoding.UTF8
                };
                using (Process p = Process.Start(psi))
                {
                    System.Threading.Tasks.Task<string> outT = p.StandardOutput.ReadToEndAsync();
                    System.Threading.Tasks.Task<string> errT = p.StandardError.ReadToEndAsync();
                    if (!p.WaitForExit(timeoutMs)) { try { p.Kill(); p.WaitForExit(2000); } catch { } }
                    StringBuilder sb = new StringBuilder();
                    if (outT.Wait(1500)) sb.Append(outT.Result);
                    string err = errT.Wait(500) ? errT.Result : "";
                    if (sb.Length == 0 && !string.IsNullOrEmpty(err)) sb.Append(err);
                    return sb.ToString();
                }
            }
            catch (Exception ex) { return "ERR: " + ex.Message; }
        }
    }
}
