import 'dart:typed_data';

import 'package:flutter/material.dart';
import '../theme.dart';
import '../services/hub_bridge.dart';

/// Album of the best face shot from every visit, newest first, grouped by day.
class FacesScreen extends StatefulWidget {
  const FacesScreen({super.key});

  @override
  State<FacesScreen> createState() => _FacesScreenState();
}

class _FacesScreenState extends State<FacesScreen> {
  final bridge = HubBridge.instance;
  List<Map<String, dynamic>> faces = [];
  bool loading = true;
  final Map<String, Future<Uint8List?>> _bytes = {};

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() => loading = true);
    try {
      faces = await bridge.facesList();
    } catch (_) {
      faces = [];
    }
    if (mounted) setState(() => loading = false);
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

  Future<void> _open(Map<String, dynamic> f) async {
    final uri = f['uri'] as String;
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
                Text('${_day(d)} • ${_two(d.hour)}:${_two(d.minute)}', style: const TextStyle(fontSize: 18)),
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
      if (ok) {
        setState(() => faces.removeWhere((e) => e['uri'] == uri));
      } else if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('ما اتمسحتش')));
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    // Group by day, keeping newest-first order.
    final groups = <String, List<Map<String, dynamic>>>{};
    for (final f in faces) {
      final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
      groups.putIfAbsent(_day(d), () => []).add(f);
    }
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(
          title: const Text('ألبوم الوشوش', style: TextStyle(fontSize: 18)),
          actions: [IconButton(icon: const Icon(Icons.refresh), onPressed: _load)],
        ),
        body: loading
            ? const Center(child: CircularProgressIndicator())
            : faces.isEmpty
            ? const Padding(
                padding: EdgeInsets.all(24),
                child: Text(
                  'لسه مفيش وشوش.\n\nلما حد يدخل والمراقبة شغالة، الموبايل بياخد كذا صورة ويحتفظ بأوضح لقطة لوشه هنا.',
                  textAlign: TextAlign.center,
                  style: TextStyle(fontSize: 17, color: Fg.soft),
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
                        child: Text(
                          '${g.key} (${g.value.length})',
                          style: const TextStyle(fontSize: 18, fontWeight: FontWeight.bold),
                        ),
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
                            InkWell(
                              onTap: () => _open(f),
                              child: Stack(
                                fit: StackFit.expand,
                                children: [
                                  ClipRRect(
                                    borderRadius: BorderRadius.circular(8),
                                    child: FutureBuilder<Uint8List?>(
                                      future: _img(f['uri'] as String),
                                      builder: (_, s) => s.data == null
                                          ? Container(color: Fg.tint)
                                          : Image.memory(s.data!, fit: BoxFit.cover, gaplessPlayback: true),
                                    ),
                                  ),
                                  Positioned(
                                    left: 4,
                                    bottom: 4,
                                    child: Container(
                                      padding: const EdgeInsets.symmetric(horizontal: 5, vertical: 1),
                                      decoration: BoxDecoration(
                                        color: Colors.black54,
                                        borderRadius: BorderRadius.circular(6),
                                      ),
                                      child: Builder(
                                        builder: (_) {
                                          final d = DateTime.fromMillisecondsSinceEpoch((f['date'] as num).toInt());
                                          return Text(
                                            '${_two(d.hour)}:${_two(d.minute)}',
                                            style: const TextStyle(fontSize: 13),
                                          );
                                        },
                                      ),
                                    ),
                                  ),
                                ],
                              ),
                            ),
                        ],
                      ),
                    ],
                  ],
                ),
              ),
      ),
    );
  }
}
