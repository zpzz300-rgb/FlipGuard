import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'theme.dart';
import 'screens/branches_screen.dart';
import 'screens/camera_tab.dart';
import 'screens/controls_tab.dart';
import 'screens/day_player_screen.dart';
import 'screens/faces_screen.dart';
import 'screens/gallery_tab.dart';
import 'screens/my_cloud_browser_screen.dart';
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
    return ValueListenableBuilder<FgPreset>(
      valueListenable: FgStyle.notifier,
      builder: (context, preset, _) {
        return MaterialApp(
          debugShowCheckedModeBanner: false,
          title: 'FlipGuard',
          theme: FgStyle.buildTheme(preset),
          // A locked branch phone: a black clock screen over everything (owner's password opens it).
          builder: (context, child) => BranchLockGate(child: child ?? const SizedBox.shrink()),
          home: const Directionality(textDirection: TextDirection.rtl, child: CoverHomeScreen()),
        );
      },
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
                    if (!_touchLocked) _buildTopPopupBar(),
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
                    if (!_touchLocked) _buildQuickBottomBar(),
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

  static const _tabMeta = [
    (Icons.camera_alt, 'كاميرا', Color(0xFFD81B60)),
    (Icons.tune, 'خدمات وتحكم', Color(0xFF6A1B9A)),
    (Icons.mic, 'صوت', Color(0xFF00838F)),
    (Icons.shield_moon, 'مراقبة والوشوش', Color(0xFF5D8A14)),
    (Icons.photo_library, 'استوديو والوشوش', Color(0xFFC2185B)),
    (Icons.phonelink, 'مشاهدة وأجهزتنا', Color(0xFF7B1FA2)),
  ];

  void _selectTab(int index) {
    setState(() => _tabIndex = index);
    if (index == 0) _bridge.bindUiCamera();
  }

  Widget _buildQuickBottomBar() {
    final s = FgStyle.current;
    Widget item(IconData icon, String label, bool active, VoidCallback onTap, {Color? activeColor}) {
      final col = active ? (activeColor ?? s.primary) : Fg.soft;
      return Expanded(
        child: InkWell(
          onTap: onTap,
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                Icon(icon, size: 20, color: col),
                const SizedBox(height: 2),
                Text(
                  label,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: TextStyle(fontSize: 10, fontWeight: active ? FontWeight.w800 : FontWeight.w600, color: col),
                ),
              ],
            ),
          ),
        ),
      );
    }

    return Container(
      decoration: BoxDecoration(
        color: s.card,
        border: Border(top: BorderSide(color: s.primary.withValues(alpha: 0.2))),
      ),
      child: Row(
        children: [
          item(Icons.camera_alt, 'كاميرا', _tabIndex == 0, () => _selectTab(0)),
          item(
            Icons.movie_filter,
            'المراجعة',
            false,
            () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const DayPlayerScreen())),
            activeColor: s.secondary,
          ),
          item(
            Icons.face_retouching_natural,
            'الوشوش',
            false,
            () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const FacesScreen())),
          ),
          item(Icons.timer, 'التايمر', _tabIndex == 3, () => _selectTab(3)),
          item(Icons.phonelink, 'أجهزتنا', _tabIndex == 5, () => _selectTab(5)),
        ],
      ),
    );
  }

  Widget _buildTopPopupBar() {
    final s = FgStyle.current;
    final activeMeta = _tabMeta[_tabIndex];
    return Container(
      height: 54,
      padding: const EdgeInsets.symmetric(horizontal: 10),
      decoration: BoxDecoration(
        gradient: LinearGradient(
          colors: s.dark
              ? [s.card, s.tint]
              : [s.card, s.tint.withValues(alpha: 0.72), s.card],
          begin: Alignment.centerRight,
          end: Alignment.centerLeft,
        ),
        border: Border(bottom: BorderSide(color: s.primary.withValues(alpha: 0.22))),
      ),
      child: Row(
        children: [
          // Single unified navigation pill (replaces duplicate "القائمة" + truncated dropdown)
          Expanded(
            child: InkWell(
              onTap: _openTopMenuPopup,
              borderRadius: BorderRadius.circular(20),
              child: Container(
                height: 38,
                padding: const EdgeInsets.symmetric(horizontal: 12),
                decoration: BoxDecoration(
                  color: s.primary,
                  borderRadius: BorderRadius.circular(20),
                ),
                child: Row(
                  children: [
                    Icon(activeMeta.$1, size: 18, color: Colors.white),
                    const SizedBox(width: 7),
                    Expanded(
                      child: Text(
                        activeMeta.$2,
                        overflow: TextOverflow.ellipsis,
                        style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w800, color: Colors.white),
                      ),
                    ),
                    const SizedBox(width: 4),
                    const Icon(Icons.keyboard_arrow_down, size: 18, color: Colors.white),
                  ],
                ),
              ),
            ),
          ),
          const SizedBox(width: 6),
          // 1-tap jump to Watch/Devices (or back to Camera when already viewing devices)
          InkWell(
            onTap: () => _selectTab(_tabIndex == 5 ? 0 : 5),
            borderRadius: BorderRadius.circular(16),
            child: Container(
              height: 36,
              padding: const EdgeInsets.symmetric(horizontal: 10),
              decoration: BoxDecoration(
                color: s.tint,
                borderRadius: BorderRadius.circular(16),
                border: Border.all(color: s.secondary.withValues(alpha: 0.35)),
              ),
              child: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(_tabIndex == 5 ? Icons.camera_alt : Icons.devices, size: 16, color: s.secondary),
                  const SizedBox(width: 4),
                  Text(
                    _tabIndex == 5 ? 'كاميرا' : 'أجهزتنا',
                    style: TextStyle(
                      fontSize: 11,
                      fontWeight: FontWeight.w800,
                      color: s.secondary,
                    ),
                  ),
                ],
              ),
            ),
          ),
          const SizedBox(width: 4),
          // Style switcher pill
          IconButton(
            tooltip: 'تغيير ستايل الألوان',
            onPressed: _openStylePicker,
            icon: Icon(Icons.palette_outlined, size: 20, color: s.primary),
            padding: const EdgeInsets.all(6),
            constraints: const BoxConstraints(),
          ),
          // Update button with red dot
          InkWell(
            onTap: () {
              setState(() => _showUpdateDialog = true);
              _checkGitHubUpdate(silent: false);
            },
            borderRadius: BorderRadius.circular(16),
            child: Padding(
              padding: const EdgeInsets.all(7),
              child: Stack(
                clipBehavior: Clip.none,
                children: [
                  Icon(Icons.system_update, size: 20, color: _updateAvailable ? Fg.warn : s.primary),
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
                          border: Border.all(color: s.card, width: 1.5),
                        ),
                      ),
                    ),
                ],
              ),
            ),
          ),
        ],
      ),
    );
  }

  void _openTopMenuPopup() {
    final s = FgStyle.current;
    showGeneralDialog<void>(
      context: context,
      barrierDismissible: true,
      barrierLabel: 'menu',
      barrierColor: Colors.black54,
      transitionDuration: const Duration(milliseconds: 200),
      pageBuilder: (ctx, _, _) {
        return SafeArea(
          child: Align(
            alignment: Alignment.topCenter,
            child: Material(
              color: Colors.transparent,
              child: Directionality(
                textDirection: TextDirection.rtl,
                child: Container(
                  margin: const EdgeInsets.fromLTRB(12, 10, 12, 0),
                  padding: const EdgeInsets.all(14),
                  constraints: const BoxConstraints(maxWidth: 520),
                  decoration: BoxDecoration(
                    color: s.card,
                    borderRadius: BorderRadius.circular(24),
                    border: Border.all(color: s.primary.withValues(alpha: 0.3), width: 1.5),
                    boxShadow: [BoxShadow(color: s.primary.withValues(alpha: 0.2), blurRadius: 22, offset: const Offset(0, 8))],
                  ),
                  child: SingleChildScrollView(
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      crossAxisAlignment: CrossAxisAlignment.stretch,
                      children: [
                        Row(
                          children: [
                            Container(
                              padding: const EdgeInsets.all(8),
                              decoration: BoxDecoration(color: s.tint, borderRadius: BorderRadius.circular(12)),
                              child: Icon(Icons.dashboard_customize, color: s.primary, size: 22),
                            ),
                            const SizedBox(width: 10),
                            Expanded(
                              child: Text(
                                'قائمة FlipGuard السريعة',
                                style: TextStyle(fontSize: 16, fontWeight: FontWeight.w900, color: s.dark ? Colors.white : Fg.text),
                              ),
                            ),
                            IconButton(onPressed: () => Navigator.pop(ctx), icon: const Icon(Icons.close)),
                          ],
                        ),
                        const SizedBox(height: 10),
                        Wrap(
                          spacing: 8,
                          runSpacing: 8,
                          children: List.generate(_tabMeta.length, (i) {
                            final item = _tabMeta[i];
                            final selected = _tabIndex == i;
                            return SizedBox(
                              width: 148,
                              child: InkWell(
                                onTap: () {
                                  Navigator.pop(ctx);
                                  _selectTab(i);
                                },
                                borderRadius: BorderRadius.circular(16),
                                child: Container(
                                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 12),
                                  decoration: BoxDecoration(
                                    color: selected ? s.primary : s.tint.withValues(alpha: 0.65),
                                    borderRadius: BorderRadius.circular(16),
                                    border: Border.all(color: selected ? s.primary : s.primary.withValues(alpha: 0.2)),
                                  ),
                                  child: Row(
                                    children: [
                                      Icon(item.$1, size: 20, color: selected ? Colors.white : item.$3),
                                      const SizedBox(width: 8),
                                      Expanded(
                                        child: Text(
                                          item.$2,
                                          style: TextStyle(
                                            fontSize: 12,
                                            fontWeight: FontWeight.w800,
                                            color: selected ? Colors.white : (s.dark ? Colors.white : Fg.text),
                                          ),
                                        ),
                                      ),
                                    ],
                                  ),
                                ),
                              ),
                            );
                          }),
                        ),
                        const SizedBox(height: 10),
                        const Divider(),
                        const SizedBox(height: 8),
                        Row(
                          children: [
                            Expanded(
                              child: FilledButton.icon(
                                onPressed: () async {
                                  Navigator.pop(ctx);
                                  final ok = await _bridge.watchOpenAll();
                                  if (!ok && mounted) _selectTab(5);
                                },
                                style: FilledButton.styleFrom(backgroundColor: s.primary),
                                icon: const Icon(Icons.videocam_rounded, size: 18),
                                label: const Text('كل الكاميرات (DVR)', style: TextStyle(fontSize: 12)),
                              ),
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: FilledButton.icon(
                                onPressed: () async {
                                  Navigator.pop(ctx);
                                  final ok = await _bridge.remoteOpenAll();
                                  if (!ok && mounted) _selectTab(5);
                                },
                                style: FilledButton.styleFrom(backgroundColor: s.secondary),
                                icon: const Icon(Icons.grid_view, size: 18),
                                label: const Text('شاشات الأجهزة', style: TextStyle(fontSize: 12)),
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 8),
                        Row(
                          children: [
                            Expanded(
                              child: FilledButton.icon(
                                onPressed: () {
                                  Navigator.pop(ctx);
                                  Navigator.of(context).push(MaterialPageRoute(builder: (_) => const MyCloudBrowserScreen()));
                                },
                                style: FilledButton.styleFrom(backgroundColor: const Color(0xFF0284C7)),
                                icon: const Icon(Icons.cloud_outlined, size: 18),
                                label: const Text('☁️ خزنة الكلاود', style: TextStyle(fontSize: 12, fontWeight: FontWeight.w800)),
                              ),
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: OutlinedButton.icon(
                                onPressed: () {
                                  Navigator.pop(ctx);
                                  _openStylePicker();
                                },
                                icon: const Icon(Icons.palette, size: 18),
                                label: const Text('ستايل الألوان', style: TextStyle(fontSize: 12)),
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 8),
                        Row(
                          children: [
                            Expanded(
                              child: OutlinedButton.icon(
                                onPressed: () {
                                  Navigator.pop(ctx);
                                  _openSettings();
                                },
                                icon: const Icon(Icons.settings, size: 18),
                                label: const Text('الإعدادات', style: TextStyle(fontSize: 12)),
                              ),
                            ),
                            const SizedBox(width: 8),
                            Expanded(
                              child: OutlinedButton.icon(
                                onPressed: () {
                                  Navigator.pop(ctx);
                                  setState(() => _showUpdateDialog = true);
                                  _checkGitHubUpdate(silent: false);
                                },
                                icon: Icon(Icons.system_update, size: 18, color: _updateAvailable ? Fg.warn : s.primary),
                                label: Text(_updateAvailable ? 'تحديث متاح!' : 'فحص التحديث', style: const TextStyle(fontSize: 12)),
                              ),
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
        );
      },
    );
  }

  void _openStylePicker() {
    showModalBottomSheet<void>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: SafeArea(
          child: Padding(
            padding: const EdgeInsets.fromLTRB(16, 14, 16, 18),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                const Text('🎨 اختار ستايل الألوان', style: TextStyle(fontSize: 17, fontWeight: FontWeight.w800)),
                const SizedBox(height: 10),
                for (final p in FgPreset.values)
                  Card(
                    margin: const EdgeInsets.only(bottom: 8),
                    child: ListTile(
                      leading: CircleAvatar(backgroundColor: p.primary, child: CircleAvatar(radius: 7, backgroundColor: p.secondary)),
                      title: Text(p.label, style: const TextStyle(fontWeight: FontWeight.w700, fontSize: 13)),
                      trailing: FgStyle.current == p ? Icon(Icons.check_circle, color: p.primary) : null,
                      onTap: () {
                        FgStyle.setById(p.id);
                        Navigator.pop(ctx);
                      },
                    ),
                  ),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
