import 'dart:typed_data';

import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';

/// Grid size: must match CctvPrefs.ZONE_COLS / ZONE_ROWS on the Android side.
const int kZoneCols = 12;
const int kZoneRows = 12;

/// Paint the areas to watch with a finger, over a photo from the camera.
/// Saved as a 12x12 string of '0'/'1' (row by row); '' = the whole picture.
class ZonesScreen extends StatefulWidget {
  final String initial;
  const ZonesScreen({super.key, required this.initial});

  @override
  State<ZonesScreen> createState() => _ZonesScreenState();
}

class _ZonesScreenState extends State<ZonesScreen> {
  final bridge = HubBridge.instance;
  late List<bool> cells;
  Uint8List? photo;
  double aspect = 3 / 4;
  bool loading = true;
  bool fresh = false;
  bool erase = false;
  bool dirty = false;

  @override
  void initState() {
    super.initState();
    final z = widget.initial;
    cells = List.generate(kZoneCols * kZoneRows, (i) => z.length == kZoneCols * kZoneRows && z[i] == '1');
    _loadPhoto();
  }

  Future<void> _loadPhoto() async {
    setState(() => loading = true);
    try {
      final res = await bridge.zoneSnapshot();
      final bytes = res['jpeg'] as Uint8List?;
      if (bytes != null) {
        final img = await decodeImageFromList(bytes);
        aspect = img.width / img.height;
      }
      if (!mounted) return;
      setState(() {
        photo = bytes;
        fresh = res['fresh'] == true;
      });
    } catch (_) {
    } finally {
      if (mounted) setState(() => loading = false);
    }
  }

  void _paint(Offset p, Size size) {
    final c = (p.dx / size.width * kZoneCols).floor();
    final r = (p.dy / size.height * kZoneRows).floor();
    if (c < 0 || r < 0 || c >= kZoneCols || r >= kZoneRows) return;
    final i = r * kZoneCols + c;
    if (cells[i] == !erase) return;
    setState(() {
      cells[i] = !erase;
      dirty = true;
    });
  }

  String get encoded => cells.contains(true) ? cells.map((b) => b ? '1' : '0').join() : '';

  Future<void> _save() async {
    await bridge.saveCctvConfig({'zones': encoded});
    if (!mounted) return;
    setState(() => dirty = false);
    // Let PopScope see canPop == true before leaving.
    WidgetsBinding.instance.addPostFrameCallback((_) {
      if (mounted) Navigator.of(context).pop(encoded);
    });
  }

  Future<bool> _confirmLeave() async {
    if (!dirty) return true;
    final r = await showDialog<bool>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('تخرج من غير ما تحفظ؟'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('لأ، استنى')),
          FilledButton(onPressed: () => Navigator.pop(c, true), child: const Text('اخرج')),
        ],
      ),
    );
    return r == true;
  }

  @override
  Widget build(BuildContext context) {
    final count = cells.where((b) => b).length;
    return PopScope(
      canPop: !dirty,
      onPopInvokedWithResult: (didPop, _) async {
        if (didPop) return;
        if (await _confirmLeave() && context.mounted) Navigator.of(context).pop();
      },
      child: Directionality(
        textDirection: TextDirection.rtl,
        child: Scaffold(
          appBar: AppBar(
            title: const Text('مناطق المراقبة', style: TextStyle(fontSize: 18)),
            actions: [
              IconButton(tooltip: 'صورة جديدة', icon: const Icon(Icons.refresh), onPressed: loading ? null : _loadPhoto),
            ],
          ),
          body: ListView(
            padding: const EdgeInsets.all(12),
            children: [
              Text(
                count == 0 ? 'دلوقتي: الصورة كلها متراقبة' : 'دلوقتي: $count مربع متراقب (الأخضر)',
                style: const TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
              ),
              const SizedBox(height: 4),
              const Text(
                'امسح بصباعك على المكان اللي يهمك (الباب، الخزنة، الكاشير). '
                'الإنذار هيجي لما حد يدخل جوّه الأخضر بس.',
                style: TextStyle(fontSize: 15, color: Colors.white70),
              ),
              const SizedBox(height: 10),
              Center(
                child: ConstrainedBox(
                  constraints: BoxConstraints(maxHeight: MediaQuery.of(context).size.height * 0.62),
                  child: AspectRatio(
                    aspectRatio: aspect,
                    child: LayoutBuilder(
                      builder: (context, box) {
                        final size = Size(box.maxWidth, box.maxHeight);
                        // The grid is in picture coordinates: never mirror it for RTL.
                        return Directionality(
                          textDirection: TextDirection.ltr,
                          child: GestureDetector(
                            onPanStart: (d) => _paint(d.localPosition, size),
                            onPanUpdate: (d) => _paint(d.localPosition, size),
                            onTapDown: (d) => _paint(d.localPosition, size),
                            child: ClipRRect(
                              borderRadius: BorderRadius.circular(10),
                              child: Stack(
                                fit: StackFit.expand,
                                children: [
                                  if (photo != null)
                                    Image.memory(photo!, fit: BoxFit.fill, gaplessPlayback: true)
                                  else
                                    Container(color: Colors.white10),
                                  CustomPaint(painter: _GridPainter(cells)),
                                  if (loading) const Center(child: CircularProgressIndicator()),
                                ],
                              ),
                            ),
                          ),
                        );
                      },
                    ),
                  ),
                ),
              ),
              if (!loading && photo == null)
                const Padding(
                  padding: EdgeInsets.only(top: 8),
                  child: Text(
                    '⚠️ شغّل المراقبة الأول عشان صورة الكاميرا تظهر هنا، وبعدين دوس 🔄 فوق.',
                    style: TextStyle(fontSize: 15, color: Colors.amber),
                  ),
                )
              else if (!loading && !fresh)
                const Padding(
                  padding: EdgeInsets.only(top: 8),
                  child: Text(
                    'دي آخر صورة اتشافت. لو حرّكت الموبايل شغّل المراقبة ودوس 🔄.',
                    style: TextStyle(fontSize: 13, color: Colors.white60),
                  ),
                ),
              const SizedBox(height: 12),
              SegmentedButton<bool>(
                segments: const [
                  ButtonSegment(value: false, icon: Icon(Icons.brush), label: Text('ارسم', style: TextStyle(fontSize: 16))),
                  ButtonSegment(value: true, icon: Icon(Icons.auto_fix_off), label: Text('امسح', style: TextStyle(fontSize: 16))),
                ],
                selected: {erase},
                onSelectionChanged: (s) => setState(() => erase = s.first),
              ),
              const SizedBox(height: 10),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      icon: const Icon(Icons.crop_free),
                      label: const Text('الصورة كلها', style: TextStyle(fontSize: 15)),
                      onPressed: () => setState(() {
                        cells = List.filled(kZoneCols * kZoneRows, false);
                        dirty = true;
                      }),
                    ),
                  ),
                  const SizedBox(width: 10),
                  Expanded(
                    child: FilledButton.icon(
                      icon: const Icon(Icons.check),
                      label: const Text('احفظ', style: TextStyle(fontSize: 16)),
                      onPressed: _save,
                    ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _GridPainter extends CustomPainter {
  final List<bool> cells;
  _GridPainter(this.cells);

  @override
  void paint(Canvas canvas, Size size) {
    final cw = size.width / kZoneCols;
    final ch = size.height / kZoneRows;
    final any = cells.contains(true);
    final on = Paint()..color = Colors.greenAccent.withValues(alpha: 0.38);
    final off = Paint()..color = Colors.black.withValues(alpha: any ? 0.35 : 0.0);
    for (var r = 0; r < kZoneRows; r++) {
      for (var c = 0; c < kZoneCols; c++) {
        final rect = Rect.fromLTWH(c * cw, r * ch, cw, ch);
        canvas.drawRect(rect, cells[r * kZoneCols + c] ? on : off);
      }
    }
    final line = Paint()
      ..color = Colors.white.withValues(alpha: 0.25)
      ..strokeWidth = 1;
    for (var c = 1; c < kZoneCols; c++) {
      canvas.drawLine(Offset(c * cw, 0), Offset(c * cw, size.height), line);
    }
    for (var r = 1; r < kZoneRows; r++) {
      canvas.drawLine(Offset(0, r * ch), Offset(size.width, r * ch), line);
    }
  }

  @override
  bool shouldRepaint(covariant _GridPainter old) => true;
}
