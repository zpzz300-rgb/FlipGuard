// Cloud & local encrypted profile sync for ShabhControl:
// - Saves preferences & tokens locally with Windows DPAPI (%APPDATA%\ShabhControl\prefs.dat)
// - Syncs settings + ADB identity keys (adbkey) + Telegram/Gemini presets into the Owner's
//   Supabase Auth user_metadata ("fg_profile") encrypted client-side with AES-256-CBC.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Collections.Generic;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Web.Script.Serialization;

namespace ShabhControl
{
    public class SyncedPrefs
    {
        public int ThemeIdx = 0; // 0 = Notion Crisp Light
        public string ViewMode = "cards"; // "cards" | "rows"
        public bool MirrorNotif = true;
        public bool AutoBackup = false;
        public bool AutoPullVideos = true;
        public string ArchiveDir = @"D:\FlipGuard_Archive";
        public string TgToken = "";
        public string TgChatId = "";
        public string GeminiKey = "";
        public string MyCloudIp = "192.168.1.107";
        public string AdbKeyPrivB64 = "";
        public string AdbKeyPubB64 = "";
        public List<string> KnownWireless = new List<string>();
    }

    public static class CloudProfile
    {
        public static SyncedPrefs Current = new SyncedPrefs();
        public static DateTime LastSyncUtc = DateTime.MinValue;
        public static event Action Changed;

        private static string PrefsFile
        {
            get
            {
                string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "ShabhControl");
                Directory.CreateDirectory(dir);
                return Path.Combine(dir, "prefs.dat");
            }
        }

        private static string AndroidDir
        {
            get { return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), ".android"); }
        }

        public static void LoadLocal()
        {
            try
            {
                if (!File.Exists(PrefsFile)) return;
                byte[] plain = ProtectedData.Unprotect(File.ReadAllBytes(PrefsFile), null, DataProtectionScope.CurrentUser);
                Dictionary<string, object> d = new JavaScriptSerializer().DeserializeObject(Encoding.UTF8.GetString(plain)) as Dictionary<string, object>;
                if (d != null) ApplyMap(d, Current);
            }
            catch { }
        }

        public static void SaveLocal()
        {
            try
            {
                CaptureLocalAdbKey();
                byte[] plain = Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(ToMap(Current)));
                File.WriteAllBytes(PrefsFile, ProtectedData.Protect(plain, null, DataProtectionScope.CurrentUser));
            }
            catch { }
        }

        public static void CaptureLocalAdbKey()
        {
            try
            {
                string priv = Path.Combine(AndroidDir, "adbkey");
                string pub = Path.Combine(AndroidDir, "adbkey.pub");
                if (File.Exists(priv)) Current.AdbKeyPrivB64 = Convert.ToBase64String(File.ReadAllBytes(priv));
                if (File.Exists(pub)) Current.AdbKeyPubB64 = Convert.ToBase64String(File.ReadAllBytes(pub));
            }
            catch { }
        }

        public static bool RestoreAdbKeyIfMissing()
        {
            try
            {
                if (string.IsNullOrEmpty(Current.AdbKeyPrivB64)) return false;
                string priv = Path.Combine(AndroidDir, "adbkey");
                string pub = Path.Combine(AndroidDir, "adbkey.pub");
                if (File.Exists(priv) && new FileInfo(priv).Length > 100) return false;
                Directory.CreateDirectory(AndroidDir);
                File.WriteAllBytes(priv, Convert.FromBase64String(Current.AdbKeyPrivB64));
                if (!string.IsNullOrEmpty(Current.AdbKeyPubB64))
                    File.WriteAllBytes(pub, Convert.FromBase64String(Current.AdbKeyPubB64));
                return true;
            }
            catch { return false; }
        }

        public static string PushToCloud()
        {
            string tok = OwnerCloud.Token();
            if (tok == null) return "سجّل دخول حساب المالك الأول";
            SaveLocal();

            string uid, email;
            string uErr = FetchUserIdentity(tok, out uid, out email);
            if (uErr != null) return uErr;

            string json = new JavaScriptSerializer().Serialize(ToMap(Current));
            string enc = Encrypt(json, uid, email);
            Dictionary<string, object> data = new Dictionary<string, object>();
            data["fg_profile"] = enc;
            data["fg_profile_at"] = DateTime.UtcNow.ToString("o");
            Dictionary<string, object> body = new Dictionary<string, object>();
            body["data"] = data;

            CloudResult r = OwnerCloud.Http("PUT", "/auth/v1/user", new JavaScriptSerializer().Serialize(body), tok);
            if (!r.Ok) return "فشل الرفع للسحابة: " + r.Message();
            LastSyncUtc = DateTime.UtcNow;
            return null;
        }

        public static string PullFromCloud()
        {
            string tok = OwnerCloud.Token();
            if (tok == null) return "سجّل دخول حساب المالك الأول";

            CloudResult r = OwnerCloud.Http("GET", "/auth/v1/user", null, tok);
            if (!r.Ok) return "فشل السحب من السحابة: " + r.Message();
            Dictionary<string, object> u = new JavaScriptSerializer().DeserializeObject(r.Body) as Dictionary<string, object>;
            if (u == null) return "رد غير متوقع من السيرفر";
            string uid = OwnerCloud.Str(u, "id");
            string email = OwnerCloud.Str(u, "email");
            Dictionary<string, object> meta = u.ContainsKey("user_metadata") ? u["user_metadata"] as Dictionary<string, object> : null;
            if (meta == null || !meta.ContainsKey("fg_profile")) return "لسه مفيش نسخة محفوظة على الحساب ده — اضغط حفظ للسحابة الأول";

            string enc = OwnerCloud.Str(meta, "fg_profile");
            string plain = Decrypt(enc, uid, email);
            if (plain == null) return "تعذر فك تشفير بيانات الحساب";

            Dictionary<string, object> map = new JavaScriptSerializer().DeserializeObject(plain) as Dictionary<string, object>;
            if (map == null) return "بيانات غير صالحة";
            ApplyMap(map, Current);
            RestoreAdbKeyIfMissing();
            SaveLocal();
            LastSyncUtc = DateTime.UtcNow;
            if (Changed != null) Changed();
            return null;
        }

        private static string FetchUserIdentity(string tok, out string uid, out string email)
        {
            uid = ""; email = "";
            CloudResult r = OwnerCloud.Http("GET", "/auth/v1/user", null, tok);
            if (!r.Ok) return "تعذر قراءة بيانات الحساب: " + r.Message();
            Dictionary<string, object> u = new JavaScriptSerializer().DeserializeObject(r.Body) as Dictionary<string, object>;
            if (u == null) return "رد الحساب فاضي";
            uid = OwnerCloud.Str(u, "id");
            email = OwnerCloud.Str(u, "email");
            if (uid.Length == 0 || email.Length == 0) return "الحساب ناقص معرف أو إيميل";
            return null;
        }

        private static byte[] DeriveKey(string uid, string email)
        {
            string pass = uid.Trim() + "|" + email.Trim().ToLowerInvariant();
            byte[] salt = Encoding.UTF8.GetBytes("fg_sync_2026");
            using (Rfc2898DeriveBytes kdf = new Rfc2898DeriveBytes(Encoding.UTF8.GetBytes(pass), salt, 10000))
            {
                return kdf.GetBytes(32);
            }
        }

        private static string Encrypt(string plain, string uid, string email)
        {
            byte[] key = DeriveKey(uid, email);
            using (AesCryptoServiceProvider aes = new AesCryptoServiceProvider())
            {
                aes.Key = key;
                aes.Mode = CipherMode.CBC;
                aes.Padding = PaddingMode.PKCS7;
                aes.GenerateIV();
                using (MemoryStream ms = new MemoryStream())
                using (CryptoStream cs = new CryptoStream(ms, aes.CreateEncryptor(), CryptoStreamMode.Write))
                {
                    byte[] raw = Encoding.UTF8.GetBytes(plain);
                    cs.Write(raw, 0, raw.Length);
                    cs.FlushFinalBlock();
                    return "v1:" + Convert.ToBase64String(aes.IV) + ":" + Convert.ToBase64String(ms.ToArray());
                }
            }
        }

        private static string Decrypt(string enc, string uid, string email)
        {
            try
            {
                if (string.IsNullOrEmpty(enc) || !enc.StartsWith("v1:")) return null;
                string[] parts = enc.Split(':');
                if (parts.Length != 3) return null;
                byte[] iv = Convert.FromBase64String(parts[1]);
                byte[] ct = Convert.FromBase64String(parts[2]);
                byte[] key = DeriveKey(uid, email);
                using (AesCryptoServiceProvider aes = new AesCryptoServiceProvider())
                {
                    aes.Key = key;
                    aes.IV = iv;
                    aes.Mode = CipherMode.CBC;
                    aes.Padding = PaddingMode.PKCS7;
                    using (MemoryStream ms = new MemoryStream())
                    using (CryptoStream cs = new CryptoStream(ms, aes.CreateDecryptor(), CryptoStreamMode.Write))
                    {
                        cs.Write(ct, 0, ct.Length);
                        cs.FlushFinalBlock();
                        return Encoding.UTF8.GetString(ms.ToArray());
                    }
                }
            }
            catch { return null; }
        }

        private static Dictionary<string, object> ToMap(SyncedPrefs p)
        {
            Dictionary<string, object> d = new Dictionary<string, object>();
            d["themeIdx"] = p.ThemeIdx;
            d["viewMode"] = p.ViewMode ?? "cards";
            d["mirrorNotif"] = p.MirrorNotif;
            d["autoBackup"] = p.AutoBackup;
            d["autoPullVideos"] = p.AutoPullVideos;
            d["archiveDir"] = p.ArchiveDir ?? @"D:\FlipGuard_Archive";
            d["tgToken"] = p.TgToken ?? "";
            d["tgChatId"] = p.TgChatId ?? "";
            d["geminiKey"] = p.GeminiKey ?? "";
            d["myCloudIp"] = p.MyCloudIp ?? "192.168.1.107";
            d["adbPriv"] = p.AdbKeyPrivB64 ?? "";
            d["adbPub"] = p.AdbKeyPubB64 ?? "";
            d["knownWireless"] = p.KnownWireless != null ? p.KnownWireless.ToArray() : new string[0];
            return d;
        }

        private static void ApplyMap(Dictionary<string, object> d, SyncedPrefs p)
        {
            int ti;
            if (d.ContainsKey("themeIdx") && int.TryParse(d["themeIdx"].ToString(), out ti)) p.ThemeIdx = ti;
            if (d.ContainsKey("viewMode") && d["viewMode"] != null) p.ViewMode = d["viewMode"].ToString();
            bool b;
            if (d.ContainsKey("mirrorNotif") && bool.TryParse(d["mirrorNotif"].ToString(), out b)) p.MirrorNotif = b;
            if (d.ContainsKey("autoBackup") && bool.TryParse(d["autoBackup"].ToString(), out b)) p.AutoBackup = b;
            if (d.ContainsKey("autoPullVideos") && bool.TryParse(d["autoPullVideos"].ToString(), out b)) p.AutoPullVideos = b;
            string arch = OwnerCloud.Str(d, "archiveDir");
            if (arch.Length > 0) p.ArchiveDir = arch;
            string tt = OwnerCloud.Str(d, "tgToken");
            if (tt.Length > 0) p.TgToken = tt;
            string tc = OwnerCloud.Str(d, "tgChatId");
            if (tc.Length > 0) p.TgChatId = tc;
            string gk = OwnerCloud.Str(d, "geminiKey");
            if (gk.Length > 0) p.GeminiKey = gk;
            string mc = OwnerCloud.Str(d, "myCloudIp");
            if (mc.Length > 0) p.MyCloudIp = mc;
            string ap = OwnerCloud.Str(d, "adbPriv");
            if (ap.Length > 0) p.AdbKeyPrivB64 = ap;
            string apb = OwnerCloud.Str(d, "adbPub");
            if (apb.Length > 0) p.AdbKeyPubB64 = apb;
            object[] kw = d.ContainsKey("knownWireless") ? d["knownWireless"] as object[] : null;
            if (kw != null && kw.Length > 0)
            {
                List<string> merged = new List<string>(p.KnownWireless ?? new List<string>());
                foreach (object o in kw)
                {
                    if (o == null) continue;
                    string s = o.ToString().Trim();
                    if (s.Length > 0 && !merged.Contains(s)) merged.Add(s);
                }
                p.KnownWireless = merged;
            }
        }
    }
}
