import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';
import '../theme.dart';
import 'media_viewer_screen.dart';

/// ☁️ خزنة وفولدرات My Cloud Home داخل FlipGuard:
/// تصفح الشهور والأيام والفولدرات الخاصة، بحث بالوصف/الفاتورة، فلاتر سريعة،
/// تشغيل مباشر، قص 30 ثانية واتساب، وصف Gemini، وحماية الحذف برقم سري.
class MyCloudBrowserScreen extends StatefulWidget {
  const MyCloudBrowserScreen({super.key});

  @override
  State<MyCloudBrowserScreen> createState() => _MyCloudBrowserScreenState();
}

class _MyCloudBrowserScreenState extends State<MyCloudBrowserScreen> {
  final _bridge = HubBridge.instance;
  final _searchCtrl = TextEditingController();
  final List<({String? id, String title})> _stack = [(id: null, title: 'خزنة الكلاود')];

  bool _loading = true;
  String? _error;
  String _filter = 'all';
  List<Map<String, dynamic>> _items = [];
  Map<String, dynamic> _status = {};
  Map<String, dynamic> _radar = {};
  double _freeGb = 0;
  double _totalGb = 0;

  static const _filters = [
    ('all', '📁 الكل'),
    ('important', '⭐ مهم/فواتير'),
    ('emergency', '🚨 طوارئ'),
    ('face', '🧑 الوشوش'),
    ('timelapse', '🎬 تايم لابس'),
  ];

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    _searchCtrl.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    final cur = _stack.last;
    final res = await _bridge.myCloudList(
      folderId: cur.id,
      filter: _filter,
      query: _searchCtrl.text.trim(),
    );
    final st = await _bridge.myCloudStatus();
    final rd = await _bridge.myCloudRadarCheck();
    if (!mounted) return;
    setState(() {
      _status = st;
      _radar = rd;
      _loading = false;
      if (res['ok'] == true) {
        final raw = (res['items'] as List?) ?? [];
        _items = raw.map((e) => Map<String, dynamic>.from(e as Map)).toList();
        _freeGb = (res['freeGb'] as num?)?.toDouble() ?? (st['cloudFreeGb'] as num?)?.toDouble() ?? 0.0;
        _totalGb = (res['totalGb'] as num?)?.toDouble() ?? (st['cloudTotalGb'] as num?)?.toDouble() ?? 0.0;
      } else {
        _error = (res['error'] as String?) ?? 'تعذّر فتح My Cloud Home';
      }
    });
  }

  void _snack(String msg) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg)));
  }

  Future<void> _openMedia(Map<String, dynamic> it) async {
    final id = (it['id'] as String?) ?? '';
    final name = (it['name'] as String?) ?? 'ملف';
    final mime = (it['mimeType'] as String?) ?? '';
    final isVid = mime.startsWith('video') || name.toLowerCase().endsWith('.mp4');
    if (isVid) {
      final sRes = await _bridge.myCloudStreamInfo(id);
      if (sRes['ok'] == true && (sRes['url'] as String? ?? '').isNotEmpty) {
        if (!mounted) return;
        final url = sRes['url'] as String;
        final tok = (sRes['token'] as String?) ?? '';
        Navigator.of(context).push(
          MaterialPageRoute(
            builder: (_) => Theme(
              data: Fg.videoTheme(),
              child: MediaViewerScreen(
                uri: url,
                path: '',
                name: name,
                isVideo: true,
                width: 0,
                height: 0,
                httpHeaders: tok.isNotEmpty ? {'Authorization': 'Bearer $tok'} : null,
              ),
            ),
          ),
        );
        return;
      }
    }
    _snack('⏳ جاري فتح $name من الكلاود هوم...');
    final res = await _bridge.myCloudDownloadPlay(id, name);
    if (!mounted) return;
    if (res['ok'] != true) {
      _snack('❌ ${(res['error'] as String?) ?? 'فشل التحميل'}');
      return;
    }
    final path = (res['path'] as String?) ?? '';
    await Navigator.of(context).push(
      MaterialPageRoute(
        builder: (_) => Theme(
          data: Fg.videoTheme(),
          child: MediaViewerScreen(uri: '', path: path, name: name, isVideo: isVid, width: 0, height: 0),
        ),
      ),
    );
  }

  Future<void> _trimAndShare(Map<String, dynamic> it) async {
    final id = (it['id'] as String?) ?? '';
    final name = (it['name'] as String?) ?? 'clip.mp4';
    _snack('✂️ جاري تحميل وقص أول 30 ثانية للمشاركة واتساب...');
    final res = await _bridge.myCloudTrimShare(source: id, isCloudId: true, fileName: name, startMs: 0, endMs: 30000);
    if (!mounted) return;
    if (res['ok'] == true) {
      final mb = ((res['sizeMb'] as num?) ?? 0).toStringAsFixed(1);
      _snack('✅ اتقص مقطع ($mb MB) واتفتح للمشاركة');
    } else {
      _snack('❌ ${(res['error'] as String?) ?? 'تعذّر القص'}');
    }
  }

  Future<void> _analyzeAi(Map<String, dynamic> it) async {
    final id = (it['id'] as String?) ?? '';
    final name = (it['name'] as String?) ?? 'clip.mp4';
    _snack('🤖 Gemini بيفحص اللقطة وبيوصفها...');
    final res = await _bridge.myCloudAnalyzeGemini(id, name);
    if (!mounted) return;
    if (res['ok'] == true) {
      _snack('🤖 ${(res['aiNote'] as String?) ?? 'تم الحفظ'}');
      _load();
    } else {
      _snack('❌ ${(res['error'] as String?) ?? 'تعذّر التحليل'}');
    }
  }

  Future<void> _deleteItem(Map<String, dynamic> it) async {
    final id = (it['id'] as String?) ?? '';
    final name = (it['name'] as String?) ?? '';
    final needsPin = _status['hasVaultPin'] == true;
    var pin = '';
    final go = await showDialog<bool>(
      context: context,
      builder: (c) {
        final ctrl = TextEditingController();
        return AlertDialog(
          title: const Text('🗑️ حذف من الكلاود هوم؟'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text('هيتمسح "$name" نهائياً من My Cloud Home.'),
              if (needsPin) ...[
                const SizedBox(height: 10),
                TextField(
                  controller: ctrl,
                  obscureText: true,
                  keyboardType: TextInputType.number,
                  decoration: const InputDecoration(labelText: '🔒 الرقم السري للخزنة', border: OutlineInputBorder()),
                  onChanged: (v) => pin = v,
                ),
              ],
            ],
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('إلغاء')),
            FilledButton(
              style: FilledButton.styleFrom(backgroundColor: Colors.red),
              onPressed: () => Navigator.pop(c, true),
              child: const Text('امسح'),
            ),
          ],
        );
      },
    );
    if (go != true) return;
    final res = await _bridge.myCloudDelete(id, pin: pin);
    if (!mounted) return;
    if (res['ok'] == true) {
      _snack('✅ اتمسح من الكلاود هوم');
      _load();
    } else {
      _snack('❌ ${(res['error'] as String?) ?? 'فشل الحذف'}');
    }
  }

  Future<void> _showPinDialog() async {
    final oldCtrl = TextEditingController();
    final newCtrl = TextEditingController();
    final hasPin = _status['hasVaultPin'] == true;
    final ok = await showDialog<bool>(
      context: context,
      builder: (c) => AlertDialog(
        title: Text(hasPin ? '🔒 تغيير الرقم السري للخزنة' : '🔒 قفل الخزنة برقم سري'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            if (hasPin) ...[
              TextField(
                controller: oldCtrl,
                obscureText: true,
                keyboardType: TextInputType.number,
                decoration: const InputDecoration(labelText: 'الرقم السري الحالي', border: OutlineInputBorder()),
              ),
              const SizedBox(height: 10),
            ],
            TextField(
              controller: newCtrl,
              obscureText: true,
              keyboardType: TextInputType.number,
              decoration: const InputDecoration(labelText: 'الرقم السري الجديد (فاضي = إلغاء القفل)', border: OutlineInputBorder()),
            ),
          ],
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('إلغاء')),
          FilledButton(onPressed: () => Navigator.pop(c, true), child: const Text('حفظ')),
        ],
      ),
    );
    if (ok == true) {
      final done = await _bridge.myCloudSetPin(oldCtrl.text, newCtrl.text);
      if (mounted) {
        _snack(done ? '✅ اتحدث الرقم السري للخزنة' : '❌ الرقم السري القديم غلط');
        _load();
      }
    }
    oldCtrl.dispose();
    newCtrl.dispose();
  }

  static String _fmtSize(int bytes) {
    if (bytes <= 0) return '';
    if (bytes >= 1024 * 1024 * 1024) return '${(bytes / (1024 * 1024 * 1024)).toStringAsFixed(1)} GB';
    if (bytes >= 1024 * 1024) return '${(bytes / (1024 * 1024)).toStringAsFixed(1)} MB';
    return '${(bytes / 1024).round()} KB';
  }

  @override
  Widget build(BuildContext context) {
    final connected = _status['connected'] == true;
    final stalled = _radar['stalled'] == true;
    final pending = (_radar['pending'] as num?)?.toInt() ?? 0;

    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(
          title: Text(_stack.last.title, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.bold)),
          leading: IconButton(
            icon: const Icon(Icons.arrow_back),
            onPressed: () {
              if (_stack.length > 1) {
                setState(() => _stack.removeLast());
                _load();
              } else {
                Navigator.of(context).pop();
              }
            },
          ),
          actions: [
            IconButton(icon: const Icon(Icons.lock_outline), tooltip: 'قفل الخزنة', onPressed: _showPinDialog),
            IconButton(icon: const Icon(Icons.refresh), tooltip: 'تحديث', onPressed: _load),
          ],
        ),
        body: Column(
          children: [
            // شريط الحالة والمساحة والرادار
            Container(
              margin: const EdgeInsets.fromLTRB(10, 8, 10, 4),
              padding: const EdgeInsets.all(10),
              decoration: BoxDecoration(
                color: Fg.card,
                borderRadius: BorderRadius.circular(14),
                border: Border.all(color: stalled ? Fg.warn : Fg.accent.withValues(alpha: 0.3)),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      Icon(connected ? Icons.cloud_done : Icons.cloud_off, color: connected ? Fg.ok : Fg.warn, size: 20),
                      const SizedBox(width: 8),
                      Expanded(
                        child: Text(
                          connected
                              ? '${_status['deviceName'] ?? 'My Cloud Home'} • مرفوع ${((_status['uploadedMb'] as num?) ?? 0).toStringAsFixed(0)} MB'
                              : 'مش مربوط لسه — اربط الحساب من الإعدادات',
                          style: const TextStyle(fontSize: 12.5, fontWeight: FontWeight.bold),
                        ),
                      ),
                      if (_totalGb > 0)
                        Chip(
                          visualDensity: VisualDensity.compact,
                          label: Text('متاح ${_freeGb.toStringAsFixed(0)}/${_totalGb.toStringAsFixed(0)} GB', style: const TextStyle(fontSize: 11)),
                        ),
                    ],
                  ),
                  if (((_status['lastResult'] as String?) ?? '').isNotEmpty)
                    Padding(
                      padding: const EdgeInsets.only(top: 4),
                      child: Text(
                        _status['running'] == true ? '⏳ جاري الرفع الآن...' : '${_status['lastResult']}',
                        style: TextStyle(
                          fontSize: 11.5,
                          color: '${_status['lastResult']}'.contains('تعذّر') ? Fg.warn : Fg.soft,
                          fontWeight: FontWeight.w600,
                        ),
                      ),
                    ),
                  const SizedBox(height: 6),
                  Wrap(
                    spacing: 6,
                    runSpacing: 6,
                    children: [
                      FilledButton.tonalIcon(
                        onPressed: () async {
                          await _bridge.myCloudUploadNow();
                          _snack('⚡ بدأ الرفع الفوري للكلاود هوم...');
                          Future.delayed(const Duration(seconds: 3), () {
                            if (mounted) _load();
                          });
                        },
                        icon: const Icon(Icons.cloud_upload, size: 16),
                        label: Text(pending > 0 ? 'ارفع الآن ($pending)' : 'ارفع الآن', style: const TextStyle(fontSize: 12)),
                      ),
                      FilledButton.tonalIcon(
                        onPressed: () async {
                          await _bridge.packToday();
                          _snack('🎬 بدأ تجهيز ملخص اليوم (تايم لابس)');
                        },
                        icon: const Icon(Icons.movie_creation_outlined, size: 16),
                        label: const Text('تايم لابس اليوم', style: TextStyle(fontSize: 12)),
                      ),
                      Chip(
                        avatar: Icon(stalled ? Icons.warning_amber : Icons.radar, size: 16, color: stalled ? Fg.warn : Fg.ok),
                        label: Text(stalled ? '⚠️ الرادار: الرفع واقف' : '📡 الرادار شغال', style: const TextStyle(fontSize: 11)),
                      ),
                    ],
                  ),
                ],
              ),
            ),

            // بحث بالوصف أو التاريخ أو الفاتورة
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
              child: TextField(
                controller: _searchCtrl,
                decoration: InputDecoration(
                  isDense: true,
                  hintText: 'ابحث بالاسم، رقم الفاتورة، التاريخ، أو وصف Gemini...',
                  prefixIcon: const Icon(Icons.search, size: 20),
                  suffixIcon: _searchCtrl.text.isNotEmpty
                      ? IconButton(
                          icon: const Icon(Icons.clear, size: 18),
                          onPressed: () {
                            _searchCtrl.clear();
                            _load();
                          },
                        )
                      : null,
                  border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
                ),
                onSubmitted: (_) => _load(),
              ),
            ),

            // فلاتر سريعة
            SizedBox(
              height: 42,
              child: ListView(
                scrollDirection: Axis.horizontal,
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                children: [
                  for (final f in _filters)
                    Padding(
                      padding: const EdgeInsetsDirectional.only(end: 6),
                      child: ChoiceChip(
                        label: Text(f.$2, style: const TextStyle(fontSize: 12)),
                        selected: _filter == f.$1,
                        onSelected: (_) {
                          if (_filter == f.$1) return;
                          setState(() => _filter = f.$1);
                          _load();
                        },
                      ),
                    ),
                ],
              ),
            ),

            // المحتوى
            Expanded(
              child: _loading
                  ? const Center(child: CircularProgressIndicator())
                  : _error != null
                      ? Center(
                          child: Padding(
                            padding: const EdgeInsets.all(20),
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                const Icon(Icons.cloud_off, size: 48, color: Colors.orange),
                                const SizedBox(height: 10),
                                Text(_error!, textAlign: TextAlign.center),
                                const SizedBox(height: 12),
                                FilledButton.icon(onPressed: _load, icon: const Icon(Icons.refresh), label: const Text('أعد المحاولة')),
                              ],
                            ),
                          ),
                        )
                      : _items.isEmpty
                          ? const Center(child: Text('مفيش ملفات أو فولدرات مطابقة للفلتر ده.'))
                          : ListView.builder(
                              padding: const EdgeInsets.fromLTRB(10, 4, 10, 24),
                              itemCount: _items.length,
                              itemBuilder: (ctx, i) {
                                final it = _items[i];
                                final isFolder = it['isFolder'] == true;
                                final name = (it['name'] as String?) ?? 'بدون اسم';
                                final sz = _fmtSize((it['size'] as num?)?.toInt() ?? 0);
                                final aiNote = (it['aiNote'] as String?) ?? '';
                                final label = (it['label'] as String?) ?? '';
                                final mime = (it['mimeType'] as String?) ?? '';
                                final isVid = mime.startsWith('video') || name.toLowerCase().endsWith('.mp4');

                                return Card(
                                  margin: const EdgeInsets.only(bottom: 8),
                                  child: Padding(
                                    padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 8),
                                    child: Column(
                                      crossAxisAlignment: CrossAxisAlignment.start,
                                      children: [
                                        InkWell(
                                          onTap: () {
                                            if (isFolder) {
                                              setState(() {
                                                _filter = 'all';
                                                _stack.add((id: it['id'] as String?, title: name));
                                              });
                                              _load();
                                            } else {
                                              _openMedia(it);
                                            }
                                          },
                                          child: Row(
                                            children: [
                                              Icon(
                                                isFolder ? Icons.folder : (isVid ? Icons.play_circle_fill : Icons.image),
                                                color: isFolder ? Fg.accent : (isVid ? Colors.lightBlueAccent : Colors.amberAccent),
                                                size: 32,
                                              ),
                                              const SizedBox(width: 10),
                                              Expanded(
                                                child: Column(
                                                  crossAxisAlignment: CrossAxisAlignment.start,
                                                  children: [
                                                    Text(name, style: const TextStyle(fontWeight: FontWeight.bold, fontSize: 13.5)),
                                                    if (label.isNotEmpty || sz.isNotEmpty)
                                                      Text(
                                                        [if (label.isNotEmpty) label, if (sz.isNotEmpty) sz].join(' • '),
                                                        style: const TextStyle(fontSize: 11.5, color: Fg.soft),
                                                      ),
                                                    if (aiNote.isNotEmpty)
                                                      Padding(
                                                        padding: const EdgeInsets.only(top: 3),
                                                        child: Text('🤖 $aiNote', style: const TextStyle(fontSize: 11.5, color: Fg.ok)),
                                                      ),
                                                  ],
                                                ),
                                              ),
                                              if (isFolder) const Icon(Icons.chevron_left),
                                            ],
                                          ),
                                        ),
                                        if (!isFolder) ...[
                                          const SizedBox(height: 6),
                                          Wrap(
                                            spacing: 6,
                                            runSpacing: 4,
                                            children: [
                                              FilledButton.tonalIcon(
                                                onPressed: () => _openMedia(it),
                                                icon: Icon(isVid ? Icons.play_arrow : Icons.visibility, size: 16),
                                                label: const Text('تشغيل', style: TextStyle(fontSize: 11.5)),
                                              ),
                                              if (isVid)
                                                OutlinedButton.icon(
                                                  onPressed: () => _trimAndShare(it),
                                                  icon: const Icon(Icons.content_cut, size: 15),
                                                  label: const Text('30 ث واتساب', style: TextStyle(fontSize: 11.5)),
                                                ),
                                              OutlinedButton.icon(
                                                onPressed: () => _analyzeAi(it),
                                                icon: const Icon(Icons.auto_awesome, size: 15),
                                                label: const Text('وصف AI', style: TextStyle(fontSize: 11.5)),
                                              ),
                                              IconButton(
                                                icon: const Icon(Icons.delete_outline, color: Colors.redAccent, size: 20),
                                                onPressed: () => _deleteItem(it),
                                                tooltip: 'حذف',
                                              ),
                                            ],
                                          ),
                                        ],
                                      ],
                                    ),
                                  ),
                                );
                              },
                            ),
            ),
          ],
        ),
      ),
    );
  }
}
