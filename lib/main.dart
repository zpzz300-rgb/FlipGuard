import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'theme.dart';
import 'screens/camera_tab.dart';
import 'screens/controls_tab.dart';
import 'screens/gallery_tab.dart';
import 'screens/onboarding_screen.dart';
import 'screens/settings_screen.dart';
import 'screens/scheduler_tab.dart';
import 'screens/voice_tab.dart';
import 'screens/watch_tab.dart';
import 'services/hub_bridge.dart';

void main() {
  WidgetsFlutterBinding.ensureInitialized();
  // Light pink look: dark status/nav bar icons.
  SystemChrome.setSystemUIOverlayStyle(
    const SystemUiOverlayStyle(
      statusBarColor: Colors.transparent,
      statusBarIconBrightness: Brightness.dark,
      systemNavigationBarColor: Fg.card,
      systemNavigationBarIconBrightness: Brightness.dark,
    ),
  );
  runApp(const FlipCoverHubApp());
}

class FlipCoverHubApp extends StatelessWidget {
  const FlipCoverHubApp({super.key});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      title: 'FlipGuard',
      theme: Fg.theme(),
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
  bool _startTabChosen = false;
  bool _hasPermissions = false;
  bool _checked = false;
  bool? _onboarded;
  bool _blackoutActive = false;
  bool _touchLocked = false;
  int _shutterTab = -1;

  /// Volume keys take a photo only on the camera tab; on the others they change the volume.
  void _syncVolumeShutter() {
    if (_shutterTab == _tabIndex) return;
    _shutterTab = _tabIndex;
    _bridge.setVolumeShutter(_tabIndex == 0);
  }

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
      // A phone used to watch other cameras (not recording itself) opens on "مشاهدة".
      if (!_startTabChosen) {
        _startTabChosen = true;
        if (st['running'] != true && (await _bridge.watchList()).isNotEmpty && mounted) {
          setState(() => _tabIndex = 5);
        }
      }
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

  Future<void> _openSettings() async {
    await Navigator.of(context).push(MaterialPageRoute(builder: (_) => const SettingsScreen()));
    await _loadProtection();
  }

  Future<void> _initPermissions() async {
    // First run: the wizard explains and asks for the permissions itself.
    _onboarded ??= await _bridge.onboardingDone().catchError((_) => true);
    if (_onboarded == false) {
      if (mounted) setState(() => _checked = true);
      return;
    }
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
    _syncVolumeShutter();

    if (_onboarded == false) {
      return OnboardingScreen(
        onDone: () async {
          await _bridge.setOnboardingDone();
          if (!mounted) return;
          setState(() {
            _onboarded = true;
            _checked = false;
          });
          _initPermissions();
        },
      );
    }

    if (!_hasPermissions) {
      return Scaffold(
        body: Center(
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Icon(Icons.security, size: 40, color: Fg.accent),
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
      // The overlays below sit outside the Scaffold: without a Material ancestor their
      // text renders red/underlined and switches/buttons throw (grey error box).
      child: Material(
        type: MaterialType.transparency,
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
                          Theme(
                            data: Fg.videoTheme(),
                            child: CameraTab(
                              onOpenGallery: () => setState(() => _tabIndex = 4),
                              onLockChanged: (locked) => setState(() => _touchLocked = locked),
                            ),
                          ),
                          const ControlsTab(),
                          const VoiceTab(),
                          SchedulerTab(
                            active: _tabIndex == 3,
                            onOpenCamera: () => setState(() => _tabIndex = 0),
                            onBlackoutChanged: _setBlackout,
                          ),
                          const GalleryTab(),
                          WatchTab(active: _tabIndex == 5),
                        ],
                      ),
                    ),
                    if (!_touchLocked)
                      Container(
                        height: 48,
                        decoration: const BoxDecoration(
                          color: Fg.card,
                          border: Border(top: BorderSide(color: Fg.line)),
                        ),
                        child: Row(
                          mainAxisAlignment: MainAxisAlignment.spaceAround,
                          children: [
                            _navItem(0, Icons.camera_alt, 'كاميرا'),
                            _navItem(1, Icons.tune, 'خدمات'),
                            _navItem(2, Icons.mic, 'صوت'),
                            _navItem(3, Icons.schedule, 'مراقبة'),
                            _navItem(4, Icons.photo_library, 'استوديو'),
                            _navItem(5, Icons.live_tv, 'مشاهدة'),
                            InkWell(
                              onTap: _openSettings,
                              child: const Padding(
                                padding: EdgeInsets.symmetric(horizontal: 4),
                                child: Icon(Icons.settings, size: 18, color: Fg.soft),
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
                                      color: _updateAvailable ? Fg.warn : Fg.soft,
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
                                            color: Fg.danger,
                                            shape: BoxShape.circle,
                                            border: Border.all(color: Fg.card, width: 1.5),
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

            // Update card: big, readable, scrolls on the small cover screen.
            if (_showUpdateDialog)
              Positioned.fill(
                child: GestureDetector(
                  onTap: _downloadingUpdate ? null : () => setState(() => _showUpdateDialog = false),
                  child: Container(
                    color: Colors.black54,
                    alignment: Alignment.center,
                    padding: const EdgeInsets.all(14),
                    child: GestureDetector(
                      onTap: () {},
                      child: ConstrainedBox(
                        constraints: const BoxConstraints(maxWidth: 440),
                        child: Container(
                          padding: const EdgeInsets.fromLTRB(18, 20, 18, 14),
                          decoration: BoxDecoration(
                            color: Fg.card,
                            borderRadius: BorderRadius.circular(22),
                            border: Border.all(color: Fg.line),
                          ),
                          child: SingleChildScrollView(child: _buildUpdateCard()),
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
                    color: Colors.black54,
                    alignment: Alignment.center,
                    padding: const EdgeInsets.all(16),
                    child: GestureDetector(
                      onTap: () {},
                      child: Container(
                        padding: const EdgeInsets.all(14),
                        decoration: BoxDecoration(
                          color: Fg.card,
                          borderRadius: BorderRadius.circular(18),
                          border: Border.all(color: Fg.accent),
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
                                style: TextStyle(fontSize: 9, color: Fg.accent),
                                textAlign: TextAlign.center,
                                textDirection: TextDirection.ltr,
                              ),
                              const SizedBox(height: 4),
                              Text(
                                'الرابط بينزّل دايماً آخر نسخة (حالياً v${_latestVersion ?? _currentVersion})',
                                style: const TextStyle(fontSize: 10, color: Fg.soft),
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
      ),
    );
  }

  /// Compares dotted versions ("1.8.0" vs "1.6.0"): >0 when [a] is newer.
  static int _compareVersions(String a, String b) {
    List<int> parts(String v) =>
        v.replaceAll(RegExp(r'^v'), '').split(RegExp(r'[.+\-]')).map((p) => int.tryParse(p) ?? 0).toList();
    final pa = parts(a), pb = parts(b);
    for (var i = 0; i < 3; i++) {
      final x = i < pa.length ? pa[i] : 0, y = i < pb.length ? pb[i] : 0;
      if (x != y) return x - y;
    }
    return 0;
  }

  Widget _versionRow(String label, String value, {Color color = Fg.text}) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 4),
      child: Row(
        children: [
          Expanded(
            child: Text(label, style: const TextStyle(fontSize: 14, color: Fg.soft)),
          ),
          Text(
            value,
            textDirection: TextDirection.ltr,
            style: TextStyle(fontSize: 16, fontWeight: FontWeight.bold, color: color),
          ),
        ],
      ),
    );
  }

  Widget _buildUpdateCard() {
    final latest = _latestVersion;
    final ahead = latest != null && _compareVersions(_currentVersion, latest) > 0;
    final Color accent = _updateAvailable ? Fg.warn : Fg.ok;
    final String title = _downloadingUpdate
        ? 'بيحمّل التحديث...'
        : _checkingUpdate
        ? 'بيدوّر على تحديث...'
        : _updateAvailable
        ? 'فيه نسخة جديدة'
        : 'التطبيق محدّث';
    final String message =
        _updateMessage ??
        (_updateAvailable
            ? (_updateDownloaded ? 'التحديث متحمّل وجاهز. اضغط "حدّث الآن".' : 'اضغط "حدّث الآن" عشان ينزل ويتثبت.')
            : 'مفيش حاجة محتاج تعملها.');

    return Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        Center(
          child: SizedBox(
            width: 76,
            height: 76,
            child: Stack(
              alignment: Alignment.center,
              children: [
                SizedBox.expand(
                  child: CircularProgressIndicator(
                    value: _downloadingUpdate ? (_downloadProgress / 100.0) : (_checkingUpdate ? null : 1.0),
                    strokeWidth: 5,
                    color: _downloadingUpdate || _checkingUpdate ? Fg.accent : accent,
                    backgroundColor: Fg.line,
                  ),
                ),
                if (_downloadingUpdate)
                  Text('$_downloadProgress%', style: const TextStyle(fontSize: 18, fontWeight: FontWeight.bold))
                else
                  Icon(
                    _updateAvailable ? Icons.system_update : Icons.check_rounded,
                    size: 36,
                    color: _checkingUpdate ? Fg.faint : accent,
                  ),
              ],
            ),
          ),
        ),
        const SizedBox(height: 12),
        Text(
          title,
          textAlign: TextAlign.center,
          style: const TextStyle(fontSize: 22, fontWeight: FontWeight.bold, color: Fg.text),
        ),
        const SizedBox(height: 14),
        Container(
          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
          decoration: BoxDecoration(
            color: Fg.tint,
            borderRadius: BorderRadius.circular(12),
          ),
          child: Column(
            children: [
              _versionRow('النسخة اللي عندك', 'v$_currentVersion', color: Fg.accent),
              if (latest != null)
                _versionRow('آخر نسخة منشورة', 'v$latest', color: _updateAvailable ? Fg.warn : Fg.text),
            ],
          ),
        ),
        if (ahead) ...[
          const SizedBox(height: 8),
          const Text(
            'عندك نسخة تجريبية أحدث من المنشورة، فمفيش تحديث ليك دلوقتي.',
            textAlign: TextAlign.center,
            style: TextStyle(fontSize: 13, color: Fg.soft),
          ),
        ],
        const SizedBox(height: 10),
        Text(
          message,
          textAlign: TextAlign.center,
          style: const TextStyle(fontSize: 15, color: Fg.text),
        ),
        if (_updateAvailable && _releaseNotes.trim().isNotEmpty)
          Container(
            margin: const EdgeInsets.only(top: 10),
            constraints: const BoxConstraints(maxHeight: 140),
            padding: const EdgeInsets.all(10),
            decoration: BoxDecoration(color: Fg.tint, borderRadius: BorderRadius.circular(10)),
            child: SingleChildScrollView(
              child: Text(_releaseNotes, style: const TextStyle(fontSize: 13, color: Fg.soft)),
            ),
          ),
        const SizedBox(height: 8),
        SwitchListTile(
          contentPadding: EdgeInsets.zero,
          activeThumbColor: Fg.accent,
          title: const Text('تحديث تلقائي في الخلفية', style: TextStyle(fontSize: 15)),
          subtitle: const Text(
            'على الواي فاي بس، ومش بيحدّث وانت بتسجل',
            style: TextStyle(fontSize: 12, color: Fg.soft),
          ),
          value: _autoUpdate,
          onChanged: (v) {
            setState(() => _autoUpdate = v);
            _bridge.setAutoUpdate(v);
          },
        ),
        const SizedBox(height: 6),
        if (_updateAvailable)
          FilledButton.icon(
            style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(48)),
            onPressed: _downloadingUpdate ? null : _startInAppUpdate,
            icon: const Icon(Icons.download),
            label: Text(_downloadingUpdate ? 'جاري التحميل...' : 'حدّث الآن', style: const TextStyle(fontSize: 16)),
          )
        else if (!_downloadingUpdate)
          FilledButton.tonalIcon(
            style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(48)),
            onPressed: _checkingUpdate ? null : () => _checkGitHubUpdate(silent: false),
            icon: const Icon(Icons.refresh),
            label: Text(_checkingUpdate ? 'جاري الفحص...' : 'افحص تاني', style: const TextStyle(fontSize: 16)),
          ),
        if (!_downloadingUpdate) ...[
          const SizedBox(height: 8),
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  style: OutlinedButton.styleFrom(minimumSize: const Size.fromHeight(44)),
                  onPressed: _openShareDialog,
                  icon: const Icon(Icons.qr_code, size: 18),
                  label: const Text('شارك التطبيق'),
                ),
              ),
              const SizedBox(width: 8),
              Expanded(
                child: TextButton(
                  style: TextButton.styleFrom(minimumSize: const Size.fromHeight(44)),
                  onPressed: () => setState(() => _showUpdateDialog = false),
                  child: const Text('إغلاق', style: TextStyle(fontSize: 15)),
                ),
              ),
            ],
          ),
        ],
      ],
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
      borderRadius: BorderRadius.circular(14),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 180),
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 3),
        decoration: BoxDecoration(
          color: selected ? Fg.accentSoft : Colors.transparent,
          borderRadius: BorderRadius.circular(14),
        ),
        // Icon above the label: six tabs fit across even a narrow screen.
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 18, color: selected ? Fg.accent : Fg.soft),
            Text(
              label,
              style: TextStyle(
                fontSize: 10,
                fontWeight: selected ? FontWeight.bold : FontWeight.normal,
                color: selected ? Fg.accent : Fg.soft,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
