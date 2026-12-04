import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';

/// "حماية البطارية والجهاز": every setting that keeps the phone cool and the battery
/// healthy while it works as a 24/7 camera, plus one button that applies the safest set.
class ProtectionScreen extends StatefulWidget {
  const ProtectionScreen({super.key});

  @override
  State<ProtectionScreen> createState() => _ProtectionScreenState();
}

class _ProtectionScreenState extends State<ProtectionScreen> {
  final _bridge = HubBridge.instance;

  int _autoDimMin = 2;
  bool _screenOff = true;
  bool _thermalGuard = true;
  int _thermalLimit = 43;
  bool _lowBattStop = true;
  int _lowBattPct = 15;
  String _quality = 'HD';
  int _fps = 15;

  int _battLevel = 0;
  bool _charging = false;
  double _tempC = 0;
  bool _batteryIgnored = false;
  bool _loaded = false;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final st = await _bridge.getCctvState();
    final sys = await _bridge.getSystemStatus();
    final perms = await _bridge.getAutomationPermissions();
    if (!mounted) return;
    final cfg = Map<String, dynamic>.from((st['config'] as Map?) ?? {});
    setState(() {
      _autoDimMin = (cfg['autoDimMin'] as int?) ?? 2;
      _screenOff = cfg['screenOffAfterDim'] != false;
      _thermalGuard = cfg['thermalGuard'] != false;
      _thermalLimit = (cfg['thermalLimit'] as int?) ?? 43;
      _lowBattStop = cfg['lowBatteryStop'] != false;
      _lowBattPct = (cfg['lowBatteryPct'] as int?) ?? 15;
      _quality = (cfg['quality'] as String?) ?? 'HD';
      _fps = (cfg['fps'] as int?) ?? 15;
      _battLevel = (sys['batteryLevel'] as int?) ?? 0;
      _charging = sys['isCharging'] == true;
      _tempC = ((sys['batteryTempC'] as num?) ?? 0).toDouble();
      _batteryIgnored = perms['batteryIgnored'] == true;
      _loaded = true;
    });
  }

  Future<void> _save(Map<String, dynamic> change) async {
    await _bridge.saveCctvConfig(change);
  }

  Future<void> _applyMax() async {
    setState(() {
      _autoDimMin = 2;
      _screenOff = true;
      _thermalGuard = true;
      _thermalLimit = 42;
      _lowBattStop = true;
      _lowBattPct = 15;
      _quality = 'HD';
      _fps = 15;
    });
    await _save({
      'autoDimMin': 2,
      'screenOffAfterDim': true,
      'thermalGuard': true,
      'thermalLimit': 42,
      'lowBatteryStop': true,
      'lowBatteryPct': 15,
      'quality': 'HD',
      'fps': 15,
    });
    if (!mounted) return;
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(const SnackBar(content: Text('اتفعّلت أقصى حماية ✓', style: TextStyle(fontSize: 12))));
  }

  Widget _section(String title, IconData icon, List<Widget> children) {
    return Card(
      margin: const EdgeInsets.only(bottom: 8),
      child: Padding(
        padding: const EdgeInsets.all(10),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(icon, size: 18, color: Colors.tealAccent),
                const SizedBox(width: 6),
                Text(title, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold)),
              ],
            ),
            const SizedBox(height: 4),
            ...children,
          ],
        ),
      ),
    );
  }

  Widget _choices<T>(T value, List<(T, String)> options, ValueChanged<T> onChanged) {
    return Wrap(
      spacing: 6,
      children: [
        for (final o in options)
          ChoiceChip(
            label: Text(o.$2, style: const TextStyle(fontSize: 10)),
            selected: value == o.$1,
            onSelected: (_) => onChanged(o.$1),
          ),
      ],
    );
  }

  Widget _tip(String text) => Padding(
    padding: const EdgeInsets.only(top: 4),
    child: Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        const Text('•  ', style: TextStyle(fontSize: 11, color: Colors.tealAccent)),
        Expanded(
          child: Text(text, style: const TextStyle(fontSize: 11, color: Colors.white70)),
        ),
      ],
    ),
  );

  @override
  Widget build(BuildContext context) {
    final hot = _tempC >= 40;
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(title: const Text('حماية البطارية والجهاز', style: TextStyle(fontSize: 15)), toolbarHeight: 44),
        body: !_loaded
            ? const Center(child: CircularProgressIndicator())
            : ListView(
                padding: const EdgeInsets.all(8),
                children: [
                  // Live status
                  Container(
                    padding: const EdgeInsets.all(10),
                    margin: const EdgeInsets.only(bottom: 8),
                    decoration: BoxDecoration(
                      color: (hot ? Colors.red : Colors.teal).withValues(alpha: 0.18),
                      borderRadius: BorderRadius.circular(12),
                      border: Border.all(color: hot ? Colors.redAccent : Colors.tealAccent),
                    ),
                    child: Row(
                      mainAxisAlignment: MainAxisAlignment.spaceAround,
                      children: [
                        Text('🔋 $_battLevel%${_charging ? ' ⚡' : ''}', style: const TextStyle(fontSize: 13)),
                        Text(
                          '🌡️ ${_tempC.toStringAsFixed(1)}°C',
                          style: TextStyle(fontSize: 13, color: hot ? Colors.redAccent : null),
                        ),
                        IconButton(icon: const Icon(Icons.refresh, size: 18), onPressed: _load),
                      ],
                    ),
                  ),
                  FilledButton.icon(
                    onPressed: _applyMax,
                    icon: const Icon(Icons.shield),
                    label: const Text('فعّل أقصى حماية بضغطة'),
                  ),
                  const Padding(
                    padding: EdgeInsets.fromLTRB(4, 4, 4, 10),
                    child: Text(
                      'تعتيم بعد دقيقتين وبعدها تطفي الشاشة، والمراقبة 720p و15 FPS، وتبريد عند 42°C، '
                      'ووقف مؤقت لو البطارية أقل من 15% ومش على الشاحن.',
                      style: TextStyle(fontSize: 10, color: Colors.white60),
                    ),
                  ),
                  _section('الشاشة', Icons.brightness_low, [
                    const Text('تعتيم تلقائي لو محدش لمس الشاشة:', style: TextStyle(fontSize: 11)),
                    const SizedBox(height: 4),
                    _choices<int>(_autoDimMin, const [(1, 'دقيقة'), (2, 'دقيقتين'), (5, '5 دقايق'), (0, 'مقفول')], (v) {
                      setState(() => _autoDimMin = v);
                      _save({'autoDimMin': v});
                    }),
                    SwitchListTile(
                      dense: true,
                      contentPadding: EdgeInsets.zero,
                      title: const Text('بعد التعتيم اطفي الشاشة خالص', style: TextStyle(fontSize: 11)),
                      subtitle: const Text(
                        'التسجيل بيكمّل في الخلفية عادي — أكبر توفير وأقل سخونية',
                        style: TextStyle(fontSize: 9),
                      ),
                      value: _screenOff,
                      onChanged: (v) {
                        setState(() => _screenOff = v);
                        _save({'screenOffAfterDim': v});
                      },
                    ),
                    const Text('أي لمسة بترجّع الشاشة.', style: TextStyle(fontSize: 9, color: Colors.white54)),
                  ]),
                  _section('الحرارة', Icons.thermostat, [
                    SwitchListTile(
                      dense: true,
                      contentPadding: EdgeInsets.zero,
                      title: const Text('تبريد تلقائي (وقفة مؤقتة وبيرجع لوحده)', style: TextStyle(fontSize: 11)),
                      value: _thermalGuard,
                      onChanged: (v) {
                        setState(() => _thermalGuard = v);
                        _save({'thermalGuard': v});
                      },
                    ),
                    if (_thermalGuard) ...[
                      const Text('يوقف عند:', style: TextStyle(fontSize: 11)),
                      _choices<int>(
                        _thermalLimit,
                        const [(40, '40°C أمان أكتر'), (42, '42°C'), (43, '43°C'), (45, '45°C')],
                        (v) {
                          setState(() => _thermalLimit = v);
                          _save({'thermalLimit': v});
                        },
                      ),
                      Text(
                        'ويرجع يسجل لما توصل ${(_thermalLimit - 3.5).toStringAsFixed(1)}°C.',
                        style: const TextStyle(fontSize: 9, color: Colors.white54),
                      ),
                    ],
                  ]),
                  _section('البطارية', Icons.battery_charging_full, [
                    SwitchListTile(
                      dense: true,
                      contentPadding: EdgeInsets.zero,
                      title: const Text('وقفة مؤقتة لو البطارية قليلة ومش على الشاحن', style: TextStyle(fontSize: 11)),
                      subtitle: const Text(
                        'بيبعتلك على تليجرام، ويكمّل لوحده أول ما توصّل الشاحن',
                        style: TextStyle(fontSize: 9),
                      ),
                      value: _lowBattStop,
                      onChanged: (v) {
                        setState(() => _lowBattStop = v);
                        _save({'lowBatteryStop': v});
                      },
                    ),
                    if (_lowBattStop)
                      _choices<int>(_lowBattPct, const [(10, '10%'), (15, '15%'), (20, '20%'), (30, '30%')], (v) {
                        setState(() => _lowBattPct = v);
                        _save({'lowBatteryPct': v});
                      }),
                    const SizedBox(height: 6),
                    Wrap(
                      spacing: 6,
                      runSpacing: 6,
                      children: [
                        ActionChip(
                          avatar: const Icon(Icons.battery_saver, size: 14),
                          label: const Text('حماية الشحن 85% (سامسونج)', style: TextStyle(fontSize: 10)),
                          onPressed: () => _bridge.openAutoStartSettings(),
                        ),
                        ActionChip(
                          avatar: Icon(
                            _batteryIgnored ? Icons.check_circle : Icons.warning_amber,
                            size: 14,
                            color: _batteryIgnored ? Colors.tealAccent : Colors.amber,
                          ),
                          label: const Text('ما تقفلش التطبيق في الخلفية', style: TextStyle(fontSize: 10)),
                          onPressed: () async {
                            await _bridge.requestIgnoreBattery();
                            await Future.delayed(const Duration(seconds: 1));
                            await _load();
                          },
                        ),
                      ],
                    ),
                    const Text(
                      'لو الموبايل على الشاحن 24 ساعة: فعّل من إعدادات البطارية "حماية البطارية" (يوقف الشحن عند 85%) — ده بيطوّل عمر البطارية جداً.',
                      style: TextStyle(fontSize: 9, color: Colors.white54),
                    ),
                  ]),
                  _section('التسجيل الموفّر', Icons.videocam, [
                    Text('المراقبة دلوقتي: $_quality • $_fps FPS', style: const TextStyle(fontSize: 11)),
                    _choices<String>(
                      '$_quality/$_fps',
                      const [
                        ('HD/15', '720p 15 (موصى بيه)'),
                        ('SD/15', '480p 15 (أوفر)'),
                        ('FHD/15', '1080p 15'),
                        ('HD/30', '720p 30'),
                      ],
                      (v) {
                        final parts = v.split('/');
                        setState(() {
                          _quality = parts[0];
                          _fps = int.parse(parts[1]);
                        });
                        _save({'quality': _quality, 'fps': _fps});
                      },
                    ),
                    const Text('بيتطبق من المقطع الجاي.', style: TextStyle(fontSize: 9, color: Colors.white54)),
                  ]),
                  _section('نصايح للتركيب (فرق 5–8 درجات)', Icons.tips_and_updates, [
                    _tip('شيل الجراب أثناء المراقبة، وحط الموبايل على حامل مهوّى مش على قماش أو مخدة.'),
                    _tip('بعيد عن الشمس المباشرة والشبابيك اللي عليها شمس.'),
                    _tip('استخدم شاحن عادي مش "سريع جداً" لو هيفضل موصّل طول اليوم.'),
                    _tip('مروحة USB صغيرة جنب الموبايل في الصيف بتفرق جداً.'),
                    _tip('اقفل الـ GPS والبلوتوث لو مش محتاجهم.'),
                    _tip('خلّي التسجيل 720p و15 FPS، والرفع على الدرايف على الواي فاي ووقت الشحن.'),
                  ]),
                ],
              ),
      ),
    );
  }
}
