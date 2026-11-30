import 'dart:async';
import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';

class ControlsTab extends StatefulWidget {
  const ControlsTab({super.key});

  @override
  State<ControlsTab> createState() => _ControlsTabState();
}

class _ControlsTabState extends State<ControlsTab> {
  final _bridge = HubBridge.instance;
  Map<String, dynamic> _status = {};
  Map<String, dynamic> _simInfo = {};
  List<Map<String, String>> _apps = [];
  bool _showApps = false;
  final _phoneCtrl = TextEditingController();
  Timer? _pollTimer;
  String? _message;

  @override
  void initState() {
    super.initState();
    _refresh();
    _pollTimer = Timer.periodic(const Duration(seconds: 3), (_) => _refresh());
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
    if (mounted) {
      setState(() {
        _status = st;
        _simInfo = sim;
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
    if (res == 'OK_SHIZUKU') {
      _notify('تم تشغيل شير الواي فاي (Hotspot)');
    } else {
      _notify('تم فتح إعدادات نقطة الاتصال');
    }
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
    if (res == 'NEED_DND_PERMISSION') {
      _notify('اسمح بصلاحية عدم الإزعاج للوضع الصامت');
    }
    await _refresh();
  }

  Future<void> _toggleDnd() async {
    final cur = _status['dndActive'] == true;
    final res = await _bridge.setDnd(!cur);
    if (res == 'NEED_DND_PERMISSION') {
      _notify('اسمح بصلاحية عدم الإزعاج أولاً');
    }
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
    final volume = ((_status['mediaVolume'] as num?) ?? 0.5).toDouble().clamp(0.0, 1.0);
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

          // Quick Tiles Grid (4 columns x 2 rows)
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

          // Dual SIM Switcher (SIM 1 / SIM 2 for Calls & Data)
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

          // Quick Cover-Screen Dialer & WhatsApp / SMS
          Card(
            margin: EdgeInsets.zero,
            child: Padding(
              padding: const EdgeInsets.all(8),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text('اتصال سريع ورسائل من الشاشة الخارجية', style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                  const SizedBox(height: 6),
                  Row(
                    children: [
                      Expanded(
                        child: TextField(
                          controller: _phoneCtrl,
                          keyboardType: TextInputType.phone,
                          style: const TextStyle(fontSize: 12),
                          decoration: const InputDecoration(
                            hintText: 'اكتب الرقم...',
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
                      IconButton.filledTonal(
                        tooltip: 'واتساب',
                        onPressed: () {
                          final num = _phoneCtrl.text.replaceAll(RegExp(r'[^0-9+]'), '');
                          if (num.isNotEmpty) _bridge.openUrl('https://wa.me/$num');
                        },
                        icon: const Icon(Icons.chat, size: 16),
                        visualDensity: VisualDensity.compact,
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ),

          const SizedBox(height: 8),

          // Brightness & Media Volume Sliders
          Card(
            margin: EdgeInsets.zero,
            child: Padding(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              child: Column(
                children: [
                  Row(
                    children: [
                      const Icon(Icons.brightness_6, size: 16),
                      Expanded(
                        child: Slider(
                          value: brightness,
                          min: 0.05,
                          max: 1.0,
                          onChanged: (v) async {
                            setState(() => _status['brightness'] = v);
                            final res = await _bridge.setBrightness(v);
                            if (res == 'NEED_WRITE_SETTINGS') {
                              _notify('اسمح بتعديل إعدادات النظام للسطوع');
                            }
                          },
                        ),
                      ),
                    ],
                  ),
                  Row(
                    children: [
                      const Icon(Icons.music_note, size: 16),
                      Expanded(
                        child: Slider(
                          value: volume,
                          min: 0.0,
                          max: 1.0,
                          onChanged: (v) async {
                            setState(() => _status['mediaVolume'] = v);
                            await _bridge.setMediaVolume(v);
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

          // Quick App Shortcuts + Full Installed Apps Drawer
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: [
              ActionChip(
                avatar: const Icon(Icons.apps, size: 15),
                label: Text(_showApps ? 'إخفاء التطبيقات' : 'كل تطبيقات التليفون', style: const TextStyle(fontSize: 11)),
                onPressed: _toggleAppsDrawer,
              ),
              ActionChip(
                avatar: const Icon(Icons.chat, size: 15),
                label: const Text('واتساب', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.launchApp('com.whatsapp'),
              ),
              ActionChip(
                avatar: const Icon(Icons.phone, size: 15),
                label: const Text('الهاتف', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.launchApp('com.samsung.android.dialer'),
              ),
              ActionChip(
                avatar: const Icon(Icons.sms, size: 15),
                label: const Text('الرسائل', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.launchApp('com.samsung.android.messaging'),
              ),
              ActionChip(
                avatar: const Icon(Icons.settings, size: 15),
                label: const Text('الإعدادات', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.openSettings('android.settings.SETTINGS'),
              ),
            ],
          ),

          if (_showApps) ...[
            const SizedBox(height: 8),
            Card(
              margin: EdgeInsets.zero,
              child: Column(
                children: [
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
