import 'dart:typed_data';
import 'package:flutter/material.dart';
import '../theme.dart';
import '../services/hub_bridge.dart';
import 'media_viewer_screen.dart';
import 'faces_screen.dart';
import 'day_player_screen.dart';
import 'my_cloud_browser_screen.dart';

class GalleryTab extends StatefulWidget {
  const GalleryTab({super.key});

  @override
  State<GalleryTab> createState() => _GalleryTabState();
}

class _GalleryTabState extends State<GalleryTab> {
  final _bridge = HubBridge.instance;
  List<Map<String, dynamic>> _media = [];
  final Map<String, Uint8List?> _thumbCache = {};
  bool _loading = true;
  // Long press picks items to send (Quick Share to a phone nearby, WhatsApp, Telegram...).
  final Set<String> _sel = {};
  // Recordings first: before, the newest 20 photos hid every video.
  static String _kind = 'video';
  static String _dayFilter = 'all'; // all | today | yesterday | week

  static const _kinds = [
    ('video', '🎥 الفيديوهات'),
    ('faces', '🧑 الوشوش'),
    ('app', '📸 صور البرنامج'),
    ('all', '🖼️ كل الملفات'),
  ];

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() => _loading = true);
    final list = await _bridge.getRecentMedia(
      kind: _kind,
      limit: _kind == 'all' ? 150 : 400,
    );
    if (mounted) {
      setState(() {
        _media = list;
        _loading = false;
      });
    }
  }

  Future<Uint8List?> _getThumb(String uri) async {
    if (_thumbCache.containsKey(uri)) return _thumbCache[uri];
    final bytes = await _bridge.getMediaThumbnail(uri);
    _thumbCache[uri] = bytes;
    return bytes;
  }

  static String _two(int v) => v.toString().padLeft(2, '0');

  /// "12-04 15:30→16:00" for videos, "12-04 15:30" for photos.
  String _whenLabel(int dateMs, int durMs, [String name = '']) {
    if (dateMs <= 0) return '';
    var s = DateTime.fromMillisecondsSinceEpoch(dateMs);
    // Start time from the file name (older Android stores the time the file was finished).
    final g = RegExp(r'^FLIP_SURV_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})').firstMatch(name);
    if (g != null) {
      int p(int i) => int.parse(g.group(i)!);
      s = DateTime(p(1), p(2), p(3), p(4), p(5), p(6));
    }
    var label =
        '${_two(s.month)}-${_two(s.day)} ${_two(s.hour)}:${_two(s.minute)}';
    if (durMs > 0) {
      final e = s.add(Duration(milliseconds: durMs));
      label += '→${_two(e.hour)}:${_two(e.minute)}';
    }
    return label;
  }

  Future<void> _send(List<Map<String, dynamic>> items) async {
    final uris = items
        .map((i) => (i['uri'] as String?) ?? '')
        .where((u) => u.isNotEmpty)
        .toList();
    if (uris.isEmpty) return;
    final ok = await _bridge.shareMedia(
      uris,
      video: items.every((i) => i['isVideo'] == true),
    );
    if (!mounted) return;
    if (!ok) {
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(const SnackBar(content: Text('ما قدرتش أفتح الإرسال')));
    } else {
      setState(() => _sel.clear());
    }
  }

  Future<void> _quickShare(List<Map<String, dynamic>> items) async {
    final uris = items
        .map((i) => (i['uri'] as String?) ?? '')
        .where((u) => u.isNotEmpty)
        .toList();
    if (uris.isEmpty) return;
    final ok = await _bridge.quickShareMedia(
      uris,
      video: items.every((i) => i['isVideo'] == true),
    );
    if (!mounted) return;
    if (!ok) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('ما قدرتش أفتح Quick Share')),
      );
    } else {
      setState(() => _sel.clear());
    }
  }

  Future<void> _pinImportant(List<Map<String, dynamic>> items) async {
    final first = items.firstOrNull;
    if (first == null) return;
    final uri = (first['uri'] as String?) ?? '';
    if (uri.isEmpty) return;
    final ctrl = TextEditingController();
    final label = await showDialog<String>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('⭐ حفظ في خزنة المهم / الفواتير'),
        content: TextField(
          controller: ctrl,
          decoration: const InputDecoration(
            labelText: 'الاسم أو رقم الفاتورة (اختياري)',
            hintText: 'مثال: فاتورة_1045 أو ضمان_آيفون',
            border: OutlineInputBorder(),
          ),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(c), child: const Text('إلغاء')),
          FilledButton(onPressed: () => Navigator.pop(c, ctrl.text.trim().isEmpty ? 'مهم' : ctrl.text.trim()), child: const Text('احفظ في الكلاود')),
        ],
      ),
    );
    ctrl.dispose();
    if (label == null || !mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('⏳ جاري الحفظ في خزنة المهم بالكلاود...')));
    final res = await _bridge.myCloudPinImportant(uri, label);
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text(res['ok'] == true ? '⭐ اتحفظ في 00_هام_ممنوع_المسح ✓' : '❌ ${(res['error'] as String?) ?? 'فشل'}')),
    );
    setState(() => _sel.clear());
  }

  Future<void> _sendMyCloud(List<Map<String, dynamic>> items) async {
    final uris = items
        .map((i) => (i['uri'] as String?) ?? '')
        .where((u) => u.isNotEmpty)
        .toList();
    if (uris.isEmpty) return;
    final res = await _bridge.shareToMyCloud(
      uris,
      video: items.every((i) => i['isVideo'] == true),
    );
    if (!mounted) return;
    final queued = res['queued'] == true || res['opened'] == true;
    final note = (res['note'] as String?) ??
        (res['error'] as String?) ??
        (queued ? 'تم الإرسال إلى My Cloud Home ✓' : 'تعذر الإرسال لـ My Cloud');
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(note)));
    if (queued) setState(() => _sel.clear());
  }

  void _toggle(String uri) =>
      setState(() => _sel.contains(uri) ? _sel.remove(uri) : _sel.add(uri));

  Widget _selectionBar(List<Map<String, dynamic>> shown) {
    final picked = _media.where((i) => _sel.contains(i['uri'])).toList();
    return Container(
      color: Fg.tint,
      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              IconButton(
                icon: const Icon(Icons.close, size: 18),
                tooltip: 'إلغاء',
                onPressed: () => setState(() => _sel.clear()),
              ),
              Expanded(
                child: Text(
                  'اخترت ${picked.length}',
                  style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold),
                ),
              ),
              TextButton(
                onPressed: () => setState(
                  () => _sel.addAll(
                    shown
                        .map((i) => (i['uri'] as String?) ?? '')
                        .where((u) => u.isNotEmpty),
                  ),
                ),
                child: const Text('اختار الكل', style: TextStyle(fontSize: 12)),
              ),
            ],
          ),
          if (picked.isNotEmpty)
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: Row(
                children: [
                  FilledButton.icon(
                    onPressed: () => _quickShare(picked),
                    icon: const Icon(Icons.bolt, size: 16),
                    label: const Text('Quick Share', style: TextStyle(fontSize: 12)),
                  ),
                  const SizedBox(width: 6),
                  OutlinedButton.icon(
                    onPressed: () => _sendMyCloud(picked),
                    icon: const Icon(Icons.cloud_upload, size: 16),
                    label: const Text('My Cloud', style: TextStyle(fontSize: 12)),
                  ),
                  const SizedBox(width: 6),
                  OutlinedButton.icon(
                    onPressed: () => _pinImportant(picked),
                    icon: const Icon(Icons.star_outline, size: 16),
                    label: const Text('⭐ مهم/فاتورة', style: TextStyle(fontSize: 12)),
                  ),
                  const SizedBox(width: 6),
                  OutlinedButton.icon(
                    onPressed: () => _send(picked),
                    icon: const Icon(Icons.send, size: 15),
                    label: const Text('مشاركة', style: TextStyle(fontSize: 12)),
                  ),
                ],
              ),
            ),
        ],
      ),
    );
  }

  Future<void> _openInApp(List<Map<String, dynamic>> list, int index) async {
    final item = list[index];
    final changed = await Navigator.of(context).push<bool>(
      MaterialPageRoute(
        builder: (_) => Theme(
          data: Fg.videoTheme(),
          child: MediaViewerScreen(
            uri: (item['uri'] as String?) ?? '',
            path: (item['path'] as String?) ?? '',
            name: (item['name'] as String?) ?? 'ملف',
            isVideo: item['isVideo'] == true,
            width: (item['width'] as int?) ?? 0,
            height: (item['height'] as int?) ?? 0,
            playlist: list,
            initialIndex: index,
          ),
        ),
      ),
    );
    if (changed == true) {
      _thumbCache.clear();
      await _load();
    }
  }

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        SizedBox(
          height: 46,
          child: ListView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 6),
            children: [
              for (final k in _kinds)
                Padding(
                  padding: const EdgeInsetsDirectional.only(end: 6),
                  child: ChoiceChip(
                    label: Text(k.$2, style: const TextStyle(fontSize: 13)),
                    selected: _kind == k.$1,
                    onSelected: (_) {
                      if (_kind == k.$1) return;
                      _kind = k.$1;
                      _load();
                    },
                  ),
                ),
            ],
          ),
        ),
        SizedBox(
          height: 36,
          child: ListView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
            children: [
              for (final df in const [
                ('all', 'الكل'),
                ('today', 'النهارده'),
                ('yesterday', 'امبارح'),
                ('week', '7 أيام'),
              ])
                Padding(
                  padding: const EdgeInsetsDirectional.only(end: 6),
                  child: ChoiceChip(
                    label: Text(df.$2, style: const TextStyle(fontSize: 11)),
                    selected: _dayFilter == df.$1,
                    onSelected: (_) => setState(() => _dayFilter = df.$1),
                  ),
                ),
              ActionChip(
                avatar: const Icon(Icons.movie_filter, size: 15),
                label: const Text('🎞️ اليوم كله', style: TextStyle(fontSize: 11)),
                onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const DayPlayerScreen())),
              ),
              const SizedBox(width: 6),
              ActionChip(
                avatar: const Icon(Icons.cloud_done_outlined, size: 15),
                label: const Text('☁️ خزنة الكلاود', style: TextStyle(fontSize: 11)),
                onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const MyCloudBrowserScreen())),
              ),
              const SizedBox(width: 6),
              ActionChip(
                avatar: const Icon(Icons.face, size: 15),
                label: const Text(
                  'الوشوش والأسامي',
                  style: TextStyle(fontSize: 11),
                ),
                onPressed: () async {
                  await Navigator.of(context).push(
                    MaterialPageRoute(builder: (_) => const FacesScreen()),
                  );
                  await _load();
                },
              ),
            ],
          ),
        ),
        Expanded(child: _body()),
      ],
    );
  }

  Widget _body() {
    if (_loading) {
      return const Center(child: CircularProgressIndicator());
    }
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final items = _media.where((item) {
      if (_dayFilter == 'all') return true;
      final dateMs = (item['dateMs'] as int?) ?? 0;
      if (dateMs <= 0) return false;
      final d = DateTime.fromMillisecondsSinceEpoch(dateMs);
      final that = DateTime(d.year, d.month, d.day);
      final diff = today.difference(that).inDays;
      if (_dayFilter == 'today') return diff == 0;
      if (_dayFilter == 'yesterday') return diff == 1;
      if (_dayFilter == 'week') return diff >= 0 && diff <= 6;
      return true;
    }).toList();

    if (items.isEmpty) {
      return Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Text(
              _kind == 'faces'
                  ? 'مفيش لقطات وشوش في الفلتر ده'
                  : (_kind == 'video'
                        ? 'مفيش فيديوهات لسه'
                        : 'مفيش صور أو فيديوهات'),
              style: const TextStyle(fontSize: 14),
            ),
            const SizedBox(height: 8),
            ElevatedButton(onPressed: _load, child: const Text('تحديث')),
          ],
        ),
      );
    }

    return Column(
      children: [
        if (_sel.isNotEmpty) _selectionBar(items),
        if (_sel.isEmpty)
          const Padding(
            padding: EdgeInsets.only(bottom: 2),
            child: Text(
              'دوسة طويلة على فيديو عشان تختاره وتبعته لموبايل تاني',
              style: TextStyle(fontSize: 11),
            ),
          ),
        Expanded(
          child: RefreshIndicator(
            onRefresh: _load,
            child: GridView.builder(
              padding: const EdgeInsets.all(6),
              gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                crossAxisCount: 3,
                crossAxisSpacing: 4,
                mainAxisSpacing: 4,
              ),
              itemCount: items.length,
              itemBuilder: (ctx, i) {
                final item = items[i];
                final uri = (item['uri'] as String?) ?? '';
                final isVideo = item['isVideo'] == true;
                final dateMs = (item['dateMs'] as int?) ?? 0;
                final durMs = (item['durationMs'] as int?) ?? 0;

                final picked = _sel.contains(uri);
                return InkWell(
                  onTap: () =>
                      _sel.isNotEmpty ? _toggle(uri) : _openInApp(items, i),
                  onLongPress: () => _toggle(uri),
                  child: Stack(
                    fit: StackFit.expand,
                    children: [
                      Container(
                        color: Fg.tint,
                        child: FutureBuilder<Uint8List?>(
                          future: _getThumb(uri),
                          builder: (context, snap) {
                            final bytes = snap.data;
                            if (bytes != null && bytes.isNotEmpty) {
                              return Image.memory(bytes, fit: BoxFit.cover);
                            }
                            return Icon(
                              isVideo ? Icons.videocam : Icons.photo,
                              color: Fg.faint,
                              size: 28,
                            );
                          },
                        ),
                      ),
                      Positioned(
                        bottom: 2,
                        left: 2,
                        right: 2,
                        child: Container(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 3,
                            vertical: 1,
                          ),
                          color: Colors.black.withValues(alpha: 0.68),
                          // When it was recorded (and for videos, start → end time).
                          child: Text(
                            _whenLabel(dateMs, isVideo ? durMs : 0, (item['name'] as String?) ?? ''),
                            style: const TextStyle(
                              fontSize: 8,
                              color: Colors.white,
                            ),
                            textDirection: TextDirection
                                .ltr, // "22:33→23:03", not reversed
                            overflow: TextOverflow.ellipsis,
                            textAlign: TextAlign.center,
                          ),
                        ),
                      ),
                      if (isVideo)
                        const Positioned(
                          top: 3,
                          right: 3,
                          child: Icon(
                            Icons.play_circle_fill,
                            size: 18,
                            color: Colors.white,
                          ),
                        ),
                      if (picked)
                        Container(
                          color: Colors.blue.withValues(alpha: 0.35),
                          alignment: Alignment.center,
                          child: const Icon(
                            Icons.check_circle,
                            size: 34,
                            color: Colors.white,
                          ),
                        ),
                    ],
                  ),
                );
              },
            ),
          ),
        ),
      ],
    );
  }
}
