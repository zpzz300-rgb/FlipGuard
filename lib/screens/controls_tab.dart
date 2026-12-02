import 'dart:async';
import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';
import 'cover_browser_screen.dart';

class ControlsTab extends StatefulWidget {
  const ControlsTab({super.key});

  @override
  State<ControlsTab> createState() => _ControlsTabState();
}

class _ControlsTabState extends State<ControlsTab> {
  final _bridge = HubBridge.instance;
  Map<String, dynamic> _status = {};
  Map<String, dynamic> _simInfo = {};
  Map<String, dynamic> _activeTasks = {};
  List<Map<String, String>> _apps = [];
  List<Map<String, String>> _runningApps = [];
  List<Map<String, String>> _contacts = [];
  List<Map<String, dynamic>> _recentCalls = [];
  bool _showApps = false;
  bool _showRunningApps = false;
  bool _showContacts = false;
  final _phoneCtrl = TextEditingController();
  Timer? _pollTimer;
  String? _message;

  @override
  void initState() {
    super.initState();
    _refresh();
    _pollTimer = Timer.periodic(const Duration(seconds: 6), (_) => _refresh());
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    _phoneCtrl.dispose();
    super.dispose();
  }

  Future<void> _refresh() async {
    final st = await _bridge.getSystemStatus();
    final sim = await _bridge.getSimStatus();
    final tasks = await _bridge.getActiveTasks();
    if (mounted) {
      setState(() {
        _status = st;
        _simInfo = sim;
        _activeTasks = tasks;
      });
    }
  }

  void _notify(String msg) {
    if (!mounted) return;
    setState(() => _message = msg);
    Future.delayed(const Duration(seconds: 2), () {
      if (mounted && _message == msg) setState(() => _message = null);
    });
  }

  Future<void> _toggleWifi() async {
    final cur = _status['wifiEnabled'] == true;
    final res = await _bridge.setWifi(!cur);
    if (res == 'OPENED_PANEL') _notify('تم فتح لوحة الواي فاي السريعة');
    await Future.delayed(const Duration(milliseconds: 400));
    await _refresh();
  }

  Future<void> _toggleHotspot() async {
    final res = await _bridge.setHotspot(true);
    _notify(res == 'OK_SHIZUKU' ? 'تم تشغيل شير الواي فاي' : 'تم فتح إعدادات نقطة الاتصال');
  }

  Future<void> _toggleBluetooth() async {
    final cur = _status['bluetoothEnabled'] == true;
    final res = await _bridge.setBluetooth(!cur);
    if (res == 'OPENED_SETTINGS') _notify('تم فتح إعدادات البلوتوث');
    await Future.delayed(const Duration(milliseconds: 400));
    await _refresh();
  }

  Future<void> _toggleData() async {
    final cur = _status['mobileDataEnabled'] == true;
    final res = await _bridge.setMobileData(!cur);
    if (res == 'OPENED_PANEL') _notify('تم فتح لوحة الإنترنت والخطوط');
    await Future.delayed(const Duration(milliseconds: 400));
    await _refresh();
  }

  Future<void> _cycleRinger() async {
    final cur = (_status['ringerMode'] as String?) ?? 'normal';
    final next = switch (cur) {
      'normal' => 'vibrate',
      'vibrate' => 'silent',
      _ => 'normal',
    };
    final res = await _bridge.setRingerMode(next);
    if (res == 'NEED_DND_PERMISSION') _notify('اسمح بصلاحية عدم الإزعاج للوضع الصامت');
    await _refresh();
  }

  Future<void> _toggleDnd() async {
    final cur = _status['dndActive'] == true;
    final res = await _bridge.setDnd(!cur);
    if (res == 'NEED_DND_PERMISSION') _notify('اسمح بصلاحية عدم الإزعاج أولاً');
    await _refresh();
  }

  Future<void> _toggleTorch() async {
    final cur = _status['torchEnabled'] == true;
    await _bridge.setTorch(!cur);
    await _refresh();
  }

  Future<void> _togglePowerSave() async {
    final cur = _status['powerSaveMode'] == true;
    await _bridge.setPowerSave(!cur);
    await Future.delayed(const Duration(milliseconds: 400));
    await _refresh();
  }

  Future<void> _toggleAppsDrawer() async {
    if (!_showApps && _apps.isEmpty) {
      final list = await _bridge.getLaunchableApps();
      if (mounted) setState(() => _apps = list);
    }
    setState(() => _showApps = !_showApps);
  }

  Future<void> _toggleRunningApps() async {
    if (!_showRunningApps) {
      final list = await _bridge.getRunningApps();
      if (mounted) {
        setState(() {
          _runningApps = list;
          _showRunningApps = true;
        });
      }
    } else {
      setState(() => _showRunningApps = false);
    }
  }

  Future<void> _toggleContacts() async {
    if (!_showContacts) {
      final c = await _bridge.getContacts(_phoneCtrl.text.trim());
      final r = await _bridge.getRecentCalls();
      if (mounted) {
        setState(() {
          _contacts = c;
          _recentCalls = r;
          _showContacts = true;
        });
      }
    } else {
      setState(() => _showContacts = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final wifi = _status['wifiEnabled'] == true;
    final bt = _status['bluetoothEnabled'] == true;
    final data = _status['mobileDataEnabled'] == true;
    final ringer = (_status['ringerMode'] as String?) ?? 'normal';
    final dnd = _status['dndActive'] == true;
    final torch = _status['torchEnabled'] == true;
    final powerSave = _status['powerSaveMode'] == true;
    final battery = (_status['batteryLevel'] as int?) ?? 0;
    final charging = _status['isCharging'] == true;
    final tempC = ((_status['batteryTempC'] as num?) ?? 0.0).toDouble();
    final voltMv = (_status['batteryVoltageMv'] as int?) ?? 0;
    final brightness = ((_status['brightness'] as num?) ?? 0.5).toDouble().clamp(0.05, 1.0);
    final mediaVol = ((_status['mediaVolume'] as num?) ?? 0.5).toDouble().clamp(0.0, 1.0);
    final ringVol = ((_status['ringVolume'] as num?) ?? 0.5).toDouble().clamp(0.0, 1.0);
    final callState = (_status['callState'] as String?) ?? 'IDLE';
    final speakerOn = _status['speakerOn'] == true;
    final shizukuRunning = _status['shizukuRunning'] == true;
    final shizukuGranted = _status['shizukuGranted'] == true;

    final sims = (_simInfo['sims'] as List?)?.map((e) => Map<String, dynamic>.from(e as Map)).toList() ?? [];
    final defaultDataSub = (_simInfo['defaultDataSubId'] as int?) ?? -1;
    final defaultVoiceSub = (_simInfo['defaultVoiceSubId'] as int?) ?? -1;

    final ringerLabel = switch (ringer) {
      'silent' => 'صامت',
      'vibrate' => 'اهتزاز',
      _ => 'صوت',
    };
    final ringerIcon = switch (ringer) {
      'silent' => Icons.volume_off,
      'vibrate' => Icons.vibration,
      _ => Icons.volume_up,
    };

    return RefreshIndicator(
      onRefresh: _refresh,
      child: ListView(
        padding: const EdgeInsets.all(8),
        children: [
          // Active Background Tasks Monitor (See & Stop anything running!)
          if (_activeTasks['cameraRecording'] == true ||
              _activeTasks['cctvRunning'] == true ||
              _activeTasks['voiceRecording'] == true ||
              _activeTasks['fileServer'] == true)
            Container(
              margin: const EdgeInsets.only(bottom: 8),
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                color: Colors.red.withValues(alpha: 0.18),
                borderRadius: BorderRadius.circular(14),
                border: Border.all(color: Colors.redAccent),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text('مهام شغالة بالخلفية الآن:', style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold, color: Colors.amberAccent)),
                  const SizedBox(height: 4),
                  Wrap(
                    spacing: 6,
                    runSpacing: 4,
                    children: [
                      if (_activeTasks['cameraRecording'] == true)
                        ActionChip(
                          avatar: const Icon(Icons.videocam_off, size: 14, color: Colors.redAccent),
                          label: const Text('إيقاف تصوير الفيديو', style: TextStyle(fontSize: 10)),
                          onPressed: () async {
                            await _bridge.stopRecording();
                            await _refresh();
                          },
                        ),
                      if (_activeTasks['cctvRunning'] == true)
                        ActionChip(
                          avatar: const Icon(Icons.security, size: 14, color: Colors.redAccent),
                          label: const Text('إيقاف المراقبة', style: TextStyle(fontSize: 10)),
                          onPressed: () async {
                            await _bridge.stopCctvService();
                            await _refresh();
                          },
                        ),
                      if (_activeTasks['voiceRecording'] == true)
                        ActionChip(
                          avatar: const Icon(Icons.mic_off, size: 14, color: Colors.redAccent),
                          label: const Text('إيقاف الصوت', style: TextStyle(fontSize: 10)),
                          onPressed: () async {
                            await _bridge.stopVoice();
                            await _refresh();
                          },
                        ),
                      if (_activeTasks['fileServer'] == true)
                        ActionChip(
                          avatar: const Icon(Icons.wifi_off, size: 14, color: Colors.redAccent),
                          label: const Text('إيقاف السيرفر', style: TextStyle(fontSize: 10)),
                          onPressed: () async {
                            await _bridge.toggleFileServer(false);
                            await _refresh();
                          },
                        ),
                    ],
                  ),
                ],
              ),
            ),

          // Active/Incoming Call Control Bar (Answer / End / Speaker right on Cover Screen!)
          if (callState != 'IDLE')
            Container(
              margin: const EdgeInsets.only(bottom: 8),
              padding: const EdgeInsets.all(8),
              decoration: BoxDecoration(
                color: callState == 'RINGING' ? Colors.green.withValues(alpha: 0.28) : Colors.teal.withValues(alpha: 0.25),
                borderRadius: BorderRadius.circular(14),
                border: Border.all(color: Colors.tealAccent),
              ),
              child: Row(
                mainAxisAlignment: MainAxisAlignment.spaceAround,
                children: [
                  Text(callState == 'RINGING' ? 'مكالمة واردة' : 'مكالمة جارية',
                      style: const TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                  if (callState == 'RINGING')
                    IconButton.filled(
                      style: IconButton.styleFrom(backgroundColor: Colors.green),
                      onPressed: () => _bridge.acceptCall(),
                      icon: const Icon(Icons.call, size: 18),
                    ),
                  IconButton.filledTonal(
                    onPressed: () async {
                      await _bridge.setSpeakerphone(!speakerOn);
                      await _refresh();
                    },
                    icon: Icon(speakerOn ? Icons.volume_up : Icons.hearing, size: 18),
                  ),
                  IconButton.filled(
                    style: IconButton.styleFrom(backgroundColor: Colors.redAccent),
                    onPressed: () => _bridge.endCall(),
                    icon: const Icon(Icons.call_end, size: 18),
                  ),
                ],
              ),
            ),

          // Battery & Shizuku Header
          Row(
            children: [
              Chip(
                avatar: Icon(
                  charging ? Icons.battery_charging_full : Icons.battery_std,
                  size: 16,
                  color: battery < 20 ? Colors.redAccent : Colors.tealAccent,
                ),
                label: Text(
                  '$battery% • ${tempC.toStringAsFixed(0)}°C${voltMv > 0 ? " • ${(voltMv / 1000).toStringAsFixed(1)}V" : ""}',
                  style: const TextStyle(fontSize: 10),
                ),
                visualDensity: VisualDensity.compact,
              ),
              const SizedBox(width: 6),
              Expanded(
                child: InkWell(
                  onTap: () async {
                    final res = await _bridge.requestShizuku();
                    _notify('Shizuku: $res');
                    await _refresh();
                  },
                  borderRadius: BorderRadius.circular(12),
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                    decoration: BoxDecoration(
                      color: shizukuGranted ? Colors.teal.withValues(alpha: 0.25) : Colors.orange.withValues(alpha: 0.2),
                      borderRadius: BorderRadius.circular(12),
                      border: Border.all(color: shizukuGranted ? Colors.tealAccent : Colors.orangeAccent),
                    ),
                    child: Text(
                      shizukuGranted
                          ? 'Shizuku: تحكم مباشر'
                          : (shizukuRunning ? 'اضغط لتفعيل Shizuku' : 'تحكم عادي'),
                      style: const TextStyle(fontSize: 10),
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                ),
              ),
            ],
          ),

          if (_message != null)
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: Text(_message!, style: const TextStyle(fontSize: 11, color: Colors.amberAccent), textAlign: TextAlign.center),
            ),

          const SizedBox(height: 8),

          // Quick Tiles Grid
          GridView.count(
            crossAxisCount: 4,
            shrinkWrap: true,
            physics: const NeverScrollableScrollPhysics(),
            mainAxisSpacing: 6,
            crossAxisSpacing: 6,
            childAspectRatio: 1.05,
            children: [
              _tile(Icons.wifi, 'Wi-Fi', wifi, _toggleWifi),
              _tile(Icons.wifi_tethering, 'هوت سبوت', false, _toggleHotspot),
              _tile(Icons.cell_tower, 'الداتا', data, _toggleData),
              _tile(Icons.bluetooth, 'بلوتوث', bt, _toggleBluetooth),
              _tile(ringerIcon, ringerLabel, ringer != 'normal', _cycleRinger),
              _tile(Icons.do_not_disturb_on, 'عدم إزعاج', dnd, _toggleDnd),
              _tile(Icons.flashlight_on, 'الكشاف', torch, _toggleTorch),
              _tile(Icons.battery_saver, 'توفير طاقة', powerSave, _togglePowerSave),
            ],
          ),

          const SizedBox(height: 8),

          // Brightness, Media Volume, Ring Volume Sliders (Instant!)
          Card(
            margin: EdgeInsets.zero,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              child: Column(
                children: [
                  Row(
                    children: [
                      const Icon(Icons.brightness_6, size: 16),
                      const SizedBox(width: 4),
                      const Text('سطوع', style: TextStyle(fontSize: 10)),
                      Expanded(
                        child: Slider(
                          value: brightness,
                          min: 0.05,
                          max: 1.0,
                          onChanged: (v) {
                            setState(() => _status['brightness'] = v);
                            _bridge.setBrightness(v);
                          },
                        ),
                      ),
                    ],
                  ),
                  Row(
                    children: [
                      const Icon(Icons.music_note, size: 16),
                      const SizedBox(width: 4),
                      const Text('ميديا', style: TextStyle(fontSize: 10)),
                      Expanded(
                        child: Slider(
                          value: mediaVol,
                          min: 0.0,
                          max: 1.0,
                          onChanged: (v) {
                            setState(() => _status['mediaVolume'] = v);
                            _bridge.setMediaVolume(v);
                          },
                        ),
                      ),
                    ],
                  ),
                  Row(
                    children: [
                      const Icon(Icons.ring_volume, size: 16),
                      const SizedBox(width: 4),
                      const Text('رنين', style: TextStyle(fontSize: 10)),
                      Expanded(
                        child: Slider(
                          value: ringVol,
                          min: 0.0,
                          max: 1.0,
                          onChanged: (v) {
                            setState(() => _status['ringVolume'] = v);
                            _bridge.setRingVolume(v);
                          },
                        ),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),

          const SizedBox(height: 8),

          // Dual SIM Switcher (SIM 1 / SIM 2)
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
                      const Text('الخطوط والشرائح (SIM 1 / SIM 2)', style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                      TextButton(
                        style: TextButton.styleFrom(visualDensity: VisualDensity.compact, padding: EdgeInsets.zero),
                        onPressed: () => _bridge.openSimManager(),
                        child: const Text('إدارة الشرائح', style: TextStyle(fontSize: 10)),
                      ),
                    ],
                  ),
                  if (sims.isEmpty)
                    const Text('اضغط "إدارة الشرائح" أو اسمح بصلاحية الهاتف لعرض الشرائح', style: TextStyle(fontSize: 10, color: Colors.white60))
                  else
                    for (final sim in sims)
                      Padding(
                        padding: const EdgeInsets.only(bottom: 4),
                        child: Row(
                          children: [
                            Expanded(
                              child: Text(
                                'SIM ${(sim['slot'] as int) + 1}: ${sim['carrier']}',
                                style: const TextStyle(fontSize: 11),
                                overflow: TextOverflow.ellipsis,
                              ),
                            ),
                            ChoiceChip(
                              label: const Text('داتا', style: TextStyle(fontSize: 9)),
                              selected: sim['subId'] == defaultDataSub,
                              visualDensity: VisualDensity.compact,
                              onSelected: (_) async {
                                await _bridge.switchSimData(sim['subId'] as int);
                                await _refresh();
                              },
                            ),
                            const SizedBox(width: 4),
                            ChoiceChip(
                              label: const Text('اتصال', style: TextStyle(fontSize: 9)),
                              selected: sim['subId'] == defaultVoiceSub,
                              visualDensity: VisualDensity.compact,
                              onSelected: (_) async {
                                await _bridge.switchSimVoice(sim['subId'] as int);
                                await _refresh();
                              },
                            ),
                          ],
                        ),
                      ),
                ],
              ),
            ),
          ),

          const SizedBox(height: 8),

          // Built-in Dialer, Contacts & Call Log (No "Open Phone" needed!)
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
                      const Text('اتصال مباشر من الشاشة الخارجية', style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                      TextButton(
                        style: TextButton.styleFrom(visualDensity: VisualDensity.compact, padding: EdgeInsets.zero),
                        onPressed: _toggleContacts,
                        child: Text(_showContacts ? 'إخفاء الأسماء' : 'الأسماء والسجل', style: const TextStyle(fontSize: 10)),
                      ),
                    ],
                  ),
                  Row(
                    children: [
                      Expanded(
                        child: TextField(
                          controller: _phoneCtrl,
                          keyboardType: TextInputType.phone,
                          style: const TextStyle(fontSize: 12),
                          decoration: const InputDecoration(
                            hintText: 'اكتب الرقم أو اسم...',
                            isDense: true,
                            contentPadding: EdgeInsets.symmetric(horizontal: 8, vertical: 8),
                          ),
                        ),
                      ),
                      const SizedBox(width: 4),
                      IconButton.filled(
                        tooltip: 'اتصال SIM 1',
                        onPressed: () => _bridge.dialNumber(_phoneCtrl.text, slot: 0),
                        icon: const Icon(Icons.call, size: 16),
                        visualDensity: VisualDensity.compact,
                      ),
                      if (sims.length > 1)
                        IconButton.filledTonal(
                          tooltip: 'اتصال SIM 2',
                          onPressed: () => _bridge.dialNumber(_phoneCtrl.text, slot: 1),
                          icon: const Text('2', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                          visualDensity: VisualDensity.compact,
                        ),
                      IconButton.filledTonal(
                        tooltip: 'مكبر الصوت',
                        onPressed: () async {
                          await _bridge.setSpeakerphone(!speakerOn);
                          await _refresh();
                        },
                        icon: Icon(speakerOn ? Icons.volume_up : Icons.hearing, size: 16),
                        visualDensity: VisualDensity.compact,
                      ),
                    ],
                  ),
                  if (_showContacts) ...[
                    const SizedBox(height: 6),
                    for (final c in _recentCalls.take(5))
                      ListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        leading: const Icon(Icons.history, size: 16, color: Colors.amberAccent),
                        title: Text(
                          (c['name'] as String).isNotEmpty ? c['name'] as String : c['number'] as String,
                          style: const TextStyle(fontSize: 11),
                        ),
                        subtitle: Text(c['number'] as String, style: const TextStyle(fontSize: 9, color: Colors.white54)),
                        trailing: IconButton(
                          icon: const Icon(Icons.call, size: 16, color: Colors.tealAccent),
                          onPressed: () => _bridge.dialNumber(c['number'] as String, slot: 0),
                        ),
                      ),
                    for (final c in _contacts.take(15))
                      ListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        leading: const Icon(Icons.person, size: 16, color: Colors.tealAccent),
                        title: Text(c['name'] ?? '', style: const TextStyle(fontSize: 11)),
                        subtitle: Text(c['number'] ?? '', style: const TextStyle(fontSize: 9, color: Colors.white54)),
                        trailing: IconButton(
                          icon: const Icon(Icons.call, size: 16, color: Colors.tealAccent),
                          onPressed: () => _bridge.dialNumber(c['number'] ?? '', slot: 0),
                        ),
                      ),
                  ],
                ],
              ),
            ),
          ),

          const SizedBox(height: 8),

          // Browser & Apps Shortcuts (with Good Lock tip)
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: [
              ActionChip(
                avatar: const Icon(Icons.language, size: 15),
                label: const Text('متصفح داخل الغلاف', style: TextStyle(fontSize: 11)),
                onPressed: () {
                  Navigator.of(context).push(
                    MaterialPageRoute(
                      builder: (_) => const CoverBrowserScreen(initialUrl: 'https://www.google.com'),
                    ),
                  );
                },
              ),
              ActionChip(
                avatar: const Icon(Icons.cleaning_services_outlined, size: 15, color: Colors.tealAccent),
                label: const Text('تنظيف الكاش والمساحة', style: TextStyle(fontSize: 11)),
                onPressed: () async {
                  final freed = await _bridge.clearAppCache();
                  final st = await _bridge.getStorageStats();
                  final freeGb = ((st['freeGb'] as num?) ?? 0).toStringAsFixed(1);
                  _notify('تم تحرير ${freed.toStringAsFixed(1)} MB • المتاح الآن $freeGb GB');
                },
              ),
              ActionChip(
                avatar: const Icon(Icons.cleaning_services, size: 15, color: Colors.redAccent),
                label: Text(_showRunningApps ? 'إخفاء الشغالة' : 'البرامج الشغالة (قفل إجباري)', style: const TextStyle(fontSize: 11)),
                onPressed: _toggleRunningApps,
              ),
              ActionChip(
                avatar: const Icon(Icons.apps, size: 15),
                label: Text(_showApps ? 'إخفاء التطبيقات' : 'التطبيقات المفعّلة للغلاف', style: const TextStyle(fontSize: 11)),
                onPressed: _toggleAppsDrawer,
              ),
              ActionChip(
                avatar: const Icon(Icons.chat, size: 15),
                label: const Text('واتساب', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.launchApp('com.whatsapp'),
              ),
              ActionChip(
                avatar: const Icon(Icons.settings, size: 15),
                label: const Text('الإعدادات', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.openSettings('android.settings.SETTINGS'),
              ),
            ],
          ),

          if (_showRunningApps) ...[
            const SizedBox(height: 8),
            Card(
              margin: EdgeInsets.zero,
              child: Column(
                children: [
                  const Padding(
                    padding: EdgeInsets.all(8),
                    child: Text(
                      'البرامج الشغالة / المثبتة — اضغط "قفل إجباري" لإغلاقها فوراً (بقوة كاملة مع Shizuku)',
                      style: TextStyle(fontSize: 10, color: Colors.amberAccent),
                    ),
                  ),
                  for (final app in _runningApps)
                    ListTile(
                      dense: true,
                      leading: const Icon(Icons.memory, size: 18, color: Colors.redAccent),
                      title: Text(app['label'] ?? '', style: const TextStyle(fontSize: 11)),
                      subtitle: Text(app['package'] ?? '', style: const TextStyle(fontSize: 9, color: Colors.white54)),
                      trailing: FilledButton.tonal(
                        style: FilledButton.styleFrom(
                          backgroundColor: Colors.red.withValues(alpha: 0.25),
                          visualDensity: VisualDensity.compact,
                        ),
                        onPressed: () async {
                          final res = await _bridge.forceStopApp(app['package'] ?? '');
                          _notify('${app['label']}: $res');
                          if (res == 'OK_FORCE_STOPPED' || res == 'KILLED_BG') {
                            setState(() => _runningApps.remove(app));
                          }
                        },
                        child: const Text('قفل إجباري', style: TextStyle(fontSize: 9, color: Colors.redAccent)),
                      ),
                    ),
                ],
              ),
            ),
          ],

          if (_showApps) ...[
            const SizedBox(height: 8),
            Card(
              margin: EdgeInsets.zero,
              child: Column(
                children: [
                  const Padding(
                    padding: EdgeInsets.all(8),
                    child: Text(
                      'ملاحظة: التطبيقات الخارجية (زي واتساب) لازم تكون مضافة في Good Lock ← MultiStar ← Launcher Widget عشان ما يطلبش فتح الشاشة الداخلية.',
                      style: TextStyle(fontSize: 10, color: Colors.amberAccent),
                    ),
                  ),
                  for (final app in _apps)
                    ListTile(
                      dense: true,
                      leading: const Icon(Icons.android, size: 18, color: Colors.tealAccent),
                      title: Text(app['label'] ?? '', style: const TextStyle(fontSize: 11)),
                      subtitle: Text(app['package'] ?? '', style: const TextStyle(fontSize: 9, color: Colors.white54)),
                      onTap: () => _bridge.launchApp(app['package'] ?? ''),
                    ),
                ],
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _tile(IconData icon, String label, bool active, VoidCallback onTap) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(12),
      child: Container(
        decoration: BoxDecoration(
          color: active ? Colors.tealAccent.withValues(alpha: 0.22) : Colors.white10,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: active ? Colors.tealAccent : Colors.white24),
        ),
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(icon, size: 19, color: active ? Colors.tealAccent : Colors.white70),
            const SizedBox(height: 3),
            Text(
              label,
              style: TextStyle(
                fontSize: 9,
                fontWeight: active ? FontWeight.bold : FontWeight.normal,
                color: active ? Colors.white : Colors.white70,
              ),
              overflow: TextOverflow.ellipsis,
            ),
          ],
        ),
      ),
    );
  }
}
