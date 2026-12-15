import 'dart:typed_data';

import 'package:flutter/material.dart';
import '../theme.dart';
import '../services/hub_bridge.dart';
import 'zones_screen.dart';

/// The day's faces + the people the owner named ("الوشوش والأسامي").
/// Write a name under a face: the phone learns it, finds the same face in other shots,
/// and (for people marked "warn me") sends a Telegram warning when they come in.
class FacesScreen extends StatefulWidget {
  const FacesScreen({super.key});

  @override
  State<FacesScreen> createState() => _FacesScreenState();
}

class _FacesScreenState extends State<FacesScreen> {
  final bridge = HubBridge.instance;
  List<Map<String, dynamic>> faces = [];
  List<Map<String, dynamic>> people = [];
  bool loading = true;
  bool capturing = false;
  final Map<String, Future<Uint8List?>> _bytes = {};

  // Live control switches
  bool _faceShots = true;
  bool _personOnly = true;
  bool _faceToTg = true;
  bool _knownAlerts = true;
  int _matchPct = 62;
  bool _serviceRunning = false;
  String _zones = '';

  // Filters: the day's list opens first.
  String _dayFilter = 'today'; // all | today | yesterday | week
  String _timeFilter = 'all'; // all | morning | afternoon | evening | night
  String? _who; // null = everyone, '?' = no name yet, else a person id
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
      _knownAlerts = cfg['knownAlerts'] != false;
      _matchPct = (cfg['faceMatchPct'] as num?)?.toInt() ?? 62;
      _zones = (cfg['zones'] as String?) ?? '';
      faces = await bridge.facesList();
      people = await bridge.facePeople();
    } catch (_) {
      faces = [];
    }
    if (_who != null && _who != '?' && !people.any((p) => p['id'] == _who)) _who = null;
    if (mounted) setState(() => loading = false);
  }

  Future<void> _saveToggle(String key, Object val) async {
    await bridge.saveCctvConfig({key: val});
  }

  Future<void> _captureNow() async {
    if (capturing) return;
    setState(() => capturing = true);
    final res = await bridge.captureFaceNow();
    if (!mounted) return;
    setState(() => capturing = false);
    if (res == 1) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('✓ اتاخدت لقطة الوش واتحفظت')));
      await _load();
    } else if (res == 0) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('مفيش وش واضح قدام الكاميرا دلوقتي')));
    } else {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('شغّل المراقبة الأول عشان تاخد لقطة')));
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

  String? _thumbFor(Map<String, dynamic> p) {
    final last = p['lastShot'] as String?;
    for (final f in faces) {
      if (f['name'] == last) return f['uri'] as String;
    }
    for (final f in faces) {
      if (f['personId'] == p['id']) return f['uri'] as String;
    }
    return null;
  }

  int _todayCount(String id) {
    final now = DateTime.now();
    return faces.where((f) {
      if (f['personId'] != id) return false;
      final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
      return d.year == now.year && d.month == now.month && d.day == now.day;
    }).length;
  }

  List<Map<String, dynamic>> _filtered() {
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final list = faces.where((f) {
      if (_who == '?' && f['personId'] != null) return false;
      if (_who != null && _who != '?' && f['personId'] != _who) return false;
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
        title: const Text('مسح اللقطات اللي اخترتها'),
        content: Text('تمسح $count لقطة؟'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('لأ')),
          FilledButton(onPressed: () => Navigator.pop(c, true), child: const Text('امسح')),
        ],
      ),
    );
    if (okConfirm != true) return;
    for (final uri in _selectedUris.toList()) {
      final name = faces.where((e) => e['uri'] == uri).map((e) => e['name'] as String? ?? '').firstOrNull ?? '';
      await bridge.deleteMedia(uri);
      if (name.isNotEmpty) await bridge.faceForget(name);
      faces.removeWhere((e) => e['uri'] == uri);
    }
    if (mounted) {
      setState(() {
        _selectedUris.clear();
        _selectMode = false;
      });
    }
  }

  /// One shot: big photo, who it is (write / change the name), warn-me switch, delete.
  Future<void> _open(Map<String, dynamic> f) async {
    final uri = f['uri'] as String;
    if (_selectMode) {
      setState(() {
        if (!_selectedUris.remove(uri)) _selectedUris.add(uri);
      });
      return;
    }
    final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
    final known = f['person'] as String?;
    final auto = f['auto'] == true;
    final nameCtl = TextEditingController(text: known ?? '');
    String knownShort = '';
    for (final p in people) {
      if (p['id'] == f['personId']) knownShort = (p['short'] as String?) ?? '';
    }
    final shortCtl = TextEditingController(text: knownShort);
    bool warn = f['alert'] == true;
    String lastTyped = known ?? '';

    final action = await showDialog<String>(
      context: context,
      builder: (c) => StatefulBuilder(
        builder: (c, setD) {
          final typed = nameCtl.text.trim();
          final match = people.where((p) => p['name'] == typed).toList();
          if (typed != lastTyped) {
            lastTyped = typed;
            if (match.isNotEmpty) warn = match.first['alert'] == true;
          }
          final suggestions = people
              .where((p) => typed.isEmpty || (p['name'] as String).contains(typed) || ((p['short'] as String?) ?? '').contains(typed))
              .where((p) => p['name'] != typed)
              .take(8)
              .toList();
          return Dialog(
            insetPadding: const EdgeInsets.all(14),
            child: Directionality(
              textDirection: TextDirection.rtl,
              child: SingleChildScrollView(
                padding: const EdgeInsets.all(12),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    FutureBuilder<Uint8List?>(
                      future: _img(uri),
                      builder: (_, s) => s.data == null
                          ? const SizedBox(height: 200, child: Center(child: CircularProgressIndicator()))
                          : ClipRRect(
                              borderRadius: BorderRadius.circular(10),
                              child: Image.memory(s.data!, height: 260, fit: BoxFit.contain),
                            ),
                    ),
                    const SizedBox(height: 6),
                    Text('${_day(d)} • ${_two(d.hour)}:${_two(d.minute)}', textAlign: TextAlign.center, style: const TextStyle(fontSize: 15)),
                    if (known != null && auto)
                      Padding(
                        padding: const EdgeInsets.only(top: 4),
                        child: Text(
                          'أنا شايف إنه $known (شبهه ${((f['score'] as num?) ?? 0) * 100 ~/ 1}٪) — لو صح دوس احفظ، لو غلط امسح الاسم',
                          textAlign: TextAlign.center,
                          style: const TextStyle(fontSize: 12, color: Fg.soft),
                        ),
                      ),
                    const SizedBox(height: 10),
                    TextField(
                      controller: nameCtl,
                      textDirection: TextDirection.rtl,
                      style: const TextStyle(fontSize: 18),
                      decoration: const InputDecoration(
                        labelText: 'اسمه إيه؟',
                        hintText: 'مثلاً: أحمد الجار',
                        border: OutlineInputBorder(),
                        prefixIcon: Icon(Icons.person),
                      ),
                      onChanged: (_) => setD(() {}),
                    ),
                    const SizedBox(height: 8),
                    TextField(
                      controller: shortCtl,
                      textDirection: TextDirection.rtl,
                      style: const TextStyle(fontSize: 16),
                      decoration: const InputDecoration(
                        labelText: 'اختصار (اختياري)',
                        hintText: 'مثلاً: حمادة، أبو علي، ج.أحمد',
                        border: OutlineInputBorder(),
                        prefixIcon: Icon(Icons.short_text),
                        isDense: true,
                      ),
                    ),
                    if (suggestions.isNotEmpty) ...[
                      const SizedBox(height: 6),
                      Wrap(
                        spacing: 6,
                        runSpacing: 4,
                        children: [
                          for (final p in suggestions)
                            ActionChip(
                              avatar: Icon(p['alert'] == true ? Icons.warning_amber : Icons.person_outline, size: 16),
                              label: Text(((p['short'] as String?) ?? '').isEmpty ? p['name'] as String : '${p['name']} (${p['short']})'),
                              onPressed: () => setD(() => nameCtl.text = p['name'] as String),
                            ),
                        ],
                      ),
                    ],
                    SwitchListTile(
                      contentPadding: EdgeInsets.zero,
                      value: warn,
                      onChanged: (v) => setD(() => warn = v),
                      title: const Text('حذّرني لما يدخل', style: TextStyle(fontSize: 15, fontWeight: FontWeight.bold)),
                      subtitle: const Text('تجيلك رسالة تحذير على التليجرام بصورته أول ما يدخل', style: TextStyle(fontSize: 12)),
                      secondary: Icon(Icons.warning_amber, color: warn ? Fg.danger : Fg.soft),
                    ),
                    const SizedBox(height: 4),
                    FilledButton.icon(
                      icon: const Icon(Icons.check),
                      label: const Text('احفظ الاسم', style: TextStyle(fontSize: 16)),
                      onPressed: nameCtl.text.trim().isEmpty ? null : () => Navigator.pop(c, 'save'),
                    ),
                    const SizedBox(height: 6),
                    Row(
                      children: [
                        if (known != null)
                          Expanded(
                            child: OutlinedButton.icon(
                              icon: const Icon(Icons.person_off_outlined),
                              label: const Text('مش هو'),
                              onPressed: () => Navigator.pop(c, 'clear'),
                            ),
                          ),
                        if (known != null) const SizedBox(width: 6),
                        Expanded(
                          child: OutlinedButton.icon(
                            icon: const Icon(Icons.delete_outline),
                            label: const Text('امسح الصورة'),
                            onPressed: () => Navigator.pop(c, 'delete'),
                          ),
                        ),
                        const SizedBox(width: 6),
                        Expanded(
                          child: TextButton(onPressed: () => Navigator.pop(c), child: const Text('رجوع')),
                        ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          );
        },
      ),
    );
    if (!mounted) return;
    final file = f['name'] as String? ?? '';
    if (action == 'save') {
      _toast('بتعلّم الوش ده وبدوّر عليه في باقي الصور…');
      final res = await bridge.faceName(file, uri, nameCtl.text.trim(), alert: warn);
      if (!mounted) return;
      if (res['ok'] == true) {
        final pid = res['id'] as String?;
        if (pid != null && shortCtl.text.trim() != knownShort) {
          await bridge.facePersonUpdate(pid, short: shortCtl.text.trim());
        }
        final found = (res['found'] as num?)?.toInt() ?? 0;
        _toast(found > 0 ? '✓ ${res['msg']} — ولقيته كمان في $found صورة تانية' : '✓ ${res['msg']}');
      } else {
        _toast('${res['msg'] ?? 'ما اتحفظش'}');
      }
      await _load();
    } else if (action == 'clear') {
      await bridge.faceClear(file);
      await _load();
    } else if (action == 'delete') {
      final ok = await bridge.deleteMedia(uri);
      if (ok && file.isNotEmpty) await bridge.faceForget(file);
      if (ok && mounted) {
        setState(() => faces.removeWhere((e) => e['uri'] == uri));
      } else if (mounted) {
        _toast('ما اتمسحتش');
      }
    }
  }

  void _toast(String s) {
    ScaffoldMessenger.of(context).hideCurrentSnackBar();
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(s)));
  }

  /// A named person: rename, warn on/off, show only their shots, forget them.
  Future<void> _openPerson(Map<String, dynamic> p) async {
    final id = p['id'] as String;
    final ctl = TextEditingController(text: p['name'] as String);
    final shortCtl = TextEditingController(text: (p['short'] as String?) ?? '');
    bool warn = p['alert'] == true;
    final action = await showModalBottomSheet<String>(
      context: context,
      isScrollControlled: true,
      builder: (c) => StatefulBuilder(
        builder: (c, setS) => Directionality(
          textDirection: TextDirection.rtl,
          child: Padding(
            padding: EdgeInsets.fromLTRB(16, 16, 16, 16 + MediaQuery.of(c).viewInsets.bottom),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                TextField(
                  controller: ctl,
                  style: const TextStyle(fontSize: 18),
                  decoration: const InputDecoration(labelText: 'الاسم', border: OutlineInputBorder()),
                ),
                const SizedBox(height: 8),
                TextField(
                  controller: shortCtl,
                  style: const TextStyle(fontSize: 16),
                  decoration: const InputDecoration(labelText: 'اختصار (بيظهر على الصور)', border: OutlineInputBorder(), isDense: true),
                ),
                SwitchListTile(
                  contentPadding: EdgeInsets.zero,
                  value: warn,
                  onChanged: (v) => setS(() => warn = v),
                  title: const Text('حذّرني لما يدخل', style: TextStyle(fontSize: 15, fontWeight: FontWeight.bold)),
                  secondary: Icon(Icons.warning_amber, color: warn ? Fg.danger : Fg.soft),
                ),
                Text('اتعلّم وشه من ${p['samples']} صورة • ظهر في ${p['shots']} لقطة', style: const TextStyle(fontSize: 12, color: Fg.soft)),
                const SizedBox(height: 10),
                FilledButton(onPressed: () => Navigator.pop(c, 'save'), child: const Text('احفظ', style: TextStyle(fontSize: 16))),
                const SizedBox(height: 6),
                OutlinedButton.icon(
                  icon: const Icon(Icons.photo_library_outlined),
                  label: const Text('اعرض صوره بس'),
                  onPressed: () => Navigator.pop(c, 'show'),
                ),
                TextButton.icon(
                  icon: const Icon(Icons.delete_outline, color: Fg.danger),
                  label: const Text('انسى الشخص ده', style: TextStyle(color: Fg.danger)),
                  onPressed: () => Navigator.pop(c, 'delete'),
                ),
              ],
            ),
          ),
        ),
      ),
    );
    if (!mounted || action == null) return;
    if (action == 'save') {
      await bridge.facePersonUpdate(id, person: ctl.text.trim(), alert: warn, short: shortCtl.text.trim());
      await _load();
    } else if (action == 'show') {
      setState(() {
        _who = id;
        _dayFilter = 'all';
      });
    } else if (action == 'delete') {
      final sure = await showDialog<bool>(
        context: context,
        builder: (c) => AlertDialog(
          title: Text('تنسى ${p['name']}؟'),
          content: const Text('الصور نفسها مش هتتمسح، بس الاسم والتحذير هيتشالوا.'),
          actions: [
            TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('لأ')),
            FilledButton(onPressed: () => Navigator.pop(c, true), child: const Text('انسى')),
          ],
        ),
      );
      if (sure == true) {
        await bridge.facePersonDelete(id);
        await _load();
      }
    }
  }

  Widget _peopleStrip() {
    final unnamedToday = faces.where((f) {
      if (f['personId'] != null) return false;
      final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
      final n = DateTime.now();
      return d.year == n.year && d.month == n.month && d.day == n.day;
    }).length;
    Widget bubble({required Widget pic, required String label, required bool selected, bool warn = false, String? badge, required VoidCallback onTap, VoidCallback? onLong}) {
      return InkWell(
        onTap: onTap,
        onLongPress: onLong,
        borderRadius: BorderRadius.circular(12),
        child: SizedBox(
          width: 74,
          child: Column(
            children: [
              Stack(
                clipBehavior: Clip.none,
                children: [
                  Container(
                    width: 58,
                    height: 58,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      border: Border.all(color: selected ? Fg.accent : (warn ? Fg.danger : Fg.line), width: selected ? 3 : 2),
                    ),
                    child: ClipOval(child: pic),
                  ),
                  if (warn)
                    const Positioned(left: -2, top: -2, child: Icon(Icons.warning_amber, color: Fg.danger, size: 18)),
                  if (badge != null)
                    Positioned(
                      right: -4,
                      bottom: -2,
                      child: Container(
                        padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1),
                        decoration: BoxDecoration(color: Fg.accent, borderRadius: BorderRadius.circular(8)),
                        child: Text(badge, style: const TextStyle(fontSize: 10, color: Colors.white)),
                      ),
                    ),
                ],
              ),
              const SizedBox(height: 3),
              Text(label, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 12)),
            ],
          ),
        ),
      );
    }

    return SizedBox(
      height: 92,
      child: ListView(
        scrollDirection: Axis.horizontal,
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        children: [
          bubble(
            pic: Container(color: Fg.tint, child: const Icon(Icons.groups, size: 30)),
            label: 'الكل',
            selected: _who == null,
            onTap: () => setState(() => _who = null),
          ),
          bubble(
            pic: Container(color: Fg.tint, child: const Icon(Icons.help_outline, size: 30)),
            label: 'مين دول؟',
            selected: _who == '?',
            badge: unnamedToday > 0 ? '$unnamedToday' : null,
            onTap: () => setState(() => _who = '?'),
          ),
          for (final p in people)
            Builder(builder: (_) {
              final t = _thumbFor(p);
              final today = _todayCount(p['id'] as String);
              return bubble(
                pic: t == null
                    ? Container(color: Fg.tint, child: const Icon(Icons.person, size: 30))
                    : FutureBuilder<Uint8List?>(
                        future: _img(t),
                        builder: (_, s) => s.data == null ? Container(color: Fg.tint) : Image.memory(s.data!, fit: BoxFit.cover, gaplessPlayback: true),
                      ),
                label: ((p['short'] as String?) ?? '').isNotEmpty ? p['short'] as String : p['name'] as String,
                selected: _who == p['id'],
                warn: p['alert'] == true,
                badge: today > 0 ? '$today' : null,
                onTap: () => setState(() {
                  _who = _who == p['id'] ? null : p['id'] as String;
                  // A person's page shows ALL their visits, day by day.
                  if (_who != null) _dayFilter = 'all';
                }),
                onLong: () => _openPerson(p),
              );
            }),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final filtered = _filtered();
    final groups = <String, List<Map<String, dynamic>>>{};
    for (final f in filtered) {
      final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
      groups.putIfAbsent(_day(d), () => []).add(f);
    }
    Map<String, dynamic>? whoP;
    for (final p in people) {
      if (p['id'] == _who) whoP = p;
    }

    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(
          title: Text(_selectMode ? 'اخترت: ${_selectedUris.length}' : 'الوشوش والأسامي', style: const TextStyle(fontSize: 16)),
          actions: [
            if (_selectMode && _selectedUris.isNotEmpty)
              IconButton(icon: const Icon(Icons.delete, color: Fg.danger), onPressed: _deleteSelected),
            IconButton(
              icon: Icon(_selectMode ? Icons.close : Icons.checklist),
              tooltip: _selectMode ? 'إلغاء الاختيار' : 'اختار وامسح',
              onPressed: () => setState(() {
                _selectMode = !_selectMode;
                if (!_selectMode) _selectedUris.clear();
              }),
            ),
            IconButton(
              icon: Icon(_newestFirst ? Icons.arrow_downward : Icons.arrow_upward),
              tooltip: _newestFirst ? 'الأحدث الأول' : 'الأقدم الأول',
              onPressed: () => setState(() => _newestFirst = !_newestFirst),
            ),
            IconButton(icon: const Icon(Icons.refresh), onPressed: _load),
          ],
        ),
        body: RefreshIndicator(
          onRefresh: _load,
          child: CustomScrollView(
            slivers: [
              SliverToBoxAdapter(child: _controls()),
              SliverToBoxAdapter(
                child: Container(
                  margin: const EdgeInsets.fromLTRB(10, 6, 10, 2),
                  padding: const EdgeInsets.all(10),
                  decoration: BoxDecoration(
                    color: Fg.tint,
                    borderRadius: BorderRadius.circular(12),
                    border: Border.all(color: Fg.accent.withValues(alpha: 0.35)),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Text(
                        '📁 مكان فولدر الوشوش على الموبايل:',
                        style: TextStyle(fontSize: 12, fontWeight: FontWeight.w800),
                      ),
                      const SizedBox(height: 3),
                      const SelectableText(
                        '• Pictures / FlipGuard / Faces / <التاريخ>\n• Pictures / ملف الوشوش / <الاسم أو غير معروف> / <التاريخ>',
                        style: TextStyle(fontSize: 11, color: Fg.soft, height: 1.45),
                      ),
                      const SizedBox(height: 6),
                      Row(
                        children: [
                          Expanded(
                            child: FilledButton.tonalIcon(
                              onPressed: () => bridge.openFacesFolder('faces'),
                              icon: const Icon(Icons.folder_open, size: 16),
                              label: const Text('افتح فولدر الوشوش', style: TextStyle(fontSize: 11)),
                            ),
                          ),
                          const SizedBox(width: 6),
                          Expanded(
                            child: OutlinedButton.icon(
                              onPressed: () => bridge.openFacesFolder('archive'),
                              icon: const Icon(Icons.folder_shared, size: 16),
                              label: const Text('ملف الأسامي', style: TextStyle(fontSize: 11)),
                            ),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ),
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(14, 6, 14, 0),
                  child: Text(
                    people.isEmpty
                        ? 'دوس على أي وش واكتب اسمه، وأنا هعرفه المرة الجاية لوحدي'
                        : 'الناس اللي تعرفهم (دوسة طويلة على حد عشان تعدّل اسمه أو التحذير)',
                    style: const TextStyle(fontSize: 12, color: Fg.soft),
                  ),
                ),
              ),
              SliverToBoxAdapter(child: _peopleStrip()),
              if (whoP != null) SliverToBoxAdapter(child: _personCard(whoP)),
              SliverToBoxAdapter(child: _filters()),
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 12),
                  child: Text(
                    '${whoP != null ? '${whoP['name']}: ' : (_who == '?' ? 'من غير اسم: ' : '')}${filtered.length} من ${faces.length} لقطة',
                    style: const TextStyle(fontSize: 11, color: Fg.soft),
                  ),
                ),
              ),
              if (loading)
                const SliverFillRemaining(child: Center(child: CircularProgressIndicator()))
              else if (filtered.isEmpty)
                const SliverFillRemaining(
                  hasScrollBody: false,
                  child: Center(
                    child: Padding(
                      padding: EdgeInsets.all(24),
                      child: Text(
                        'مفيش وشوش هنا.\n\nجرّب «كل الأيام»، واتأكد إن لقطات الوشوش شغالة والمراقبة شغالة.',
                        textAlign: TextAlign.center,
                        style: TextStyle(fontSize: 14, color: Fg.soft),
                      ),
                    ),
                  ),
                )
              else
                for (final g in groups.entries) ...[
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.fromLTRB(14, 10, 14, 6),
                      child: Text('${g.key} (${g.value.length})', style: const TextStyle(fontSize: 15, fontWeight: FontWeight.bold)),
                    ),
                  ),
                  SliverPadding(
                    padding: const EdgeInsets.symmetric(horizontal: 10),
                    sliver: SliverGrid.count(
                      crossAxisCount: 3,
                      mainAxisSpacing: 6,
                      crossAxisSpacing: 6,
                      childAspectRatio: 0.72,
                      children: [for (final f in g.value) _tile(f)],
                    ),
                  ),
                ],
              const SliverToBoxAdapter(child: SizedBox(height: 24)),
            ],
          ),
        ),
      ),
    );
  }

  /// The selected person's history: first/last time, number of days and visits.
  Widget _personCard(Map<String, dynamic> p) {
    final mine = faces.where((f) => f['personId'] == p['id']).toList();
    if (mine.isEmpty) return const SizedBox.shrink();
    final ds = mine.map((f) => DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt())).toList()..sort();
    final days = <String>{for (final d in ds) '${d.year}-${_two(d.month)}-${_two(d.day)}'};
    String fmt(DateTime d) => '${_day(d)} ${_two(d.hour)}:${_two(d.minute)}';
    final visitor = p['visitor'] == true;
    return Container(
      margin: const EdgeInsets.fromLTRB(10, 4, 10, 4),
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(color: Fg.tint, borderRadius: BorderRadius.circular(12), border: Border.all(color: Fg.line)),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(visitor ? '${p['name']} (رجع أكتر من مرة ومالوش اسم لسه)' : '${p['name']}', style: const TextStyle(fontSize: 15, fontWeight: FontWeight.bold)),
          const SizedBox(height: 4),
          Text('جه ${days.length} يوم • ${mine.length} زيارة', style: const TextStyle(fontSize: 13)),
          Text('أول مرة: ${fmt(ds.first)}', style: const TextStyle(fontSize: 12, color: Fg.soft)),
          Text('آخر مرة: ${fmt(ds.last)}', style: const TextStyle(fontSize: 12, color: Fg.soft)),
          if (visitor)
            const Padding(
              padding: EdgeInsets.only(top: 4),
              child: Text('دوس على أي صورة له واكتب اسمه، وكل زياراته تتسمّى.', style: TextStyle(fontSize: 12, color: Fg.soft)),
            ),
        ],
      ),
    );
  }

  Widget _tile(Map<String, dynamic> f) {
    final uri = f['uri'] as String;
    final selected = _selectedUris.contains(uri);
    final person = (f['short'] as String?) ?? f['person'] as String?;
    final auto = f['auto'] == true;
    final warn = f['alert'] == true;
    final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
    return InkWell(
      onTap: () => _open(f),
      onLongPress: () => setState(() {
        _selectMode = true;
        _selectedUris.add(uri);
      }),
      child: Container(
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(8),
          border: selected ? Border.all(color: Fg.accent, width: 3) : (warn ? Border.all(color: Fg.danger, width: 2) : null),
        ),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(8),
          child: Stack(
            fit: StackFit.expand,
            children: [
              FutureBuilder<Uint8List?>(
                future: _img(uri),
                builder: (_, s) => s.data == null ? Container(color: Fg.tint) : Image.memory(s.data!, fit: BoxFit.cover, gaplessPlayback: true),
              ),
              Positioned(
                left: 0,
                right: 0,
                bottom: 0,
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 4, vertical: 3),
                  color: person == null ? Colors.black54 : (warn ? Fg.danger.withValues(alpha: 0.85) : Colors.black87),
                  child: Row(
                    children: [
                      Expanded(
                        child: Text(
                          person == null ? 'اكتب اسمه' : '${auto ? '؟ ' : ''}$person',
                          maxLines: 1,
                          overflow: TextOverflow.ellipsis,
                          style: TextStyle(fontSize: 12, color: Colors.white, fontWeight: person == null ? FontWeight.normal : FontWeight.bold),
                        ),
                      ),
                      Text('${_two(d.hour)}:${_two(d.minute)}', style: const TextStyle(fontSize: 10, color: Colors.white70)),
                    ],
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
        ),
      ),
    );
  }

  Widget _controls() {
    return Container(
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
          SwitchListTile(
            dense: true,
            contentPadding: EdgeInsets.zero,
            title: const Text('خد لقطات للوشوش لوحدك', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
            value: _faceShots,
            onChanged: (v) {
              setState(() => _faceShots = v);
              _saveToggle('faceShots', v);
            },
          ),
          SwitchListTile(
            dense: true,
            contentPadding: EdgeInsets.zero,
            title: const Text('تحذيرات الناس اللي معلّم عليهم', style: TextStyle(fontSize: 12, fontWeight: FontWeight.bold)),
            subtitle: const Text('رسالة على التليجرام أول ما حد منهم يدخل', style: TextStyle(fontSize: 11)),
            value: _knownAlerts,
            onChanged: (v) {
              setState(() => _knownAlerts = v);
              _saveToggle('knownAlerts', v);
            },
          ),
          Row(
            children: [
              const Text('التعرّف: ', style: TextStyle(fontSize: 12)),
              for (final m in const [(55, 'سهل'), (62, 'عادي'), (70, 'دقيق')])
                Padding(
                  padding: const EdgeInsetsDirectional.only(end: 6),
                  child: ChoiceChip(
                    label: Text(m.$2, style: const TextStyle(fontSize: 11)),
                    selected: _matchPct == m.$1,
                    onSelected: (_) {
                      setState(() => _matchPct = m.$1);
                      _saveToggle('faceMatchPct', m.$1);
                    },
                  ),
                ),
            ],
          ),
          Row(
            children: [
              Expanded(
                child: FilterChip(
                  label: const Text('أشخاص بس', style: TextStyle(fontSize: 11)),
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
                  label: const Text('ابعتها تليجرام', style: TextStyle(fontSize: 11)),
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
                  label: Text(_serviceRunning ? 'خد لقطة وش دلوقتي' : 'شغّل المراقبة الأول', style: const TextStyle(fontSize: 11)),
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
    );
  }

  Widget _filters() {
    return Column(
      children: [
        SingleChildScrollView(
          scrollDirection: Axis.horizontal,
          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
          child: Row(
            children: [
              for (final d in const [('today', 'النهارده'), ('yesterday', 'امبارح'), ('week', 'آخر 7 أيام'), ('all', 'كل الأيام')])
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
                ('morning', 'الصبح 6–12'),
                ('afternoon', 'الضهر 12–6'),
                ('evening', 'بالليل 6–12'),
                ('night', 'آخر الليل 12–6')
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
      ],
    );
  }
}
