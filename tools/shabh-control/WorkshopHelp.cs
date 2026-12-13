// «❓ دليل الورشة» — Built-in Arabic step-by-step Workshop Manual + Interactive
// "Tap Any Button to Explain" dialog so the owner can understand every button in plain Arabic.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Collections.Generic;
using System.Drawing;
using System.Windows.Forms;

namespace ShabhControl
{
    public class ButtonHelpEntry
    {
        public string Title = "";
        public string WhatItDoes = "";
        public string WhenToUse = "";
        public string HowToConnect = "";
    }

    public static class ButtonHelpCatalog
    {
        private static readonly Dictionary<string, ButtonHelpEntry> Map = BuildMap();

        private static Dictionary<string, ButtonHelpEntry> BuildMap()
        {
            Dictionary<string, ButtonHelpEntry> m = new Dictionary<string, ButtonHelpEntry>();

            Add(m, "refresh", "🔄 تحديث الأجهزة",
                "بيدور على كل الموبايلات المتوصلة بالكمبيوتر سواء بكابل USB أو على شبكة الواي فاي ويجيب حالتهم (بطارية، حرارة، مراقبة شغالة ولا لأ).",
                "دوس عليه لو وصلت موبايل جديد أو رجعت الشبكة وعايزه يظهر فوراً (والبرنامج كمان بيعمل كده لوحده كل 30 ثانية).");

            Add(m, "dvr_all", "📺 فتح الكل كـ DVR",
                "بيفتح شاشات كل الموبايلات المتصلة جنب بعض في نفس اللحظة على شاشة الكمبيوتر كأنهم شاشات كاميرات مراقبة DVR.",
                "لما تحب تراقب المحل والبيت وكل الكاميرات مع بعض من شاشة واحدة.");

            Add(m, "owner", "👑 الفروع (المالك)",
                "بيفتح لوحة الفروع السحابية اللي مربوطة بحساب المالك (نفس حساب الفولد)، تقدر تشوف حالة الفروع اللي في أماكن تانية أو تقفل شاشاتها عن بُعد.",
                "لما تتابع المحل أو البيت من برّه عن طريق الإنترنت.");

            Add(m, "mycloud", "☁️ My Cloud Home",
                "بيفتح متصفح جهاز التخزين السحابي My Cloud Home على الشبكة المحلية (192.168.1.107) عشان تتصفح الفيديوهات، ترفع ملفات، تحمّلها، أو تمسح منها.",
                "لمراجعة الفيديوهات المرفوعة تلقائياً من الموبايلات أو مسح الفولدرات القديمة.");

            Add(m, "gemini", "🤖 اسأل Gemini (الشبح برو)",
                "مساعد ذكي بالعامية المصرية جوه البرنامج! تقدر تسأله عن حالة الأجهزة، أو أي عطل، أو إزاي تعمل أي خطوة، وكمان توزع مفتاح الذكاء الاصطناعي على كل الموبايلات بضغطة.",
                "أي وقت تحتاج تستفسر عن مشكلة أو تسأل في أي حاجة.");

            Add(m, "settings_sync", "⚙️ الضبط والسحابة",
                "من هنا تسجّل بحساب المالك بتاعك وترفع كل إعداداتك (الثيم، بوت تليجرام، Gemini، ومفتاح ADB للأجهزة) للسحابة أو تسحبهم على أي كمبيوتر جديد في ثانية.",
                "أول مرة تظبط البرنامج، أو أول ما تفتحه على كمبيوتر تاني جديد عشان يسحب كل حاجتك لوحده.");

            Add(m, "archive", "📥 الأرشيف والملفات",
                "بيفتح مجلد الأرشيف على الهارد (D:\\FlipGuard_Archive) اللي بيتجمع فيه تلقائياً الفيديوهات والصور والوشوش اللي اتسحبت من الموبايلات.",
                "لو عايز تشوف الفيديوهات المحفوظة على الكمبيوتر حتى لو الموبايل مش متوصل.");

            Add(m, "setup_pkg", "📦 صنع ملف التسطيب (Setup)",
                "بيجمع البرنامج مع أدوات التشغيل (ADB وScrcpy) جوه ملف واحد اسمه ShabhControl_Setup.exe تقدر تنقله بفلاشة أو تبعته لأي كمبيوتر تاني ويسطّب كله بضغطة واحدة.",
                "قبل ما تنقل الشغل لكمبيوتر جديد أو تعمله نسخة احتياطية.");

            Add(m, "help_guide", "📖 الدليل الشامل للورشة",
                "بيفتح كتيب شرح كامل خطوة بخطوة بالعامية لكل حاجة في السيستم: توصيل الكابل، الشاشات المحروقة، DVR، ونقل الكمبيوتر.",
                "في أي وقت تراجع فيه الخطوات.");

            Add(m, "card_screen", "📺 الشاشة (تحكم كامل)",
                "بيعرضلك شاشة الموبايل حية على الكمبيوتر وتقدر تدوس بالماوس وتكتب بالكيبورد كأن الموبايل في إيدك (منقذ للشاشات المحروقة زي S10+).",
                "لما تحب تتحكم في أي موبايل عن بُعد من الكمبيوتر.");

            Add(m, "card_live", "🎥 البث المباشر",
                "بيفتح تطبيق FlipGuard على الكاميرا في الموبايل ويعرضلك الشاشة مباشرة على الكمبيوتر.",
                "لما تحب تتفرج على اللي قدام كاميرا الموبايل دلوقتي.");

            Add(m, "card_surv", "🔄 تشغيل/إيقاف المراقبة",
                "بيشغّل أو يوقف خدمة المراقبة الخلفية (تسجيل فيديو وصوت 24 ساعة في الخلفية) بدون ما تفتح الموبايل بإيدك.",
                "لتشغيل أو إيقاف الكاميرا في الموبايل عن بُعد.");

            Add(m, "card_pull_vid", "📥 سحب الفيديوهات (نسخ بدون مسح)",
                "بينسخ فيديوهات المراقبة المكتملة من الموبايل للكمبيوتر (من غير ما يمسح حاجة من الموبايل عشان الموبايل يدير مساحته لوحده زي الـ DVR).",
                "لمراجعة التسجيلات على الكمبيوتر أو أخذ نسخة منها.");

            Add(m, "card_bigscreen", "📺 الشاشة الكبيرة (Smart View)",
                "يديك اختيارين: تعرض الموبايل بملء الشاشة على شاشة الكمبيوتر/التلفزيون، أو تفتح Smart View على الموبايل يبعت للتلفزيون لاسلكياً.",
                "لما تحب تشوف الموبايل أو التسجيلات على شاشة كبيرة.");

            Add(m, "card_more", "••• المزيد من أدوات الجهاز",
                "قايمة فيها: تثبيت/تحديث FlipGuard + فتح كل الأذونات، دفع إعدادات تليجرام وGemini، سحب الصور، سحب الوشوش، لقطة شاشة، وفحص صحة الجهاز.",
                "لصيانة الموبايل وتحديثه أو ضبط أذوناته بضغطة.");

            return m;
        }

        private static void Add(Dictionary<string, ButtonHelpEntry> m, string k, string title, string what, string when)
        {
            ButtonHelpEntry e = new ButtonHelpEntry();
            e.Title = title;
            e.WhatItDoes = what;
            e.WhenToUse = when;
            m[k] = e;
        }

        public static void ShowFor(IWin32Window owner, string key, Action runNow)
        {
            ButtonHelpEntry e;
            if (!Map.TryGetValue(key, out e))
            {
                e = new ButtonHelpEntry { Title = "شرح الأداة", WhatItDoes = "أداة مساعدة جوه الشبح كنترول.", WhenToUse = "تقدر تنفذها دلوقتي." };
            }

            using (Form f = new Form())
            {
                f.Text = "❓ شرح: " + e.Title;
                f.Size = new Size(520, 320);
                f.StartPosition = FormStartPosition.CenterParent;
                f.RightToLeft = RightToLeft.Yes;
                f.RightToLeftLayout = true;
                f.BackColor = Color.White;
                f.ForeColor = Color.FromArgb(15, 23, 42);
                f.Font = new Font("Segoe UI", 10f);

                Label hdr = new Label
                {
                    Text = e.Title,
                    Dock = DockStyle.Top,
                    Height = 44,
                    Font = new Font("Segoe UI", 13f, FontStyle.Bold),
                    BackColor = Color.FromArgb(248, 250, 252),
                    Padding = new Padding(14, 10, 14, 6)
                };

                Label body = new Label
                {
                    Dock = DockStyle.Fill,
                    Padding = new Padding(16, 12, 16, 12),
                    Text = "🔹 بيعمل إيه؟\r\n" + e.WhatItDoes + "\r\n\r\n🔸 امتى تستخدمه؟\r\n" + e.WhenToUse
                };

                FlowLayoutPanel btns = new FlowLayoutPanel { Dock = DockStyle.Bottom, Height = 52, Padding = new Padding(12, 8, 12, 8) };
                if (runNow != null)
                {
                    Button runB = new Button
                    {
                        Text = "▶️ نفّذ الأمر دلوقتي",
                        BackColor = Color.FromArgb(2, 132, 199),
                        ForeColor = Color.White,
                        FlatStyle = FlatStyle.Flat,
                        Height = 34,
                        AutoSize = true,
                        Padding = new Padding(10, 2, 10, 2)
                    };
                    runB.FlatAppearance.BorderSize = 0;
                    runB.Click += delegate { f.Close(); runNow(); };
                    btns.Controls.Add(runB);
                }
                Button closeB = new Button
                {
                    Text = "فهمت ✓",
                    BackColor = Color.FromArgb(241, 245, 249),
                    ForeColor = Color.FromArgb(15, 23, 42),
                    FlatStyle = FlatStyle.Flat,
                    Height = 34,
                    AutoSize = true,
                    Padding = new Padding(12, 2, 12, 2)
                };
                closeB.FlatAppearance.BorderSize = 0;
                closeB.Click += delegate { f.Close(); };
                btns.Controls.Add(closeB);

                f.Controls.Add(body);
                f.Controls.Add(btns);
                f.Controls.Add(hdr);
                f.ShowDialog(owner);
            }
        }
    }

    public class WorkshopGuideForm : Form
    {
        public WorkshopGuideForm()
        {
            Text = "📖 دليل الورشة الشامل — خطوة بخطوة بالعامية";
            Size = new Size(860, 620);
            MinimumSize = new Size(640, 480);
            StartPosition = FormStartPosition.CenterParent;
            RightToLeft = RightToLeft.Yes;
            RightToLeftLayout = true;
            BackColor = Color.White;
            ForeColor = Color.FromArgb(15, 23, 42);
            Font = new Font("Segoe UI", 10f);

            TabControl tabs = new TabControl { Dock = DockStyle.Fill, Font = new Font("Segoe UI", 10f, FontStyle.Bold) };
            tabs.TabPages.Add(MakePage("1️⃣ البداية والتوصيل",
                "أهلاً بيك في الشبح كنترول (تصميم Notion Crisp الحديث).\r\n\r\n" +
                "إزاي توصل أي موبايل لأول مرة (كأنك في الورشة خطوة بخطوة):\r\n" +
                "1) وصّل الموبايل بالكمبيوتر بكابل USB نقل بيانات سليم (مش كابل شحن بس، ومباشرة في فتحة USB في الكمبيوتر).\r\n" +
                "2) الشبح كنترول هيلقطه لوحده في ثواني ويعمل الآتي أوتوماتيك:\r\n" +
                "   • يثبّت تطبيق FlipGuard لو مش موجود أو يحدّثه.\r\n" +
                "   • يفتح كل الأذونات (الكاميرا، المايك، الإشعارات، الظهور فوق التطبيقات، استثناء البطارية، إمكانية الوصول للتحكم بالشاشة عن بُعد).\r\n" +
                "   • يفعّل إذن WRITE_SECURE_SETTINGS ويفتح التصحيح اللاسلكي (5555 وWi-Fi ADB).\r\n" +
                "   • يبعت للموبايل إعدادات بوت التليجرام ومفتاح Gemini بتوعك (لو مسجلهم في الضبط).\r\n" +
                "3) بعد 10 ثواني تقدر تشيل الكابل وتتعامل بالواي فاي للأبد."));

            tabs.TabPages.Add(MakePage("2️⃣ نقل البرنامج لكمبيوتر تاني (ملف واحد)",
                "بدل ما تنقل ملفات كتير بإيدك وتدوخ، السيستم بقى شغال بحسابك السحابي:\r\n\r\n" +
                "على الكمبيوتر الحالي:\r\n" +
                "1) افتح «⚙️ الضبط والسحابة» وسجّل دخول بإيميل وباسورد المالك.\r\n" +
                "2) اكتب إعدادات بوت التليجرام ومفتاح Gemini واضغط «☁️ حفظ ورفع الضبط للسحابة».\r\n" +
                "   (مهم: ده بيرفع كمان مفتاح الـ ADB التعريفي بتاع جهازك مشفر بحسابك، عشان الموبايلات تثق في أي كمبيوتر جديد بدون ما تطلب تأكيد على الشاشة).\r\n" +
                "3) اضغط «📦 صنع ملف التسطيب (Setup)» عشان يعملك ملف واحد ShabhControl_Setup.exe فيه البرنامج + أدوات adb وscrcpy.\r\n\r\n" +
                "على الكمبيوتر التاني:\r\n" +
                "1) انقل ملف ShabhControl_Setup.exe لوحده وشغّله (ضغطتين هيسطّب ويفتح البرنامج).\r\n" +
                "2) افتح «⚙️ الضبط والسحابة» ← سجّل دخول بحسابك ← اضغط «⬇️ سحب الضبط من السحابة الآن».\r\n" +
                "3) كل ثيمك، موبايلاتك، التليجرام، مفتاح ADB، وأزرار المتابعة هينزلوا في نفس اللحظة ويشوفوا كل الأجهزة كـ DVR!"));

            tabs.TabPages.Add(MakePage("3️⃣ نظام الـ DVR وربط الفروع",
                "إزاي تخلي كل تليفوناتك كأنهم كاميرات DVR متوصلة ببعض:\r\n\r\n" +
                "• على الشبكة المحلية (الواي فاي):\r\n" +
                "  اضغط «📺 فتح الكل كـ DVR» في الشريط فوق؛ هيقسم الشاشة ويفتح كل التليفونات جنب بعض.\r\n" +
                "  ولأي موبايل واحد، دوس «🎥 البث المباشر» أو «📺 الشاشة».\r\n\r\n" +
                "• من أي مكان عبر الإنترنت (فروع):\r\n" +
                "  1) من تبويب «👑 الفروع (المالك)» أو من تطبيق الفولد، اعمل «QR فرع جديد».\r\n" +
                "  2) افتح FlipGuard على التليفون التاني وامسح الـ QR — هياخد جودة التصوير، البطارية، التبريد، الجدول، وتوكن التليجرام والوشوش لوحده ويبدأ يشتغل.\r\n\r\n" +
                "• سحب الفيديوهات للكمبيوتر:\r\n" +
                "  البرنامج بينسخ الفيديوهات المكتملة تلقائياً لمجلد D:\\FlipGuard_Archive\\<اسم الموبايل>\\Videos\\ من غير ما يمسح حاجة من الموبايل (الموبايل بينظف نفسه دوري زي الـ DVR)."));

            tabs.TabPages.Add(MakePage("4️⃣ تليفون شاشته محروقة (زي S10+)",
                "التليفون اللي شاشته محروقة ومش بتشوفها معموله 3 حمايات:\r\n\r\n" +
                "1) في الشبح كنترول، بمجرد توصيله مرة واحدة بالكابل ياخد إذن WRITE_SECURE_SETTINGS + تفعيل FlipRemoteAccessibility.\r\n" +
                "2) جوه FlipGuard، خاصية «خلّي التصحيح اللاسلكي شغال» شغالة افتراضياً: كل ما التليفون يرستر أو يفصل شحن ويرجع يفتح، أول ما يلقط واي فاي بيشغّل adb_wifi_enabled لوحده.\r\n" +
                "3) الشبح كنترول بيعمل بحث تلقائي بالشبكة (mDNS + IPs المحفوظة) كل 30 ثانية ويلقطه تاني من غير ما تحتاج شاشة أو وصلة HDMI للتليفزيون.\r\n" +
                "4) تقدر دايماً تفتح شاشته بالماوس من زرار «📺 الشاشة»."));

            tabs.TabPages.Add(MakePage("5️⃣ My Cloud + Smart View + Gemini",
                "• ☁️ My Cloud Home (192.168.1.107):\r\n" +
                "  من تبويب My Cloud تقدر تربط حساب WD مرة واحدة بالمتصفح (عشان كود التحقق)، وبعدها تفتح الفولدرات، ترفع، تحمّل، أو تحذف بدون ما ويندوز 11 يمنعك.\r\n\r\n" +
                "• 📺 الشاشة الكبيرة (Smart View):\r\n" +
                "  من كارت أي موبايل تقدر تعرض شاشته بملء الشاشة على شاشة الكمبيوتر/التلفزيون، أو تفتح Smart View على الموبايل يبعت لشاشة السامسونج.\r\n\r\n" +
                "• 🤖 اسأل Gemini (الشبح برو):\r\n" +
                "  اضغط «🤖 اسأل Gemini» فوق واسأله عن أي عطل أو أي زرار أو حالة الموبايلات، وكمان وزّع مفتاح Gemini من هناك لكل تليفوناتك بضغطة."));

            Controls.Add(tabs);
        }

        private TabPage MakePage(string title, string content)
        {
            TabPage tp = new TabPage(title) { BackColor = Color.White, Padding = new Padding(12) };
            TextBox tb = new TextBox
            {
                Dock = DockStyle.Fill,
                Multiline = true,
                ReadOnly = true,
                ScrollBars = ScrollBars.Vertical,
                BorderStyle = BorderStyle.None,
                BackColor = Color.White,
                ForeColor = Color.FromArgb(15, 23, 42),
                Font = new Font("Segoe UI", 10.5f),
                Text = content
            };
            tp.Controls.Add(tb);
            return tp;
        }
    }
}
