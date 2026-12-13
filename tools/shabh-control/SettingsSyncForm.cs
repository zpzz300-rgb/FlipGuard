// «⚙️ الضبط والسحابة والنقل» — Owner Cloud Profile Sync + Telegram/Gemini/Archive setup +
// Push settings over ADB to phones + One-click Single-File Installer builder.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Drawing;
using System.Threading;
using System.Windows.Forms;

namespace ShabhControl
{
    public class SettingsSyncForm : Form
    {
        private readonly Action _onApplied;
        private readonly Action _onPushToPhones;
        private readonly Action _onBuildSetup;

        private TextBox _emailBox;
        private TextBox _passBox;
        private Label _authLbl;
        private TextBox _tgTokenBox;
        private TextBox _tgChatBox;
        private TextBox _geminiBox;
        private TextBox _myCloudIpBox;
        private TextBox _archiveBox;
        private CheckBox _chkPullVid;
        private CheckBox _chkMirror;
        private CheckBox _chkBackup;
        private Label _syncLbl;

        public SettingsSyncForm(Action onApplied, Action onPushToPhones, Action onBuildSetup)
        {
            _onApplied = onApplied;
            _onPushToPhones = onPushToPhones;
            _onBuildSetup = onBuildSetup;

            Text = "⚙️ الضبط والمزامنة السحابية والنقل لكمبيوتر تاني";
            Size = new Size(720, 620);
            MinimumSize = new Size(600, 500);
            StartPosition = FormStartPosition.CenterParent;
            RightToLeft = RightToLeft.Yes;
            RightToLeftLayout = true;
            BackColor = Color.White;
            ForeColor = Color.FromArgb(15, 23, 42);
            Font = new Font("Segoe UI", 9.5f);

            BuildUi();
            LoadValues();
        }

        private void BuildUi()
        {
            Panel scroll = new Panel { Dock = DockStyle.Fill, AutoScroll = true, Padding = new Padding(16) };
            int y = 10;

            // Section 1: Owner Cloud Account
            Label h1 = HeaderLbl("1) حساب المالك والمزامنة السحابية (اسحب ضبطك على أي كمبيوتر تاني)", 14, ref y);
            scroll.Controls.Add(h1);

            Panel pAuth = CardPanel(14, ref y, 138);
            _authLbl = new Label { Location = new Point(14, 10), Size = new Size(620, 22), Font = new Font("Segoe UI", 9.5f, FontStyle.Bold) };
            Label el = new Label { Text = "إيميل المالك:", Location = new Point(14, 40), Size = new Size(95, 22) };
            _emailBox = new TextBox { Location = new Point(115, 38), Width = 220, BorderStyle = BorderStyle.FixedSingle };
            Label pl = new Label { Text = "الباسورد:", Location = new Point(350, 40), Size = new Size(70, 22) };
            _passBox = new TextBox { Location = new Point(425, 38), Width = 210, UseSystemPasswordChar = true, BorderStyle = BorderStyle.FixedSingle };

            Button bLogin = Btn("🔑 دخول", Color.FromArgb(15, 23, 42), 14, 76, 110, delegate { DoLogin(); });
            Button bPull = Btn("⬇️ سحب الضبط من السحابة الآن", Color.FromArgb(2, 132, 199), 132, 76, 210, delegate { DoPull(); });
            Button bPush = Btn("☁️ حفظ ورفع الضبط للسحابة", Color.FromArgb(16, 185, 129), 350, 76, 200, delegate { DoPush(); });
            Button bOut = Btn("خروج", Color.FromArgb(220, 38, 38), 558, 76, 76, delegate { OwnerCloud.SignOut(); RefreshAuthState(); });
            pAuth.Controls.AddRange(new Control[] { _authLbl, el, _emailBox, pl, _passBox, bLogin, bPull, bPush, bOut });
            scroll.Controls.Add(pAuth);

            y += 10;
            Label h2 = HeaderLbl("2) إعدادات التليجرام وGemini والكمبيوتر (تتزامن وتتوزع تلقائياً للموبايلات بالـ USB)", 14, ref y);
            scroll.Controls.Add(h2);

            Panel pCfg = CardPanel(14, ref y, 240);
            _tgTokenBox = RowInput(pCfg, "توكن بوت تليجرام:", 14, 14, 480, true);
            _tgChatBox = RowInput(pCfg, "Chat ID تليجرام:", 14, 48, 220, false);
            _geminiBox = RowInput(pCfg, "مفتاح Gemini AI:", 14, 82, 480, true);
            _myCloudIpBox = RowInput(pCfg, "IP جهاز My Cloud:", 14, 116, 180, false);
            _archiveBox = RowInput(pCfg, "مجلد الأرشيف:", 14, 150, 480, false);

            _chkPullVid = new CheckBox { Text = "سحب الفيديوهات تلقائياً عند التوصيل (بدون حذف)", Location = new Point(14, 184), AutoSize = true };
            _chkMirror = new CheckBox { Text = "عرض إشعارات الموبايلات على الكمبيوتر", Location = new Point(14, 208), AutoSize = true };
            _chkBackup = new CheckBox { Text = "نسخ الصور احتياطياً كل ساعة", Location = new Point(320, 208), AutoSize = true };
            pCfg.Controls.AddRange(new Control[] { _chkPullVid, _chkMirror, _chkBackup });
            scroll.Controls.Add(pCfg);

            y += 10;
            Label h3 = HeaderLbl("3) حفظ، دفع للموبايلات، وصنع ملف واحد للنقل", 14, ref y);
            scroll.Controls.Add(h3);

            Panel pAct = CardPanel(14, ref y, 80);
            Button bSaveLocal = Btn("💾 حفظ محلي", Color.FromArgb(15, 23, 42), 14, 14, 140, delegate { SaveFromUi(); _syncLbl.Text = "✓ اتحفظ محلياً"; if (_onApplied != null) _onApplied(); });
            Button bPushPhones = Btn("📲 ادفع التليجرام وGemini للموبايلات المتصلة", Color.FromArgb(99, 102, 241), 162, 14, 275, delegate
            {
                SaveFromUi();
                if (_onPushToPhones != null) _onPushToPhones();
                _syncLbl.Text = "✓ اتبعت الإعدادات لكل الموبايلات المتصلة";
            });
            Button bSetupExe = Btn("📦 صنع ShabhControl_Setup.exe", Color.FromArgb(16, 185, 129), 445, 14, 195, delegate
            {
                SaveFromUi();
                if (_onBuildSetup != null) _onBuildSetup();
            });
            _syncLbl = new Label { Location = new Point(14, 50), Size = new Size(620, 22), ForeColor = Color.FromArgb(2, 132, 199) };
            pAct.Controls.AddRange(new Control[] { bSaveLocal, bPushPhones, bSetupExe, _syncLbl });
            scroll.Controls.Add(pAct);

            Controls.Add(scroll);
        }

        private void LoadValues()
        {
            CloudProfile.LoadLocal();
            SyncedPrefs p = CloudProfile.Current;
            _tgTokenBox.Text = p.TgToken ?? "";
            _tgChatBox.Text = p.TgChatId ?? "";
            _geminiBox.Text = p.GeminiKey ?? "";
            _myCloudIpBox.Text = string.IsNullOrEmpty(p.MyCloudIp) ? "192.168.1.107" : p.MyCloudIp;
            _archiveBox.Text = string.IsNullOrEmpty(p.ArchiveDir) ? @"D:\FlipGuard_Archive" : p.ArchiveDir;
            _chkPullVid.Checked = p.AutoPullVideos;
            _chkMirror.Checked = p.MirrorNotif;
            _chkBackup.Checked = p.AutoBackup;
            RefreshAuthState();
        }

        private void SaveFromUi()
        {
            SyncedPrefs p = CloudProfile.Current;
            p.TgToken = _tgTokenBox.Text.Trim();
            p.TgChatId = _tgChatBox.Text.Trim();
            p.GeminiKey = _geminiBox.Text.Trim();
            p.MyCloudIp = _myCloudIpBox.Text.Trim().Length > 0 ? _myCloudIpBox.Text.Trim() : "192.168.1.107";
            p.ArchiveDir = _archiveBox.Text.Trim().Length > 0 ? _archiveBox.Text.Trim() : @"D:\FlipGuard_Archive";
            p.AutoPullVideos = _chkPullVid.Checked;
            p.MirrorNotif = _chkMirror.Checked;
            p.AutoBackup = _chkBackup.Checked;
            CloudProfile.SaveLocal();
        }

        private void RefreshAuthState()
        {
            if (OwnerCloud.SignedIn)
            {
                _authLbl.Text = "متصل بحساب المالك ✓ (" + OwnerCloud.Email + ")";
                _authLbl.ForeColor = Color.FromArgb(22, 163, 74);
                if (_emailBox.Text.Length == 0) _emailBox.Text = OwnerCloud.Email;
            }
            else
            {
                _authLbl.Text = "غير مسجّل دخول — اكتب إيميل وباسورد المالك لسحب أو حفظ إعداداتك";
                _authLbl.ForeColor = Color.FromArgb(180, 83, 9);
            }
        }

        private void DoLogin()
        {
            string em = _emailBox.Text.Trim();
            string pw = _passBox.Text;
            if (em.Length == 0 || pw.Length == 0) { MessageBox.Show(this, "اكتب الإيميل والباسورد الأول."); return; }
            _syncLbl.Text = "⏳ جاري تسجيل الدخول ومزامنة حسابك...";
            ThreadPool.QueueUserWorkItem(delegate
            {
                string err = OwnerCloud.SignIn(em, pw);
                if (err == null)
                {
                    string pullErr = CloudProfile.PullFromCloud();
                    SafeUi(delegate
                    {
                        _passBox.Text = "";
                        LoadValues();
                        if (_onApplied != null) _onApplied();
                        _syncLbl.Text = pullErr == null ? "✓ تم تسجيل الدخول وسحب كل ضبطك ومفتاح ADB بنجاح!" : "✓ تم الدخول (" + pullErr + ")";
                    });
                }
                else
                {
                    SafeUi(delegate { _syncLbl.Text = "❌ " + err; });
                }
            });
        }

        private void DoPull()
        {
            _syncLbl.Text = "⏳ جاري سحب الإعدادات ومفتاح ADB من السحابة...";
            ThreadPool.QueueUserWorkItem(delegate
            {
                string err = CloudProfile.PullFromCloud();
                SafeUi(delegate
                {
                    if (err == null)
                    {
                        LoadValues();
                        if (_onApplied != null) _onApplied();
                        _syncLbl.Text = "✓ نزل كل ضبطك + التليجرام + Gemini + مفتاح ADB بتاع الأجهزة!";
                    }
                    else _syncLbl.Text = "❌ " + err;
                });
            });
        }

        private void DoPush()
        {
            SaveFromUi();
            _syncLbl.Text = "⏳ جاري تشفير ورفع كل ضبطك ومفتاح ADB للسحابة...";
            ThreadPool.QueueUserWorkItem(delegate
            {
                string err = CloudProfile.PushToCloud();
                SafeUi(delegate
                {
                    _syncLbl.Text = err == null ? "✓ اترفع كل ضبطك مشفر على حسابك السحابي بنجاح!" : "❌ " + err;
                });
            });
        }

        private Label HeaderLbl(string txt, int x, ref int y)
        {
            Label l = new Label
            {
                Text = txt,
                Location = new Point(x, y),
                Size = new Size(650, 24),
                Font = new Font("Segoe UI", 10f, FontStyle.Bold),
                ForeColor = Color.FromArgb(15, 23, 42)
            };
            y += 28;
            return l;
        }

        private Panel CardPanel(int x, ref int y, int h)
        {
            Panel p = new Panel
            {
                Location = new Point(x, y),
                Size = new Size(650, h),
                BackColor = Color.FromArgb(248, 250, 252),
                BorderStyle = BorderStyle.FixedSingle
            };
            y += h + 6;
            return p;
        }

        private TextBox RowInput(Panel parent, string label, int x, int y, int w, bool mask)
        {
            Label l = new Label { Text = label, Location = new Point(x, y + 3), Size = new Size(135, 22), ForeColor = Color.FromArgb(71, 85, 105) };
            TextBox t = new TextBox { Location = new Point(x + 140, y), Width = w, BorderStyle = BorderStyle.FixedSingle, UseSystemPasswordChar = mask };
            parent.Controls.Add(l);
            parent.Controls.Add(t);
            return t;
        }

        private Button Btn(string txt, Color bg, int x, int y, int w, EventHandler click)
        {
            Button b = new Button
            {
                Text = txt,
                BackColor = bg,
                ForeColor = Color.White,
                FlatStyle = FlatStyle.Flat,
                Location = new Point(x, y),
                Size = new Size(w, 30),
                Cursor = Cursors.Hand,
                Font = new Font("Segoe UI", 9f, FontStyle.Bold)
            };
            b.FlatAppearance.BorderSize = 0;
            b.Click += click;
            return b;
        }

        private void SafeUi(Action a)
        {
            if (IsDisposed) return;
            try { if (InvokeRequired) BeginInvoke(a); else a(); } catch { }
        }
    }
}
