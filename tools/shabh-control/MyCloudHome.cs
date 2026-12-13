// «☁️ My Cloud Home» manager for ShabhControl:
// Connects to WD My Cloud Home (192.168.1.107 + remotewd REST SDK v2) with DPAPI-encrypted
// OAuth tokens (never stores passwords), plus optional mapped local folder browsing.
// C# 5 (.NET Framework 4): no string interpolation ($""), no ?. operator.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace ShabhControl
{
    public class MyCloudItem
    {
        public string Id = "";
        public string Name = "";
        public string MimeType = "";
        public long Size = 0;
        public string Modified = "";
        public bool IsFolder { get { return MimeType == "application/x.wd.dir"; } }
        public string LocalFullPath = "";
    }

    public static class MyCloudClient
    {
        public const string ClientId = "KldIWb3s0OQySINZOis4u478Fk1gJnJm";
        public const string AuthBase = "https://auth0.accounts.westerndigital.com";
        public const string RedirectUri = "https://prod.accounts.westerndigital.com";
        public const string KeystoneDevices = "https://prod.wdckeystone.com/device/v1/user/devices";
        public const string FolderMime = "application/x.wd.dir";

        private static string StorePath
        {
            get
            {
                string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "ShabhControl");
                Directory.CreateDirectory(dir);
                return Path.Combine(dir, "mycloud.dat");
            }
        }

        private static string _accessToken = "";
        private static string _refreshToken = "";
        private static long _expiresMs = 0;
        private static string _localIp = "192.168.1.107";
        private static string _sdkBase = "";
        private static string _deviceName = "";
        private static string _localSharePath = "";
        private static bool _loaded = false;
        private static readonly object _lock = new object();

        static MyCloudClient()
        {
            try
            {
                ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072 | (SecurityProtocolType)768;
            }
            catch { }
            ServicePointManager.ServerCertificateValidationCallback = ValidateServerCert;
        }

        private static bool ValidateServerCert(object sender, X509Certificate cert, X509Chain chain, SslPolicyErrors errors)
        {
            if (errors == SslPolicyErrors.None) return true;
            HttpWebRequest req = sender as HttpWebRequest;
            if (req != null && req.Address != null)
            {
                string h = (req.Address.Host ?? "").ToLowerInvariant();
                if (h.EndsWith(".remotewd.com") || h.StartsWith("192.168.")) return true;
            }
            return false;
        }

        public static void EnsureLoaded()
        {
            lock (_lock)
            {
                if (_loaded) return;
                _loaded = true;
                try
                {
                    if (!File.Exists(StorePath)) return;
                    byte[] raw = ProtectedData.Unprotect(File.ReadAllBytes(StorePath), null, DataProtectionScope.CurrentUser);
                    string json = Encoding.UTF8.GetString(raw);
                    Dictionary<string, object> d = new JavaScriptSerializer().DeserializeObject(json) as Dictionary<string, object>;
                    if (d == null) return;
                    _accessToken = Str(d, "access_token", "");
                    _refreshToken = Str(d, "refresh_token", "");
                    long exp = 0;
                    long.TryParse(Str(d, "expires_ms", "0"), out exp);
                    _expiresMs = exp;
                    string ip = Str(d, "local_ip", "192.168.1.107");
                    if (ip.Length > 0) _localIp = ip;
                    _sdkBase = Str(d, "sdk_base", "");
                    _deviceName = Str(d, "device_name", "");
                    _localSharePath = Str(d, "local_share", "");
                }
                catch { }
            }
        }

        private static void Save()
        {
            lock (_lock)
            {
                try
                {
                    Dictionary<string, object> d = new Dictionary<string, object>();
                    d["access_token"] = _accessToken ?? "";
                    d["refresh_token"] = _refreshToken ?? "";
                    d["expires_ms"] = _expiresMs.ToString();
                    d["local_ip"] = _localIp ?? "192.168.1.107";
                    d["sdk_base"] = _sdkBase ?? "";
                    d["device_name"] = _deviceName ?? "";
                    d["local_share"] = _localSharePath ?? "";
                    string json = new JavaScriptSerializer().Serialize(d);
                    byte[] enc = ProtectedData.Protect(Encoding.UTF8.GetBytes(json), null, DataProtectionScope.CurrentUser);
                    File.WriteAllBytes(StorePath, enc);
                }
                catch { }
            }
        }

        public static bool Connected { get { EnsureLoaded(); return _refreshToken.Length > 0 || _accessToken.Length > 0; } }
        public static string LocalIp { get { EnsureLoaded(); return _localIp; } set { EnsureLoaded(); _localIp = string.IsNullOrEmpty(value) ? "192.168.1.107" : value.Trim(); Save(); } }
        public static string DeviceName { get { EnsureLoaded(); return _deviceName; } }
        public static string SdkBase { get { EnsureLoaded(); return _sdkBase; } }
        public static string LocalSharePath { get { EnsureLoaded(); return _localSharePath; } set { EnsureLoaded(); _localSharePath = value == null ? "" : value.Trim(); Save(); } }

        public static void Disconnect()
        {
            EnsureLoaded();
            _accessToken = "";
            _refreshToken = "";
            _expiresMs = 0;
            _sdkBase = "";
            _deviceName = "";
            Save();
        }

        public static string BuildAuthUrl(string ip)
        {
            string stateJson = new JavaScriptSerializer().Serialize(new Dictionary<string, object>
            {
                { "app", "My Cloud Home" },
                { "clientId", ClientId },
                { "url", "http://" + ip + "/static/" },
                { "locale", "ar" },
                { "ui_locales", "ar" }
            });
            string stateB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(stateJson));
            return AuthBase + "/authorize?response_type=code" +
                   "&client_id=" + Uri.EscapeDataString(ClientId) +
                   "&redirect_uri=" + Uri.EscapeDataString(RedirectUri) +
                   "&scope=" + Uri.EscapeDataString("openid offline_access") +
                   "&audience=" + Uri.EscapeDataString("mycloud.com") +
                   "&state=" + Uri.EscapeDataString(stateB64);
        }

        public static string ProbeLocalDevice(string ip)
        {
            HttpResult r = Http("GET", "http://" + ip + "/nas/v2/device", null, null, "application/json", 5000);
            if (!r.Ok) return "غير متاح (HTTP " + r.Code + ")";
            Dictionary<string, object> d = ParseObj(r.Body);
            string kind = Str(d, "deviceType", "My Cloud");
            string redir = Str(d, "redirectURL", "");
            return "متاح على الشبكة (" + kind + ")" + (redir.Length > 0 ? " | " + redir : "");
        }

        public static void CompleteAuthFromInput(string rawInput, string localIp)
        {
            EnsureLoaded();
            if (!string.IsNullOrEmpty(localIp)) _localIp = localIp.Trim();
            string s = (rawInput ?? "").Trim();
            if (s.Length == 0) throw new Exception("الصق اللينك اللي ظهر بعد تسجيل الدخول أو الكود.");

            // Case 1: User pasted a raw JWT access token
            if (s.StartsWith("eyJ") && !s.Contains("code="))
            {
                _accessToken = s;
                _expiresMs = NowMs() + 3600L * 1000L;
                Save();
                DiscoverDevice();
                return;
            }

            // Case 2: User pasted JSON with tokens
            if (s.StartsWith("{"))
            {
                Dictionary<string, object> j = ParseObj(s);
                string a = Str(j, "access_token", "");
                string rf = Str(j, "refresh_token", "");
                if (a.Length > 0 || rf.Length > 0)
                {
                    _accessToken = a;
                    _refreshToken = rf;
                    _expiresMs = NowMs() + 3600L * 1000L;
                    Save();
                    DiscoverDevice();
                    return;
                }
            }

            // Case 3: Redirect URL or ?code=
            string code = s;
            int idx = s.IndexOf("code=", StringComparison.OrdinalIgnoreCase);
            if (idx >= 0)
            {
                string sub = s.Substring(idx + 5);
                int amp = sub.IndexOf('&');
                if (amp >= 0) sub = sub.Substring(0, amp);
                code = Uri.UnescapeDataString(sub.Trim());
            }

            Dictionary<string, object> payload = new Dictionary<string, object>();
            payload["grant_type"] = "authorization_code";
            payload["client_id"] = ClientId;
            payload["code"] = code;
            payload["redirect_uri"] = RedirectUri;
            string body = new JavaScriptSerializer().Serialize(payload);

            // Try local NAS proxy first, then Auth0 directly
            HttpResult res = Http("POST", "http://" + _localIp + "/proxy/account/oauth/token", null, body, "application/json", 15000);
            if (!res.Ok)
            {
                res = Http("POST", AuthBase + "/oauth/token", null, body, "application/json", 15000);
            }
            if (!res.Ok) throw new Exception("فشل تفعيل الكود (HTTP " + res.Code + "): " + Trunc(res.Body, 180));

            Dictionary<string, object> tok = ParseObj(res.Body);
            string at = Str(tok, "access_token", "");
            string rt = Str(tok, "refresh_token", "");
            long expIn = 3600;
            long.TryParse(Str(tok, "expires_in", "3600"), out expIn);
            if (at.Length == 0 && rt.Length == 0) throw new Exception("الرد مفيهوش توكن صالح.");

            _accessToken = at;
            _refreshToken = rt;
            _expiresMs = NowMs() + Math.Max(60, expIn - 120) * 1000L;
            Save();
            DiscoverDevice();
        }

        private static string ValidToken()
        {
            EnsureLoaded();
            if (_accessToken.Length > 0 && NowMs() < _expiresMs) return _accessToken;
            if (_refreshToken.Length == 0) return _accessToken;

            Dictionary<string, object> payload = new Dictionary<string, object>();
            payload["grant_type"] = "refresh_token";
            payload["client_id"] = ClientId;
            payload["refresh_token"] = _refreshToken;
            string body = new JavaScriptSerializer().Serialize(payload);

            HttpResult r = Http("POST", AuthBase + "/oauth/token", null, body, "application/json", 15000);
            if (r.Ok)
            {
                Dictionary<string, object> j = ParseObj(r.Body);
                string na = Str(j, "access_token", "");
                string nr = Str(j, "refresh_token", "");
                long ei = 3600;
                long.TryParse(Str(j, "expires_in", "3600"), out ei);
                if (na.Length > 0)
                {
                    _accessToken = na;
                    if (nr.Length > 0) _refreshToken = nr;
                    _expiresMs = NowMs() + Math.Max(60, ei - 120) * 1000L;
                    Save();
                    return _accessToken;
                }
            }
            return _accessToken;
        }

        public static string DiscoverDevice()
        {
            string tok = ValidToken();
            if (tok.Length == 0) throw new Exception("مش مسجّل دخول My Cloud Home.");
            HttpResult r = Http("GET", KeystoneDevices, tok, null, "application/json", 15000);
            if (!r.Ok) throw new Exception("تعذر قراءة أجهزة My Cloud (HTTP " + r.Code + ")");
            Dictionary<string, object> root = ParseObj(r.Body);
            object[] arr = root != null && root.ContainsKey("data") ? root["data"] as object[] : null;
            if (arr != null)
            {
                foreach (object item in arr)
                {
                    Dictionary<string, object> d = item as Dictionary<string, object>;
                    if (d == null) continue;
                    Dictionary<string, object> net = d.ContainsKey("network") ? d["network"] as Dictionary<string, object> : null;
                    if (net == null) continue;
                    string internalUrl = Str(net, "internalURL", "");
                    string externalUrl = Str(net, "externalURL", "");
                    string chosen = internalUrl.Length > 0 ? internalUrl : externalUrl;
                    if (chosen.Length > 0)
                    {
                        _sdkBase = chosen.TrimEnd('/');
                        _deviceName = Str(d, "name", "My Cloud Home");
                        Save();
                        return _sdkBase;
                    }
                }
            }
            throw new Exception("ملقيناش جهاز My Cloud Home على الحساب.");
        }

        private static string EnsureBase()
        {
            EnsureLoaded();
            if (_sdkBase.Length > 0) return _sdkBase;
            return DiscoverDevice();
        }

        public static List<MyCloudItem> ListFolder(string parentId)
        {
            string tok = ValidToken();
            if (tok.Length == 0) throw new Exception("سجّل دخول أولاً.");
            string b = EnsureBase();
            string url = b + "/sdk/v2/filesSearch/parents?fields=id,name,mimeType,size,mTime,cTime&limit=200&parentID=" + Uri.EscapeDataString(parentId);
            HttpResult r = Http("GET", url, tok, null, "application/json", 20000);
            if (r.Code == 0 || r.Code >= 500)
            {
                b = DiscoverDevice();
                url = b + "/sdk/v2/filesSearch/parents?fields=id,name,mimeType,size,mTime,cTime&limit=200&parentID=" + Uri.EscapeDataString(parentId);
                r = Http("GET", url, tok, null, "application/json", 20000);
            }
            if (!r.Ok) throw new Exception("خطأ قراءة المجلد (HTTP " + r.Code + "): " + Trunc(r.Body, 140));

            List<MyCloudItem> outList = new List<MyCloudItem>();
            Dictionary<string, object> j = ParseObj(r.Body);
            object[] files = j != null && j.ContainsKey("files") ? j["files"] as object[] : null;
            if (files != null)
            {
                foreach (object o in files)
                {
                    Dictionary<string, object> f = o as Dictionary<string, object>;
                    if (f == null) continue;
                    MyCloudItem it = new MyCloudItem();
                    it.Id = Str(f, "id", "");
                    it.Name = Str(f, "name", "");
                    it.MimeType = Str(f, "mimeType", "");
                    long sz = 0;
                    long.TryParse(Str(f, "size", "0"), out sz);
                    it.Size = sz;
                    it.Modified = Str(f, "mTime", Str(f, "cTime", ""));
                    outList.Add(it);
                }
            }
            outList.Sort(delegate(MyCloudItem x, MyCloudItem y)
            {
                if (x.IsFolder != y.IsFolder) return x.IsFolder ? -1 : 1;
                return string.Compare(x.Name, y.Name, StringComparison.CurrentCultureIgnoreCase);
            });
            return outList;
        }

        public static void CreateFolder(string parentId, string name)
        {
            string tok = ValidToken();
            string b = EnsureBase();
            Dictionary<string, object> meta = new Dictionary<string, object>();
            meta["name"] = name;
            meta["parentID"] = parentId;
            meta["mimeType"] = FolderMime;
            HttpResult r = Http("POST", b + "/sdk/v2/files", tok, new JavaScriptSerializer().Serialize(meta), "application/json", 20000);
            if (!r.Ok) throw new Exception("فشل إنشاء المجلد (HTTP " + r.Code + ")");
        }

        public static void DeleteItem(string id)
        {
            string tok = ValidToken();
            string b = EnsureBase();
            HttpResult r = Http("DELETE", b + "/sdk/v2/files/" + Uri.EscapeDataString(id), tok, null, "application/json", 30000);
            if (!r.Ok) throw new Exception("فشل الحذف (HTTP " + r.Code + ")");
        }

        public static void DownloadFile(string id, string destPath, Action<long, long> onProg)
        {
            string tok = ValidToken();
            string b = EnsureBase();
            HttpWebRequest req = (HttpWebRequest)WebRequest.Create(b + "/sdk/v2/files/" + Uri.EscapeDataString(id) + "/content");
            req.Method = "GET";
            req.Timeout = 120000;
            req.ReadWriteTimeout = 120000;
            req.Headers["Authorization"] = "Bearer " + tok;
            using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
            using (Stream s = resp.GetResponseStream())
            using (FileStream fs = new FileStream(destPath, FileMode.Create, FileAccess.Write))
            {
                byte[] buf = new byte[65536];
                long done = 0;
                long total = resp.ContentLength;
                int n;
                while ((n = s.Read(buf, 0, buf.Length)) > 0)
                {
                    fs.Write(buf, 0, n);
                    done += n;
                    if (onProg != null) onProg(done, total);
                }
            }
        }

        public static void UploadFile(string parentId, string localPath, Action<long, long> onProg)
        {
            string tok = ValidToken();
            string b = EnsureBase();
            FileInfo fi = new FileInfo(localPath);
            if (!fi.Exists) throw new Exception("الملف مش موجود.");
            Dictionary<string, object> meta = new Dictionary<string, object>();
            meta["name"] = fi.Name;
            meta["parentID"] = parentId;
            meta["mimeType"] = GuessMime(fi.Name);
            HttpResult init = Http("POST", b + "/sdk/v2/files/resumable", tok, new JavaScriptSerializer().Serialize(meta), "application/json", 30000);
            if (!init.Ok) throw new Exception("فشل بدء الرفع (HTTP " + init.Code + ")");
            string loc = init.Location ?? "";
            string fileId = "";
            if (loc.Length > 0)
            {
                int sl = loc.LastIndexOf('/');
                fileId = sl >= 0 ? loc.Substring(sl + 1) : loc;
            }
            else
            {
                fileId = Str(ParseObj(init.Body), "id", "");
            }
            if (fileId.Length == 0) throw new Exception("ملقيناش ID الملف للرفع.");

            const int chunk = 4 * 1024 * 1024;
            byte[] buf = new byte[chunk];
            long sent = 0;
            using (FileStream fs = new FileStream(localPath, FileMode.Open, FileAccess.Read))
            {
                while (sent < fi.Length || fi.Length == 0)
                {
                    int read = fs.Read(buf, 0, (int)Math.Min(chunk, Math.Max(0, fi.Length - sent)));
                    bool done = (sent + read) >= fi.Length;
                    string u = b + "/sdk/v2/files/" + Uri.EscapeDataString(fileId) + "/resumable/content?offset=" + sent + "&done=" + (done ? "true" : "false");
                    HttpWebRequest req = (HttpWebRequest)WebRequest.Create(u);
                    req.Method = "PUT";
                    req.Timeout = 120000;
                    req.ReadWriteTimeout = 120000;
                    req.Headers["Authorization"] = "Bearer " + tok;
                    req.ContentType = "application/octet-stream";
                    req.ContentLength = read;
                    using (Stream rs = req.GetRequestStream())
                    {
                        if (read > 0) rs.Write(buf, 0, read);
                    }
                    using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                    {
                        int code = (int)resp.StatusCode;
                        if (code < 200 || code >= 300) throw new Exception("فشل رفع جزء عند " + sent);
                    }
                    sent += read;
                    if (onProg != null) onProg(sent, fi.Length);
                    if (done) break;
                }
            }
        }

        private static string GuessMime(string name)
        {
            string l = name.ToLowerInvariant();
            if (l.EndsWith(".mp4")) return "video/mp4";
            if (l.EndsWith(".jpg") || l.EndsWith(".jpeg")) return "image/jpeg";
            if (l.EndsWith(".png")) return "image/png";
            if (l.EndsWith(".m4a") || l.EndsWith(".mp3")) return "audio/mpeg";
            if (l.EndsWith(".apk")) return "application/vnd.android.package-archive";
            return "application/octet-stream";
        }

        private class HttpResult
        {
            public int Code;
            public string Body = "";
            public string Location = "";
            public bool Ok { get { return Code >= 200 && Code < 300; } }
        }

        private static HttpResult Http(string method, string url, string bearer, string jsonBody, string contentType, int timeoutMs)
        {
            HttpResult hr = new HttpResult();
            try
            {
                HttpWebRequest req = (HttpWebRequest)WebRequest.Create(url);
                req.Method = method;
                req.Timeout = timeoutMs;
                req.ReadWriteTimeout = timeoutMs;
                if (!string.IsNullOrEmpty(bearer)) req.Headers["Authorization"] = "Bearer " + bearer;
                if (jsonBody != null)
                {
                    byte[] data = Encoding.UTF8.GetBytes(jsonBody);
                    req.ContentType = contentType;
                    req.ContentLength = data.Length;
                    using (Stream s = req.GetRequestStream()) { s.Write(data, 0, data.Length); }
                }
                using (HttpWebResponse resp = (HttpWebResponse)req.GetResponse())
                {
                    hr.Code = (int)resp.StatusCode;
                    hr.Location = resp.Headers["Location"] ?? "";
                    using (StreamReader sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                    {
                        hr.Body = sr.ReadToEnd();
                    }
                }
            }
            catch (WebException wex)
            {
                HttpWebResponse resp = wex.Response as HttpWebResponse;
                if (resp != null)
                {
                    hr.Code = (int)resp.StatusCode;
                    try
                    {
                        using (StreamReader sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8)) { hr.Body = sr.ReadToEnd(); }
                    }
                    catch { }
                }
                else
                {
                    hr.Code = 0;
                    hr.Body = wex.Message;
                }
            }
            catch (Exception ex)
            {
                hr.Code = 0;
                hr.Body = ex.Message;
            }
            return hr;
        }

        private static Dictionary<string, object> ParseObj(string body)
        {
            try { return new JavaScriptSerializer().DeserializeObject(body) as Dictionary<string, object>; }
            catch { return null; }
        }

        private static string Str(Dictionary<string, object> d, string k, string defVal)
        {
            if (d == null || !d.ContainsKey(k) || d[k] == null) return defVal;
            return d[k].ToString();
        }

        private static long NowMs()
        {
            return (long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds;
        }

        private static string Trunc(string s, int n)
        {
            if (string.IsNullOrEmpty(s)) return "";
            return s.Length > n ? s.Substring(0, n) : s;
        }
    }

    /// <summary>Dark-themed My Cloud Home browser / manager window (Cloud SDK v2 + optional local mapped folder).</summary>
    public class MyCloudForm : Form
    {
        private readonly string _archiveRoot;
        private TextBox _ipBox;
        private TextBox _localFolderBox;
        private Label _statusLbl;
        private Label _pathLbl;
        private ListView _list;
        private Button _btnCloudMode;
        private Button _btnLocalMode;
        private Button _btnConnect;
        private Button _btnDisconnect;
        private Button _btnUp;
        private Button _btnRefresh;
        private Button _btnNewFolder;
        private Button _btnUpload;
        private Button _btnDownload;
        private Button _btnDelete;

        private bool _localMode = false;
        private Stack<KeyValuePair<string, string>> _crumb = new Stack<KeyValuePair<string, string>>();
        private string _curFolderId = "root";
        private string _curFolderName = "الرئيسي";
        private string _curLocalDir = "";
        private List<MyCloudItem> _items = new List<MyCloudItem>();

        public MyCloudForm(string archiveRoot)
        {
            _archiveRoot = archiveRoot;
            Text = "☁️ My Cloud Home — مدير ملفات السحابة المنزلية";
            Size = new Size(980, 660);
            MinimumSize = new Size(760, 500);
            StartPosition = FormStartPosition.CenterParent;
            RightToLeft = RightToLeft.Yes;
            RightToLeftLayout = true;
            BackColor = UiKit.Bg;
            ForeColor = UiKit.Text;
            Font = UiKit.F(9.5f, FontStyle.Regular);

            BuildUi();
            Load += delegate
            {
                MyCloudClient.EnsureLoaded();
                _ipBox.Text = MyCloudClient.LocalIp;
                _localFolderBox.Text = MyCloudClient.LocalSharePath;
                RefreshState();
            };
        }

        private void BuildUi()
        {
            Panel top = new Panel { Dock = DockStyle.Top, Height = 122, BackColor = UiKit.Surface, Padding = new Padding(12, 8, 12, 8) };
            Panel row1 = new Panel { Dock = DockStyle.Top, Height = 36 };
            Label ipLbl = new Label { Text = "IP الجهاز:", AutoSize = true, ForeColor = UiKit.Muted, Location = new Point(4, 9) };
            _ipBox = new TextBox { Width = 135, BackColor = UiKit.Surface2, ForeColor = UiKit.Text, BorderStyle = BorderStyle.FixedSingle, Location = new Point(78, 6) };
            Button probeBtn = MakeBtn("فحص LAN", UiKit.Surface2, delegate { ProbeLan(); });
            probeBtn.Location = new Point(220, 4);
            probeBtn.Width = 86;

            _btnConnect = MakeBtn("🔑 ربط الحساب (OAuth)", UiKit.Accent, delegate { StartConnect(); });
            _btnConnect.Location = new Point(314, 4);
            _btnConnect.Width = 175;

            _btnDisconnect = MakeBtn("فصل", UiKit.Red, delegate
            {
                MyCloudClient.Disconnect();
                _items.Clear();
                RenderItems();
                RefreshState();
            });
            _btnDisconnect.Location = new Point(496, 4);
            _btnDisconnect.Width = 65;

            _btnCloudMode = MakeBtn("☁️ وضع السحابة (API)", UiKit.Green, delegate { SetMode(false); });
            _btnCloudMode.Location = new Point(575, 4);
            _btnCloudMode.Width = 160;

            _btnLocalMode = MakeBtn("📁 مجلد شبكة / Drive", UiKit.Surface2, delegate { SetMode(true); });
            _btnLocalMode.Location = new Point(742, 4);
            _btnLocalMode.Width = 160;

            row1.Controls.AddRange(new Control[] { ipLbl, _ipBox, probeBtn, _btnConnect, _btnDisconnect, _btnCloudMode, _btnLocalMode });

            Panel row2 = new Panel { Dock = DockStyle.Top, Height = 36 };
            Label lfLbl = new Label { Text = "مسار محلي/شبكة (اختياري):", AutoSize = true, ForeColor = UiKit.Muted, Location = new Point(4, 9) };
            _localFolderBox = new TextBox { Width = 340, BackColor = UiKit.Surface2, ForeColor = UiKit.Text, BorderStyle = BorderStyle.FixedSingle, Location = new Point(165, 6) };
            Button pickLocalBtn = MakeBtn("اختار مجلد", UiKit.Surface2, delegate { PickLocalFolder(); });
            pickLocalBtn.Location = new Point(512, 4);
            pickLocalBtn.Width = 96;
            Label smbNote = new Label { Text = "لو ويندوز 11 منع SMB استخدم وضع السحابة API ↑", AutoSize = true, ForeColor = UiKit.Amber, Location = new Point(620, 9) };
            row2.Controls.AddRange(new Control[] { lfLbl, _localFolderBox, pickLocalBtn, smbNote });

            _statusLbl = new Label { Dock = DockStyle.Bottom, Height = 26, ForeColor = UiKit.Cyan, TextAlign = ContentAlignment.MiddleLeft };

            top.Controls.Add(_statusLbl);
            top.Controls.Add(row2);
            top.Controls.Add(row1);

            Panel bar = new Panel { Dock = DockStyle.Top, Height = 42, BackColor = UiKit.Bg, Padding = new Padding(12, 5, 12, 5) };
            FlowLayoutPanel fl = new FlowLayoutPanel { Dock = DockStyle.Fill, WrapContents = false };
            _btnUp = MakeBtn("⬆️ لأعلى", UiKit.Surface2, delegate { GoUp(); });
            Button btnRoot = MakeBtn("🏠 الرئيسي", UiKit.Surface2, delegate { GoRoot(); });
            _btnRefresh = MakeBtn("🔄 تحديث", UiKit.Surface2, delegate { LoadCurrentFolder(); });
            _btnNewFolder = MakeBtn("📁 مجلد جديد", UiKit.Accent, delegate { CreateNewFolder(); });
            _btnUpload = MakeBtn("⬆️ رفع ملف", UiKit.Green, delegate { UploadFiles(); });
            _btnDownload = MakeBtn("⬇️ تحميل للكمبيوتر", UiKit.Cyan, delegate { DownloadSelected(); });
            _btnDelete = MakeBtn("🗑️ حذف", UiKit.Red, delegate { DeleteSelected(); });
            _pathLbl = new Label { AutoSize = true, ForeColor = UiKit.Text, Font = UiKit.Semi(10f), Padding = new Padding(10, 7, 10, 0), Text = "المسار: /" };

            fl.Controls.AddRange(new Control[] { _btnUp, btnRoot, _btnRefresh, _btnNewFolder, _btnUpload, _btnDownload, _btnDelete, _pathLbl });
            bar.Controls.Add(fl);

            _list = new ListView
            {
                Dock = DockStyle.Fill,
                View = View.Details,
                FullRowSelect = true,
                GridLines = false,
                BackColor = UiKit.Bg,
                ForeColor = UiKit.Text,
                BorderStyle = BorderStyle.None,
                MultiSelect = true
            };
            _list.Columns.Add("الاسم", 430);
            _list.Columns.Add("النوع", 120);
            _list.Columns.Add("الحجم", 130);
            _list.Columns.Add("تاريخ التعديل", 210);
            _list.DoubleClick += delegate { OpenSelected(); };

            Controls.Add(_list);
            Controls.Add(bar);
            Controls.Add(top);
        }

        private Button MakeBtn(string txt, Color bg, EventHandler click)
        {
            Button b = new Button();
            b.Text = txt;
            b.BackColor = bg;
            b.ForeColor = Color.White;
            b.FlatStyle = FlatStyle.Flat;
            b.FlatAppearance.BorderSize = 0;
            b.Height = 28;
            b.AutoSize = true;
            b.MinimumSize = new Size(76, 28);
            b.Padding = new Padding(8, 2, 8, 2);
            b.Cursor = Cursors.Hand;
            b.Click += click;
            return b;
        }

        private void SetMode(bool local)
        {
            _localMode = local;
            _btnCloudMode.BackColor = _localMode ? UiKit.Surface2 : UiKit.Green;
            _btnLocalMode.BackColor = _localMode ? UiKit.Green : UiKit.Surface2;
            GoRoot();
        }

        private void PickLocalFolder()
        {
            using (FolderBrowserDialog fbd = new FolderBrowserDialog())
            {
                if (fbd.ShowDialog(this) != DialogResult.OK) return;
                _localFolderBox.Text = fbd.SelectedPath;
                MyCloudClient.LocalSharePath = fbd.SelectedPath;
                SetMode(true);
            }
        }

        private void ProbeLan()
        {
            string ip = _ipBox.Text.Trim();
            if (ip.Length == 0) ip = "192.168.1.107";
            MyCloudClient.LocalIp = ip;
            _statusLbl.Text = "⏳ جاري فحص " + ip + " ...";
            ThreadPool.QueueUserWorkItem(delegate
            {
                string msg = MyCloudClient.ProbeLocalDevice(ip);
                SafeUi(delegate { _statusLbl.Text = msg; });
            });
        }

        private void StartConnect()
        {
            string ip = _ipBox.Text.Trim();
            if (ip.Length == 0) ip = "192.168.1.107";
            MyCloudClient.LocalIp = ip;
            string authUrl = MyCloudClient.BuildAuthUrl(ip);

            using (Form dlg = new Form())
            {
                dlg.Text = "ربط حساب My Cloud Home";
                dlg.Size = new Size(600, 320);
                dlg.StartPosition = FormStartPosition.CenterParent;
                dlg.RightToLeft = RightToLeft.Yes;
                dlg.RightToLeftLayout = true;
                dlg.BackColor = UiKit.Bg;
                dlg.ForeColor = UiKit.Text;

                Label info = new Label
                {
                    Dock = DockStyle.Top,
                    Height = 105,
                    Padding = new Padding(12),
                    Text = "1) اضغط \"فتح صفحة تسجيل الدخول\" عشان تفتح في المتصفح وتكمّل الدخول (والـ CAPTCHA لو ظهرت).\n" +
                           "2) بعد ما تخلص هيتحول المتصفح لعنوان أوله https://prod.accounts.westerndigital.com/?code=...\n" +
                           "3) انسخ العنوان من شريط المتصفح والصقه هنا تحت واضغط \"تفعيل الربط\" (كلمة السر مش بتتحفظ نهائياً):"
                };
                TextBox box = new TextBox
                {
                    Dock = DockStyle.Top,
                    Height = 56,
                    Multiline = true,
                    BackColor = UiKit.Surface2,
                    ForeColor = UiKit.Text
                };
                FlowLayoutPanel btns = new FlowLayoutPanel { Dock = DockStyle.Bottom, Height = 48, Padding = new Padding(10, 6, 10, 6) };
                Button openBr = MakeBtn("🌐 فتح صفحة تسجيل الدخول في المتصفح", UiKit.Accent, delegate
                {
                    try { Process.Start(authUrl); } catch { }
                });
                Button okBtn = null;
                okBtn = MakeBtn("✅ تفعيل الربط", UiKit.Green, delegate
                {
                    okBtn.Enabled = false;
                    string raw = box.Text;
                    ThreadPool.QueueUserWorkItem(delegate
                    {
                        try
                        {
                            MyCloudClient.CompleteAuthFromInput(raw, ip);
                            SafeUi(delegate
                            {
                                dlg.DialogResult = DialogResult.OK;
                                dlg.Close();
                            });
                        }
                        catch (Exception ex)
                        {
                            SafeUi(delegate
                            {
                                okBtn.Enabled = true;
                                MessageBox.Show(dlg, ex.Message, "تعذر الربط", MessageBoxButtons.OK, MessageBoxIcon.Warning);
                            });
                        }
                    });
                });
                btns.Controls.Add(openBr);
                btns.Controls.Add(okBtn);
                dlg.Controls.Add(btns);
                dlg.Controls.Add(box);
                dlg.Controls.Add(info);

                try { Process.Start(authUrl); } catch { }
                if (dlg.ShowDialog(this) == DialogResult.OK)
                {
                    RefreshState();
                }
            }
        }

        private void RefreshState()
        {
            if (_localMode)
            {
                _statusLbl.Text = "وضع المجلد المحلي / الشبكة: " + (_curLocalDir.Length > 0 ? _curLocalDir : _localFolderBox.Text);
                LoadCurrentFolder();
                return;
            }
            if (MyCloudClient.Connected)
            {
                _statusLbl.Text = "متصل بـ My Cloud Home ✓" +
                    (MyCloudClient.DeviceName.Length > 0 ? " | الجهاز: " + MyCloudClient.DeviceName : "") +
                    (MyCloudClient.SdkBase.Length > 0 ? " | " + MyCloudClient.SdkBase : "");
                _btnDisconnect.Visible = true;
                LoadCurrentFolder();
            }
            else
            {
                _statusLbl.Text = "مش مربوط لسه — اضغط \"🔑 ربط الحساب (OAuth)\" لتسجيل الدخول";
                _btnDisconnect.Visible = false;
            }
        }

        private void GoRoot()
        {
            _crumb.Clear();
            if (_localMode)
            {
                string root = _localFolderBox.Text.Trim();
                MyCloudClient.LocalSharePath = root;
                _curLocalDir = root;
            }
            else
            {
                _curFolderId = "root";
                _curFolderName = "الرئيسي";
            }
            LoadCurrentFolder();
        }

        private void GoUp()
        {
            if (_localMode)
            {
                if (_curLocalDir.Length == 0) return;
                DirectoryInfo di = Directory.GetParent(_curLocalDir);
                if (di != null) { _curLocalDir = di.FullName; LoadCurrentFolder(); }
                return;
            }
            if (_crumb.Count == 0) return;
            KeyValuePair<string, string> prev = _crumb.Pop();
            _curFolderId = prev.Key;
            _curFolderName = prev.Value;
            LoadCurrentFolder();
        }

        private void OpenSelected()
        {
            if (_list.SelectedIndices.Count == 0) return;
            int idx = _list.SelectedIndices[0];
            if (idx < 0 || idx >= _items.Count) return;
            MyCloudItem it = _items[idx];
            if (it.IsFolder)
            {
                if (_localMode)
                {
                    _curLocalDir = it.LocalFullPath;
                }
                else
                {
                    _crumb.Push(new KeyValuePair<string, string>(_curFolderId, _curFolderName));
                    _curFolderId = it.Id;
                    _curFolderName = it.Name;
                }
                LoadCurrentFolder();
            }
            else
            {
                DownloadSelected();
            }
        }

        private void LoadCurrentFolder()
        {
            if (_localMode)
            {
                string dir = _curLocalDir.Length > 0 ? _curLocalDir : _localFolderBox.Text.Trim();
                _curLocalDir = dir;
                _pathLbl.Text = "المسار: " + (dir.Length > 0 ? dir : "(اختار مجلد)");
                if (dir.Length == 0) { _items.Clear(); RenderItems(); return; }
                _statusLbl.Text = "⏳ جاري قراءة " + dir + " ...";
                ThreadPool.QueueUserWorkItem(delegate
                {
                    try
                    {
                        List<MyCloudItem> res = new List<MyCloudItem>();
                        foreach (string d in Directory.GetDirectories(dir))
                        {
                            DirectoryInfo info = new DirectoryInfo(d);
                            MyCloudItem m = new MyCloudItem();
                            m.Id = info.FullName;
                            m.Name = info.Name;
                            m.MimeType = MyCloudClient.FolderMime;
                            m.Modified = info.LastWriteTime.ToString("yyyy-MM-dd HH:mm");
                            m.LocalFullPath = info.FullName;
                            res.Add(m);
                        }
                        foreach (string f in Directory.GetFiles(dir))
                        {
                            FileInfo info = new FileInfo(f);
                            MyCloudItem m = new MyCloudItem();
                            m.Id = info.FullName;
                            m.Name = info.Name;
                            m.MimeType = "file";
                            m.Size = info.Length;
                            m.Modified = info.LastWriteTime.ToString("yyyy-MM-dd HH:mm");
                            m.LocalFullPath = info.FullName;
                            res.Add(m);
                        }
                        SafeUi(delegate
                        {
                            _items = res;
                            RenderItems();
                            _statusLbl.Text = "اتعرض " + res.Count + " عنصر في " + dir;
                        });
                    }
                    catch (Exception ex)
                    {
                        SafeUi(delegate { _statusLbl.Text = "خطأ فتح المجلد: " + ex.Message; });
                    }
                });
                return;
            }

            if (!MyCloudClient.Connected) return;
            _pathLbl.Text = "المسار: /" + _curFolderName;
            string fid = _curFolderId;
            _statusLbl.Text = "⏳ جاري تحميل الملفات...";
            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    List<MyCloudItem> res = MyCloudClient.ListFolder(fid);
                    SafeUi(delegate
                    {
                        _items = res;
                        RenderItems();
                        _statusLbl.Text = "تم تحميل " + res.Count + " عنصر | " + MyCloudClient.DeviceName;
                    });
                }
                catch (Exception ex)
                {
                    SafeUi(delegate { _statusLbl.Text = "خطأ: " + ex.Message; });
                }
            });
        }

        private void RenderItems()
        {
            _list.BeginUpdate();
            _list.Items.Clear();
            foreach (MyCloudItem it in _items)
            {
                ListViewItem li = new ListViewItem((it.IsFolder ? "📁 " : "📄 ") + it.Name);
                li.SubItems.Add(it.IsFolder ? "مجلد" : Path.GetExtension(it.Name).TrimStart('.').ToUpperInvariant());
                li.SubItems.Add(it.IsFolder ? "-" : FormatBytes(it.Size));
                li.SubItems.Add(it.Modified);
                _list.Items.Add(li);
            }
            _list.EndUpdate();
        }

        private void CreateNewFolder()
        {
            string name = PromptInput("إنشاء مجلد جديد", "اسم المجلد:", "");
            if (string.IsNullOrEmpty(name)) return;
            name = name.Trim();
            if (_localMode)
            {
                try
                {
                    Directory.CreateDirectory(Path.Combine(_curLocalDir, name));
                    LoadCurrentFolder();
                }
                catch (Exception ex) { MessageBox.Show(this, ex.Message); }
                return;
            }
            string fid = _curFolderId;
            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    MyCloudClient.CreateFolder(fid, name);
                    SafeUi(delegate { LoadCurrentFolder(); });
                }
                catch (Exception ex) { SafeUi(delegate { MessageBox.Show(this, ex.Message); }); }
            });
        }

        private void UploadFiles()
        {
            using (OpenFileDialog ofd = new OpenFileDialog())
            {
                ofd.Multiselect = true;
                ofd.Title = "اختر الملفات أو الفيديوهات لرفعها على My Cloud Home";
                if (ofd.ShowDialog(this) != DialogResult.OK) return;
                string[] files = ofd.FileNames;
                if (_localMode)
                {
                    string dir = _curLocalDir;
                    ThreadPool.QueueUserWorkItem(delegate
                    {
                        foreach (string f in files)
                        {
                            File.Copy(f, Path.Combine(dir, Path.GetFileName(f)), true);
                        }
                        SafeUi(delegate { LoadCurrentFolder(); });
                    });
                    return;
                }
                string fid = _curFolderId;
                ThreadPool.QueueUserWorkItem(delegate
                {
                    int done = 0;
                    foreach (string f in files)
                    {
                        string fname = Path.GetFileName(f);
                        SafeUi(delegate { _statusLbl.Text = "⬆️ جاري رفع " + fname + " ..."; });
                        try
                        {
                            MyCloudClient.UploadFile(fid, f, delegate(long s, long tot)
                            {
                                int pct = tot > 0 ? (int)(s * 100 / tot) : 0;
                                SafeUi(delegate { _statusLbl.Text = "⬆️ جاري رفع " + fname + " (" + pct + "%)"; });
                            });
                            done++;
                        }
                        catch (Exception ex)
                        {
                            SafeUi(delegate { _statusLbl.Text = "فشل رفع " + fname + ": " + ex.Message; });
                        }
                    }
                    SafeUi(delegate
                    {
                        _statusLbl.Text = "اكتمل رفع " + done + " ملف ✓";
                        LoadCurrentFolder();
                    });
                });
            }
        }

        private void DownloadSelected()
        {
            if (_list.SelectedIndices.Count == 0) { MessageBox.Show(this, "اختر ملف واحد على الأقل للتحميل."); return; }
            string destDir = Path.Combine(_archiveRoot, "MyCloudHome");
            Directory.CreateDirectory(destDir);
            List<MyCloudItem> sel = new List<MyCloudItem>();
            foreach (int i in _list.SelectedIndices)
            {
                if (i >= 0 && i < _items.Count && !_items[i].IsFolder) sel.Add(_items[i]);
            }
            if (sel.Count == 0) { MessageBox.Show(this, "المجلدات اضغط عليها مرتين لفتحها؛ اختار ملفات للتحميل."); return; }

            if (_localMode)
            {
                foreach (MyCloudItem it in sel) File.Copy(it.LocalFullPath, Path.Combine(destDir, it.Name), true);
                _statusLbl.Text = "تم نسخ " + sel.Count + " ملف إلى " + destDir;
                try { Process.Start("explorer.exe", destDir); } catch { }
                return;
            }

            ThreadPool.QueueUserWorkItem(delegate
            {
                int done = 0;
                foreach (MyCloudItem it in sel)
                {
                    string outPath = Path.Combine(destDir, it.Name);
                    SafeUi(delegate { _statusLbl.Text = "⬇️ جاري تحميل " + it.Name + " ..."; });
                    try
                    {
                        MyCloudClient.DownloadFile(it.Id, outPath, delegate(long s, long tot)
                        {
                            int pct = tot > 0 ? (int)(s * 100 / tot) : 0;
                            SafeUi(delegate { _statusLbl.Text = "⬇️ " + it.Name + " (" + pct + "%)"; });
                        });
                        done++;
                    }
                    catch (Exception ex)
                    {
                        SafeUi(delegate { _statusLbl.Text = "فشل تحميل " + it.Name + ": " + ex.Message; });
                    }
                }
                SafeUi(delegate
                {
                    _statusLbl.Text = "اتحمّل " + done + " ملف في " + destDir;
                    try { Process.Start("explorer.exe", destDir); } catch { }
                });
            });
        }

        private void DeleteSelected()
        {
            if (_list.SelectedIndices.Count == 0) return;
            List<MyCloudItem> sel = new List<MyCloudItem>();
            foreach (int i in _list.SelectedIndices)
            {
                if (i >= 0 && i < _items.Count) sel.Add(_items[i]);
            }
            if (sel.Count == 0) return;
            if (MessageBox.Show(this, "هل أنت متأكد من حذف " + sel.Count + " عنصر نهائياً من My Cloud Home؟",
                "تأكيد الحذف", MessageBoxButtons.YesNo, MessageBoxIcon.Warning) != DialogResult.Yes) return;

            if (_localMode)
            {
                foreach (MyCloudItem it in sel)
                {
                    if (it.IsFolder) Directory.Delete(it.LocalFullPath, true);
                    else File.Delete(it.LocalFullPath);
                }
                LoadCurrentFolder();
                return;
            }

            ThreadPool.QueueUserWorkItem(delegate
            {
                foreach (MyCloudItem it in sel)
                {
                    try { MyCloudClient.DeleteItem(it.Id); } catch { }
                }
                SafeUi(delegate
                {
                    _statusLbl.Text = "تم الحذف ✓";
                    LoadCurrentFolder();
                });
            });
        }

        private string PromptInput(string title, string label, string def)
        {
            using (Form f = new Form())
            {
                f.Text = title;
                f.Size = new Size(380, 155);
                f.StartPosition = FormStartPosition.CenterParent;
                f.RightToLeft = RightToLeft.Yes;
                f.RightToLeftLayout = true;
                f.BackColor = UiKit.Bg;
                f.ForeColor = UiKit.Text;
                Label l = new Label { Text = label, Dock = DockStyle.Top, Padding = new Padding(10, 10, 10, 4), Height = 30 };
                TextBox t = new TextBox { Text = def, Dock = DockStyle.Top, BackColor = UiKit.Surface2, ForeColor = UiKit.Text };
                Button ok = MakeBtn("موافق", UiKit.Green, delegate { f.DialogResult = DialogResult.OK; f.Close(); });
                ok.Dock = DockStyle.Bottom;
                f.Controls.Add(ok);
                f.Controls.Add(t);
                f.Controls.Add(l);
                f.AcceptButton = ok;
                return f.ShowDialog(this) == DialogResult.OK ? t.Text : null;
            }
        }

        private static string FormatBytes(long b)
        {
            if (b < 1024) return b + " B";
            if (b < 1024 * 1024) return (b / 1024.0).ToString("0.0") + " KB";
            if (b < 1024L * 1024 * 1024) return (b / (1024.0 * 1024.0)).ToString("0.0") + " MB";
            return (b / (1024.0 * 1024.0 * 1024.0)).ToString("0.00") + " GB";
        }

        private void SafeUi(Action a)
        {
            if (IsDisposed) return;
            try
            {
                if (InvokeRequired) BeginInvoke(a); else a();
            }
            catch { }
        }
    }
}
