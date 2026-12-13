// «👑 الفروع» — owner mode of ShabhControl: the same account as the owner's phone (FlipGuard
// over Supabase). Coloured branch cards, orders (photo, video, recording, siren, open/closed,
// schedule), live view of one camera or all of them, and tray alerts when a branch goes silent.
// Text and numbers only go through Supabase; photos/videos go to Telegram, live video is
// phone → browser directly (WebRTC).
// C# 5 (csc of .NET Framework 4): no string interpolation, no ?. operator.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace ShabhControl
{
    public class CloudResult
    {
        public int Code;
        public string Body = "";
        public bool Ok { get { return Code >= 200 && Code < 300; } }

        public string Message()
        {
            try
            {
                Dictionary<string, object> d = new JavaScriptSerializer().DeserializeObject(Body) as Dictionary<string, object>;
                if (d != null)
                {
                    foreach (string k in new string[] { "message", "msg", "error_description" })
                        if (d.ContainsKey(k) && d[k] != null && d[k].ToString().Length > 0) return d[k].ToString();
                }
            }
            catch { }
            if (Code == -1) return "مفيش إنترنت";
            return Body.Length > 120 ? Body.Substring(0, 120) : Body;
        }
    }

    /// <summary>Owner session + REST calls (same project and anon key as the app's CloudLink.kt).</summary>
    public static class OwnerCloud
    {
        public const string UrlBase = "https://avsflapajqenqfihgtqw.supabase.co";
        public const string LiveViewer = "https://zpzz300-rgb.github.io/FlipGuard/live/";
        private const string Anon =
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF2c2ZsYXBhanFlbnFmaWhndHF3Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTY5Njc4NzYsImV4cCI6MjExMjU0Mzg3Nn0.3aXBFDey_YbFiHFz6948AymWjib-KUg5ML6Bvji1s8Y";
        private static readonly string StoreFile = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "ShabhControl", "owner.dat");

        public static string Email = "";
        private static string _refresh = "";
        private static string _access = "";
        private static DateTime _expires = DateTime.MinValue;
        private static readonly object Gate = new object();

        static OwnerCloud()
        {
            ServicePointManager.SecurityProtocol = (SecurityProtocolType)3072; // TLS 1.2
            Load();
        }

        public static bool SignedIn { get { return _refresh.Length > 0; } }

        private static void Load()
        {
            try
            {
                if (!File.Exists(StoreFile)) return;
                byte[] plain = ProtectedData.Unprotect(File.ReadAllBytes(StoreFile), null, DataProtectionScope.CurrentUser);
                Dictionary<string, object> d = new JavaScriptSerializer().DeserializeObject(Encoding.UTF8.GetString(plain)) as Dictionary<string, object>;
                if (d == null) return;
                Email = Str(d, "email");
                _refresh = Str(d, "refresh");
            }
            catch { }
        }

        private static void Save()
        {
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(StoreFile));
                Dictionary<string, object> d = new Dictionary<string, object>();
                d["email"] = Email;
                d["refresh"] = _refresh;
                byte[] plain = Encoding.UTF8.GetBytes(new JavaScriptSerializer().Serialize(d));
                File.WriteAllBytes(StoreFile, ProtectedData.Protect(plain, null, DataProtectionScope.CurrentUser));
            }
            catch { }
        }

        public static string Str(Dictionary<string, object> d, string k)
        {
            if (d == null || !d.ContainsKey(k) || d[k] == null) return "";
            return d[k].ToString();
        }

        public static CloudResult Http(string method, string path, string body, string bearer)
        {
            CloudResult r = new CloudResult();
            try
            {
                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(UrlBase + path);
                req.Method = method;
                req.Timeout = 15000;
                req.ReadWriteTimeout = 15000;
                req.Headers["apikey"] = Anon;
                req.Headers["Authorization"] = "Bearer " + (bearer ?? Anon);
                req.ContentType = "application/json";
                if (body != null)
                {
                    byte[] b = Encoding.UTF8.GetBytes(body);
                    req.ContentLength = b.Length;
                    using (Stream s = req.GetRequestStream()) s.Write(b, 0, b.Length);
                }
                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                using (StreamReader sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                {
                    r.Code = (int)resp.StatusCode;
                    r.Body = sr.ReadToEnd();
                }
            }
            catch (WebException we)
            {
                HttpWebResponse resp = we.Response as HttpWebResponse;
                if (resp == null) { r.Code = -1; return r; }
                r.Code = (int)resp.StatusCode;
                try { using (StreamReader sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8)) r.Body = sr.ReadToEnd(); } catch { }
            }
            catch (Exception ex)
            {
                r.Code = -2;
                r.Body = ex.Message;
            }
            return r;
        }

        private static string Json(Dictionary<string, object> d) { return new JavaScriptSerializer().Serialize(d); }

        private static void TakeSession(string body)
        {
            Dictionary<string, object> d = new JavaScriptSerializer().DeserializeObject(body) as Dictionary<string, object>;
            _access = Str(d, "access_token");
            string rt = Str(d, "refresh_token");
            if (rt.Length > 0) _refresh = rt;
            int sec = 3600;
            int.TryParse(Str(d, "expires_in"), out sec);
            _expires = DateTime.UtcNow.AddSeconds(sec - 60);
            Save();
        }

        /// <summary>Sign in with the owner's account (new accounts are closed on the server).</summary>
        public static string SignIn(string email, string pass)
        {
            Dictionary<string, object> d = new Dictionary<string, object>();
            d["email"] = email.Trim();
            d["password"] = pass;
            CloudResult r = Http("POST", "/auth/v1/token?grant_type=password", Json(d), null);
            if (!r.Ok)
            {
                string m = r.Message();
                if (m.IndexOf("Invalid login", StringComparison.OrdinalIgnoreCase) >= 0) return "الإيميل أو الباسورد غلط";
                return m;
            }
            lock (Gate)
            {
                Email = email.Trim();
                TakeSession(r.Body);
            }
            return null;
        }

        public static void SignOut()
        {
            lock (Gate)
            {
                _refresh = ""; _access = ""; Email = "";
                try { File.Delete(StoreFile); } catch { }
            }
        }

        /// <summary>A valid access token, refreshed when needed; null = sign in again.</summary>
        public static string Token()
        {
            lock (Gate)
            {
                if (_refresh.Length == 0) return null;
                if (_access.Length > 0 && DateTime.UtcNow < _expires) return _access;
                Dictionary<string, object> d = new Dictionary<string, object>();
                d["refresh_token"] = _refresh;
                CloudResult r = Http("POST", "/auth/v1/token?grant_type=refresh_token", Json(d), null);
                if (r.Ok) { TakeSession(r.Body); return _access; }
                if (r.Code == -1) return _access.Length > 0 ? _access : null;
                _refresh = ""; _access = "";
                Save();
                return null;
            }
        }

        public static object[] GetArray(string path, out string error)
        {
            error = null;
            string tok = Token();
            if (tok == null) { error = "login"; return null; }
            CloudResult r = Http("GET", path, null, tok);
            if (!r.Ok) { error = r.Message(); return null; }
            object[] arr = new JavaScriptSerializer().DeserializeObject(r.Body) as object[];
            return arr ?? new object[0];
        }

        public static string Rpc(string fn, Dictionary<string, object> args)
        {
            string tok = Token();
            if (tok == null) return "سجّل دخول تاني";
            CloudResult r = Http("POST", "/rest/v1/rpc/" + fn, Json(args), tok);
            return r.Ok ? null : r.Message();
        }
    }

    public class Branch
    {
        public string Id = "", Place = "", Model = "", Live = "", Activity = "", Version = "";
        public bool HasStatus, Charging, Recording, ChargingKnown, RecordingKnown;
        public int Battery = -1, FreeMb = -1;
        public double Temp = double.NaN;
        public DateTime Updated = DateTime.MinValue, ActivityAt = DateTime.MinValue;
        public string LastCmd = "", LastState = "", LastResult = "";
        public DateTime LastCmdAt = DateTime.MinValue;
    }

}
