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
    super.dispose();
  }

  Future<void> _refresh() async {
    final st = await _bridge.getSystemStatus();
    if (mounted) {
      setState(() => _status = st);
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
    if (res == 'OPENED_PANEL') _notify('تم فتح لوحة الإنترنت');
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

  @override
  Widget build(BuildContext context) {
    final wifi = _status['wifiEnabled'] == true;
    final bt = _status['bluetoothEnabled'] == true;
    final data = _status['mobileDataEnabled'] == true;
    final ringer = (_status['ringerMode'] as String?) ?? 'normal';
    final dnd = _status['dndActive'] == true;
    final torch = _status['torchEnabled'] == true;
    final battery = (_status['batteryLevel'] as int?) ?? 0;
    final charging = _status['isCharging'] == true;
    final tempC = ((_status['batteryTempC'] as num?) ?? 0.0).toDouble();
    final brightness = ((_status['brightness'] as num?) ?? 0.5).toDouble().clamp(0.05, 1.0);
    final volume = ((_status['mediaVolume'] as num?) ?? 0.5).toDouble().clamp(0.0, 1.0);
    final shizukuRunning = _status['shizukuRunning'] == true;
    final shizukuGranted = _status['shizukuGranted'] == true;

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
          // Top Status Row
          Row(
            children: [
              Chip(
                avatar: Icon(
                  charging ? Icons.battery_charging_full : Icons.battery_std,
                  size: 16,
                  color: battery < 20 ? Colors.redAccent : Colors.tealAccent,
                ),
                label: Text('$battery% • ${tempC.toStringAsFixed(0)}°C', style: const TextStyle(fontSize: 10)),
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
                      color: shizukuGranted
                          ? Colors.teal.withValues(alpha: 0.25)
                          : Colors.orange.withValues(alpha: 0.2),
                      borderRadius: BorderRadius.circular(12),
                      border: Border.all(
                        color: shizukuGranted ? Colors.tealAccent : Colors.orangeAccent,
                      ),
                    ),
                    child: Text(
                      shizukuGranted
                          ? 'Shizuku: مفعّل (تحكم مباشر)'
                          : (shizukuRunning ? 'اضغط لتفعيل صلاحية Shizuku' : 'تحكم عادي (بدون Shizuku)'),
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
              child: Text(
                _message!,
                style: const TextStyle(fontSize: 11, color: Colors.amberAccent),
                textAlign: TextAlign.center,
              ),
            ),

          const SizedBox(height: 8),

          // Quick Tiles Grid (3 columns)
          GridView.count(
            crossAxisCount: 3,
            shrinkWrap: true,
            physics: const NeverScrollableScrollPhysics(),
            mainAxisSpacing: 6,
            crossAxisSpacing: 6,
            childAspectRatio: 1.25,
            children: [
              _tile(Icons.wifi, 'Wi-Fi', wifi, _toggleWifi),
              _tile(Icons.bluetooth, 'بلوتوث', bt, _toggleBluetooth),
              _tile(Icons.cell_tower, 'بيانات', data, _toggleData),
              _tile(ringerIcon, ringerLabel, ringer != 'normal', _cycleRinger),
              _tile(Icons.do_not_disturb_on, 'عدم إزعاج', dnd, _toggleDnd),
              _tile(Icons.flashlight_on, 'الكشاف', torch, _toggleTorch),
            ],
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

          // Quick Shortcuts Row
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: [
              ActionChip(
                avatar: const Icon(Icons.camera_alt, size: 15),
                label: const Text('كاميرا سامسونج', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.launchApp('com.sec.android.app.camera'),
              ),
              ActionChip(
                avatar: const Icon(Icons.phone, size: 15),
                label: const Text('الهاتف', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.launchApp('com.samsung.android.dialer'),
              ),
              ActionChip(
                avatar: const Icon(Icons.settings, size: 15),
                label: const Text('الإعدادات', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.openSettings('android.settings.SETTINGS'),
              ),
              ActionChip(
                avatar: const Icon(Icons.photo_library, size: 15),
                label: const Text('الاستوديو', style: TextStyle(fontSize: 11)),
                onPressed: () => _bridge.launchApp('com.sec.android.gallery3d'),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _tile(IconData icon, String label, bool active, VoidCallback onTap) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(14),
      child: Container(
        decoration: BoxDecoration(
          color: active ? Colors.tealAccent.withValues(alpha: 0.22) : Colors.white10,
          borderRadius: BorderRadius.circular(14),
          border: Border.all(
            color: active ? Colors.tealAccent : Colors.white24,
          ),
        ),
        child: Column(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            Icon(icon, size: 22, color: active ? Colors.tealAccent : Colors.white70),
            const SizedBox(height: 4),
            Text(
              label,
              style: TextStyle(
                fontSize: 11,
                fontWeight: active ? FontWeight.bold : FontWeight.normal,
                color: active ? Colors.white : Colors.white70,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
