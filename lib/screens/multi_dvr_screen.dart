import 'dart:async';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/hub_bridge.dart';

/// Multi-Camera Synchronized DVR Playback ("مراجعة DVR متعددة الكاميرات"):
/// Plays up to 4 cameras simultaneously (e.g. Flip + S10+ from My Cloud Home or local),
/// with synchronized timelines, event markers, per-cam audio, smart skip idle,
/// auto-advance, and tap-to-enlarge / minimize any camera like a hardware DVR.
class MultiDvrScreen extends StatefulWidget {
  const MultiDvrScreen({super.key});

  @override
  State<MultiDvrScreen> createState() => _MultiDvrScreenState();
}

class _DvrClip {
  final String name;
  final String uri;
  final String? cloudFileId;
  final int startMs; // ms since midnight
  final int durMs;
  _DvrClip({
    required this.name,
    required this.uri,
    this.cloudFileId,
    required this.startMs,
    required this.durMs,
  });
  int get endMs => startMs + durMs;
}

class _CamTrack {
  final String label;
  final Color color;
  final Map<String, List<_DvrClip>> byDay = {};
  final Map<String, List<int>> eventsByDay = {};
  int? vid;
  int curClipIdx = -1;
  int vw = 0, vh = 0;
  bool opening = false;
  bool hasSignal = false;
  bool muted = true;
  String? statusNote;

  _CamTrack({required this.label, required this.color, this.muted = true});
}

class _MultiDvrScreenState extends State<MultiDvrScreen> {
  static const _ch = MethodChannel('flip_cover_hub/vplayer');
  static const _dayMs = 86400000;
  static const _speeds = [1.0, 2.0, 4.0, 8.0];
  static const _colors = [
    Color(0xFF22C55E), // Green - Cam 1 (e.g. Flip)
    Color(0xFF38BDF8), // Blue  - Cam 2 (e.g. S10+)
    Color(0xFFF59E0B), // Amber - Cam 3
    Color(0xFFA855F7), // Purple - Cam 4
  ];

  final _bridge = HubBridge.instance;
  final List<_CamTrack> _cams = [];
  List<String> _days = [];
  int _dayIx = 0;
  bool _loading = true;
  String? _loadError;

  int _clockMs = 12 * 3600 * 1000;
  bool _playing = true;
  bool _syncLock = true;
  bool _skipIdle = true;
  double _speed = 1.0;
  int? _expandedIdx;
  bool _dragging = false;
  int _dragMs = 0;
  Timer? _poll;

  static final _clipRe = RegExp(r'FLIP_SURV_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})');

  @override
  void initState() {
    super.initState();
    SystemChrome.setPreferredOrientations(const [
      DeviceOrientation.portraitUp,
      DeviceOrientation.landscapeLeft,
      DeviceOrientation.landscapeRight,
    ]);
    _loadAll();
  }

  @override
  void dispose() {
    _poll?.cancel();
    for (final c in _cams) {
      if (c.vid != null) _ch.invokeMethod('dispose', {'id': c.vid});
    }
    SystemChrome.setPreferredOrientations(const []);
    super.dispose();
  }

  static String _two(int v) => v.toString().padLeft(2, '0');
  static String _fmtClock(int ms) {
    final s = (ms ~/ 1000).clamp(0, 86399);
    return '${_two(s ~/ 3600)}:${_two((s % 3600) ~/ 60)}:${_two(s % 60)}';
  }

  Future<void> _loadAll() async {
    setState(() {
      _loading = true;
      _loadError = null;
    });
    final tracks = <_CamTrack>[];
    final allDays = <String>{};

    // 1) Local device clips + face/event markers
    try {
      final local = await _bridge.getRecentMedia(kind: 'video', limit: 600);
      final t = _CamTrack(label: 'هذا الجهاز', color: _colors[0], muted: false);
      for (final m in local) {
        if (m['isVideo'] != true) continue;
        final name = (m['name'] as String?) ?? '';
        final g = _clipRe.firstMatch(name);
        if (g == null) continue;
        final day = '${g.group(1)}-${g.group(2)}-${g.group(3)}';
        final startMs = ((int.parse(g.group(4)!) * 60 + int.parse(g.group(5)!)) * 60 + int.parse(g.group(6)!)) * 1000;
        final dur = ((m['durationMs'] as num?)?.toInt() ?? 0).clamp(60_000, 30 * 60_000);
        t.byDay.putIfAbsent(day, () => []).add(_DvrClip(
          name: name,
          uri: (m['uri'] as String?) ?? '',
          startMs: startMs,
          durMs: dur,
        ));
        allDays.add(day);
      }
      if (t.byDay.isNotEmpty) tracks.add(t);
    } catch (_) {}

    // 2) My Cloud Home cameras (Flip, S10+, etc.) via FlipGuard/<Place>/...
    try {
      final root = await _bridge.myCloudList();
      if (root['ok'] == true) {
        final rootItems = (root['items'] as List?)?.cast<Map>() ?? const [];
        for (final folder in rootItems) {
          if (folder['isFolder'] != true) continue;
          final place = (folder['name'] as String?) ?? 'كاميرا';
          final placeId = (folder['id'] as String?) ?? '';
          if (placeId.isEmpty || place.startsWith('00_')) continue;
          final cam = _CamTrack(
            label: place,
            color: _colors[tracks.length % _colors.length],
            muted: tracks.isNotEmpty,
          );
          await _collectCloudClips(placeId, cam, allDays, depth: 0);
          if (cam.byDay.isNotEmpty && tracks.length < 4) tracks.add(cam);
        }
      }
    } catch (_) {}

    for (final t in tracks) {
      for (final list in t.byDay.values) {
        list.sort((a, b) => a.startMs.compareTo(b.startMs));
      }
    }

    final sortedDays = allDays.toList()..sort((a, b) => b.compareTo(a));
    if (!mounted) return;
    setState(() {
      _cams
        ..clear()
        ..addAll(tracks);
      _days = sortedDays;
      _dayIx = 0;
      _loading = false;
      if (tracks.isEmpty || sortedDays.isEmpty) {
        _loadError = 'لا توجد تسجيلات متاحة بعد على الجهاز أو My Cloud Home';
      }
    });

    if (tracks.isNotEmpty && sortedDays.isNotEmpty) {
      final day = sortedDays.first;
      int startClock = 12 * 3600 * 1000;
      for (final c in tracks) {
        final clips = c.byDay[day];
        if (clips != null && clips.isNotEmpty) {
          startClock = clips.last.startMs;
          break;
        }
      }
      await _seekAllToClock(startClock);
      _startPoll();
    }
  }

  Future<void> _collectCloudClips(String folderId, _CamTrack cam, Set<String> allDays, {required int depth}) async {
    if (depth > 3) return;
    final res = await _bridge.myCloudList(folderId: folderId);
    if (res['ok'] != true) return;
    final items = (res['items'] as List?)?.cast<Map>() ?? const [];
    for (final it in items) {
      final isDir = it['isFolder'] == true;
      final id = (it['id'] as String?) ?? '';
      final name = (it['name'] as String?) ?? '';
      if (isDir && id.isNotEmpty) {
        await _collectCloudClips(id, cam, allDays, depth: depth + 1);
      } else if (!isDir && name.toLowerCase().endsWith('.mp4')) {
        final g = _clipRe.firstMatch(name);
        if (g == null) continue;
        final day = '${g.group(1)}-${g.group(2)}-${g.group(3)}';
        final startMs = ((int.parse(g.group(4)!) * 60 + int.parse(g.group(5)!)) * 60 + int.parse(g.group(6)!)) * 1000;
        cam.byDay.putIfAbsent(day, () => []).add(_DvrClip(
          name: name,
          uri: '',
          cloudFileId: id,
          startMs: startMs,
          durMs: 30 * 60_000,
        ));
        allDays.add(day);
      } else if (!isDir && name.startsWith('FACE_') && name.endsWith('.jpg')) {
        final m = RegExp(r'FACE_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})').firstMatch(name);
        if (m != null) {
          final day = '${m.group(1)}-${m.group(2)}-${m.group(3)}';
          final evMs = ((int.parse(m.group(4)!) * 60 + int.parse(m.group(5)!)) * 60 + int.parse(m.group(6)!)) * 1000;
          cam.eventsByDay.putIfAbsent(day, () => []).add(evMs);
        }
      }
    }
  }

  void _startPoll() {
    _poll?.cancel();
    _poll = Timer.periodic(const Duration(milliseconds: 500), (_) async {
      if (!mounted || _dragging || _cams.isEmpty || _days.isEmpty) return;
      final masterIdx = _expandedIdx ?? 0;
      if (masterIdx < _cams.length) {
        final master = _cams[masterIdx];
        if (master.vid != null && !master.opening) {
          final st = await _ch.invokeMethod<Map>('getState', {'id': master.vid});
          if (st != null && mounted) {
            final pos = (st['posMs'] as num?)?.toInt() ?? 0;
            final dur = (st['durMs'] as num?)?.toInt() ?? 0;
            final ended = st['ended'] == true || (dur > 1000 && pos >= dur - 600);
            final day = _days[_dayIx];
            final clips = master.byDay[day] ?? const [];
            if (master.curClipIdx >= 0 && master.curClipIdx < clips.length) {
              final nextClock = (clips[master.curClipIdx].startMs + pos).clamp(0, _dayMs - 1);
              setState(() => _clockMs = nextClock);
              // Auto-advance or smart skip idle to next clip when current clip finishes
              if (ended && _playing) {
                final nextStart = _findNextClipStart(day, nextClock + 1500);
                if (nextStart != null) {
                  await _seekAllToClock(nextStart);
                }
              }
            }
          }
        }
      }
    });
  }

  int? _findNextClipStart(String day, int afterMs) {
    int? earliest;
    for (final c in _cams) {
      for (final clip in (c.byDay[day] ?? const <_DvrClip>[])) {
        if (clip.startMs >= afterMs && (earliest == null || clip.startMs < earliest)) {
          earliest = clip.startMs;
          break;
        }
      }
    }
    return earliest;
  }

  Future<void> _seekAllToClock(int targetMs) async {
    if (_days.isEmpty) return;
    int clamped = targetMs.clamp(0, _dayMs - 1);
    final day = _days[_dayIx];
    if (_skipIdle) {
      final anyHere = _cams.any((c) => (c.byDay[day] ?? const []).any((cl) => clamped >= cl.startMs && clamped <= cl.endMs));
      if (!anyHere) {
        final next = _findNextClipStart(day, clamped);
        if (next != null) clamped = next;
      }
    }
    setState(() => _clockMs = clamped);
    await Future.wait(_cams.map((cam) => _seekCamToClock(cam, day, clamped)));
  }

  Future<void> _seekCamToClock(_CamTrack cam, String day, int targetMs) async {
    final clips = cam.byDay[day] ?? const [];
    int idx = -1;
    for (int i = 0; i < clips.length; i++) {
      if (targetMs >= clips[i].startMs && targetMs <= clips[i].endMs) {
        idx = i;
        break;
      }
    }
    if (idx < 0) {
      if (cam.vid != null) await _ch.invokeMethod('pause', {'id': cam.vid});
      if (mounted) {
        setState(() {
          cam.curClipIdx = -1;
          cam.hasSignal = false;
          cam.statusNote = 'لا يوجد تسجيل في هذا التوقيت';
        });
      }
      return;
    }

    final clip = clips[idx];
    final offsetMs = (targetMs - clip.startMs).clamp(0, clip.durMs);
    if (cam.curClipIdx == idx && cam.vid != null) {
      await _ch.invokeMethod('seekTo', {'id': cam.vid, 'ms': offsetMs, 'exact': false});
      if (_playing) await _ch.invokeMethod('play', {'id': cam.vid});
      if (mounted) setState(() => cam.hasSignal = true);
      return;
    }

    if (cam.opening) return;
    cam.opening = true;
    try {
      String uri = clip.uri;
      Map<String, String>? headers;
      if (uri.isEmpty && clip.cloudFileId != null) {
        final info = await _bridge.myCloudStreamInfo(clip.cloudFileId!);
        if (info['ok'] == true) {
          uri = (info['url'] as String?) ?? '';
          final tok = (info['token'] as String?) ?? '';
          if (tok.isNotEmpty) headers = {'Authorization': 'Bearer $tok'};
        }
      }
      if (uri.isEmpty) {
        if (mounted) setState(() => cam.statusNote = 'تعذر فتح الملف');
        return;
      }
      final old = cam.vid;
      if (old != null) await _ch.invokeMethod('dispose', {'id': old});
      final r = await _ch.invokeMethod<Map>('create', {
        'uri': uri,
        if (headers != null) 'headers': headers,
      });
      final vid = (r?['id'] as num?)?.toInt();
      if (vid == null || !mounted) return;
      cam.vid = vid;
      cam.curClipIdx = idx;
      cam.hasSignal = true;
      cam.statusNote = null;
      await _ch.invokeMethod('setVolume', {'id': vid, 'volume': cam.muted ? 0.0 : 1.0});
      await _ch.invokeMethod('setSpeed', {'id': vid, 'speed': _speed});
      if (offsetMs > 1000) {
        await _ch.invokeMethod('seekTo', {'id': vid, 'ms': offsetMs, 'exact': false});
      }
      if (!_playing) await _ch.invokeMethod('pause', {'id': vid});
      if (mounted) setState(() {});
    } finally {
      cam.opening = false;
    }
  }

  Future<void> _toggleMute(int idx) async {
    final cam = _cams[idx];
    final nextMuted = !cam.muted;
    setState(() => cam.muted = nextMuted);
    if (cam.vid != null) {
      await _ch.invokeMethod('setVolume', {'id': cam.vid, 'volume': nextMuted ? 0.0 : 1.0});
    }
  }

  Future<void> _togglePlay() async {
    final next = !_playing;
    setState(() => _playing = next);
    for (final c in _cams) {
      if (c.vid != null) {
        await _ch.invokeMethod(next ? 'play' : 'pause', {'id': c.vid});
      }
    }
  }

  Future<void> _cycleSpeed() async {
    final idx = _speeds.indexOf(_speed);
    final next = _speeds[(idx + 1) % _speeds.length];
    setState(() => _speed = next);
    for (final c in _cams) {
      if (c.vid != null) {
        await _ch.invokeMethod('setSpeed', {'id': c.vid, 'speed': next});
      }
    }
  }

  void _copySyncTimestamp() {
    final day = _days.isEmpty ? '' : _days[_dayIx];
    final summary = '$day ${_fmtClock(_clockMs)} — ' +
        _cams.map((c) => '${c.label}: ${c.hasSignal ? "متاح" : "فراغ"}').join(' | ');
    Clipboard.setData(ClipboardData(text: summary));
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(content: Text('📋 تم نسخ توقيت المراجعة: $summary')),
    );
  }

  @override
  Widget build(BuildContext context) {
    final day = _days.isEmpty ? '' : _days[_dayIx];
    return Scaffold(
      backgroundColor: const Color(0xFF0B0F17),
      appBar: AppBar(
        backgroundColor: const Color(0xFF111827),
        foregroundColor: Colors.white,
        title: const Text('🎬 مراجعة DVR متزامنة', style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700)),
        actions: [
          if (_days.isNotEmpty)
            DropdownButton<int>(
              value: _dayIx,
              dropdownColor: const Color(0xFF1F2937),
              underline: const SizedBox.shrink(),
              style: const TextStyle(color: Colors.white, fontSize: 12),
              items: List.generate(_days.length, (i) => DropdownMenuItem(value: i, child: Text(_days[i]))),
              onChanged: (v) async {
                if (v == null) return;
                setState(() => _dayIx = v);
                final first = _cams.first.byDay[_days[v]]?.firstOrNull?.startMs ?? 12 * 3600 * 1000;
                await _seekAllToClock(first);
              },
            ),
          IconButton(
            tooltip: _skipIdle ? 'تخطي الفراغات شغال' : 'تخطي الفراغات مقفول',
            icon: Icon(Icons.skip_next_rounded, color: _skipIdle ? Colors.amber : Colors.grey),
            onPressed: () => setState(() => _skipIdle = !_skipIdle),
          ),
          IconButton(
            tooltip: _syncLock ? 'المزامنة شغالة' : 'مزامنة مفصولة',
            icon: Icon(_syncLock ? Icons.link : Icons.link_off, color: _syncLock ? const Color(0xFF22C55E) : Colors.grey),
            onPressed: () => setState(() => _syncLock = !_syncLock),
          ),
        ],
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : _loadError != null
              ? Center(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Text(_loadError!, style: const TextStyle(color: Colors.white70, fontSize: 15), textAlign: TextAlign.center),
                  ),
                )
              : Column(
                  children: [
                    Expanded(
                      child: _expandedIdx != null && _expandedIdx! < _cams.length
                          ? _buildCamTile(_cams[_expandedIdx!], _expandedIdx!, expanded: true)
                          : GridView.builder(
                              padding: const EdgeInsets.all(6),
                              gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
                                crossAxisCount: _cams.length <= 1 ? 1 : 2,
                                childAspectRatio: _cams.length <= 2 ? 0.85 : 1.15,
                                mainAxisSpacing: 6,
                                crossAxisSpacing: 6,
                              ),
                              itemCount: _cams.length,
                              itemBuilder: (_, i) => _buildCamTile(_cams[i], i, expanded: false),
                            ),
                    ),
                    _buildTimelinePanel(day),
                  ],
                ),
    );
  }

  Widget _buildCamTile(_CamTrack cam, int idx, {required bool expanded}) {
    return GestureDetector(
      onTap: () => setState(() => _expandedIdx = expanded ? null : idx),
      child: Container(
        decoration: BoxDecoration(
          color: Colors.black,
          borderRadius: BorderRadius.circular(10),
          border: Border.all(color: cam.color.withValues(alpha: 0.7), width: 1.5),
        ),
        clipBehavior: Clip.antiAlias,
        child: Stack(
          fit: StackFit.expand,
          children: [
            if (cam.vid != null && cam.hasSignal)
              FittedBox(
                fit: BoxFit.contain,
                child: SizedBox(
                  width: cam.vw > 0 ? cam.vw.toDouble() : 720,
                  height: cam.vh > 0 ? cam.vh.toDouble() : 1280,
                  child: Texture(textureId: cam.vid!),
                ),
              )
            else
              Center(
                child: Text(
                  cam.statusNote ?? 'جاري التحميل...',
                  style: const TextStyle(color: Colors.white54, fontSize: 12),
                  textAlign: TextAlign.center,
                ),
              ),
            Positioned(
              top: 6,
              left: 8,
              right: 8,
              child: Row(
                children: [
                  Container(
                    padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
                    decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(6)),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Container(width: 8, height: 8, decoration: BoxDecoration(color: cam.color, shape: BoxShape.circle)),
                        const SizedBox(width: 6),
                        Text(cam.label, style: const TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w600)),
                      ],
                    ),
                  ),
                  const Spacer(),
                  GestureDetector(
                    onTap: () => _toggleMute(idx),
                    child: Container(
                      padding: const EdgeInsets.all(4),
                      margin: const EdgeInsets.only(right: 6),
                      decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(6)),
                      child: Icon(cam.muted ? Icons.volume_off : Icons.volume_up, color: cam.muted ? Colors.white54 : Colors.amber, size: 16),
                    ),
                  ),
                  Container(
                    padding: const EdgeInsets.all(4),
                    decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(6)),
                    child: Icon(expanded ? Icons.fullscreen_exit : Icons.fullscreen, color: Colors.white, size: 16),
                  ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _buildTimelinePanel(String day) {
    final displayMs = _dragging ? _dragMs : _clockMs;
    return Container(
      color: const Color(0xFF111827),
      padding: const EdgeInsets.fromLTRB(12, 8, 12, 12),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            children: [
              Text(_fmtClock(displayMs), style: const TextStyle(color: Colors.white, fontSize: 15, fontWeight: FontWeight.bold, fontFeatures: [FontFeature.tabularFigures()])),
              const SizedBox(width: 8),
              IconButton(onPressed: _copySyncTimestamp, icon: const Icon(Icons.copy_all, color: Colors.white70, size: 18), tooltip: 'نسخ التوقيت'),
              const Spacer(),
              IconButton(onPressed: () => _seekAllToClock(_clockMs - 60_000), icon: const Icon(Icons.fast_rewind, color: Colors.white70, size: 20)),
              IconButton(onPressed: () => _seekAllToClock(_clockMs - 10_000), icon: const Icon(Icons.replay_10, color: Colors.white, size: 22)),
              IconButton(
                onPressed: _togglePlay,
                icon: Icon(_playing ? Icons.pause_circle_filled : Icons.play_circle_filled, color: const Color(0xFF22C55E), size: 36),
              ),
              IconButton(onPressed: () => _seekAllToClock(_clockMs + 10_000), icon: const Icon(Icons.forward_10, color: Colors.white, size: 22)),
              IconButton(onPressed: () => _seekAllToClock(_clockMs + 60_000), icon: const Icon(Icons.fast_forward, color: Colors.white70, size: 20)),
              TextButton(
                onPressed: _cycleSpeed,
                child: Text('${_speed.toInt()}x', style: const TextStyle(color: Colors.amber, fontWeight: FontWeight.bold)),
              ),
            ],
          ),
          for (int i = 0; i < _cams.length; i++) _buildTrackBar(_cams[i], i, day, displayMs),
        ],
      ),
    );
  }

  Widget _buildTrackBar(_CamTrack cam, int idx, String day, int displayMs) {
    final clips = cam.byDay[day] ?? const [];
    final events = cam.eventsByDay[day] ?? const [];
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 3),
      child: Row(
        children: [
          SizedBox(
            width: 68,
            child: Text(cam.label, maxLines: 1, overflow: TextOverflow.ellipsis, style: TextStyle(color: cam.color, fontSize: 11, fontWeight: FontWeight.w600)),
          ),
          Expanded(
            child: LayoutBuilder(
              builder: (_, box) {
                final w = box.maxWidth;
                void scrub(double dx) {
                  final ms = ((dx / w).clamp(0.0, 1.0) * _dayMs).round();
                  setState(() {
                    _dragging = true;
                    _dragMs = ms;
                  });
                }

                Future<void> endScrub() async {
                  final target = _dragMs;
                  setState(() => _dragging = false);
                  if (_syncLock) {
                    await _seekAllToClock(target);
                  } else {
                    await _seekCamToClock(cam, day, target);
                  }
                }

                return GestureDetector(
                  onHorizontalDragStart: (d) => scrub(d.localPosition.dx),
                  onHorizontalDragUpdate: (d) => scrub(d.localPosition.dx),
                  onHorizontalDragEnd: (_) => endScrub(),
                  onTapDown: (d) async {
                    final ms = ((d.localPosition.dx / w).clamp(0.0, 1.0) * _dayMs).round();
                    if (_syncLock) {
                      await _seekAllToClock(ms);
                    } else {
                      await _seekCamToClock(cam, day, ms);
                    }
                  },
                  child: Container(
                    height: 20,
                    decoration: BoxDecoration(color: const Color(0xFF1F2937), borderRadius: BorderRadius.circular(4)),
                    child: CustomPaint(
                      painter: _TrackPainter(clips: clips, events: events, color: cam.color, clockMs: displayMs, dayMs: _dayMs),
                    ),
                  ),
                );
              },
            ),
          ),
        ],
      ),
    );
  }
}

class _TrackPainter extends CustomPainter {
  final List<_DvrClip> clips;
  final List<int> events;
  final Color color;
  final int clockMs;
  final int dayMs;

  _TrackPainter({required this.clips, required this.events, required this.color, required this.clockMs, required this.dayMs});

  @override
  void paint(Canvas canvas, Size size) {
    final segPaint = Paint()..color = color.withValues(alpha: 0.65);
    for (final c in clips) {
      final l = (c.startMs / dayMs) * size.width;
      final r = (c.endMs / dayMs) * size.width;
      canvas.drawRect(Rect.fromLTRB(l, 2, (r - l < 2 ? l + 2 : r), size.height - 2), segPaint);
    }
    final evPaint = Paint()..color = const Color(0xFFFACC15);
    for (final ev in events) {
      final x = (ev / dayMs) * size.width;
      canvas.drawRect(Rect.fromLTRB(x - 1, 0, x + 1, 5), evPaint);
    }
    final cx = (clockMs / dayMs) * size.width;
    canvas.drawLine(Offset(cx, 0), Offset(cx, size.height), Paint()..color = Colors.white..strokeWidth = 2);
  }

  @override
  bool shouldRepaint(covariant _TrackPainter old) => old.clockMs != clockMs || old.clips != clips || old.events != events;
}
