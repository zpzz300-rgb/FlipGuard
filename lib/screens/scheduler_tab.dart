import 'dart:async';
import 'package:flutter/material.dart';
import '../theme.dart';
import '../services/hub_bridge.dart';
import 'day_player_screen.dart';
import 'faces_screen.dart';
import 'zones_screen.dart';

class SchedulerTab extends StatefulWidget {
  final VoidCallback onOpenCamera;
  final void Function(bool active) onBlackoutChanged;

  /// Whether this tab is on screen. The tab lives in an IndexedStack, so without this it
  /// kept polling (and querying storage) every 8 seconds even while hidden.
  final bool active;

  const SchedulerTab({
    super.key,
    required this.onOpenCamera,
    required this.onBlackoutChanged,
    this.active = true,
  });

  @override
  State<SchedulerTab> createState() => _SchedulerTabState();
}

class _SchedulerTabState extends State<SchedulerTab> {
  final _bridge = HubBridge.instance;

  bool _serviceRunning = false;
  String _statusText = 'متوقف';
  double _tempC = 0.0;
  int _chunksRecorded = 0;

  String _lensKey = 'back_main';
  String _quality = 'HD';
  String _effectiveQuality = 'HD';
  int _fps = 15;
  int _effectiveFps = 15;
  int _chunkMinutes = 30;
  double _maxGb = 350;
  bool _thermalGuard = true;
  bool _lockQuality = false;
  bool _adaptiveBoosted = false;
  String _captureMode = 'av';
  bool _motionOnly = false;
  bool _schedulerEnabled = false;
  String _offHours = 'off';
  bool _blackoutOnStart = false;

  // Toggleable timed recording (start delay + auto-stop duration, or disabled completely)
  bool _timedModeEnabled = false;
  int _startDelayMin = 0;
  int _recordForMin = 30;
  int _pendingStartSec = 0;
  int _pendingStopSec = 0;
  Timer? _timedRecTicker;

  // Face & person monitor controls right inside SchedulerTab
  bool _personOnly = true;
  bool _faceShots = true;
  bool _faceToTelegram = true;
  String _zones = '';

  bool _serverRunning = false;
  String? _serverUrl;

  // Time stamp + recording indicator
  bool _stampEnabled = true;
  String _indicatorMode = 'overlay';
  bool _autoTime = true;
  bool _overlayAllowed = false;
  final _camLabelCtrl = TextEditingController();

  // Google Drive backup
  Map<String, dynamic> _drive = {};
  bool _driveBusy = false;

  final _tgTokenCtrl = TextEditingController();
  final _tgChatCtrl = TextEditingController();

  List<Map<String, dynamic>> _windows = [];
  Map<String, bool> _perms = {};
  Map<String, dynamic> _storage = {};
  Timer? _pollTimer;

  @override
  void initState() {
    super.initState();
    _loadAll();
    _pollTimer = Timer.periodic(const Duration(seconds: 8), (_) {
      if (widget.active) _loadAll();
    });
  }

  @override
  void didUpdateWidget(covariant SchedulerTab oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (widget.active && !oldWidget.active) _loadAll();
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    _timedRecTicker?.cancel();
    _tgTokenCtrl.dispose();
    _tgChatCtrl.dispose();
    _camLabelCtrl.dispose();
    super.dispose();
  }

  Future<void> _loadAll() async {
    final state = await _bridge.getCctvState();
    final perms = await _bridge.getAutomationPermissions();
    final storage = await _bridge.getStorageStats();
    final drive = await _bridge.driveStatus();
    if (!mounted) return;
    final cfg = Map<String, dynamic>.from((state['config'] as Map?) ?? {});
    final wins = (state['windows'] as List?) ?? [];
    setState(() {
      _serviceRunning = state['running'] == true;
      _statusText = (state['statusText'] as String?) ?? 'متوقف';
      _tempC = ((state['tempC'] as num?) ?? 0.0).toDouble();
      _chunksRecorded = (state['chunksRecorded'] as int?) ?? 0;
      _serverRunning = state['serverRunning'] == true;
      _serverUrl = state['serverUrl'] as String?;

      _lensKey = (cfg['lensKey'] as String?) ?? _lensKey;
      _quality = (cfg['quality'] as String?) ?? _quality;
      _effectiveQuality = (state['effectiveQuality'] as String?) ?? _quality;
      _fps = (cfg['fps'] as int?) ?? _fps;
      _effectiveFps = (state['effectiveFps'] as int?) ?? _fps;
      _chunkMinutes = (cfg['chunkMinutes'] as int?) ?? _chunkMinutes;
      _maxGb = ((cfg['maxGb'] as num?) ?? _maxGb).toDouble();
      _thermalGuard = cfg['thermalGuard'] != false;
      _lockQuality = cfg['lockQuality'] == true;
      _adaptiveBoosted = state['adaptiveBoosted'] == true;
      _captureMode = (cfg['captureMode'] as String?) ?? 'av';
      _motionOnly = cfg['motionOnly'] == true;
      _schedulerEnabled = cfg['schedulerEnabled'] == true;
      _offHours = (cfg['offHoursMode'] as String?) ?? 'off';
      _personOnly = cfg['personOnly'] != false;
      _faceShots = cfg['faceShots'] != false;
      _faceToTelegram = cfg['faceToTelegram'] != false;
      _zones = (cfg['zones'] as String?) ?? '';

      if (_tgTokenCtrl.text.isEmpty && (cfg['tgToken'] as String?)?.isNotEmpty == true) {
        _tgTokenCtrl.text = cfg['tgToken'] as String;
      }
      if (_tgChatCtrl.text.isEmpty && (cfg['tgChatId'] as String?)?.isNotEmpty == true) {
        _tgChatCtrl.text = cfg['tgChatId'] as String;
      }

      _stampEnabled = cfg['stampEnabled'] != false;
      _indicatorMode = (cfg['indicatorMode'] as String?) ?? _indicatorMode;
      _autoTime = state['autoTime'] != false;
      _overlayAllowed = state['overlayAllowed'] == true;
      if (_camLabelCtrl.text.isEmpty && (cfg['camLabel'] as String?)?.isNotEmpty == true) {
        _camLabelCtrl.text = cfg['camLabel'] as String;
      }

      _windows = wins.map((e) => Map<String, dynamic>.from(e as Map)).toList();
      _perms = perms;
      _storage = storage;
      _drive = drive;
    });
  }

  Future<void> _driveConnect() async {
    setState(() => _driveBusy = true);
    final res = await _bridge.driveConnect();
    if (!mounted) return;
    setState(() {
      _driveBusy = false;
      if (res['ok'] == true) _drive = res;
    });
    if (res['ok'] != true && mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('تعذر الربط: ${res['error'] ?? ''}', style: const TextStyle(fontSize: 11))),
      );
    }
  }

  Future<void> _driveSave(Map<String, dynamic> change) async {
    final st = await _bridge.driveSaveSettings(change);
    if (mounted) setState(() => _drive = st);
  }

  String _fmtLastRun(int ms) {
    if (ms <= 0) return '';
    final d = DateTime.fromMillisecondsSinceEpoch(ms);
    return '${d.year}-${d.month.toString().padLeft(2, '0')}-${d.day.toString().padLeft(2, '0')} '
        '${d.hour.toString().padLeft(2, '0')}:${d.minute.toString().padLeft(2, '0')}';
  }

  Future<void> _saveConfig() async {
    await _bridge.saveCctvConfig({
      'lensKey': _lensKey,
      'quality': _quality,
      'fps': _fps,
      'chunkMinutes': _chunkMinutes,
      'maxGb': _maxGb,
      'minFreeGb': 20.0,
      'thermalGuard': _thermalGuard,
      'lockQuality': _lockQuality,
      'captureMode': _captureMode,
      'motionOnly': _motionOnly,
      'schedulerEnabled': _schedulerEnabled,
      'tgToken': _tgTokenCtrl.text.trim(),
      'tgChatId': _tgChatCtrl.text.trim(),
      'stampEnabled': _stampEnabled,
      'camLabel': _camLabelCtrl.text.trim(),
      'indicatorMode': _indicatorMode,
    });
  }

  Future<void> _toggleService() async {
    await _saveConfig();
    _timedRecTicker?.cancel();
    if (_serviceRunning) {
      await _bridge.stopCctvService();
      setState(() {
        _pendingStartSec = 0;
        _pendingStopSec = 0;
      });
      widget.onBlackoutChanged(false);
    } else if (_pendingStartSec > 0) {
      setState(() {
        _pendingStartSec = 0;
        _statusText = 'تم إلغاء مؤقت التشغيل';
      });
      return;
    } else if (_timedModeEnabled && _startDelayMin > 0) {
      setState(() {
        _pendingStartSec = _startDelayMin * 60;
        _pendingStopSec = _recordForMin > 0 ? _recordForMin * 60 : 0;
        _statusText = '⏱️ سيبدأ التسجيل تلقائياً بعد $_startDelayMin دقيقة';
      });
      _timedRecTicker = Timer.periodic(const Duration(seconds: 1), (t) async {
        if (!mounted || !_timedModeEnabled) {
          t.cancel();
          return;
        }
        if (_pendingStartSec > 1) {
          setState(() => _pendingStartSec -= 1);
        } else {
          t.cancel();
          setState(() {
            _pendingStartSec = 0;
            _statusText = 'جاري تشغيل خدمة المراقبة الخلفية...';
          });
          await _bridge.startCctvService();
          if (_blackoutOnStart) widget.onBlackoutChanged(true);
          if (_timedModeEnabled && _recordForMin > 0) {
            _startAutoStopCountdown();
          }
          await Future.delayed(const Duration(milliseconds: 900));
          await _loadAll();
        }
      });
      return;
    } else {
      setState(() => _statusText = 'جاري تشغيل خدمة المراقبة الخلفية...');
      await _bridge.startCctvService();
      if (_blackoutOnStart) widget.onBlackoutChanged(true);
      if (_timedModeEnabled && _recordForMin > 0) {
        setState(() => _pendingStopSec = _recordForMin * 60);
        _startAutoStopCountdown();
      }
    }
    await Future.delayed(const Duration(milliseconds: 900));
    await _loadAll();
  }

  void _startAutoStopCountdown() {
    _timedRecTicker?.cancel();
    if (_pendingStopSec <= 0) return;
    _timedRecTicker = Timer.periodic(const Duration(seconds: 1), (t) async {
      if (!mounted || !_timedModeEnabled) {
        t.cancel();
        return;
      }
      if (_pendingStopSec > 1) {
        setState(() => _pendingStopSec -= 1);
      } else {
        t.cancel();
        setState(() => _pendingStopSec = 0);
        await _bridge.stopCctvService();
        widget.onBlackoutChanged(false);
        await Future.delayed(const Duration(milliseconds: 700));
        await _loadAll();
      }
    });
  }

  String _fmtSecClock(int s) {
    final m = (s ~/ 60).toString().padLeft(2, '0');
    final r = (s % 60).toString().padLeft(2, '0');
    return '$m:$r';
  }

  Future<void> _applyDefaultCoolingPreset() async {
    final preset = [
      {'id': 1, 'startHour': 12, 'startMin': 0, 'endHour': 15, 'endMin': 0, 'enabled': true},
      {'id': 2, 'startHour': 15, 'startMin': 3, 'endHour': 18, 'endMin': 0, 'enabled': true},
      {'id': 3, 'startHour': 18, 'startMin': 3, 'endHour': 21, 'endMin': 0, 'enabled': true},
      {'id': 4, 'startHour': 21, 'startMin': 3, 'endHour': 23, 'endMin': 59, 'enabled': true},
    ];
    setState(() {
      _windows = preset;
      _schedulerEnabled = true;
    });
    await _bridge.saveCctvWindows(preset);
    await _saveConfig();
  }

  Future<void> _addWindowDialog() async {
    final start = await showTimePicker(context: context, initialTime: const TimeOfDay(hour: 12, minute: 0));
    if (start == null || !mounted) return;
    final end = await showTimePicker(context: context, initialTime: const TimeOfDay(hour: 15, minute: 0));
    if (end == null || !mounted) return;

    final nextId = _windows.isEmpty
        ? 1
        : (_windows.map((e) => (e['id'] as int?) ?? 1).reduce((a, b) => a > b ? a : b) + 1);
    final updated = List<Map<String, dynamic>>.from(_windows)
      ..add({
        'id': nextId,
        'startHour': start.hour,
        'startMin': start.minute,
        'endHour': end.hour,
        'endMin': end.minute,
        'enabled': true,
      });
    setState(() => _windows = updated);
    await _bridge.saveCctvWindows(updated);
  }

  String _fmtTime(int h, int m) => '${h.toString().padLeft(2, '0')}:${m.toString().padLeft(2, '0')}';

  @override
  Widget build(BuildContext context) {
    final freeGb = ((_storage['freeGb'] as num?) ?? 0).toStringAsFixed(1);
    final totalGb = ((_storage['totalGb'] as num?) ?? 0).toStringAsFixed(0);
    final survGb = ((_storage['survGb'] as num?) ?? 0).toStringAsFixed(2);

    return ListView(
      padding: const EdgeInsets.all(8),
      children: [
        // 1. Live Headless CCTV Service Banner
        Container(
          padding: const EdgeInsets.all(10),
          decoration: BoxDecoration(
            color: _serviceRunning ? Fg.danger.withValues(alpha: 0.10) : Fg.tint,
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: _serviceRunning ? Fg.danger : Fg.line),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(_serviceRunning ? Icons.fiber_manual_record : Icons.security,
                      color: _serviceRunning ? Fg.danger : Fg.accent, size: 18),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(
                      _serviceRunning ? 'المراقبة الخلفية شغالة (#$_chunksRecorded)' : 'المراقبة الخلفية متوقفة',
                      style: const TextStyle(fontSize: 12, fontWeight: FontWeight.bold),
                    ),
                  ),
                  Text('${_tempC.toStringAsFixed(1)}°C',
                      style: TextStyle(
                        fontSize: 11,
                        color: _tempC >= 42 ? Fg.danger : Fg.accent,
                        fontWeight: FontWeight.bold,
                      )),
                ],
              ),
              const SizedBox(height: 4),
              Wrap(
                spacing: 6,
                runSpacing: 4,
                children: [
                  Container(
                    padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
                    decoration: BoxDecoration(
                      color: Colors.green.withValues(alpha: 0.14),
                      borderRadius: BorderRadius.circular(8),
                    ),
                    child: const Text('📴 يسجل محلياً بدون نت أو واي فاي', style: TextStyle(fontSize: 10, fontWeight: FontWeight.w700, color: Colors.green)),
                  ),
                  if (_serviceRunning)
                    Container(
                      padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
                      decoration: BoxDecoration(
                        color: _effectiveQuality == 'FHD' ? const Color(0xFF7C3AED).withValues(alpha: 0.18) : Fg.accent.withValues(alpha: 0.16),
                        borderRadius: BorderRadius.circular(8),
                        border: Border.all(
                          color: _effectiveQuality == 'FHD' ? const Color(0xFF7C3AED) : Fg.accent,
                        ),
                      ),
                      child: Text(
                        '${_lockQuality ? '🔒 ' : (_adaptiveBoosted ? '⚡ ' : '')}يصور الآن: ${_effectiveQuality == 'FHD' ? '1080p FHD' : (_effectiveQuality == 'SD' ? '480p SD' : '720p HD')} • ${_effectiveFps}fps',
                        style: TextStyle(
                          fontSize: 10,
                          fontWeight: FontWeight.w900,
                          color: _effectiveQuality == 'FHD' ? const Color(0xFF7C3AED) : Fg.accent,
                        ),
                      ),
                    ),
                ],
              ),
              const SizedBox(height: 6),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const DayPlayerScreen())),
                      icon: const Icon(Icons.movie_filter, size: 16),
                      label: const Text('🎬 المراجعة', style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                    ),
                  ),
                  const SizedBox(width: 6),
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const FacesScreen())),
                      icon: const Icon(Icons.face_retouching_natural, size: 16),
                      label: const Text('👤 فولدر الوشوش', style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 4),
              Text(_statusText, style: const TextStyle(fontSize: 10, color: Fg.soft)),
              const SizedBox(height: 6),
              // Toggleable Timed Recording Control
              Container(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                decoration: BoxDecoration(
                  color: Fg.tint,
                  borderRadius: BorderRadius.circular(10),
                  border: Border.all(color: _timedModeEnabled ? Fg.accent : Fg.line),
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Row(
                      children: [
                        const Icon(Icons.timer_outlined, size: 15, color: Fg.accent),
                        const SizedBox(width: 6),
                        const Expanded(
                          child: Text(
                            'تسجيل مؤقت بوقت (تشغيل / إلغاء تفعيل)',
                            style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold),
                          ),
                        ),
                        Switch(
                          value: _timedModeEnabled,
                          onChanged: (v) {
                            setState(() {
                              _timedModeEnabled = v;
                              if (!v) {
                                _timedRecTicker?.cancel();
                                _pendingStartSec = 0;
                                _pendingStopSec = 0;
                              }
                            });
                          },
                        ),
                      ],
                    ),
                    if (_timedModeEnabled) ...[
                      Row(
                        children: [
                          const Text('يبدأ بعد:', style: TextStyle(fontSize: 10, color: Fg.soft)),
                          const SizedBox(width: 6),
                          DropdownButton<int>(
                            value: _startDelayMin,
                            isDense: true,
                            underline: const SizedBox.shrink(),
                            style: const TextStyle(fontSize: 11, color: Colors.white),
                            items: const [
                              DropdownMenuItem(value: 0, child: Text('فوراً')),
                              DropdownMenuItem(value: 1, child: Text('1 دقيقة')),
                              DropdownMenuItem(value: 5, child: Text('5 دقايق')),
                              DropdownMenuItem(value: 15, child: Text('15 دقيقة')),
                              DropdownMenuItem(value: 30, child: Text('30 دقيقة')),
                            ],
                            onChanged: (v) => setState(() => _startDelayMin = v ?? 0),
                          ),
                          const Spacer(),
                          const Text('المدة:', style: TextStyle(fontSize: 10, color: Fg.soft)),
                          const SizedBox(width: 6),
                          DropdownButton<int>(
                            value: _recordForMin,
                            isDense: true,
                            underline: const SizedBox.shrink(),
                            style: const TextStyle(fontSize: 11, color: Colors.white),
                            items: const [
                              DropdownMenuItem(value: 0, child: Text('مفتوح')),
                              DropdownMenuItem(value: 10, child: Text('10 دقايق')),
                              DropdownMenuItem(value: 15, child: Text('15 دقيقة')),
                              DropdownMenuItem(value: 30, child: Text('30 دقيقة')),
                              DropdownMenuItem(value: 60, child: Text('ساعة')),
                              DropdownMenuItem(value: 120, child: Text('ساعتين')),
                            ],
                            onChanged: (v) => setState(() => _recordForMin = v ?? 30),
                          ),
                        ],
                      ),
                      if (_pendingStartSec > 0)
                        Padding(
                          padding: const EdgeInsets.only(top: 4),
                          child: Text(
                            '⏳ يبدأ التسجيل خلال ${_fmtSecClock(_pendingStartSec)}',
                            style: const TextStyle(fontSize: 11, color: Colors.amberAccent, fontWeight: FontWeight.bold),
                          ),
                        ),
                      if (_serviceRunning && _pendingStopSec > 0)
                        Padding(
                          padding: const EdgeInsets.only(top: 4),
                          child: Text(
                            '⏱️ متبقي على الإيقاف التلقائي: ${_fmtSecClock(_pendingStopSec)}',
                            style: const TextStyle(fontSize: 11, color: Fg.accent, fontWeight: FontWeight.bold),
                          ),
                        ),
                    ],
                  ],
                ),
              ),
              const SizedBox(height: 8),
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  style: FilledButton.styleFrom(
                    backgroundColor: _serviceRunning
                        ? Fg.danger
                        : (_pendingStartSec > 0 ? Colors.amber.shade800 : Fg.accent),
                    foregroundColor: Fg.onAccent,
                  ),
                  onPressed: _toggleService,
                  icon: Icon(_serviceRunning ? Icons.stop : (_pendingStartSec > 0 ? Icons.cancel : Icons.play_arrow)),
                  label: Text(
                    _serviceRunning
                        ? 'إيقاف المراقبة الفوري'
                        : (_pendingStartSec > 0
                            ? 'إلغاء مؤقت البدء (${_fmtSecClock(_pendingStartSec)})'
                            : (_timedModeEnabled ? 'بدء المراقبة بالمؤقت' : 'تشغيل المراقبة بالخلفية الآن')),
                  ),
                ),
              ),
            ],
          ),
        ),

        const SizedBox(height: 8),

        // 2. Camera & Thermal Settings
        Card(
          margin: EdgeInsets.zero,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('إعدادات الكاميرا والأداء (بدون Preview)', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                const SizedBox(height: 6),
                Row(
                  children: [
                    Expanded(
                      child: DropdownButtonFormField<String>(
                        initialValue: _lensKey,
                        decoration: const InputDecoration(labelText: 'الكاميرا', isDense: true),
                        items: const [
                          DropdownMenuItem(value: 'back_main', child: Text('خلفية', style: TextStyle(fontSize: 10))),
                          DropdownMenuItem(value: 'front', child: Text('أمامية', style: TextStyle(fontSize: 10))),
                        ],
                        onChanged: (v) async {
                          setState(() => _lensKey = v ?? 'back_main');
                          await _saveConfig();
                        },
                      ),
                    ),
                    const SizedBox(width: 6),
                    Expanded(
                      child: DropdownButtonFormField<String>(
                        initialValue: _quality,
                        decoration: const InputDecoration(labelText: 'الجودة', isDense: true),
                        items: const [
                          DropdownMenuItem(value: 'HD', child: Text('720p HD', style: TextStyle(fontSize: 10))),
                          DropdownMenuItem(value: 'SD', child: Text('480p SD', style: TextStyle(fontSize: 10))),
                          DropdownMenuItem(value: 'FHD', child: Text('1080p', style: TextStyle(fontSize: 10))),
                        ],
                        onChanged: (v) async {
                          setState(() => _quality = v ?? 'HD');
                          await _saveConfig();
                        },
                      ),
                    ),
                    const SizedBox(width: 6),
                    Expanded(
                      child: DropdownButtonFormField<int>(
                        initialValue: _fps,
                        decoration: const InputDecoration(labelText: 'FPS', isDense: true),
                        items: const [
                          DropdownMenuItem(value: 15, child: Text('15 FPS', style: TextStyle(fontSize: 10))),
                          DropdownMenuItem(value: 30, child: Text('30 FPS', style: TextStyle(fontSize: 10))),
                        ],
                        onChanged: (v) async {
                          setState(() => _fps = v ?? 15);
                          await _saveConfig();
                        },
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 8),
                const Text('جودة التصوير الآن:', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700)),
                const SizedBox(height: 4),
                SegmentedButton<String>(
                  showSelectedIcon: false,
                  style: const ButtonStyle(visualDensity: VisualDensity.compact),
                  segments: const [
                    ButtonSegment(value: 'FHD', label: Text('1080p FHD', style: TextStyle(fontSize: 10))),
                    ButtonSegment(value: 'HD', label: Text('720p HD', style: TextStyle(fontSize: 10))),
                    ButtonSegment(value: 'SD', label: Text('480p SD', style: TextStyle(fontSize: 10))),
                  ],
                  selected: {_quality},
                  onSelectionChanged: (s) async {
                    setState(() => _quality = s.first);
                    await _saveConfig();
                    await _loadAll();
                  },
                ),
                const SizedBox(height: 8),
                const Text('وضع المراقبة والتسجيل:', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700)),
                const SizedBox(height: 4),
                SegmentedButton<String>(
                  showSelectedIcon: false,
                  style: const ButtonStyle(visualDensity: VisualDensity.compact),
                  segments: const [
                    ButtonSegment(value: 'av', label: Text('🎬 صوت وصورة', style: TextStyle(fontSize: 10))),
                    ButtonSegment(value: 'audio', label: Text('🎧 صوت بس', style: TextStyle(fontSize: 10))),
                    ButtonSegment(value: 'video', label: Text('🎥 صورة بس', style: TextStyle(fontSize: 10))),
                  ],
                  selected: {_captureMode},
                  onSelectionChanged: (s) async {
                    setState(() => _captureMode = s.first);
                    await _saveConfig();
                    await _loadAll();
                  },
                ),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('🔒 تثبيت الجودة المختارة (1080/720 حتى لو سخن الجهاز)', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700)),
                  subtitle: const Text('ما ينزلش الجودة ولا يوقف التبريد لوحده مهما زادت الحرارة', style: TextStyle(fontSize: 9)),
                  value: _lockQuality,
                  onChanged: (v) async {
                    setState(() => _lockQuality = v);
                    await _saveConfig();
                    await _loadAll();
                  },
                ),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('حماية حرارية ذكية (تبريد تلقائي عند 43°C)', style: TextStyle(fontSize: 11)),
                  value: _thermalGuard,
                  onChanged: (v) async {
                    setState(() => _thermalGuard = v);
                    await _saveConfig();
                  },
                ),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('تسجيل عند كشف الحركة فقط (Motion Detection)', style: TextStyle(fontSize: 11)),
                  value: _motionOnly,
                  onChanged: (v) async {
                    setState(() => _motionOnly = v);
                    await _saveConfig();
                  },
                ),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('تعتيم الشاشة السوداء عند البدء (AMOLED)', style: TextStyle(fontSize: 11)),
                  value: _blackoutOnStart,
                  onChanged: (v) => setState(() => _blackoutOnStart = v),
                ),
              ],
            ),
          ),
        ),

        const SizedBox(height: 8),

        // 2b. Date/time stamp + recording indicator
        Card(
          margin: EdgeInsets.zero,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('ختم الوقت والتاريخ + مؤشر التسجيل', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('اطبع التاريخ والوقت على الفيديو', style: TextStyle(fontSize: 11)),
                  subtitle: const Text('مثال: 2026-12-04 Fri 15:34:12 — في المراقبة وفيديو الكاميرا', style: TextStyle(fontSize: 9)),
                  value: _stampEnabled,
                  onChanged: (v) async {
                    setState(() => _stampEnabled = v);
                    await _saveConfig();
                  },
                ),
                if (_stampEnabled)
                  Row(
                    children: [
                      Expanded(
                        child: TextField(
                          controller: _camLabelCtrl,
                          maxLength: 40,
                          style: const TextStyle(fontSize: 11),
                          decoration: const InputDecoration(
                            labelText: 'اسم الكاميرا تحت الوقت (اختياري) — مثلاً: المحل - المدخل',
                            isDense: true,
                            counterText: '',
                          ),
                        ),
                      ),
                      IconButton(icon: const Icon(Icons.save, size: 18), onPressed: _saveConfig),
                    ],
                  ),
                if (!_autoTime)
                  Container(
                    margin: const EdgeInsets.only(top: 6),
                    padding: const EdgeInsets.all(6),
                    decoration: BoxDecoration(color: Fg.warn.withValues(alpha: 0.10), borderRadius: BorderRadius.circular(8)),
                    child: Row(
                      children: [
                        const Icon(Icons.warning_amber, size: 16, color: Fg.warn),
                        const SizedBox(width: 6),
                        const Expanded(
                          child: Text('"الوقت التلقائي" مقفول في الموبايل — الوقت على الفيديو ممكن يبقى غلط. فعّله من الإعدادات.',
                              style: TextStyle(fontSize: 10)),
                        ),
                        TextButton(
                          onPressed: () => _bridge.openSettings('android.settings.DATE_SETTINGS'),
                          child: const Text('ضبط', style: TextStyle(fontSize: 10)),
                        ),
                      ],
                    ),
                  ),
                const SizedBox(height: 8),
                const Text('إظهار إن الموبايل بيسجل:', style: TextStyle(fontSize: 11)),
                const SizedBox(height: 4),
                SegmentedButton<String>(
                  showSelectedIcon: false,
                  style: const ButtonStyle(visualDensity: VisualDensity.compact),
                  segments: const [
                    ButtonSegment(value: 'overlay', label: Text('دايرة حمرا', style: TextStyle(fontSize: 10))),
                    ButtonSegment(value: 'notification', label: Text('إشعار بس', style: TextStyle(fontSize: 10))),
                    ButtonSegment(value: 'hidden', label: Text('هادئ', style: TextStyle(fontSize: 10))),
                  ],
                  selected: {_indicatorMode},
                  onSelectionChanged: (s) async {
                    setState(() => _indicatorMode = s.first);
                    await _saveConfig();
                  },
                ),
                const SizedBox(height: 4),
                Text(
                  _indicatorMode == 'overlay'
                      ? (_overlayAllowed
                          ? 'دايرة حمرا بتنور فوق أي تطبيق طول ما فيه تسجيل.'
                          : 'محتاج صلاحية "الظهور فوق التطبيقات" عشان الدايرة تظهر.')
                      : _indicatorMode == 'notification'
                          ? 'إشعار عادي في شريط الإشعارات بس.'
                          : 'إشعار مصغّر من غير أيقونة في الشريط. أندرويد نفسه هيفضل يظهر نقطة الكاميرا الخضرا.',
                  style: const TextStyle(fontSize: 9, color: Fg.soft),
                ),
                if (_indicatorMode == 'overlay' && !_overlayAllowed)
                  TextButton(
                    onPressed: () async {
                      await _bridge.requestOverlay();
                      await Future.delayed(const Duration(seconds: 1));
                      await _loadAll();
                    },
                    child: const Text('اسمح بالظهور فوق التطبيقات', style: TextStyle(fontSize: 10)),
                  ),
              ],
            ),
          ),
        ),

        const SizedBox(height: 8),

        // 2.5 Face & Person Monitoring Card
        Card(
          margin: EdgeInsets.zero,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(Icons.face_retouching_natural, size: 17, color: Fg.accent),
                    const SizedBox(width: 6),
                    const Expanded(
                      child: Text('المراقب بالوشوش والأشخاص', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                    ),
                    TextButton.icon(
                      icon: const Icon(Icons.photo_library_outlined, size: 15),
                      label: const Text('الوشوش والأسامي', style: TextStyle(fontSize: 11)),
                      onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const FacesScreen())),
                    ),
                  ],
                ),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('أخذ أوضح لقطة لوش كل شخص يدخل', style: TextStyle(fontSize: 11)),
                  value: _faceShots,
                  onChanged: (v) async {
                    setState(() => _faceShots = v);
                    await _bridge.saveCctvConfig({'faceShots': v});
                  },
                ),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('تنبيه عند وجود أشخاص فقط (منع الإنذار الكاذب)', style: TextStyle(fontSize: 11)),
                  value: _personOnly,
                  onChanged: (v) async {
                    setState(() => _personOnly = v);
                    await _bridge.saveCctvConfig({'personOnly': v});
                  },
                ),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: const Text('إرسال لقطة الوش على تليجرام تلقائياً', style: TextStyle(fontSize: 11)),
                  value: _faceToTelegram,
                  onChanged: (v) async {
                    setState(() => _faceToTelegram = v);
                    await _bridge.saveCctvConfig({'faceToTelegram': v});
                  },
                ),
                Wrap(
                  spacing: 6,
                  children: [
                    ActionChip(
                      avatar: const Icon(Icons.gesture, size: 14),
                      label: const Text('تحديد مناطق المراقبة', style: TextStyle(fontSize: 10)),
                      onPressed: () async {
                        final res = await Navigator.of(context).push<String>(
                          MaterialPageRoute(builder: (_) => Theme(data: Fg.videoTheme(), child: ZonesScreen(initial: _zones))),
                        );
                        if (res != null) {
                          setState(() => _zones = res);
                          await _bridge.saveCctvConfig({'zones': res});
                        }
                      },
                    ),
                    ActionChip(
                      avatar: const Icon(Icons.camera_alt, size: 14),
                      label: const Text('التقاط وش الآن', style: TextStyle(fontSize: 10)),
                      onPressed: () async {
                        final messenger = ScaffoldMessenger.of(context);
                        final r = await _bridge.captureFaceNow();
                        if (!mounted) return;
                        messenger.showSnackBar(SnackBar(
                          content: Text(r == 1 ? '✓ تم حفظ لقطة الوش!' : (r == 0 ? 'مفيش وش قدام الكاميرا دلوقتي' : 'شغّل المراقبة الخلفية الأول')),
                        ));
                      },
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),

        const SizedBox(height: 8),

        // 2c. Google Drive backup
        _buildDriveCard(),

        const SizedBox(height: 8),

        // 3. Smart Multi-Schedule + Cooling Intervals
        Card(
          margin: EdgeInsets.zero,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  mainAxisAlignment: MainAxisAlignment.spaceBetween,
                  children: [
                    const Text('الجدولة اليومية + التبريد', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                    Switch(
                      value: _schedulerEnabled,
                      onChanged: (v) async {
                        setState(() => _schedulerEnabled = v);
                        await _saveConfig();
                      },
                    ),
                  ],
                ),
                Wrap(
                  spacing: 6,
                  children: [
                    ActionChip(
                      label: const Text('تطبيق جدول 12م–12ص (تبريد 3د)', style: TextStyle(fontSize: 10)),
                      onPressed: _applyDefaultCoolingPreset,
                    ),
                    ActionChip(
                      label: const Text('+ إضافة فترة', style: TextStyle(fontSize: 10)),
                      onPressed: _addWindowDialog,
                    ),
                  ],
                ),
                const SizedBox(height: 4),
                const Text('بره المواعيد دي (بالليل مثلاً):', style: TextStyle(fontSize: 11)),
                Wrap(
                  spacing: 6,
                  children: [
                    for (final o in const [('off', 'يقفل خالص'), ('watch', 'يسجل بس لما حد يتحرك')])
                      ChoiceChip(
                        label: Text(o.$2, style: const TextStyle(fontSize: 10)),
                        selected: _offHours == o.$1,
                        onSelected: (_) async {
                          setState(() => _offHours = o.$1);
                          await _bridge.saveCctvConfig({'offHoursMode': o.$1});
                        },
                      ),
                  ],
                ),
                if (_offHours == 'watch')
                  const Text(
                    'الكاميرا تفضل بتراقب بأقل استهلاك، وأول ما حد يتحرك يسجل. ولو مش على الشاحن يشغّل توفير الطاقة عشان البطارية تكفّي لحد ما الكهربا ترجع.',
                    style: TextStyle(fontSize: 10, color: Fg.soft),
                  ),
                const SizedBox(height: 4),
                for (var i = 0; i < _windows.length; i++)
                  Row(
                    children: [
                      Checkbox(
                        value: _windows[i]['enabled'] == true,
                        visualDensity: VisualDensity.compact,
                        onChanged: (v) async {
                          _windows[i]['enabled'] = v ?? true;
                          setState(() {});
                          await _bridge.saveCctvWindows(_windows);
                        },
                      ),
                      Expanded(
                        child: Text(
                          '${_fmtTime(_windows[i]['startHour'] as int, _windows[i]['startMin'] as int)} → ${_fmtTime(_windows[i]['endHour'] as int, _windows[i]['endMin'] as int)}',
                          style: const TextStyle(fontSize: 11),
                        ),
                      ),
                      IconButton(
                        icon: const Icon(Icons.delete_outline, size: 16, color: Fg.danger),
                        onPressed: () async {
                          _windows.removeAt(i);
                          setState(() {});
                          await _bridge.saveCctvWindows(_windows);
                        },
                      ),
                    ],
                  ),
              ],
            ),
          ),
        ),

        const SizedBox(height: 8),

        // 4. Loop Storage Quota
        Card(
          margin: EdgeInsets.zero,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text('التسجيل الدائري (متاح $freeGb / $totalGb GB | مراقبة $survGb GB)', style: const TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                Row(
                  children: [
                    const Text('الحد الأقصى:', style: TextStyle(fontSize: 10)),
                    Expanded(
                      child: Slider(
                        value: _maxGb.clamp(50, 420),
                        min: 50,
                        max: 420,
                        divisions: 37,
                        onChanged: (v) => setState(() => _maxGb = v),
                        onChangeEnd: (_) => _saveConfig(),
                      ),
                    ),
                    Text('${_maxGb.round()} GB', style: const TextStyle(fontSize: 10)),
                  ],
                ),
              ],
            ),
          ),
        ),

        const SizedBox(height: 8),

        // 5. Local Wi-Fi File Server + Telegram Alert (#15, #16)
        Card(
          margin: EdgeInsets.zero,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('نقل ومراقبة لاسلكية (Wi-Fi / Telegram)', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                SwitchListTile(
                  dense: true,
                  contentPadding: EdgeInsets.zero,
                  title: Text(_serverRunning ? 'سيرفر التحميل شغال: ${_serverUrl ?? ""}' : 'فتح سيرفر تحميل الفيديوهات عبر المتصفح', style: const TextStyle(fontSize: 10)),
                  value: _serverRunning,
                  onChanged: (v) async {
                    final url = await _bridge.toggleFileServer(v);
                    setState(() {
                      _serverRunning = v && url != null;
                      _serverUrl = url;
                    });
                  },
                ),
                Row(
                  children: [
                    Expanded(
                      child: TextField(
                        controller: _tgTokenCtrl,
                        style: const TextStyle(fontSize: 10),
                        decoration: const InputDecoration(labelText: 'Telegram Bot Token', isDense: true),
                      ),
                    ),
                    const SizedBox(width: 6),
                    Expanded(
                      child: TextField(
                        controller: _tgChatCtrl,
                        style: const TextStyle(fontSize: 10),
                        decoration: const InputDecoration(labelText: 'Chat ID', isDense: true),
                      ),
                    ),
                    IconButton(
                      icon: const Icon(Icons.save, size: 18),
                      onPressed: _saveConfig,
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),

        const SizedBox(height: 8),

        // 6. Smart Permissions & Battery Helper
        Card(
          margin: EdgeInsets.zero,
          child: Padding(
            padding: const EdgeInsets.all(8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('شاشة الصلاحيات الذكية (لضمان عدم التوقف)', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                const SizedBox(height: 6),
                Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: [
                    _permChip('الكاميرا', _perms['camera'] == true, () => _bridge.requestPermissions()),
                    _permChip('المايك', _perms['mic'] == true, () => _bridge.requestPermissions()),
                    _permChip('الإشعارات', _perms['notifications'] == true, () => _bridge.requestPermissions()),
                    _permChip('فوق التطبيقات', _perms['overlay'] == true, () => _bridge.requestOverlay()),
                    _permChip('تجاهل البطارية', _perms['batteryIgnored'] == true, () => _bridge.requestIgnoreBattery()),
                    _permChip('منبه دقيق', _perms['exactAlarm'] == true, () => _bridge.openExactAlarmSettings()),
                    ActionChip(
                      label: const Text('إعدادات Auto-Start / البطارية', style: TextStyle(fontSize: 10)),
                      onPressed: () => _bridge.openAutoStartSettings(),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ],
    );
  }

  Widget _buildDriveCard() {
    final connected = _drive['connected'] == true;
    final enabled = _drive['enabled'] == true;
    final email = (_drive['email'] as String?) ?? '';
    final usedGb = ((_drive['quotaUsedGb'] as num?) ?? 0).toDouble();
    final limitGb = ((_drive['quotaLimitGb'] as num?) ?? 0).toDouble();
    final uploadedCount = (_drive['uploadedCount'] as int?) ?? 0;
    final lastResult = (_drive['lastResult'] as String?) ?? '';
    final lastRun = _fmtLastRun((_drive['lastRunMs'] as int?) ?? 0);
    final folderLink = _drive['folderLink'] as String?;

    Widget sw(String title, String key, bool def, {String? sub}) => SwitchListTile(
          dense: true,
          contentPadding: EdgeInsets.zero,
          title: Text(title, style: const TextStyle(fontSize: 11)),
          subtitle: sub == null ? null : Text(sub, style: const TextStyle(fontSize: 9)),
          value: (_drive[key] as bool?) ?? def,
          onChanged: (v) => _driveSave({key: v}),
        );

    return Card(
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.all(8),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                const Icon(Icons.cloud_upload, size: 18, color: Fg.accent),
                const SizedBox(width: 6),
                const Expanded(
                  child: Text('رفع التسجيلات على Google Drive', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                ),
                if (connected)
                  Switch(
                    value: enabled,
                    onChanged: (v) => _driveSave({'enabled': v}),
                  ),
              ],
            ),
            if (!connected) ...[
              const Text(
                'التسجيلات بتترفع على حساب جوجل بتاعك (15 جيجا مجاناً أو مساحتك المدفوعة) في فولدر FlipGuard مقسم بالأيام. '
                'التطبيق بيشوف الملفات اللي هو رفعها بس، مش باقي الدرايف.',
                style: TextStyle(fontSize: 10, color: Fg.soft),
              ),
              const SizedBox(height: 6),
              FilledButton.icon(
                onPressed: _driveBusy ? null : _driveConnect,
                icon: const Icon(Icons.login, size: 16),
                label: Text(_driveBusy ? 'جاري الربط...' : 'اربط حساب جوجل'),
              ),
            ] else ...[
              Text(
                '$email${limitGb > 0 ? '  •  مستخدم ${usedGb.toStringAsFixed(1)} من ${limitGb.toStringAsFixed(0)} جيجا' : ''}',
                style: const TextStyle(fontSize: 10, color: Fg.soft),
              ),
              Text('اترفع $uploadedCount تسجيل${lastRun.isNotEmpty ? ' • آخر محاولة $lastRun' : ''}',
                  style: const TextStyle(fontSize: 10, color: Fg.soft)),
              if (lastResult.isNotEmpty) Text(lastResult, style: const TextStyle(fontSize: 10, color: Fg.accent)),
              if (enabled) ...[
                sw('على الواي فاي بس', 'wifiOnly', true, sub: 'عشان ما يصرفش الباقة'),
                sw('وهو بيشحن بس', 'chargingOnly', false, sub: 'أوفر للبطارية والحرارة'),
                sw('ارفع فيديوهات الكاميرا العادية كمان', 'includeCamera', true),
                sw('امسح من الموبايل بعد الرفع', 'deleteAfter', false, sub: 'يوفر مساحة — الأصل يفضل على الدرايف'),
              ],
              Wrap(
                spacing: 6,
                children: [
                  if (enabled)
                    ActionChip(
                      avatar: const Icon(Icons.sync, size: 14),
                      label: const Text('ارفع دلوقتي', style: TextStyle(fontSize: 10)),
                      onPressed: () async {
                        await _bridge.driveUploadNow();
                        await Future.delayed(const Duration(seconds: 2));
                        await _loadAll();
                      },
                    ),
                  if (folderLink != null && folderLink.isNotEmpty)
                    ActionChip(
                      avatar: const Icon(Icons.folder_open, size: 14),
                      label: const Text('افتح الفولدر / شاركه', style: TextStyle(fontSize: 10)),
                      onPressed: () => _bridge.openUrl(folderLink),
                    ),
                  ActionChip(
                    avatar: const Icon(Icons.logout, size: 14),
                    label: const Text('فصل الحساب', style: TextStyle(fontSize: 10)),
                    onPressed: () async {
                      final st = await _bridge.driveDisconnect();
                      if (mounted) setState(() => _drive = st);
                    },
                  ),
                ],
              ),
            ],
          ],
        ),
      ),
    );
  }

  Widget _permChip(String label, bool granted, Future<void> Function() onTap) {
    return ActionChip(
      avatar: Icon(granted ? Icons.check_circle : Icons.warning_amber, size: 14, color: granted ? Fg.accent : Fg.warn),
      label: Text(label, style: const TextStyle(fontSize: 10)),
      onPressed: () async {
        await onTap();
        await Future.delayed(const Duration(seconds: 1));
        await _loadAll();
      },
    );
  }
}
