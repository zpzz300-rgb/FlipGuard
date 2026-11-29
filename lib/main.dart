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

  @override
  void initState() {
    super.initState();
    _initPermissions();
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
    if (mounted) {
      setState(() => _blackoutActive = active);
    }
  }

  @override
  Widget build(BuildContext context) {
    if (!_checked) {
      return const Scaffold(
        body: Center(child: CircularProgressIndicator()),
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
                const Icon(Icons.security, size: 40, color: Colors.tealAccent),
                const SizedBox(height: 10),
                const Text(
                  'نحتاج أذونات الكاميرا والمايك والتخزين لتشغيل التطبيق',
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
                      const CameraTab(),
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
                Container(
                  height: 44,
                  color: const Color(0xFF101316),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.spaceAround,
                    children: [
                      _navItem(0, Icons.camera_alt, 'كاميرا'),
                      _navItem(1, Icons.tune, 'خدمات'),
                      _navItem(2, Icons.mic, 'صوت'),
                      _navItem(3, Icons.schedule, 'مجدول'),
                      _navItem(4, Icons.photo_library, 'استوديو'),
                    ],
                  ),
                ),
              ],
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
      onTap: () => setState(() => _tabIndex = index),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              icon,
              size: 16,
              color: selected ? Colors.tealAccent : Colors.white60,
            ),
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
