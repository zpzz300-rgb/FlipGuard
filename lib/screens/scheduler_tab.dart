import 'dart:async';
import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';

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
  int _fps = 15;
  int _chunkMinutes = 30;
  double _maxGb = 350;
  bool _thermalGuard = true;
  bool _motionOnly = false;
  bool _schedulerEnabled = false;
  bool _blackoutOnStart = false;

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
      _fps = (cfg['fps'] as int?) ?? _fps;
      _chunkMinutes = (cfg['chunkMinutes'] as int?) ?? _chunkMinutes;
      _maxGb = ((cfg['maxGb'] as num?) ?? _maxGb).toDouble();
      _thermalGuard = cfg['thermalGuard'] != false;
      _motionOnly = cfg['motionOnly'] == true;
      _schedulerEnabled = cfg['schedulerEnabled'] == true;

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
    if (_serviceRunning) {
      await _bridge.stopCctvService();
      widget.onBlackoutChanged(false);
    } else {
      setState(() => _statusText = 'جاري تشغيل خدمة المراقبة الخلفية...');
      await _bridge.startCctvService();
      if (_blackoutOnStart) widget.onBlackoutChanged(true);
    }
    await Future.delayed(const Duration(milliseconds: 900));
    await _loadAll();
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
            color: _serviceRunning ? Colors.red.withValues(alpha: 0.22) : Colors.white10,
            borderRadius: BorderRadius.circular(14),
            border: Border.all(color: _serviceRunning ? Colors.redAccent : Colors.white24),
          ),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Icon(_serviceRunning ? Icons.fiber_manual_record : Icons.security,
                      color: _serviceRunning ? Colors.redAccent : Colors.tealAccent, size: 18),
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
                        color: _tempC >= 42 ? Colors.redAccent : Colors.tealAccent,
                        fontWeight: FontWeight.bold,
                      )),
                ],
              ),
              const SizedBox(height: 4),
              Text(_statusText, style: const TextStyle(fontSize: 10, color: Colors.white70)),
              const SizedBox(height: 8),
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  style: FilledButton.styleFrom(
                    backgroundColor: _serviceRunning ? Colors.redAccent : Colors.tealAccent,
                    foregroundColor: Colors.black,
                  ),
                  onPressed: _toggleService,
                  icon: Icon(_serviceRunning ? Icons.stop : Icons.play_arrow),
                  label: Text(_serviceRunning ? 'إيقاف المراقبة الفوري' : 'تشغيل المراقبة بالخلفية الآن'),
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
                    decoration: BoxDecoration(color: Colors.amber.withValues(alpha: 0.15), borderRadius: BorderRadius.circular(8)),
                    child: Row(
                      children: [
                        const Icon(Icons.warning_amber, size: 16, color: Colors.amber),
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
                  style: const TextStyle(fontSize: 9, color: Colors.white60),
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
                        icon: const Icon(Icons.delete_outline, size: 16, color: Colors.redAccent),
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
                const Icon(Icons.cloud_upload, size: 18, color: Colors.tealAccent),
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
                style: TextStyle(fontSize: 10, color: Colors.white70),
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
                style: const TextStyle(fontSize: 10, color: Colors.white70),
              ),
              Text('اترفع $uploadedCount تسجيل${lastRun.isNotEmpty ? ' • آخر محاولة $lastRun' : ''}',
                  style: const TextStyle(fontSize: 10, color: Colors.white54)),
              if (lastResult.isNotEmpty) Text(lastResult, style: const TextStyle(fontSize: 10, color: Colors.tealAccent)),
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
      avatar: Icon(granted ? Icons.check_circle : Icons.warning_amber, size: 14, color: granted ? Colors.tealAccent : Colors.amber),
      label: Text(label, style: const TextStyle(fontSize: 10)),
      onPressed: () async {
        await onTap();
        await Future.delayed(const Duration(seconds: 1));
        await _loadAll();
      },
    );
  }
}
