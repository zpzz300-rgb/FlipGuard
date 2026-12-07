import 'dart:typed_data';

import 'package:flutter/material.dart';
import '../theme.dart';
import '../services/hub_bridge.dart';
import 'zones_screen.dart';

/// Album + live control panel for face monitoring ("المراقب بالوشوش ولقطات الوجوه").
class FacesScreen extends StatefulWidget {
  const FacesScreen({super.key});

  @override
  State<FacesScreen> createState() => _FacesScreenState();
}

class _FacesScreenState extends State<FacesScreen> {
  final bridge = HubBridge.instance;
  List<Map<String, dynamic>> faces = [];
  bool loading = true;
  bool capturing = false;
  final Map<String, Future<Uint8List?>> _bytes = {};

  // Live control switches
  bool _faceShots = true;
  bool _personOnly = true;
  bool _faceToTg = true;
  bool _serviceRunning = false;
  String _zones = '';

  // Filters
  String _dayFilter = 'all'; // all | today | yesterday | week
  String _timeFilter = 'all'; // all | morning | afternoon | evening | night
  bool _newestFirst = true;

  // Multi-select batch deletion
  bool _selectMode = false;
  final Set<String> _selectedUris = {};

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() => loading = true);
    try {
      final st = await bridge.getCctvState();
      final cfg = Map<String, dynamic>.from((st['config'] as Map?) ?? {});
      _serviceRunning = st['running'] == true;
      _faceShots = cfg['faceShots'] != false;
      _personOnly = cfg['personOnly'] != false;
      _faceToTg = cfg['faceToTelegram'] != false;
      _zones = (cfg['zones'] as String?) ?? '';
      faces = await bridge.facesList();
    } catch (_) {
      faces = [];
    }
    if (mounted) setState(() => loading = false);
  }

  Future<void> _saveToggle(String key, bool val) async {
    await bridge.saveCctvConfig({key: val});
  }

  Future<void> _captureNow() async {
    if (capturing) return;
    setState(() => capturing = true);
    final res = await bridge.captureFaceNow();
    if (!mounted) return;
    setState(() => capturing = false);
    if (res == 1) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('✓ تم التقاط وحفظ لقطة الوش!')));
      await _load();
    } else if (res == 0) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('مفيش وش واضح قدام الكاميرا دلوقتي')));
    } else {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('شغّل المراقبة الخلفية الأول عشان تاخد لقطة فورية')));
    }
  }

  Future<Uint8List?> _img(String uri) => _bytes.putIfAbsent(uri, () => bridge.getMediaBytes(uri));

  static String _two(int n) => n.toString().padLeft(2, '0');

  String _day(DateTime d) {
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final that = DateTime(d.year, d.month, d.day);
    final diff = today.difference(that).inDays;
    if (diff == 0) return 'النهارده';
    if (diff == 1) return 'امبارح';
    return '${d.year}-${_two(d.month)}-${_two(d.day)}';
  }

  List<Map<String, dynamic>> _filtered() {
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final list = faces.where((f) {
      final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
      final that = DateTime(d.year, d.month, d.day);
      final diffDays = today.difference(that).inDays;
      if (_dayFilter == 'today' && diffDays != 0) return false;
      if (_dayFilter == 'yesterday' && diffDays != 1) return false;
      if (_dayFilter == 'week' && (diffDays < 0 || diffDays > 6)) return false;

      final h = d.hour;
      if (_timeFilter == 'morning' && (h < 6 || h >= 12)) return false;
      if (_timeFilter == 'afternoon' && (h < 12 || h >= 18)) return false;
      if (_timeFilter == 'evening' && (h < 18 || h >= 24)) return false;
      if (_timeFilter == 'night' && (h < 0 || h >= 6)) return false;
      return true;
    }).toList();
    if (!_newestFirst) {
      return list.reversed.toList();
    }
    return list;
  }

  Future<void> _deleteSelected() async {
    if (_selectedUris.isEmpty) return;
    final count = _selectedUris.length;
    final okConfirm = await showDialog<bool>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('مسح اللقطات المحددة'),
        content: Text('هل تريد مسح $count لقطة وش؟'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('إلغاء')),
          FilledButton(onPressed: () => Navigator.pop(c, true), child: const Text('مسح')),
        ],
      ),
    );
    if (okConfirm != true) return;
    for (final uri in _selectedUris.toList()) {
      await bridge.deleteMedia(uri);
      faces.removeWhere((e) => e['uri'] == uri);
    }
    if (mounted) {
      setState(() {
        _selectedUris.clear();
        _selectMode = false;
      });
    }
  }

  Future<void> _open(Map<String, dynamic> f) async {
    final uri = f['uri'] as String;
    if (_selectMode) {
      setState(() {
        if (!_selectedUris.remove(uri)) _selectedUris.add(uri);
      });
      return;
    }
    final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
    final del = await showDialog<bool>(
      context: context,
      builder: (c) => Dialog(
        child: Directionality(
          textDirection: TextDirection.rtl,
          child: Padding(
            padding: const EdgeInsets.all(12),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                FutureBuilder<Uint8List?>(
                  future: _img(uri),
                  builder: (_, s) => s.data == null
                      ? const SizedBox(height: 200, child: Center(child: CircularProgressIndicator()))
                      : ClipRRect(borderRadius: BorderRadius.circular(10), child: Image.memory(s.data!)),
                ),
                const SizedBox(height: 8),
                Text('${_day(d)} • ${_two(d.hour)}:${_two(d.minute)}', style: const TextStyle(fontSize: 16)),
                const SizedBox(height: 8),
                Row(
                  children: [
                    Expanded(
                      child: OutlinedButton.icon(
                        icon: const Icon(Icons.delete_outline),
                        label: const Text('امسحها'),
                        onPressed: () => Navigator.pop(c, true),
                      ),
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: FilledButton(onPressed: () => Navigator.pop(c, false), child: const Text('تمام')),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
    if (del == true) {
      final ok = await bridge.deleteMedia(uri);
      if (ok && mounted) {
        setState(() => faces.removeWhere((e) => e['uri'] == uri));
      } else if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('ما اتمسحتش')));
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final filtered = _filtered();
    final groups = <String, List<Map<String, dynamic>>>{};
    for (final f in filtered) {
      final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
      groups.putIfAbsent(_day(d), () => []).add(f);
    }

    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(
          title: Text(_selectMode ? 'محدد: ${_selectedUris.length}' : 'المراقب بالوشوش ولقطاتها', style: const TextStyle(fontSize: 16)),
          actions: [
            if (_selectMode && _selectedUris.isNotEmpty)
              IconButton(icon: const Icon(Icons.delete, color: Fg.danger), onPressed: _deleteSelected),
            IconButton(
              icon: Icon(_selectMode ? Icons.close : Icons.checklist),
              tooltip: _selectMode ? 'إلغاء التحديد' : 'تحديد وحذف',
              onPressed: () => setState(() {
                _selectMode = !_selectMode;
                if (!_selectMode) _selectedUris.clear();
              }),
            ),
            IconButton(
              icon: Icon(_newestFirst ? Icons.arrow_downward : Icons.arrow_upward),
              tooltip: _newestFirst ? 'الأحدث أولاً' : 'الأقدم أولاً',
              onPressed: () => setState(() => _newestFirst = !_newestFirst),
            ),
            IconButton(icon: const Icon(Icons.refresh), onPressed: _load),
          ],
        ),
        body: Column(
          children: [
            // 1. Live Face Monitor Controls
            Container(
              margin: const EdgeInsets.fromLTRB(10, 8, 10, 4),
              padding: const EdgeInsets.all(10),
              decoration: BoxDecoration(
                color: Fg.tint,
                borderRadius: BorderRadius.circular(14),
                border: Border.all(color: Fg.line),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Expanded(
                        child: SwitchListTile(
                          dense: true,
                          contentPadding: EdgeInsets.zero,
                          title: const Text('أخذ لقطات الوشوش تلقائياً', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
                          value: _faceShots,
                          onChanged: (v) {
                            setState(() => _faceShots = v);
                            _saveToggle('faceShots', v);
                          },
                        ),
                      ),
                    ],
                  ),
                  Row(
                    children: [
                      Expanded(
                        child: FilterChip(
                          label: const Text('أشخاص فقط', style: TextStyle(fontSize: 11)),
                          selected: _personOnly,
                          onSelected: (v) {
                            setState(() => _personOnly = v);
                            _saveToggle('personOnly', v);
                          },
                        ),
                      ),
                      const SizedBox(width: 6),
                      Expanded(
                        child: FilterChip(
                          label: const Text('إرسال لتليجرام', style: TextStyle(fontSize: 11)),
                          selected: _faceToTg,
                          onSelected: (v) {
                            setState(() => _faceToTg = v);
                            _saveToggle('faceToTelegram', v);
                          },
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  Row(
                    children: [
                      Expanded(
                        child: FilledButton.icon(
                          onPressed: _serviceRunning && !capturing ? _captureNow : null,
                          icon: capturing
                              ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                              : const Icon(Icons.camera_alt, size: 16),
                          label: Text(_serviceRunning ? 'التقاط وش الآن' : 'شغّل المراقبة أولاً', style: const TextStyle(fontSize: 11)),
                        ),
                      ),
                      const SizedBox(width: 6),
                      OutlinedButton.icon(
                        icon: const Icon(Icons.gesture, size: 16),
                        label: const Text('المناطق', style: TextStyle(fontSize: 11)),
                        onPressed: () async {
                          final res = await Navigator.of(context).push<String>(
                            MaterialPageRoute(
                              builder: (_) => Theme(data: Fg.videoTheme(), child: ZonesScreen(initial: _zones)),
                            ),
                          );
                          if (res != null) {
                            setState(() => _zones = res);
                            await bridge.saveCctvConfig({'zones': res});
                          }
                        },
                      ),
                    ],
                  ),
                ],
              ),
            ),

            // 2. Day + Time Filters
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              child: Row(
                children: [
                  for (final d in const [('all', 'كل الأيام'), ('today', 'النهارده'), ('yesterday', 'امبارح'), ('week', 'آخر 7 أيام')])
                    Padding(
                      padding: const EdgeInsetsDirectional.only(end: 6),
                      child: ChoiceChip(
                        label: Text(d.$2, style: const TextStyle(fontSize: 11)),
                        selected: _dayFilter == d.$1,
                        onSelected: (_) => setState(() => _dayFilter = d.$1),
                      ),
                    ),
                ],
              ),
            ),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.fromLTRB(10, 0, 10, 4),
              child: Row(
                children: [
                  for (final t in const [
                    ('all', 'كل الأوقات'),
                    ('morning', 'صباحاً 6–12'),
                    ('afternoon', 'ظهراً 12–6'),
                    ('evening', 'مساءً 6–12'),
                    ('night', 'ليلاً 12–6')
                  ])
                    Padding(
                      padding: const EdgeInsetsDirectional.only(end: 6),
                      child: ChoiceChip(
                        label: Text(t.$2, style: const TextStyle(fontSize: 10)),
                        selected: _timeFilter == t.$1,
                        onSelected: (_) => setState(() => _timeFilter = t.$1),
                      ),
                    ),
                ],
              ),
            ),

            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 12),
              child: Align(
                alignment: Alignment.centerRight,
                child: Text('عرض ${filtered.length} من ${faces.length} لقطة', style: const TextStyle(fontSize: 11, color: Fg.soft)),
              ),
            ),

            // 3. Faces Grid
            Expanded(
              child: loading
                  ? const Center(child: CircularProgressIndicator())
                  : filtered.isEmpty
                      ? const Center(
                          child: Padding(
                            padding: EdgeInsets.all(24),
                            child: Text(
                              'مفيش لقطات وشوش مطابقة للفلتر ده.\n\nتأكد من تفعيل أخذ لقطات الوشوش وتشغيل المراقبة.',
                              textAlign: TextAlign.center,
                              style: TextStyle(fontSize: 14, color: Fg.soft),
                            ),
                          ),
                        )
                      : RefreshIndicator(
                          onRefresh: _load,
                          child: ListView(
                            padding: const EdgeInsets.all(10),
                            children: [
                              for (final g in groups.entries) ...[
                                Padding(
                                  padding: const EdgeInsets.fromLTRB(4, 8, 4, 6),
                                  child: Text('${g.key} (${g.value.length})', style: const TextStyle(fontSize: 15, fontWeight: FontWeight.bold)),
                                ),
                                GridView.count(
                                  crossAxisCount: 3,
                                  shrinkWrap: true,
                                  physics: const NeverScrollableScrollPhysics(),
                                  mainAxisSpacing: 6,
                                  crossAxisSpacing: 6,
                                  childAspectRatio: 0.8,
                                  children: [
                                    for (final f in g.value)
                                      Builder(builder: (_) {
                                        final uri = f['uri'] as String;
                                        final selected = _selectedUris.contains(uri);
                                        return InkWell(
                                          onTap: () => _open(f),
                                          onLongPress: () => setState(() {
                                            _selectMode = true;
                                            _selectedUris.add(uri);
                                          }),
                                          child: Stack(
                                            fit: StackFit.expand,
                                            children: [
                                              Container(
                                                decoration: BoxDecoration(
                                                  borderRadius: BorderRadius.circular(8),
                                                  border: selected ? Border.all(color: Fg.accent, width: 3) : null,
                                                ),
                                                child: ClipRRect(
                                                  borderRadius: BorderRadius.circular(8),
                                                  child: FutureBuilder<Uint8List?>(
                                                    future: _img(uri),
                                                    builder: (_, s) => s.data == null
                                                        ? Container(color: Fg.tint)
                                                        : Image.memory(s.data!, fit: BoxFit.cover, gaplessPlayback: true),
                                                  ),
                                                ),
                                              ),
                                              Positioned(
                                                left: 4,
                                                bottom: 4,
                                                child: Container(
                                                  padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1),
                                                  decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(6)),
                                                  child: Builder(
                                                    builder: (_) {
                                                      final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
                                                      return Text('${_two(d.hour)}:${_two(d.minute)}', style: const TextStyle(fontSize: 11));
                                                    },
                                                  ),
                                                ),
                                              ),
                                              if (_selectMode)
                                                Positioned(
                                                  top: 4,
                                                  right: 4,
                                                  child: Icon(
                                                    selected ? Icons.check_circle : Icons.radio_button_unchecked,
                                                    color: selected ? Fg.accent : Colors.white70,
                                                    size: 20,
                                                  ),
                                                ),
                                            ],
                                          ),
                                        );
                                      }),
                                  ],
                                ),
                              ],
                            ],
                          ),
                        ),
            ),
          ],
        ),
      ),
    );
  }
}
