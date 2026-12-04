import 'dart:async';
import 'dart:typed_data';
import 'package:flutter/material.dart';
import 'screens/camera_tab.dart';
import 'screens/controls_tab.dart';
import 'screens/gallery_tab.dart';
import 'screens/protection_screen.dart';
import 'screens/scheduler_tab.dart';
import 'screens/voice_tab.dart';
import 'services/hub_bridge.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  runApp(const FlipCoverHubApp());
}

class FlipCoverHubApp extends StatelessWidget {
  const FlipCoverHubApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      title: 'FlipGuard',
      theme: ThemeData.dark(useMaterial3: true).copyWith(
        scaffoldBackgroundColor: Colors.black,
        colorScheme: const ColorScheme.dark(primary: Colors.tealAccent, secondary: Colors.teal),
      ),
      home: const Directionality(textDirection: TextDirection.rtl, child: CoverHomeScreen()),
    );
  }
}

class CoverHomeScreen extends StatefulWidget {
  const CoverHomeScreen({super.key});

  @override
  State<CoverHomeScreen> createState() => _CoverHomeScreenState();
}

class _CoverHomeScreenState extends State<CoverHomeScreen> with WidgetsBindingObserver {
  final _bridge = HubBridge.instance;
  int _tabIndex = 0;
  bool _hasPermissions = false;
  bool _checked = false;
  bool _blackoutActive = false;
  bool _touchLocked = false;

  // Auto-dim: after N minutes without a touch the screen goes black, then (optionally)
  // the keep-screen-on flag is dropped so Android switches the display off. Recording
  // keeps running in the foreground service; any touch / reopening brings the UI back.
  int _autoDimMin = 2;
  bool _screenOffAfterDim = true;
  bool _autoBlackout = false;
  bool _appVisible = true;
  Timer? _idleTimer;
  DateTime _lastTouch = DateTime.now();

  // GitHub Self-Updater state
  static const _downloadLink = 'https://github.com/zpzz300-rgb/FlipGuard/releases/latest/download/FlipGuard.apk';
  String _currentVersion = '';
  String? _latestVersion;
  String _releaseNotes = '';
  bool _updateAvailable = false;
  bool _updateDownloaded = false;
  bool _autoUpdate = true;
  bool _showUpdateDialog = false;
  bool _showShareDialog = false;
  bool _downloadingUpdate = false;
  bool _checkingUpdate = false;
  int _downloadProgress = 0;
  String? _updateMessage;
  Uint8List? _qrPng;
  StreamSubscription<Map<String, dynamic>>? _updateSub;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _loadProtection();
    _initPermissions();
    _updateSub = _bridge.events.listen((event) {
      if (!mounted) return;
      if (event['type'] == 'update_progress') {
        setState(() => _downloadProgress = (event['progress'] as int?) ?? 0);
      } else if (event['type'] == 'show_update') {
        setState(() => _showUpdateDialog = true);
        _checkGitHubUpdate(silent: true);
      }
    });
    _loadCachedUpdateState();
  }

  /// Lights the red dot immediately from what the background job already found,
  /// then refreshes from GitHub.
  Future<void> _loadCachedUpdateState() async {
    try {
      _applyUpdateState(await _bridge.getUpdateState());
    } catch (_) {}
    _checkGitHubUpdate(silent: true);
  }

  void _applyUpdateState(Map<String, dynamic> st) {
    if (!mounted) return;
    setState(() {
      _currentVersion = (st['current'] as String?) ?? _currentVersion;
      _latestVersion = st['latest'] as String?;
      _releaseNotes = (st['notes'] as String?) ?? '';
      _updateAvailable = st['available'] == true;
      _updateDownloaded = st['downloaded'] == true;
      _autoUpdate = st['autoUpdate'] != false;
    });
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _idleTimer?.cancel();
    _updateSub?.cancel();
    super.dispose();
  }

  Future<void> _loadProtection() async {
    try {
      final st = await _bridge.getCctvState();
      final cfg = Map<String, dynamic>.from((st['config'] as Map?) ?? {});
      _autoDimMin = (cfg['autoDimMin'] as int?) ?? 2;
      _screenOffAfterDim = cfg['screenOffAfterDim'] != false;
    } catch (_) {}
    _onUserActivity();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _appVisible = true;
      // The user turned the screen back on / reopened the app: show it normally.
      if (_autoBlackout) _wakeFromAutoDim();
      _onUserActivity();
    } else if (state == AppLifecycleState.paused || state == AppLifecycleState.hidden) {
      _appVisible = false;
      _idleTimer?.cancel();
    }
  }

  /// Called on every touch. Throttled so a finger dragging across the screen
  /// doesn't recreate the timer hundreds of times.
  void _onUserActivity() {
    final now = DateTime.now();
    if (_idleTimer != null && _idleTimer!.isActive && now.difference(_lastTouch).inSeconds < 5) return;
    _lastTouch = now;
    _idleTimer?.cancel();
    if (_autoDimMin <= 0 || !_appVisible) return;
    _idleTimer = Timer(Duration(minutes: _autoDimMin), _autoDim);
  }

  Future<void> _autoDim() async {
    if (!mounted || !_appVisible || _blackoutActive || _downloadingUpdate) return;
    setState(() => _autoBlackout = true);
    await _setBlackout(true);
    if (_screenOffAfterDim) await _bridge.setKeepScreenOn(false);
  }

  Future<void> _wakeFromAutoDim() async {
    _autoBlackout = false;
    await _bridge.setKeepScreenOn(true);
    await _setBlackout(false);
    _lastTouch = DateTime.fromMillisecondsSinceEpoch(0);
    _onUserActivity();
  }

  Future<void> _openProtection() async {
    await Navigator.of(context).push(MaterialPageRoute(builder: (_) => const ProtectionScreen()));
    await _loadProtection();
  }

  Future<void> _initPermissions() async {
    var ok = await _bridge.checkPermissions();
    if (!ok) {
      ok = await _bridge.requestPermissions();
    }
    if (mounted) {
      setState(() {
        _hasPermissions = ok;
        _checked = true;
      });
    }
  }

  Future<void> _setBlackout(bool active) async {
    await _bridge.setWindowBlackout(active);
    if (mounted) setState(() => _blackoutActive = active);
  }

  Future<void> _checkGitHubUpdate({bool silent = false}) async {
    if (_checkingUpdate) return;
    setState(() {
      _checkingUpdate = true;
      if (!silent) {
        _showUpdateDialog = true;
        _updateMessage = 'جاري الفحص على GitHub...';
      }
    });
    try {
      final st = await _bridge.checkUpdate();
      _applyUpdateState(st);
      if (!mounted) return;
      setState(() {
        if (st['ok'] != true) {
          if (!silent) _updateMessage = 'تعذر الاتصال بـ GitHub — تأكد من الإنترنت';
        } else if (_updateAvailable) {
          _updateMessage = null;
        } else if (!silent) {
          _updateMessage = 'أنت على أحدث إصدار (v$_currentVersion)';
        }
      });
    } catch (_) {
      if (!silent && mounted) {
        setState(() => _updateMessage = 'لا يوجد اتصال بالإنترنت لفحص التحديث');
      }
    } finally {
      if (mounted) setState(() => _checkingUpdate = false);
    }
  }

  Future<void> _startInAppUpdate() async {
    setState(() {
      _downloadingUpdate = true;
      _downloadProgress = 0;
      _updateMessage = _updateDownloaded ? 'التحديث محمّل مسبقاً — جاري التثبيت...' : 'جاري التحميل من GitHub...';
    });
    final res = await _bridge.downloadAndInstallApk();
    if (!mounted) return;
    setState(() {
      _downloadingUpdate = false;
      if (res == 'OK_SILENT') {
        _updateAvailable = false;
        _updateMessage = 'تم التحديث بنجاح في الخلفية — أعد فتح التطبيق.';
      } else if (res == 'NEED_INSTALL_PERMISSION') {
        _updateMessage = 'اسمح بتثبيت التطبيقات لـ FlipGuard ثم اضغط تحديث مرة أخرى';
      } else if (res == 'INSTALLING') {
        _updateMessage = 'تم التحميل — اضغط "تثبيت" في الشاشة اللي ظهرت';
      } else {
        _updateMessage = 'خطأ: $res';
      }
    });
  }

  Future<void> _openShareDialog() async {
    setState(() => _showShareDialog = true);
    _qrPng ??= await _bridge.qrPng(_downloadLink);
    if (mounted) setState(() {});
  }

  @override
  Widget build(BuildContext context) {
    if (!_checked) {
      return const Scaffold(body: Center(child: CircularProgressIndicator()));
    }

    if (!_hasPermissions) {
      return Scaffold(
        body: Center(
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Icon(Icons.security, size: 40, color: Colors.tealAccent),
                const SizedBox(height: 10),
                const Text(
                  'نحتاج أذونات الكاميرا والمايك والهاتف لتشغيل FlipGuard',
                  textAlign: TextAlign.center,
                  style: TextStyle(fontSize: 13),
                ),
                const SizedBox(height: 12),
                FilledButton(onPressed: _initPermissions, child: const Text('منح الأذونات')),
              ],
            ),
          ),
        ),
      );
    }

    return Listener(
      behavior: HitTestBehavior.translucent,
      onPointerDown: (_) => _onUserActivity(),
      child: Stack(
        children: [
          Scaffold(
            body: SafeArea(
              child: Column(
                children: [
                  Expanded(
                    child: IndexedStack(
                      index: _tabIndex,
                      children: [
                        CameraTab(
                          onOpenGallery: () => setState(() => _tabIndex = 4),
                          onLockChanged: (locked) => setState(() => _touchLocked = locked),
                        ),
                        const ControlsTab(),
                        const VoiceTab(),
                        SchedulerTab(
                          active: _tabIndex == 3,
                          onOpenCamera: () => setState(() => _tabIndex = 0),
                          onBlackoutChanged: _setBlackout,
                        ),
                        const GalleryTab(),
                      ],
                    ),
                  ),
                  if (!_touchLocked)
                    Container(
                      height: 44,
                      color: const Color(0xFF101316),
                      child: Row(
                        mainAxisAlignment: MainAxisAlignment.spaceAround,
                        children: [
                          _navItem(0, Icons.camera_alt, 'كاميرا'),
                          _navItem(1, Icons.tune, 'خدمات'),
                          _navItem(2, Icons.mic, 'صوت'),
                          _navItem(3, Icons.schedule, 'مراقبة'),
                          _navItem(4, Icons.photo_library, 'استوديو'),
                          InkWell(
                            onTap: _openProtection,
                            child: const Padding(
                              padding: EdgeInsets.symmetric(horizontal: 4),
                              child: Icon(Icons.shield_outlined, size: 18, color: Colors.white60),
                            ),
                          ),
                          InkWell(
                            onTap: () {
                              setState(() => _showUpdateDialog = true);
                              _checkGitHubUpdate(silent: false);
                            },
                            child: Padding(
                              padding: const EdgeInsets.symmetric(horizontal: 4),
                              child: Stack(
                                clipBehavior: Clip.none,
                                children: [
                                  Icon(
                                    Icons.system_update,
                                    size: 18,
                                    color: _updateAvailable ? Colors.amberAccent : Colors.white60,
                                  ),
                                  // Red dot = a newer version is on GitHub (found here or by the background job).
                                  if (_updateAvailable)
                                    Positioned(
                                      top: -3,
                                      right: -3,
                                      child: Container(
                                        width: 9,
                                        height: 9,
                                        decoration: BoxDecoration(
                                          color: Colors.red,
                                          shape: BoxShape.circle,
                                          border: Border.all(color: const Color(0xFF101316), width: 1.5),
                                        ),
                                      ),
                                    ),
                                ],
                              ),
                            ),
                          ),
                        ],
                      ),
                    ),
                ],
              ),
            ),
          ),

          // In-App GitHub Auto-Update Modal Card with Circular Progress Ring
          if (_showUpdateDialog)
            Positioned.fill(
              child: GestureDetector(
                onTap: _downloadingUpdate ? null : () => setState(() => _showUpdateDialog = false),
                child: Container(
                  color: Colors.black87,
                  alignment: Alignment.center,
                  padding: const EdgeInsets.all(16),
                  child: GestureDetector(
                    onTap: () {},
                    child: Container(
                      padding: const EdgeInsets.all(14),
                      decoration: BoxDecoration(
                        color: const Color(0xFF141B22),
                        borderRadius: BorderRadius.circular(18),
                        border: Border.all(color: Colors.tealAccent),
                      ),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Stack(
                            alignment: Alignment.center,
                            children: [
                              SizedBox(
                                width: 56,
                                height: 56,
                                child: CircularProgressIndicator(
                                  value: _downloadingUpdate
                                      ? (_downloadProgress / 100.0)
                                      : (_updateAvailable ? 1.0 : 0.0),
                                  strokeWidth: 4,
                                  color: Colors.tealAccent,
                                  backgroundColor: Colors.white12,
                                ),
                              ),
                              Text(
                                _downloadingUpdate ? '$_downloadProgress%' : 'v${_latestVersion ?? _currentVersion}',
                                style: const TextStyle(fontSize: 11, fontWeight: FontWeight.bold),
                              ),
                            ],
                          ),
                          const SizedBox(height: 10),
                          Text(
                            _updateAvailable ? 'تحديث جديد متاح: v$_latestVersion' : 'تحديثات FlipGuard',
                            style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
                          ),
                          const SizedBox(height: 2),
                          Text(
                            'نسختك الحالية: v$_currentVersion${_latestVersion != null ? '  •  آخر نسخة على GitHub: v$_latestVersion' : ''}',
                            style: const TextStyle(fontSize: 10, color: Colors.white54),
                            textAlign: TextAlign.center,
                          ),
                          const SizedBox(height: 4),
                          Text(
                            _updateMessage ??
                                (_updateAvailable
                                    ? (_updateDownloaded
                                          ? 'التحديث محمّل وجاهز — اضغط للتثبيت.'
                                          : 'اضغط لتنزيل وتثبيت التحديث.')
                                    : 'اضغط "فحص" للبحث عن تحديث.'),
                            style: const TextStyle(fontSize: 11, color: Colors.white70),
                            textAlign: TextAlign.center,
                          ),
                          if (_updateAvailable && _releaseNotes.trim().isNotEmpty)
                            Container(
                              margin: const EdgeInsets.only(top: 6),
                              constraints: const BoxConstraints(maxHeight: 90),
                              padding: const EdgeInsets.all(6),
                              decoration: BoxDecoration(color: Colors.white10, borderRadius: BorderRadius.circular(8)),
                              child: SingleChildScrollView(
                                child: Text(_releaseNotes, style: const TextStyle(fontSize: 10, color: Colors.white70)),
                              ),
                            ),
                          SwitchListTile(
                            dense: true,
                            contentPadding: EdgeInsets.zero,
                            title: const Text(
                              'تحديث تلقائي في الخلفية (على الواي فاي)',
                              style: TextStyle(fontSize: 11),
                            ),
                            subtitle: const Text(
                              'مع Shizuku يتثبت لوحده، وما بيحدّثش أثناء التسجيل',
                              style: TextStyle(fontSize: 9),
                            ),
                            value: _autoUpdate,
                            onChanged: (v) {
                              setState(() => _autoUpdate = v);
                              _bridge.setAutoUpdate(v);
                            },
                          ),
                          Wrap(
                            alignment: WrapAlignment.center,
                            spacing: 8,
                            children: [
                              if (_updateAvailable)
                                FilledButton(
                                  onPressed: _downloadingUpdate ? null : _startInAppUpdate,
                                  child: Text(_downloadingUpdate ? 'جاري التحميل...' : 'حدّث الآن'),
                                ),
                              if (!_updateAvailable && !_downloadingUpdate)
                                OutlinedButton(
                                  onPressed: _checkingUpdate ? null : () => _checkGitHubUpdate(silent: false),
                                  child: Text(_checkingUpdate ? 'جاري الفحص...' : 'فحص'),
                                ),
                              if (!_downloadingUpdate)
                                OutlinedButton.icon(
                                  onPressed: _openShareDialog,
                                  icon: const Icon(Icons.qr_code, size: 16),
                                  label: const Text('مشاركة التطبيق'),
                                ),
                              if (!_downloadingUpdate)
                                TextButton(
                                  onPressed: () => setState(() => _showUpdateDialog = false),
                                  child: const Text('إغلاق'),
                                ),
                            ],
                          ),
                        ],
                      ),
                    ),
                  ),
                ),
              ),
            ),

          // Share the app: QR code + link (for merchants / customers)
          if (_showShareDialog)
            Positioned.fill(
              child: GestureDetector(
                onTap: () => setState(() => _showShareDialog = false),
                child: Container(
                  color: Colors.black87,
                  alignment: Alignment.center,
                  padding: const EdgeInsets.all(16),
                  child: GestureDetector(
                    onTap: () {},
                    child: Container(
                      padding: const EdgeInsets.all(14),
                      decoration: BoxDecoration(
                        color: const Color(0xFF141B22),
                        borderRadius: BorderRadius.circular(18),
                        border: Border.all(color: Colors.tealAccent),
                      ),
                      child: SingleChildScrollView(
                        child: Column(
                          mainAxisSize: MainAxisSize.min,
                          children: [
                            const Text(
                              'امسح الكود لتنزيل FlipGuard',
                              style: TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
                            ),
                            const SizedBox(height: 8),
                            Container(
                              width: 180,
                              height: 180,
                              color: Colors.white,
                              alignment: Alignment.center,
                              child: _qrPng == null
                                  ? const CircularProgressIndicator()
                                  : Image.memory(_qrPng!, filterQuality: FilterQuality.none),
                            ),
                            const SizedBox(height: 8),
                            const SelectableText(
                              _downloadLink,
                              style: TextStyle(fontSize: 9, color: Colors.tealAccent),
                              textAlign: TextAlign.center,
                              textDirection: TextDirection.ltr,
                            ),
                            const SizedBox(height: 4),
                            Text(
                              'الرابط بينزّل دايماً آخر نسخة (حالياً v${_latestVersion ?? _currentVersion})',
                              style: const TextStyle(fontSize: 10, color: Colors.white54),
                            ),
                            const SizedBox(height: 8),
                            Wrap(
                              spacing: 8,
                              alignment: WrapAlignment.center,
                              children: [
                                FilledButton.icon(
                                  onPressed: () =>
                                      _bridge.shareText('حمّل تطبيق FlipGuard (كاميرا مراقبة وDVR):\n$_downloadLink'),
                                  icon: const Icon(Icons.share, size: 16),
                                  label: const Text('مشاركة الرابط'),
                                ),
                                TextButton(
                                  onPressed: () => setState(() => _showShareDialog = false),
                                  child: const Text('إغلاق'),
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ),
                  ),
                ),
              ),
            ),

          if (_blackoutActive)
            Positioned.fill(
              child: GestureDetector(
                // Auto-dim wakes on a single touch; the manual blackout keeps double-tap
                // so a pocket/accidental touch doesn't light it up.
                onTap: _autoBlackout ? _wakeFromAutoDim : null,
                onDoubleTap: _autoBlackout ? null : () => _setBlackout(false),
                child: Container(
                  color: Colors.black,
                  alignment: Alignment.center,
                  child: Text(
                    _autoBlackout
                        ? 'تعتيم تلقائي لتوفير البطارية (المس للعرض)'
                        : 'وضع توفير الطاقة شغال (اضغط مرتين للعرض)',
                    style: const TextStyle(color: Color(0xFF222222), fontSize: 11),
                  ),
                ),
              ),
            ),
        ],
      ),
    );
  }

  Widget _navItem(int index, IconData icon, String label) {
    final selected = _tabIndex == index;
    return InkWell(
      onTap: () {
        setState(() => _tabIndex = index);
        if (index == 0) {
          _bridge.bindUiCamera();
        }
      },
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 4),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 16, color: selected ? Colors.tealAccent : Colors.white60),
            const SizedBox(width: 3),
            Text(
              label,
              style: TextStyle(
                fontSize: 10,
                fontWeight: selected ? FontWeight.bold : FontWeight.normal,
                color: selected ? Colors.tealAccent : Colors.white60,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
