import 'dart:typed_data';
import 'package:flutter/material.dart';
import '../theme.dart';
import '../services/hub_bridge.dart';
import 'media_viewer_screen.dart';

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

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() => _loading = true);
    final list = await _bridge.getRecentMedia();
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
  String _whenLabel(int dateMs, int durMs) {
    if (dateMs <= 0) return '';
    final s = DateTime.fromMillisecondsSinceEpoch(dateMs);
    var label = '${_two(s.month)}-${_two(s.day)} ${_two(s.hour)}:${_two(s.minute)}';
    if (durMs > 0) {
      final e = s.add(Duration(milliseconds: durMs));
      label += '→${_two(e.hour)}:${_two(e.minute)}';
    }
    return label;
  }

  Future<void> _openInApp(Map<String, dynamic> item) async {
    final deleted = await Navigator.of(context).push<bool>(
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
          ),
        ),
      ),
    );
    if (deleted == true) {
      _thumbCache.remove((item['uri'] as String?) ?? '');
      await _load();
    }
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) {
      return const Center(child: CircularProgressIndicator());
    }
    if (_media.isEmpty) {
      return Center(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Text('لا توجد صور أو فيديوهات حديثة', style: TextStyle(fontSize: 12)),
            const SizedBox(height: 8),
            ElevatedButton(onPressed: _load, child: const Text('تحديث')),
          ],
        ),
      );
    }

    return RefreshIndicator(
      onRefresh: _load,
      child: GridView.builder(
        padding: const EdgeInsets.all(6),
        gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
          crossAxisCount: 3,
          crossAxisSpacing: 4,
          mainAxisSpacing: 4,
        ),
        itemCount: _media.length,
        itemBuilder: (ctx, i) {
          final item = _media[i];
          final uri = (item['uri'] as String?) ?? '';
          final isVideo = item['isVideo'] == true;
          final dateMs = (item['dateMs'] as int?) ?? 0;
          final durMs = (item['durationMs'] as int?) ?? 0;

          return InkWell(
            onTap: () => _openInApp(item),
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
                    padding: const EdgeInsets.symmetric(horizontal: 3, vertical: 1),
                    color: Colors.black.withValues(alpha: 0.68),
                    // When it was recorded (and for videos, start → end time).
                    child: Text(
                      _whenLabel(dateMs, isVideo ? durMs : 0),
                      style: const TextStyle(fontSize: 8, color: Colors.white),
                      overflow: TextOverflow.ellipsis,
                      textAlign: TextAlign.center,
                    ),
                  ),
                ),
                if (isVideo)
                  const Positioned(
                    top: 3,
                    right: 3,
                    child: Icon(Icons.play_circle_fill, size: 18, color: Colors.white),
                  ),
              ],
            ),
          );
        },
      ),
    );
  }
}
