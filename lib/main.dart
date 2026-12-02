import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'package:flutter/material.dart';
import 'screens/camera_tab.dart';
import 'screens/controls_tab.dart';
import 'screens/gallery_tab.dart';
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
        colorScheme: const ColorScheme.dark(
          primary: Colors.tealAccent,
          secondary: Colors.teal,
        ),
      ),
      home: const Directionality(
        textDirection: TextDirection.rtl,
        child: CoverHomeScreen(),
      ),
    );
  }
}

class CoverHomeScreen extends StatefulWidget {
  const CoverHomeScreen({super.key});

  @override
  State<CoverHomeScreen> createState() => _CoverHomeScreenState();
}

class _CoverHomeScreenState extends State<CoverHomeScreen> {
  final _bridge = HubBridge.instance;
  int _tabIndex = 0;
  bool _hasPermissions = false;
  bool _checked = false;
  bool _blackoutActive = false;
  bool _touchLocked = false;

  // GitHub Self-Updater state
  String _currentVersion = '1.5.0';
  String? _latestVersion;
  String? _latestApkUrl;
  bool _updateAvailable = false;
  bool _showUpdateDialog = false;
  bool _downloadingUpdate = false;
  int _downloadProgress = 0;
  String? _updateMessage;
  StreamSubscription<Map<String, dynamic>>? _updateSub;

  @override
  void initState() {
    super.initState();
    _initPermissions();
    _updateSub = _bridge.events.listen((event) {
      if (event['type'] == 'update_progress' && mounted) {
        setState(() => _downloadProgress = (event['progress'] as int?) ?? 0);
      }
    });
    _checkGitHubUpdate(silent: true);
  }

  @override
  void dispose() {
    _updateSub?.cancel();
    super.dispose();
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

  int _compareSemver(String a, String b) {
    final pa = a.replaceFirst(RegExp(r'^v'), '').split('.').map((e) => int.tryParse(e) ?? 0).toList();
    final pb = b.replaceFirst(RegExp(r'^v'), '').split('.').map((e) => int.tryParse(e) ?? 0).toList();
    for (var i = 0; i < 3; i++) {
      final va = i < pa.length ? pa[i] : 0;
      final vb = i < pb.length ? pb[i] : 0;
      if (va != vb) return va.compareTo(vb);
    }
    return 0;
  }

  Future<void> _checkGitHubUpdate({bool silent = false}) async {
    try {
      _currentVersion = await _bridge.getAppVersion();
      final client = HttpClient()..connectionTimeout = const Duration(seconds: 6);
      final req = await client.getUrl(Uri.parse('https://api.github.com/repos/zpzz300-rgb/FlipGuard/releases/latest'));
      req.headers.set('User-Agent', 'FlipGuard-App');
      final res = await req.close();
      if (res.statusCode == 200) {
        final body = await res.transform(utf8.decoder).join();
        final json = jsonDecode(body) as Map<String, dynamic>;
        final tag = (json['tag_name'] as String?) ?? '';
        final assets = (json['assets'] as List?) ?? [];
        String? apkUrl;
        for (final a in assets) {
          final m = a as Map<String, dynamic>;
          if ((m['name'] as String? ?? '').endsWith('.apk')) {
            apkUrl = m['browser_download_url'] as String?;
            break;
          }
        }
        apkUrl ??= 'https://github.com/zpzz300-rgb/FlipGuard/releases/latest/download/FlipGuard.apk';
        final newer = tag.isNotEmpty && _compareSemver(tag, _currentVersion) > 0;
        if (mounted) {
          setState(() {
            _latestVersion = tag;
            _latestApkUrl = apkUrl;
            _updateAvailable = newer;
            if (newer || !silent) {
              _showUpdateDialog = true;
              _updateMessage = newer ? null : 'أنت على أحدث إصدار ($_currentVersion)';
            }
          });
        }
      } else if (!silent && mounted) {
        setState(() {
          _showUpdateDialog = true;
          _updateMessage = 'تعذر الاتصال بـ GitHub (${res.statusCode})';
        });
      }
    } catch (_) {
      if (!silent && mounted) {
        setState(() {
          _showUpdateDialog = true;
          _updateMessage = 'لا يوجد اتصال بالإنترنت لفحص التحديث';
        });
      }
    }
  }

  Future<void> _startInAppUpdate() async {
    final url = _latestApkUrl ?? 'https://github.com/zpzz300-rgb/FlipGuard/releases/latest/download/FlipGuard.apk';
    setState(() {
      _downloadingUpdate = true;
      _downloadProgress = 0;
      _updateMessage = 'جاري التحميل من GitHub...';
    });
    final res = await _bridge.downloadAndInstallApk(url);
    if (!mounted) return;
    setState(() {
      _downloadingUpdate = false;
      if (res == 'OK_SILENT') {
        _updateAvailable = false;
        _updateMessage = 'تم التحديث صامتاً بنجاح دون فتح الهاتف! أعد فتح التطبيق.';
      } else if (res == 'NEED_INSTALL_PERMISSION') {
        _updateMessage = 'اسمح بتثبيت التطبيقات لـ FlipGuard ثم اضغط تحديث مرة أخرى';
      } else if (res == 'INSTALLING') {
        _updateMessage = 'تم التحميل — جاري التثبيت (مع Shizuku يتم صامتاً بدون فتح الهاتف)';
      } else {
        _updateMessage = 'خطأ: $res';
      }
    });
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
                FilledButton(
                  onPressed: _initPermissions,
                  child: const Text('منح الأذونات'),
                ),
              ],
            ),
          ),
        ),
      );
    }

    return Stack(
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
                          onTap: () => _checkGitHubUpdate(silent: false),
                          child: Padding(
                            padding: const EdgeInsets.symmetric(horizontal: 4),
                            child: Stack(
                              clipBehavior: Clip.none,
                              children: [
                                Icon(Icons.system_update, size: 18, color: _updateAvailable ? Colors.amberAccent : Colors.white60),
                                if (_updateAvailable)
                                  const Positioned(
                                    top: -2,
                                    right: -2,
                                    child: CircleAvatar(radius: 4, backgroundColor: Colors.redAccent),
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
                                value: _downloadingUpdate ? (_downloadProgress / 100.0) : (_updateAvailable ? 1.0 : 0.0),
                                strokeWidth: 4,
                                color: Colors.tealAccent,
                                backgroundColor: Colors.white12,
                              ),
                            ),
                            Text(
                              _downloadingUpdate ? '$_downloadProgress%' : (_latestVersion ?? _currentVersion),
                              style: const TextStyle(fontSize: 11, fontWeight: FontWeight.bold),
                            ),
                          ],
                        ),
                        const SizedBox(height: 10),
                        Text(
                          _updateAvailable ? 'تحديث جديد متاح ($_latestVersion)' : 'تحديث FlipGuard من GitHub',
                          style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
                        ),
                        const SizedBox(height: 4),
                        Text(
                          _updateMessage ?? 'الإصدار الحالي: $_currentVersion — اضغط لتنزيل وتثبيت التحديث فوراً.',
                          style: const TextStyle(fontSize: 11, color: Colors.white70),
                          textAlign: TextAlign.center,
                        ),
                        const SizedBox(height: 10),
                        Row(
                          mainAxisAlignment: MainAxisAlignment.center,
                          children: [
                            if (_updateAvailable)
                              FilledButton(
                                onPressed: _downloadingUpdate ? null : _startInAppUpdate,
                                child: Text(_downloadingUpdate ? 'جاري التحميل...' : 'حدّث البرنامج الآن'),
                              ),
                            if (_updateAvailable) const SizedBox(width: 8),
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

        if (_blackoutActive)
          Positioned.fill(
            child: GestureDetector(
              onDoubleTap: () => _setBlackout(false),
              child: Container(
                color: Colors.black,
                alignment: Alignment.center,
                child: const Text(
                  'وضع توفير الطاقة شغال (اضغط مرتين للعرض)',
                  style: TextStyle(color: Color(0xFF222222), fontSize: 11),
                ),
              ),
            ),
          ),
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
