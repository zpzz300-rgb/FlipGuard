// «🤖 اسأل Gemini (الشبح برو)» — Built-in AI assistant inside ShabhControl:
// Uses the proven Gemini 3.x/latest fallback chain (matching FlipGuard's GeminiClient.kt)
// with live phone telemetry context, quick troubleshooting chips, and key distribution.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Net;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace ShabhControl
{
    public static class GeminiPcClient
    {
        private static readonly string[] Models = new string[] {
            "gemini-3.5-flash-lite",
            "gemini-flash-lite-latest",
            "gemini-3.1-flash-lite",
            "gemini-3.5-flash",
            "gemini-3-flash-preview",
            "gemini-flash-latest"
        };

        public static string Ask(string apiKey, string question, string liveContext, out bool usedOffline)
        {
            usedOffline = false;
            string key = (apiKey ?? "").Trim();
            if (key.Length < 20)
            {
                usedOffline = true;
                return OfflineAnswer(question, liveContext) +
                    "\r\n\r\n💡 ملحوظة: حط مفتاح Gemini API فوق عشان أرد عليك بالذكاء الاصطناعي الكامل في أي سؤال.";
            }

            string prompt =
                "أنت «الشبح برو»، المساعد الذكي المدمج جوه برنامج الشبح كنترول (ShabhControl) للتحكم في موبايلات المراقبة بنظام FlipGuard وDVR.\r\n" +
                "اتكلم دائماً باللهجة المصرية البسيطة، وادّي خطوات واضحة ومختصرة وعملية.\r\n" +
                "دي الحالة اللحظية الحالية للأجهزة المتصلة على الشبكة:\r\n" +
                liveContext + "\r\n\r\n" +
                "سؤال المستخدم:\r\n" + question;

            Dictionary<string, object> part = new Dictionary<string, object>();
            part["text"] = prompt;
            Dictionary<string, object> content = new Dictionary<string, object>();
            content["parts"] = new object[] { part };
            Dictionary<string, object> payload = new Dictionary<string, object>();
            payload["contents"] = new object[] { content };
            string jsonBody = new JavaScriptSerializer().Serialize(payload);

            string lastErr = "";
            foreach (string model in Models)
            {
                string url = "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent";
                int code = 0;
                string body = "";
                try
                {
                    ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;
                    HttpWebRequest req = (HttpWebRequest)WebRequest.Create(url);
                    req.Method = "POST";
                    req.Timeout = 25000;
                    req.ReadWriteTimeout = 25000;
                    req.ContentType = "application/json";
                    req.Headers["x-goog-api-key"] = key;
                    byte[] raw = Encoding.UTF8.GetBytes(jsonBody);
                    req.ContentLength = raw.Length;
                    using (Stream s = req.GetRequestStream()) s.Write(raw, 0, raw.Length);
                    using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                    using (StreamReader sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                    {
                        code = (int)resp.StatusCode;
                        body = sr.ReadToEnd();
                    }
                }
                catch (WebException wex)
                {
                    HttpWebResponse r = wex.Response as HttpWebResponse;
                    if (r != null)
                    {
                        code = (int)r.StatusCode;
                        try { using (StreamReader sr = new StreamReader(r.GetResponseStream(), Encoding.UTF8)) body = sr.ReadToEnd(); } catch { }
                    }
                    else
                    {
                        lastErr = wex.Message;
                        continue;
                    }
                }
                catch (Exception ex) { lastErr = ex.Message; continue; }

                if (code >= 200 && code < 300)
                {
                    string answer = ExtractCandidateText(body);
                    if (!string.IsNullOrEmpty(answer)) return answer;
                }
                if (code == 400 || code == 401 || code == 403)
                {
                    return "❌ مفتاح Gemini مرفوض (HTTP " + code + "). تأكد من المفتاح من إعدادات الضبط أو Google AI Studio.";
                }
                lastErr = "HTTP " + code;
            }

            usedOffline = true;
            return OfflineAnswer(question, liveContext) + "\r\n\r\n⚠️ تعذر الاتصال بجيميناي حالياً (" + lastErr + ") فجاوبتك من الدليل المحلي.";
        }

        private static string ExtractCandidateText(string body)
        {
            try
            {
                Dictionary<string, object> root = new JavaScriptSerializer().DeserializeObject(body) as Dictionary<string, object>;
                object[] cands = root != null && root.ContainsKey("candidates") ? root["candidates"] as object[] : null;
                if (cands == null || cands.Length == 0) return null;
                Dictionary<string, object> c0 = cands[0] as Dictionary<string, object>;
                Dictionary<string, object> content = c0 != null && c0.ContainsKey("content") ? c0["content"] as Dictionary<string, object> : null;
                object[] parts = content != null && content.ContainsKey("parts") ? content["parts"] as object[] : null;
                if (parts == null || parts.Length == 0) return null;
                Dictionary<string, object> p0 = parts[0] as Dictionary<string, object>;
                return p0 != null && p0.ContainsKey("text") && p0["text"] != null ? p0["text"].ToString() : null;
            }
            catch { return null; }
        }

        private static string OfflineAnswer(string q, string liveContext)
        {
            string l = (q ?? "").ToLowerInvariant();
            if (l.Contains("حالة") || l.Contains("الأجهزة") || l.Contains("متصل"))
                return "دي الحالة الحالية للأجهزة المتصلة:\r\n" + liveContext;
            if (l.Contains("نقل") || l.Contains("كمبيوتر") || l.Contains("جهاز تاني"))
                return "عشان تنقل الشبح كنترول لأي كمبيوتر تاني بسهولة:\r\n1) اعمل ملف تسطيب واحد من زرار «📦 صنع ملف التسطيب (Setup)».\r\n2) شغّله على الكمبيوتر التاني.\r\n3) افتح «⚙️ الضبط والسحابة» وسجّل دخولك بحساب المالك واضغط «سحب الضبط من السحابة» — هينزلك كل الإعدادات ومفتاح ADB بتاع موبايلاتك تلقائي!";
            if (l.Contains("s10") || l.Contains("محروقة") || l.Contains("رستر"))
                return "عشان الموبايل اللي شاشته محروقة (زي S10+) يفضل متوصل حتى بعد الريستارت:\r\n1) في النسخة v2.11.3+ الشبح كنترول بيدي إذن WRITE_SECURE_SETTINGS تلقائياً.\r\n2) تطبيق FlipGuard بيشغّل adb_wifi_enabled عند الإقلاع وكل دقيقة لوحده بمجرد رجوع الواي فاي.\r\n3) بمجرد ما يظهر في الشبكة، الشبح كنترول هيلقطه لوحده.";
            if (l.Contains("cloud") || l.Contains("كلاود"))
                return "My Cloud Home على الشبكة المحلية (192.168.1.107): افتح تبويب «☁️ My Cloud Home» واضغط ربط الحساب، وهتقدر تستعرض الفولدرات وترفع وتحمّل الفيديوهات من الكمبيوتر والموبايل.";
            return "أقدر أساعدك في أي حاجة تخص الشبح كنترول وFlipGuard:\r\n• ربط موبايل جديد بالكابل أو QR كفرع DVR\r\n• سحب الفيديوهات للكمبيوتر أو My Cloud Home\r\n• نقل البرنامج لكمبيوتر تاني بحسابك\r\n• أو فعّل زرار «👆 اسألني عن أي زرار» واضغط على أي زرار أشرحهولك.";
        }
    }

    public class GeminiChatForm : Form
    {
        private readonly Func<string> _getLiveContext;
        private readonly Action<string> _onPushKeyToPhones;
        private TextBox _keyBox;
        private TextBox _chatBox;
        private TextBox _inputBox;
        private Button _sendBtn;
        private Label _statusLbl;

        public GeminiChatForm(Func<string> getLiveContext, Action<string> onPushKeyToPhones)
        {
            _getLiveContext = getLiveContext;
            _onPushKeyToPhones = onPushKeyToPhones;
            Text = "🤖 مساعد الشبح برو — اسأل Gemini عن كل حاجة";
            Size = new Size(760, 620);
            MinimumSize = new Size(580, 480);
            StartPosition = FormStartPosition.CenterParent;
            RightToLeft = RightToLeft.Yes;
            RightToLeftLayout = true;
            BackColor = Color.White;
            ForeColor = Color.FromArgb(15, 23, 42);
            Font = new Font("Segoe UI", 9.5f);

            BuildUi();
        }

        private void BuildUi()
        {
            Panel top = new Panel
            {
                Dock = DockStyle.Top,
                Height = 64,
                BackColor = Color.FromArgb(248, 250, 252),
                Padding = new Padding(12, 8, 12, 8)
            };
            Label kl = new Label { Text = "مفتاح Gemini:", AutoSize = true, Location = new Point(12, 20), ForeColor = Color.FromArgb(71, 85, 105) };
            _keyBox = new TextBox
            {
                Width = 260,
                Location = new Point(108, 17),
                Text = CloudProfile.Current.GeminiKey ?? "",
                UseSystemPasswordChar = true,
                BorderStyle = BorderStyle.FixedSingle
            };
            Button saveKeyBtn = MakeBtn("💾 حفظ + سحابة", Color.FromArgb(2, 132, 199), delegate
            {
                CloudProfile.Current.GeminiKey = _keyBox.Text.Trim();
                CloudProfile.SaveLocal();
                _statusLbl.Text = "✓ اتحفظ مفتاح Gemini محلياً" + (OwnerCloud.SignedIn ? " (جاري رفعه للسحابة...)" : "");
                if (OwnerCloud.SignedIn)
                {
                    ThreadPool.QueueUserWorkItem(delegate
                    {
                        string err = CloudProfile.PushToCloud();
                        SafeUi(delegate { _statusLbl.Text = err == null ? "✓ اتحفظ المفتاح واتزامن على حسابك السحابي" : err; });
                    });
                }
            });
            saveKeyBtn.Location = new Point(378, 15);
            saveKeyBtn.Width = 132;

            Button pushPhonesBtn = MakeBtn("📤 وزّع على كل الموبايلات", Color.FromArgb(16, 185, 129), delegate
            {
                string k = _keyBox.Text.Trim();
                if (k.Length < 20) { MessageBox.Show(this, "اكتب مفتاح Gemini صحيح الأول."); return; }
                CloudProfile.Current.GeminiKey = k;
                CloudProfile.SaveLocal();
                if (_onPushKeyToPhones != null) _onPushKeyToPhones(k);
                _statusLbl.Text = "✓ اتبعت أمر توزيع مفتاح Gemini لكل الموبايلات المتصلة!";
            });
            pushPhonesBtn.Location = new Point(518, 15);
            pushPhonesBtn.Width = 195;

            top.Controls.AddRange(new Control[] { kl, _keyBox, saveKeyBtn, pushPhonesBtn });

            FlowLayoutPanel quick = new FlowLayoutPanel
            {
                Dock = DockStyle.Top,
                AutoSize = true,
                BackColor = Color.White,
                Padding = new Padding(10, 6, 10, 6)
            };
            string[] qs = new string[] {
                "إيه حالة الموبايلات المتصلة دلوقتي؟",
                "إزاي أوصل موبايل جديد كأنه DVR؟",
                "إزاي أنقل الشبح كنترول لكمبيوتر تاني؟",
                "إزاي أخلي S10+ شاشته محروقة ما يفصلش؟"
            };
            foreach (string q in qs)
            {
                string cap = q;
                Button qb = MakeBtn(cap, Color.FromArgb(241, 245, 249), delegate
                {
                    _inputBox.Text = cap;
                    SendQuestion();
                });
                qb.ForeColor = Color.FromArgb(15, 23, 42);
                qb.Height = 28;
                quick.Controls.Add(qb);
            }

            _chatBox = new TextBox
            {
                Dock = DockStyle.Fill,
                Multiline = true,
                ReadOnly = true,
                ScrollBars = ScrollBars.Vertical,
                BackColor = Color.FromArgb(248, 250, 252),
                ForeColor = Color.FromArgb(15, 23, 42),
                BorderStyle = BorderStyle.FixedSingle,
                Font = new Font("Segoe UI", 10.5f),
                Text = "أهلاً بيك في مساعد الشبح برو 🤖\r\n" +
                       "اسألني أي سؤال بالعامية عن الموبايلات، الفيديوهات، التوصيل، الأعطال، أو طريقة استخدام أي حاجة في البرنامج وهرد عليك فوراً."
            };

            Panel bot = new Panel { Dock = DockStyle.Bottom, Height = 92, Padding = new Padding(12, 6, 12, 10), BackColor = Color.White };
            _statusLbl = new Label { Dock = DockStyle.Top, Height = 20, ForeColor = Color.FromArgb(100, 116, 139), Text = "جاهز — اسأل سؤالك تحت أو اختار من الأسئلة السريعة" };
            Panel inpRow = new Panel { Dock = DockStyle.Fill, Padding = new Padding(0, 4, 0, 0) };
            _inputBox = new TextBox { Dock = DockStyle.Fill, Multiline = true, Font = new Font("Segoe UI", 10f), BorderStyle = BorderStyle.FixedSingle };
            _inputBox.KeyDown += delegate(object s, KeyEventArgs e)
            {
                if (e.KeyCode == Keys.Enter && !e.Shift) { e.SuppressKeyPress = true; SendQuestion(); }
            };
            _sendBtn = MakeBtn("إرسال ✨", Color.FromArgb(99, 102, 241), delegate { SendQuestion(); });
            _sendBtn.Dock = DockStyle.Left;
            _sendBtn.Width = 110;
            inpRow.Controls.Add(_inputBox);
            inpRow.Controls.Add(_sendBtn);
            bot.Controls.Add(inpRow);
            bot.Controls.Add(_statusLbl);

            Controls.Add(_chatBox);
            Controls.Add(quick);
            Controls.Add(top);
            Controls.Add(bot);
        }

        private void SendQuestion()
        {
            string q = _inputBox.Text.Trim();
            if (q.Length == 0) return;
            _inputBox.Clear();
            _sendBtn.Enabled = false;
            _statusLbl.Text = "⏳ الشبح برو بيفكر...";
            AppendChat("أنت: " + q);
            string key = _keyBox.Text.Trim();
            string ctx = _getLiveContext != null ? _getLiveContext() : "";

            ThreadPool.QueueUserWorkItem(delegate
            {
                bool offline;
                string ans = GeminiPcClient.Ask(key, q, ctx, out offline);
                SafeUi(delegate
                {
                    AppendChat("الشبح برو: " + ans);
                    _statusLbl.Text = offline ? "رد من الدليل المحلي (حط مفتاح Gemini للرد الذكي الكامل)" : "تم الرد من Gemini ✓";
                    _sendBtn.Enabled = true;
                });
            });
        }

        private void AppendChat(string msg)
        {
            _chatBox.AppendText("\r\n\r\n" + msg);
            _chatBox.SelectionStart = _chatBox.TextLength;
            _chatBox.ScrollToCaret();
        }

        private Button MakeBtn(string txt, Color bg, EventHandler click)
        {
            Button b = new Button();
            b.Text = txt;
            b.BackColor = bg;
            b.ForeColor = Color.White;
            b.FlatStyle = FlatStyle.Flat;
            b.FlatAppearance.BorderSize = 0;
            b.AutoSize = true;
            b.Height = 30;
            b.Padding = new Padding(8, 2, 8, 2);
            b.Margin = new Padding(3);
            b.Cursor = Cursors.Hand;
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
