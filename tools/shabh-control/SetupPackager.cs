// Single-file installer generator: bundles ShabhControl.exe + tools (adb.exe, scrcpy.exe, DLLs)
// into a standalone self-extracting Windows executable: D:\ShabhControl\ShabhControl_Setup.exe.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Text;

namespace ShabhControl
{
    public static class SetupPackager
    {
        public static string BuildSingleFileInstaller(string adbExe, string scrcpyExe, Action<string> log)
        {
            string baseDir = AppDomain.CurrentDomain.BaseDirectory;
            string exePath = Path.Combine(baseDir, "ShabhControl.exe");
            if (!File.Exists(exePath)) exePath = @"D:\ShabhControl\ShabhControl.exe";
            if (!File.Exists(exePath)) return "ملف ShabhControl.exe غير موجود.";

            string outExe = Path.Combine(Path.GetDirectoryName(exePath), "ShabhControl_Setup.exe");
            string tmpRoot = Path.Combine(Path.GetTempPath(), "ShabhSetup_" + DateTime.Now.Ticks);
            string stageDir = Path.Combine(tmpRoot, "stage");
            string toolsDir = Path.Combine(stageDir, "tools");
            string zipPath = Path.Combine(tmpRoot, "payload.zip");
            string stubCs = Path.Combine(tmpRoot, "InstallerStub.cs");

            try
            {
                Directory.CreateDirectory(toolsDir);
                if (log != null) log("📦 جاري تجهيز ملفات التثبيت الواحد...");

                File.Copy(exePath, Path.Combine(stageDir, "ShabhControl.exe"), true);

                // Copy adb + scrcpy runtime files into tools\
                string adbDir = File.Exists(adbExe) ? Path.GetDirectoryName(adbExe) : "";
                string scDir = File.Exists(scrcpyExe) ? Path.GetDirectoryName(scrcpyExe) : "";
                CopyToolFiles(scDir, toolsDir);
                CopyToolFiles(adbDir, toolsDir);

                if (!File.Exists(Path.Combine(toolsDir, "adb.exe")))
                {
                    return "لم يتم العثور على adb.exe لتضمينه.";
                }

                ZipFile.CreateFromDirectory(stageDir, zipPath, CompressionLevel.Optimal, false);
                File.WriteAllText(stubCs, BuildStubSource(), new UTF8Encoding(true));

                string csc = @"C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe";
                if (!File.Exists(csc)) csc = @"C:\Windows\Microsoft.NET\Framework\v4.0.30319\csc.exe";
                if (!File.Exists(csc)) return "مترجم C# (csc.exe) غير موجود على الجهاز.";

                string args = "/nologo /codepage:65001 /target:winexe /out:\"" + outExe + "\" " +
                              "/reference:System.Windows.Forms.dll /reference:System.Drawing.dll /reference:System.dll " +
                              "/reference:System.IO.Compression.dll /reference:System.IO.Compression.FileSystem.dll " +
                              "/resource:\"" + zipPath + "\",ShabhControl.payload.zip \"" + stubCs + "\"";

                ProcessStartInfo psi = new ProcessStartInfo(csc, args);
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                using (Process p = Process.Start(psi))
                {
                    string so = p.StandardOutput.ReadToEnd();
                    string se = p.StandardError.ReadToEnd();
                    p.WaitForExit(60000);
                    if (p.ExitCode != 0 || !File.Exists(outExe))
                    {
                        return "فشل تجميع المثبت: " + so + " " + se;
                    }
                }
                if (log != null) log("✓ تم إنشاء ملف التسطيب الواحد بنجاح: " + outExe);
                return null;
            }
            catch (Exception ex)
            {
                return "خطأ إنشاء ملف التسطيب: " + ex.Message;
            }
            finally
            {
                try { if (Directory.Exists(tmpRoot)) Directory.Delete(tmpRoot, true); } catch { }
            }
        }

        private static void CopyToolFiles(string srcDir, string dstDir)
        {
            if (string.IsNullOrEmpty(srcDir) || !Directory.Exists(srcDir)) return;
            string[] exts = new string[] { ".exe", ".dll" };
            foreach (string f in Directory.GetFiles(srcDir))
            {
                string fn = Path.GetFileName(f);
                string ext = Path.GetExtension(fn).ToLowerInvariant();
                bool want = fn.Equals("scrcpy-server", StringComparison.OrdinalIgnoreCase) ||
                            fn.StartsWith("adb", StringComparison.OrdinalIgnoreCase) ||
                            fn.StartsWith("Adb", StringComparison.OrdinalIgnoreCase) ||
                            fn.StartsWith("scrcpy", StringComparison.OrdinalIgnoreCase) ||
                            fn.StartsWith("av", StringComparison.OrdinalIgnoreCase) ||
                            fn.StartsWith("SDL", StringComparison.OrdinalIgnoreCase) ||
                            fn.StartsWith("swresample", StringComparison.OrdinalIgnoreCase) ||
                            fn.StartsWith("libusb", StringComparison.OrdinalIgnoreCase);
                if (!want && Array.IndexOf(exts, ext) < 0) continue;
                if (want)
                {
                    string dst = Path.Combine(dstDir, fn);
                    if (!File.Exists(dst)) File.Copy(f, dst, true);
                }
            }
        }

        private static string BuildStubSource()
        {
            return
@"using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Windows.Forms;

namespace ShabhSetup
{
    static class Program
    {
        [STAThread]
        static void Main()
        {
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            string defDir = Directory.Exists(@""D:\"") ? @""D:\ShabhControl"" : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), ""ShabhControl"");

            using (Form f = new Form())
            {
                f.Text = ""تثبيت الشبح كنترول — التجهيز الكامل"";
                f.Size = new Size(480, 230);
                f.StartPosition = FormStartPosition.CenterScreen;
                f.RightToLeft = RightToLeft.Yes;
                f.RightToLeftLayout = true;
                f.BackColor = Color.White;
                f.Font = new Font(""Segoe UI"", 10f);

                Label lbl = new Label { Text = ""اختر مسار تثبيت الشبح كنترول (البرنامج + ADB + Scrcpy):"", Location = new Point(20, 20), Size = new Size(420, 26) };
                TextBox pathBox = new TextBox { Text = defDir, Location = new Point(20, 54), Size = new Size(340, 28), BorderStyle = BorderStyle.FixedSingle };
                Button br = new Button { Text = ""تصفح"", Location = new Point(368, 52), Size = new Size(72, 28) };
                br.Click += delegate { using (FolderBrowserDialog fbd = new FolderBrowserDialog()) { if (fbd.ShowDialog() == DialogResult.OK) pathBox.Text = fbd.SelectedPath; } };

                Label note = new Label { Text = ""بعد التثبيت افتح «⚙️ الضبط والسحابة» وسجّل بحساب المالك لسحب كل ضبطك وأجهزتك."", Location = new Point(20, 94), Size = new Size(420, 40), ForeColor = Color.DimGray };
                Button go = new Button { Text = ""تثبيت وتشغيل الآن 🚀"", Location = new Point(20, 142), Size = new Size(420, 38), BackColor = Color.FromArgb(2, 132, 199), ForeColor = Color.White, FlatStyle = FlatStyle.Flat };
                go.FlatAppearance.BorderSize = 0;
                go.Click += delegate
                {
                    string target = pathBox.Text.Trim();
                    if (target.Length == 0) return;
                    go.Enabled = false;
                    try
                    {
                        foreach (Process pr in Process.GetProcessesByName(""ShabhControl"")) { try { pr.Kill(); pr.WaitForExit(3000); } catch { } }
                        Directory.CreateDirectory(target);
                        string tmpZip = Path.Combine(Path.GetTempPath(), ""shabh_payload_"" + Guid.NewGuid().ToString(""N"") + "".zip"");
                        using (Stream rs = Assembly.GetExecutingAssembly().GetManifestResourceStream(""ShabhControl.payload.zip""))
                        using (FileStream fs = new FileStream(tmpZip, FileMode.Create, FileAccess.Write))
                        {
                            rs.CopyTo(fs);
                        }
                        using (ZipArchive za = ZipFile.OpenRead(tmpZip))
                        {
                            foreach (ZipArchiveEntry ent in za.Entries)
                            {
                                if (string.IsNullOrEmpty(ent.Name)) continue;
                                string dst = Path.Combine(target, ent.FullName.Replace('/', Path.DirectorySeparatorChar));
                                Directory.CreateDirectory(Path.GetDirectoryName(dst));
                                ent.ExtractToFile(dst, true);
                            }
                        }
                        try { File.Delete(tmpZip); } catch { }
                        string sharedAdb = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), ""AlshabhSharedAdb"");
                        Directory.CreateDirectory(sharedAdb);
                        foreach (string fn in new string[] { ""adb.exe"", ""AdbWinApi.dll"", ""AdbWinUsbApi.dll"" })
                        {
                            string sf = Path.Combine(target, ""tools"", fn);
                            if (File.Exists(sf)) File.Copy(sf, Path.Combine(sharedAdb, fn), true);
                        }
                        CreateDesktopShortcut(Path.Combine(target, ""ShabhControl.exe""));
                        Process.Start(Path.Combine(target, ""ShabhControl.exe""));
                        f.Close();
                    }
                    catch (Exception ex)
                    {
                        go.Enabled = true;
                        MessageBox.Show(f, ""تعذر التثبيت: "" + ex.Message);
                    }
                };
                f.Controls.AddRange(new Control[] { lbl, pathBox, br, note, go });
                Application.Run(f);
            }
        }

        private static void CreateDesktopShortcut(string exe)
        {
            try
            {
                string lnk = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), ""الشبح كنترول.lnk"");
                Type t = Type.GetTypeFromProgID(""WScript.Shell"");
                object sh = Activator.CreateInstance(t);
                object sc = t.InvokeMember(""CreateShortcut"", System.Reflection.BindingFlags.InvokeMethod, null, sh, new object[] { lnk });
                Type st = sc.GetType();
                st.InvokeMember(""TargetPath"", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { exe });
                st.InvokeMember(""WorkingDirectory"", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { Path.GetDirectoryName(exe) });
                st.InvokeMember(""Description"", System.Reflection.BindingFlags.SetProperty, null, sc, new object[] { ""الشبح كنترول — مركز التحكم والمراقبة"" });
                st.InvokeMember(""Save"", System.Reflection.BindingFlags.InvokeMethod, null, sc, null);
            }
            catch { }
        }
    }
}
";
        }
    }
}
