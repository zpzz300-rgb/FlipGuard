import 'dart:async';

import 'package:flutter/material.dart';

import '../services/hub_bridge.dart';
import '../theme.dart';

/// Unified single-screen setup shown right after a phone pairs as a branch via QR/code:
/// confirms the auto-applied owner settings, requests all critical permissions on one screen,
/// and starts monitoring automatically as soon as permissions are ready.
class BranchAutoSetupScreen extends StatefulWidget {
  final String place;
  final String summary;
  final VoidCallback? onStarted;

  const BranchAutoSetupScreen({
    super.key,
    required this.place,
    required this.summary,
    this.onStarted,
  });

  @override
  State<BranchAutoSetupScreen> createState() => _BranchAutoSetupScreenState();
}

class _BranchAutoSetupScreenState extends State<BranchAutoSetupScreen> with WidgetsBindingObserver {
  final _bridge = HubBridge.instance;
  Map<String, bool> _perm = {};
  bool _basicOk = false;
  bool _loading = true;
  bool _starting = false;
  bool _done = false;
  bool _autoFlowActive = false;

  bool get _batteryOk => _perm['batteryIgnored'] == true;
  bool get _alarmOk => _perm['exactAlarm'] != false;
  bool get _overlayOk => _perm['overlay'] == true;
  bool get _allCriticalOk => _basicOk && _batteryOk && _alarmOk;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh(autoStartIfReady: true);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _refresh(autoStartIfReady: true);
    }
  }

  Future<void> _refresh({bool autoStartIfReady = false}) async {
    try {
      final p = await _bridge.getAutomationPermissions();
      final ok = await _bridge.checkPermissions();
      if (!mounted) return;
      setState(() {
        _perm = p;
        _basicOk = ok;
        _loading = false;
      });
      if (_autoFlowActive && !_allCriticalOk) {
        await _advanceAutoStep();
        return;
      }
      if (autoStartIfReady && _allCriticalOk && !_starting && !_done) {
        await _startNow();
      }
    } catch (_) {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _advanceAutoStep() async {
    if (!_basicOk) {
      await _bridge.requestPermissions();
      await _refresh(autoStartIfReady: true);
      return;
    }
    if (!_batteryOk) {
      await _bridge.requestIgnoreBattery();
      return;
    }
    if (!_alarmOk) {
      await _bridge.openExactAlarmSettings();
      return;
    }
    _autoFlowActive = false;
    await _startNow();
  }

  Future<void> _grantAllAndStart() async {
    _autoFlowActive = true;
    await _advanceAutoStep();
  }

  Future<void> _startNow() async {
    if (_starting || _done) return;
    setState(() => _starting = true);
    try {
      if (!_basicOk) {
        final ok = await _bridge.requestPermissions();
        if (!ok) {
          if (mounted) {
            setState(() => _starting = false);
            ScaffoldMessenger.of(context).showSnackBar(
              const SnackBar(content: Text('لازم توافق على إذن الكاميرا والمايك الأول')),
            );
          }
          return;
        }
      }
      await _bridge.setOnboardingDone();
      await _bridge.startCctvService();
      _done = true;
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(
          content: Text('🟢 فرع «${widget.place}» اتظبّط وبدأ المراقبة فوراً!'),
          backgroundColor: Fg.ok,
        ),
      );
      widget.onStarted?.call();
      if (Navigator.of(context).canPop()) {
        Navigator.of(context).pop(true);
      }
    } catch (e) {
      if (mounted) {
        setState(() => _starting = false);
        ScaffoldMessenger.of(context).showSnackBar(
          SnackBar(content: Text('تعذر بدء المراقبة تلقائياً: $e')),
        );
      }
    }
  }

  Widget _permRow({
    required IconData icon,
    required String title,
    required String sub,
    required bool ok,
    required VoidCallback onTap,
    bool optional = false,
  }) {
    final s = FgStyle.current;
    return Card(
      margin: const EdgeInsets.only(bottom: 8),
      child: ListTile(
        leading: Icon(
          ok ? Icons.check_circle : (optional ? Icons.tune : Icons.warning_amber_rounded),
          color: ok ? Fg.ok : (optional ? s.secondary : Fg.warn),
          size: 28,
        ),
        title: Text(title, style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w800)),
        subtitle: Text(sub, style: const TextStyle(fontSize: 12, color: Fg.soft)),
        trailing: ok
            ? const Text('جاهز', style: TextStyle(color: Fg.ok, fontWeight: FontWeight.w800, fontSize: 12))
            : FilledButton.tonal(
                onPressed: onTap,
                child: const Text('اسمح', style: TextStyle(fontSize: 13)),
              ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final s = FgStyle.current;
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(
          title: Text('تجهيز فرع «${widget.place.isEmpty ? 'جديد' : widget.place}»'),
        ),
        body: _loading
            ? const Center(child: CircularProgressIndicator())
            : ListView(
                padding: const EdgeInsets.all(16),
                children: [
                  Container(
                    padding: const EdgeInsets.all(14),
                    decoration: BoxDecoration(
                      color: Fg.ok.withValues(alpha: 0.12),
                      borderRadius: BorderRadius.circular(18),
                      border: Border.all(color: Fg.ok.withValues(alpha: 0.45)),
                    ),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            const Icon(Icons.qr_code_2, color: Fg.ok, size: 28),
                            const SizedBox(width: 8),
                            Expanded(
                              child: Text(
                                '✅ اتربط فرع «${widget.place}» واتنقلت إعدادات المالك تلقائياً:',
                                style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w900, color: Fg.ok),
                              ),
                            ),
                          ],
                        ),
                        const SizedBox(height: 8),
                        Text(
                          widget.summary.isNotEmpty
                              ? widget.summary
                              : '720p HD • 15 FPS • تبريد 42°C • بطارية 15% • جدول مواعيد • بث مباشر',
                          style: const TextStyle(fontSize: 13, height: 1.5, fontWeight: FontWeight.w600),
                        ),
                      ],
                    ),
                  ),
                  const SizedBox(height: 16),
                  const Text(
                    'صلاحيات التشغيل في الخلفية (شاشة واحدة):',
                    style: TextStyle(fontSize: 16, fontWeight: FontWeight.w900),
                  ),
                  const SizedBox(height: 8),
                  _permRow(
                    icon: Icons.videocam,
                    title: 'الكاميرا والمايك والإشعارات',
                    sub: 'ضروري للتصوير والإنذار وبعت التنبيهات',
                    ok: _basicOk,
                    onTap: () async {
                      await _bridge.requestPermissions();
                      await _refresh(autoStartIfReady: true);
                    },
                  ),
                  _permRow(
                    icon: Icons.battery_saver,
                    title: 'تشغيل مستمر في الخلفية',
                    sub: 'استثناء من توفير البطارية عشان أندرويد ما يقفلوش',
                    ok: _batteryOk,
                    onTap: () => _bridge.requestIgnoreBattery(),
                  ),
                  _permRow(
                    icon: Icons.alarm_on,
                    title: 'المواعيد الدقيقة بالثانية',
                    sub: 'عشان جدول الفتح والقفل يشتغل في ميعاده بالظبط',
                    ok: _alarmOk,
                    onTap: () => _bridge.openExactAlarmSettings(),
                  ),
                  _permRow(
                    icon: Icons.layers_outlined,
                    title: 'مؤشر التسجيل فوق الشاشة (اختياري)',
                    sub: 'يسمح للتطبيق بفتح الكاميرا والمؤشر فوق التطبيقات',
                    ok: _overlayOk,
                    optional: true,
                    onTap: () => _bridge.requestOverlay(),
                  ),
                  const SizedBox(height: 16),
                  FilledButton.icon(
                    onPressed: _starting ? null : (_allCriticalOk ? _startNow : _grantAllAndStart),
                    style: FilledButton.styleFrom(
                      backgroundColor: s.primary,
                      minimumSize: const Size.fromHeight(56),
                    ),
                    icon: _starting
                        ? const SizedBox(
                            width: 20,
                            height: 20,
                            child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white),
                          )
                        : const Icon(Icons.bolt, size: 26),
                    label: Text(
                      _starting
                          ? 'بيشغّل المراقبة وبيبعت أول نبضة...'
                          : _allCriticalOk
                              ? '🟢 كله جاهز — ابدأ المراقبة فوراً'
                              : '⚡ امنح الصلاحيات وابدأ المراقبة أوتوماتيك',
                      style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800),
                    ),
                  ),
                  if (_basicOk && !_allCriticalOk) ...[
                    const SizedBox(height: 10),
                    OutlinedButton.icon(
                      onPressed: _starting ? null : _startNow,
                      style: OutlinedButton.styleFrom(minimumSize: const Size.fromHeight(48)),
                      icon: const Icon(Icons.play_arrow_rounded),
                      label: const Text('تخطّي الباقي وابدأ المراقبة دلوقتي', style: TextStyle(fontSize: 14)),
                    ),
                  ],
                ],
              ),
      ),
    );
  }
}
