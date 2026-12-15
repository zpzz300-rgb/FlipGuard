import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/hub_bridge.dart';

/// "اليوم كله فيديو واحد": every recording of a day laid on one 00:00–24:00 timeline.
/// Drag anywhere on the bar, play straight through (the next clip starts by itself),
/// fast-forward up to 64×, jump clip to clip, or ±10 s / 1 min / 10 min.
class DayPlayerScreen extends StatefulWidget {
  const DayPlayerScreen({super.key});

  @override
  State<DayPlayerScreen> createState() => _DayPlayerScreenState();
}

class _Clip {
  final String uri;
  final int startMs; // ms since midnight of the day
  final int durMs;
  _Clip(this.uri, this.startMs, this.durMs);
  int get endMs => startMs + durMs;
}

class _DayPlayerScreenState extends State<DayPlayerScreen> {
  static const _ch = MethodChannel('flip_cover_hub/vplayer');
  static const _dayMs = 86400000;
  static const _speeds = [1.0, 2.0, 4.0, 8.0, 16.0, 32.0, 64.0];

  final _bridge = HubBridge.instance;
  final Map<String, List<_Clip>> _byDay = {};
  List<String> _days = []; // newest first, "yyyy-mm-dd"
  int _dayIx = 0;
  bool _loading = true;

  int? _vid; // texture id of the clip now playing
  int _cur = -1; // index in the current day's clips
  int _posMs = 0; // inside the current clip
  bool _playing = true;
  bool _opening = false;
  double _speed = 1.0;
  int _vw = 0, _vh = 0, _rot = 0;
  int _quarterTurns = 0;
  int _orientMode = 0; // 0=auto(all 4), 1=landscapeLeft, 2=landscapeRight, 3=portrait
  bool _fillCrop = false;
  bool _showOverlay = true;
  bool _peopleOnly = false;
  List<(int, int)> _peopleSegs = const [];
  String? _toast;
  Timer? _poll, _toastTimer, _jump, _hideTimer;
  bool _dragging = false;
  int _dragMs = 0;

  List<_Clip> get _clips => _days.isEmpty ? const [] : (_byDay[_days[_dayIx]] ?? const []);

  @override
  void initState() {
    super.initState();
    SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
    SystemChrome.setPreferredOrientations(const [
      DeviceOrientation.portraitUp,
      DeviceOrientation.landscapeLeft,
      DeviceOrientation.landscapeRight,
      DeviceOrientation.portraitDown,
    ]);
    _kickHide();
    _load();
  }

  @override
  void dispose() {
    _poll?.cancel();
    _toastTimer?.cancel();
    _jump?.cancel();
    _hideTimer?.cancel();
    final id = _vid;
    if (id != null) _ch.invokeMethod('dispose', {'id': id});
    SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    SystemChrome.setPreferredOrientations(const []);
    super.dispose();
  }

  void _kickHide() {
    _hideTimer?.cancel();
    _hideTimer = Timer(const Duration(seconds: 4), () {
      if (mounted && _playing && !_dragging) setState(() => _showOverlay = false);
    });
  }

  Future<void> _cycleOrientation() async {
    final next = (_orientMode + 1) % 4;
    setState(() => _orientMode = next);
    await SystemChrome.setPreferredOrientations(switch (next) {
      1 => const [DeviceOrientation.landscapeLeft],
      2 => const [DeviceOrientation.landscapeRight],
      3 => const [DeviceOrientation.portraitUp],
      _ => const [
        DeviceOrientation.portraitUp,
        DeviceOrientation.landscapeLeft,
        DeviceOrientation.landscapeRight,
        DeviceOrientation.portraitDown,
      ],
    });
    _say(switch (next) {
      1 => '📱 يمين',
      2 => '📱 شمال',
      3 => '📱 طولي',
      _ => '🔄 تلقائي (يمين وشمال)',
    });
    _kickHide();
  }

  static String _two(int v) => v.toString().padLeft(2, '0');

  Future<void> _load() async {
    final list = await _bridge.getRecentMedia(kind: 'video', limit: 1500);
    final re = RegExp(r'^FLIP_SURV_(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})');
    // (day key, start ms-of-day, duration or 0, uri)
    final raw = <(String, int, int, String)>[];
    for (final m in list) {
      if (m['isVideo'] != true) continue;
      // The start time comes from the file name: on older Android the gallery's "date" is when
      // the file was finished, which put every clip one chunk (30 min) too late.
      final g = re.firstMatch((m['name'] as String?) ?? '');
      if (g == null) continue; // surveillance clips only
      int p(int i) => int.parse(g.group(i)!);
      final startMs = ((p(4) * 60 + p(5)) * 60 + p(6)) * 1000;
      final key = '${g.group(1)}-${g.group(2)}-${g.group(3)}';
      raw.add((key, startMs, (m['durationMs'] as num?)?.toInt() ?? 0, (m['uri'] as String?) ?? ''));
    }
    raw.sort((a, b) => a.$1 == b.$1 ? a.$2.compareTo(b.$2) : a.$1.compareTo(b.$1));
    for (var i = 0; i < raw.length; i++) {
      final r = raw[i];
      var dur = r.$3;
      if (dur <= 0) {
        // No length stored for this file: it lasts until the next clip begins (max 1 h), or one chunk.
        final nextSame = i + 1 < raw.length && raw[i + 1].$1 == r.$1;
        dur = nextSame ? (raw[i + 1].$2 - r.$2).clamp(1000, 3600000) : 30 * 60000;
      }
      (_byDay[r.$1] ??= []).add(_Clip(r.$4, r.$2, dur));
    }    for (final l in _byDay.values) {
      l.sort((a, b) => a.startMs.compareTo(b.startMs));
    }
    _days = _byDay.keys.toList()..sort((a, b) => b.compareTo(a));
    if (!mounted) return;
    setState(() => _loading = false);
    if (_clips.isNotEmpty) await _openClip(0, 0);
  }

  void _say(String t) {
    _toastTimer?.cancel();
    setState(() => _toast = t);
    _toastTimer = Timer(const Duration(milliseconds: 1600), () {
      if (mounted) setState(() => _toast = null);
    });
  }

  Future<dynamic> _call(String m, [Map<String, dynamic>? a]) async {
    final id = _vid;
    if (id == null) return null;
    try {
      return await _ch.invokeMethod(m, {'id': id, ...?a});
    } catch (_) {
      return null;
    }
  }

  /// Opens clip [i] of the day and starts it at [atMs]; the old player is released after the new one is up.
  Future<void> _openClip(int i, int atMs) async {
    if (_opening || i < 0 || i >= _clips.length || defaultTargetPlatform != TargetPlatform.android) return;
    _opening = true;
    final old = _vid;
    try {
      final r = await _ch.invokeMethod<Map>('create', {'uri': _clips[i].uri});
      final id = (r?['id'] as num?)?.toInt();
      if (id == null || !mounted) {
        if (id != null) _ch.invokeMethod('dispose', {'id': id});
        return;
      }
      _vid = id;
      _cur = i;
      _posMs = atMs;
      await _applySpeed();
      if (atMs > 0) await _call('seekTo', {'ms': atMs, 'exact': _speed < 8});
      if (_playing) await _call('play');
      if (old != null) _ch.invokeMethod('dispose', {'id': old});
      _poll ??= Timer.periodic(const Duration(milliseconds: 250), (_) => _tick());
      if (mounted) setState(() {});
      if (old == null || _peopleSegs.isEmpty) await _loadActivityMarkers();
    } catch (e) {
      _say('تعذّر تشغيل الفيديو');
    } finally {
      _opening = false;
    }
  }

  Future<void> _loadActivityMarkers() async {
    if (_days.isEmpty) return;
    final dayStr = _days[_dayIx];
    final parts = dayStr.split('-');
    if (parts.length != 3) return;
    final midnight = DateTime(int.parse(parts[0]), int.parse(parts[1]), int.parse(parts[2])).millisecondsSinceEpoch;
    final res = await _bridge.dayActivity(dayStr);
    final raw = (res['seg'] as List?) ?? const [];
    final list = <(int, int)>[];
    for (final item in raw) {
      if (item is List && item.length >= 2) {
        final s = ((item[0] as num).toInt() - midnight).clamp(0, _dayMs);
        final e = ((item[1] as num).toInt() - midnight).clamp(0, _dayMs);
        if (e >= s) list.add((s, e));
      }
    }
    if (mounted) setState(() => _peopleSegs = list);
  }

  Future<void> _tick() async {
    if (_vid == null || _opening) return;
    final st = await _call('getState');
    if (st is! Map || !mounted) return;
    final pos = (st['positionMs'] as num?)?.toInt() ?? 0;
    final ended = st['ended'] == true;
    setState(() {
      if (!_dragging) _posMs = pos;
      _vw = (st['width'] as num?)?.toInt() ?? 0;
      _vh = (st['height'] as num?)?.toInt() ?? 0;
      _rot = (st['rotation'] as num?)?.toInt() ?? 0;
    });
    if (_peopleOnly && _playing && !ended && _peopleSegs.isNotEmpty) {
      final now = _nowDayMs;
      final inPeople = _peopleSegs.any((s) => now >= s.$1 - 2000 && now <= s.$2 + 4000);
      if (!inPeople) {
        final nextSeg = _peopleSegs.where((s) => s.$1 > now).firstOrNull;
        if (nextSeg != null && nextSeg.$1 - now > 5000) {
          _say('⏩ قفزنا للحركة التالية');
          await _seekDay(nextSeg.$1);
          return;
        }
      }
    }
    if (ended && _playing) await _next(auto: true);
  }

  Future<void> _next({bool auto = false}) async {
    if (_cur + 1 < _clips.length) {
      final gap = _clips[_cur + 1].startMs - _clips[_cur].endMs;
      if (auto && gap > 60000) _say('قفزنا فجوة ${(gap / 60000).round()} دقيقة');
      await _openClip(_cur + 1, 0);
    } else if (_dayIx > 0) {
      // Cross into the newer day smoothly.
      await _changeDay(-1);
    } else if (auto) {
      setState(() => _playing = false);
      _say('خلص اليوم');
    } else {
      _say('ده آخر مقطع');
    }
  }

  Future<void> _prev() async {
    if (_posMs > 3000) {
      await _call('seekTo', {'ms': 0, 'exact': true});
    } else if (_cur > 0) {
      await _openClip(_cur - 1, 0);
    } else if (_dayIx + 1 < _days.length) {
      await _changeDay(1, jumpToLast: true);
    } else {
      _say('ده أول مقطع');
    }
  }

  /// Jump to a time of day: inside a clip, or to the start of the next one after a gap.
  Future<void> _seekDay(int tMs) async {
    final cs = _clips;
    if (cs.isEmpty) return;
    tMs = tMs.clamp(0, _dayMs - 1);
    var ix = cs.indexWhere((c) => tMs >= c.startMs && tMs < c.endMs);
    var at = 0;
    if (ix >= 0) {
      at = tMs - cs[ix].startMs;
    } else {
      ix = cs.indexWhere((c) => c.startMs > tMs);
      if (ix < 0) ix = cs.length - 1;
      _say('مفيش تسجيل في الوقت ده، رحت لأقرب فيديو');
    }
    if (ix == _cur) {
      await _call('seekTo', {'ms': at, 'exact': _speed < 8});
    } else {
      await _openClip(ix, at);
    }
  }

  int get _nowDayMs => _cur < 0 || _cur >= _clips.length ? 0 : _clips[_cur].startMs + _posMs;

  Future<void> _skip(int deltaMs) => _seekDay(_nowDayMs + deltaMs);

  Future<void> _applySpeed() async {
    _jump?.cancel();
    // The player itself goes up to 8×; beyond that it samples the footage by hopping ahead
    // (like a DVR), so the phone doesn't decode every frame and stays cool.
    final real = _speed > 8 ? 8.0 : _speed;
    await _call('setSpeed', {'speed': real});
    if (_speed > 8) {
      final hop = ((_speed - 8) * 250).round(); // extra media-ms to skip every 250 ms
      _jump = Timer.periodic(const Duration(milliseconds: 250), (_) {
        if (_playing && !_opening) _call('seekTo', {'ms': _posMs + hop, 'exact': false});
      });
    }
  }

  Future<void> _setSpeed(double s) async {
    setState(() => _speed = s);
    await _applySpeed();
    _say('${s.toStringAsFixed(0)}×');
  }

  Future<void> _togglePlay() async {
    setState(() => _playing = !_playing);
    await _call(_playing ? 'play' : 'pause');
  }

  Future<void> _changeDay(int delta, {bool jumpToLast = false}) async {
    final n = _dayIx + delta;
    if (n < 0 || n >= _days.length) return;
    _dayIx = n;
    _peopleSegs = const [];
    final old = _vid;
    _vid = null;
    _cur = -1;
    if (old != null) _ch.invokeMethod('dispose', {'id': old});
    setState(() {});
    await _loadActivityMarkers();
    if (_clips.isNotEmpty) await _openClip(jumpToLast ? _clips.length - 1 : 0, 0);
  }

  String _clock(int dayMs) {
    final s = (dayMs ~/ 1000).clamp(0, 86399);
    return '${_two(s ~/ 3600)}:${_two((s % 3600) ~/ 60)}:${_two(s % 60)}';
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) {
      return const Scaffold(backgroundColor: Colors.black, body: Center(child: CircularProgressIndicator()));
    }
    if (_days.isEmpty) {
      return Scaffold(
        backgroundColor: Colors.black,
        appBar: AppBar(backgroundColor: Colors.black, title: const Text('اليوم كله')),
        body: const Center(child: Text('مفيش تسجيلات لسه', style: TextStyle(color: Colors.white70, fontSize: 18))),
      );
    }
    final shown = _dragging ? _dragMs : _nowDayMs;
    final day = _days[_dayIx];
    final w = _vw > 0 ? _vw.toDouble() : 16.0;
    final h = _vh > 0 ? _vh.toDouble() : 9.0;
    return Scaffold(
      backgroundColor: Colors.black,
      body: Stack(
        children: [
          Positioned.fill(
            child: GestureDetector(
              behavior: HitTestBehavior.opaque,
              onTap: () {
                setState(() => _showOverlay = !_showOverlay);
                if (_showOverlay) _kickHide();
              },
              child: InteractiveViewer(
                minScale: 1.0,
                maxScale: 8.0,
                child: _vid == null
                    ? const SizedBox.shrink()
                    : SizedBox.expand(
                        child: FittedBox(
                          fit: _fillCrop ? BoxFit.cover : BoxFit.contain,
                          clipBehavior: Clip.hardEdge,
                          child: RotatedBox(
                            quarterTurns: (_quarterTurns + (_rot ~/ 90)) % 4,
                            child: SizedBox(width: w, height: h, child: Texture(textureId: _vid!)),
                          ),
                        ),
                      ),
              ),
            ),
          ),
          if (_showOverlay)
            Positioned(
              top: 0,
              left: 0,
              right: 0,
              child: SafeArea(
                bottom: false,
                child: Container(
                  color: Colors.black.withValues(alpha: 0.55),
                  padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                  child: Row(
                    children: [
                      IconButton(
                        icon: const Icon(Icons.arrow_back, color: Colors.white),
                        onPressed: () => Navigator.of(context).pop(),
                      ),
                      Container(
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                        decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(10)),
                        child: Text(
                          '$day  ${_clock(shown)}',
                          textDirection: TextDirection.ltr,
                          style: const TextStyle(color: Colors.white, fontSize: 14, fontWeight: FontWeight.bold, fontFeatures: [FontFeature.tabularFigures()]),
                        ),
                      ),
                      const Spacer(),
                      IconButton(
                        icon: const Icon(Icons.rotate_right, color: Colors.white),
                        tooltip: 'تدوير 90°',
                        onPressed: () {
                          setState(() => _quarterTurns = (_quarterTurns + 1) % 4);
                          _kickHide();
                        },
                      ),
                      IconButton(
                        icon: Icon(_peopleOnly ? Icons.directions_run : Icons.skip_next_outlined, color: _peopleOnly ? Colors.amberAccent : Colors.white),
                        tooltip: 'الناس والحركة فقط',
                        onPressed: () {
                          setState(() => _peopleOnly = !_peopleOnly);
                          _say(_peopleOnly ? '⏩ وضع الناس والحركة فقط' : '🎬 عرض اليوم كله');
                          _kickHide();
                        },
                      ),
                      IconButton(
                        icon: const Icon(Icons.screen_rotation, color: Colors.white),
                        tooltip: 'تدوير الشاشة يمين/شمال',
                        onPressed: _cycleOrientation,
                      ),
                      IconButton(
                        icon: Icon(_fillCrop ? Icons.fit_screen : Icons.aspect_ratio, color: _fillCrop ? Colors.pinkAccent : Colors.white),
                        tooltip: 'ملء / احتواء',
                        onPressed: () {
                          setState(() => _fillCrop = !_fillCrop);
                          _say(_fillCrop ? 'ملء الشاشة كامل' : 'عرض كامل');
                          _kickHide();
                        },
                      ),
                    ],
                  ),
                ),
              ),
            ),
          if (_showOverlay)
            Positioned(
              left: 0,
              right: 0,
              bottom: 0,
              child: SafeArea(
                top: false,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [_timeline(shown), _controls()],
                ),
              ),
            ),
          if (_toast != null)
            Center(
              child: Container(
                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 10),
                decoration: BoxDecoration(color: Colors.black87, borderRadius: BorderRadius.circular(12)),
                child: Text(_toast!, style: const TextStyle(color: Colors.white, fontSize: 16)),
              ),
            ),
        ],
      ),
    );
  }

  Widget _timeline(int shown) {
    return LayoutBuilder(
      builder: (context, c) {
        final w = c.maxWidth;
        int toMs(double dx) => ((dx / w) * _dayMs).round().clamp(0, _dayMs - 1);
        return GestureDetector(
          behavior: HitTestBehavior.opaque,
          onHorizontalDragStart: (d) => setState(() {
            _dragging = true;
            _dragMs = toMs(d.localPosition.dx);
          }),
          onHorizontalDragUpdate: (d) => setState(() => _dragMs = toMs(d.localPosition.dx)),
          onHorizontalDragEnd: (_) async {
            final t = _dragMs;
            setState(() => _dragging = false);
            await _seekDay(t);
          },
          onTapUp: (d) => _seekDay(toMs(d.localPosition.dx)),
          child: SizedBox(
            height: 74,
            width: double.infinity,
            child: CustomPaint(painter: _DayBarPainter(_clips, _peopleSegs, shown, _dayMs)),
          ),
        );
      },
    );
  }

  Widget _controls() {
    Widget btn(IconData i, String tip, VoidCallback f, {double size = 28}) =>
        IconButton(icon: Icon(i, color: Colors.white, size: size), tooltip: tip, onPressed: f);
    Widget skip(String label, int ms) => TextButton(
          style: TextButton.styleFrom(foregroundColor: Colors.white, minimumSize: const Size(44, 36), padding: const EdgeInsets.symmetric(horizontal: 6)),
          onPressed: () => _skip(ms),
          child: Text(label, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold)),
        );
    return Container(
      color: const Color(0xCC111827),
      padding: const EdgeInsets.fromLTRB(6, 4, 6, 8),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [
              btn(Icons.chevron_right, 'اليوم اللي قبله', () => _changeDay(1), size: 30),
              btn(Icons.skip_previous, 'الفيديو اللي فات', _prev),
              btn(Icons.replay_10, '10 ثواني ورا', () => _skip(-10000)),
              IconButton(
                iconSize: 44,
                icon: Icon(_playing ? Icons.pause_circle_filled : Icons.play_circle_fill, color: Colors.white),
                onPressed: _togglePlay,
              ),
              btn(Icons.forward_10, '10 ثواني قدام', () => _skip(10000)),
              btn(Icons.skip_next, 'الفيديو اللي بعده', () => _next()),
              btn(Icons.chevron_left, 'اليوم اللي بعده', () => _changeDay(-1), size: 30),
            ],
          ),
          Row(
            mainAxisAlignment: MainAxisAlignment.center,
            children: [skip('-10د', -600000), skip('-1د', -60000), skip('+1د', 60000), skip('+10د', 600000)],
          ),
          SizedBox(
            height: 40,
            child: ListView(
              scrollDirection: Axis.horizontal,
              shrinkWrap: true,
              children: [
                for (final s in _speeds)
                  Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 3),
                    child: ChoiceChip(
                      label: Text('${s.toStringAsFixed(0)}×', style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold)),
                      selected: _speed == s,
                      onSelected: (_) => _setSpeed(s),
                    ),
                  ),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class _DayBarPainter extends CustomPainter {
  final List<_Clip> clips;
  final List<(int, int)> peopleSegs;
  final int nowMs;
  final int dayMs;
  _DayBarPainter(this.clips, this.peopleSegs, this.nowMs, this.dayMs);

  @override
  void paint(Canvas canvas, Size size) {
    final w = size.width;
    final bar = RRect.fromRectAndRadius(Rect.fromLTWH(0, 22, w, 30), const Radius.circular(6));
    canvas.drawRRect(bar, Paint()..color = const Color(0xFF1F2937));
    canvas.save();
    canvas.clipRRect(bar);
    final green = Paint()..color = const Color(0xFF22C55E);
    for (final c in clips) {
      final x1 = c.startMs / dayMs * w;
      final x2 = c.endMs / dayMs * w;
      canvas.drawRect(Rect.fromLTRB(x1, 22, (x2 > x1 + 1.5 ? x2 : x1 + 1.5), 52), green);
    }
    // علامات ملونة: أصفر للناس/الحركة، وأحمر لحركة بالليل (<7 أو >=23).
    final yellow = Paint()..color = const Color(0xFFFACC15);
    final red = Paint()..color = const Color(0xFFEF4444);
    for (final s in peopleSegs) {
      final x1 = s.$1 / dayMs * w;
      final x2 = (s.$2 / dayMs * w).clamp(x1 + 2.0, w);
      final h = (s.$1 ~/ 3600000);
      final isNight = h < 7 || h >= 23;
      canvas.drawRect(Rect.fromLTRB(x1, 22, x2, 34), isNight ? red : yellow);
    }
    canvas.restore();
    // Hour ticks and labels (every 3 h).
    final tick = Paint()..color = Colors.white24;
    for (var h = 0; h <= 24; h++) {
      final x = h / 24 * w;
      canvas.drawLine(Offset(x, 52), Offset(x, h % 3 == 0 ? 60 : 56), tick);
      if (h % 3 == 0 && h < 24) {
        final tp = TextPainter(
          text: TextSpan(text: h.toString().padLeft(2, '0'), style: const TextStyle(color: Colors.white54, fontSize: 11)),
          textDirection: TextDirection.ltr,
        )..layout();
        tp.paint(canvas, Offset(x + 2, 58));
      }
    }
    // Playhead.
    final px = (nowMs / dayMs * w).clamp(0.0, w);
    canvas.drawLine(Offset(px, 10), Offset(px, 56), Paint()..color = Colors.white..strokeWidth = 2.5);
    canvas.drawCircle(Offset(px, 10), 6, Paint()..color = Colors.white);
  }

  @override
  bool shouldRepaint(_DayBarPainter o) => o.nowMs != nowMs || o.clips != clips || o.peopleSegs != peopleSegs;
}
