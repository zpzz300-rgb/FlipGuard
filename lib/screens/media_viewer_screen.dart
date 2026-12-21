import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import '../theme.dart';
import 'package:flutter/services.dart';
import '../services/hub_bridge.dart';

class MediaViewerScreen extends StatefulWidget {
  final String uri;
  final String path;
  final String name;
  final bool isVideo;
  final int width;
  final int height;
  final List<Map<String, dynamic>> playlist;
  final int initialIndex;
  final Map<String, String>? httpHeaders;

  const MediaViewerScreen({
    super.key,
    required this.uri,
    required this.path,
    required this.name,
    required this.isVideo,
    required this.width,
    required this.height,
    this.playlist = const [],
    this.initialIndex = 0,
    this.httpHeaders,
  });

  @override
  State<MediaViewerScreen> createState() => _MediaViewerScreenState();
}

class _MediaViewerScreenState extends State<MediaViewerScreen> {
  static const _ch = MethodChannel('flip_cover_hub/vplayer');

  // Remembered for the next video opened in this session.
  static double _keepVolume = 1.0;
  static bool _keepMuted = false;
  static double _keepSpeed = 1.0;

  int? _vid;
  Timer? _pollTimer;
  Timer? _hideTimer;
  Timer? _flashTimer;

  bool _isPlaying = true;
  bool _ended = false;
  int _posMs = 0;
  int _durMs = 0;
  int _vw = 0, _vh = 0, _rot = 0;
  double _speed = 1.0;
  double _volume = 1.0;
  bool _muted = false;
  bool _hasAudio = true;
  String? _error;
  bool _dragging = false;

  bool _full = true;
  bool _fillCrop = false;
  int _orientMode = 0; // 0=auto(all 4), 1=landscapeLeft, 2=landscapeRight, 3=portrait
  bool _autoNext = true;
  bool _anyDeleted = false;
  bool _controls = true;
  double? _holdRestoreSpeed;
  double _zoom = 1.0;
  Offset? _doubleTapPos;
  String? _flash;

  late final List<Map<String, dynamic>> _items;
  int _curIdx = 0;

  Map<String, dynamic>? get _curItem =>
      (_curIdx >= 0 && _curIdx < _items.length) ? _items[_curIdx] : null;
  String get _curUri => (_curItem?['uri'] as String?) ?? widget.uri;
  String get _curPath => (_curItem?['path'] as String?) ?? widget.path;
  String get _curName => (_curItem?['name'] as String?) ?? widget.name;
  bool get _curIsVideo => _curItem != null ? (_curItem!['isVideo'] == true) : widget.isVideo;
  int get _curW => (_curItem?['width'] as int?) ?? widget.width;
  int get _curH => (_curItem?['height'] as int?) ?? widget.height;
  bool get _hasPrev => _curIdx > 0;
  bool get _hasNext => _curIdx + 1 < _items.length;

  // Swipe gestures (like the well-known phone players): right half ↕ volume, left half ↕
  // picture light, ↔ seek. Only with one finger and no zoom, so pinch/pan still work.
  static double _keepBright = 0;
  double _bright = 0; // -0.6 (darker) .. 1.0 (much lighter): night recordings are dark
  int _sysCur = 0, _sysMax = 15;
  int _pointers = 0;
  Offset? _swStart;
  String? _swAxis; // 'v' or 'h' once decided
  bool _swLeft = false;
  double _swBase = 0;
  int _swTarget = 0;
  IconData? _hudIcon;
  String? _hudText;
  double? _hudValue; // 0..1 bar under the text
  Timer? _hudTimer;

  final _tc = TransformationController();

  int _quarterTurns = 0;
  Uint8List? _imageBytes;
  bool _loadingImage = false;
  int? _clipStartMs;
  bool _busyClip = false;
  String? _toastMsg;

  static const _speeds = [0.1, 0.25, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 6.0, 8.0, 10.0, 12.0, 14.0, 16.0];

  @override
  void initState() {
    super.initState();
    _items = widget.playlist.map((e) => Map<String, dynamic>.from(e)).toList();
    _curIdx = _items.isEmpty ? 0 : widget.initialIndex.clamp(0, _items.length - 1);
    _tc.addListener(() {
      final z = _tc.value.getMaxScaleOnAxis();
      if ((z - _zoom).abs() > 0.01 && mounted) setState(() => _zoom = z);
    });
    SystemChrome.setEnabledSystemUIMode(SystemUiMode.immersiveSticky);
    SystemChrome.setPreferredOrientations(const [
      DeviceOrientation.portraitUp,
      DeviceOrientation.landscapeLeft,
      DeviceOrientation.landscapeRight,
      DeviceOrientation.portraitDown,
    ]);
    _kickHide();
    if (_curIsVideo) {
      _openVideo();
    } else {
      _loadPhoto();
    }
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    _hideTimer?.cancel();
    _flashTimer?.cancel();
    _hudTimer?.cancel();
    final id = _vid;
    if (id != null) _ch.invokeMethod('dispose', {'id': id});
    SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    SystemChrome.setPreferredOrientations(const []);
    _tc.dispose();
    super.dispose();
  }

  // ---------------------------------------------------------------- player

  Future<void> _openVideo() async {
    if (defaultTargetPlatform != TargetPlatform.android) return;
    try {
      final r = await _ch.invokeMethod<Map>('create', {
        'uri': _curUri,
        if (widget.httpHeaders != null) 'headers': widget.httpHeaders,
      });
      final id = (r?['id'] as num?)?.toInt();
      if (id == null || !mounted) {
        if (id != null) _ch.invokeMethod('dispose', {'id': id});
        return;
      }
      setState(() {
        _vid = id;
        _posMs = 0;
        _durMs = 0;
        _vw = 0;
        _vh = 0;
        _rot = 0;
        _ended = false;
        _isPlaying = true;
        _error = null;
        _clipStartMs = null;
        _volume = _keepVolume;
        _muted = _keepMuted;
        _speed = _keepSpeed;
        _bright = _keepBright;
      });
      _readSysVol();
      await _applyVolume();
      if (_speed != 1.0) await _call('setSpeed', {'speed': _speed});
      _pollTimer ??= Timer.periodic(const Duration(milliseconds: 250), (_) => _poll());
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
    }
  }

  Future<void> _openClipAt(int index) async {
    if (index < 0 || index >= _items.length) return;
    final oldVid = _vid;
    setState(() {
      _curIdx = index;
      _vid = null;
      _imageBytes = null;
      _error = null;
      _posMs = 0;
      _durMs = 0;
      _ended = false;
      _clipStartMs = null;
    });
    _tc.value = Matrix4.identity();
    if (oldVid != null) _ch.invokeMethod('dispose', {'id': oldVid});
    if (_items.length > 1) _showToast('${index + 1} / ${_items.length} • $_curName');
    _kickHide();
    if (_curIsVideo) {
      await _openVideo();
    } else {
      await _loadPhoto();
    }
  }

  Future<dynamic> _call(String m, [Map<String, dynamic>? args]) async {
    final id = _vid;
    if (id == null) return null;
    try {
      return await _ch.invokeMethod(m, {'id': id, ...?args});
    } catch (_) {
      return null;
    }
  }

  Future<void> _poll() async {
    final st = await _call('getState');
    if (st is! Map || !mounted) return;
    final wasEnded = _ended;
    final nowEnded = st['ended'] == true;
    setState(() {
      if (!_dragging) _posMs = (st['positionMs'] as num?)?.toInt() ?? 0;
      _durMs = (st['durationMs'] as num?)?.toInt() ?? 0;
      _isPlaying = st['playWhenReady'] == true && !nowEnded;
      _ended = nowEnded;
      _vw = (st['width'] as num?)?.toInt() ?? 0;
      _vh = (st['height'] as num?)?.toInt() ?? 0;
      _rot = (st['rotation'] as num?)?.toInt() ?? 0;
      _hasAudio = st['hasAudio'] != false;
      _error = st['error'] as String?;
    });
    if (!wasEnded && nowEnded && _autoNext && _hasNext) {
      await _openClipAt(_curIdx + 1);
    }
  }

  Future<void> _applyVolume() => _call('setVolume', {'volume': _muted ? 0.0 : _volume});

  Future<void> _readSysVol() async {
    try {
      final r = await _ch.invokeMethod<Map>('getSysVol');
      _sysCur = (r?['cur'] as num?)?.toInt() ?? _sysCur;
      _sysMax = ((r?['max'] as num?)?.toInt() ?? _sysMax).clamp(1, 100);
    } catch (_) {}
  }

  /// 0..1 = the phone's media volume, 1..2 = extra boost inside the player (up to 200%).
  double _level() => _muted ? 0 : (_volume > 1.0 ? _volume : _sysCur / _sysMax);

  void _setLevel(double l) {
    l = l.clamp(0.0, 2.0);
    final sys = l <= 1.0 ? (l * _sysMax).round() : _sysMax;
    final vol = l <= 1.0 ? 1.0 : l;
    if (sys != _sysCur) {
      _sysCur = sys;
      _ch.invokeMethod('setSysVol', {'v': sys});
    }
    if (vol != _volume || _muted) {
      _volume = vol;
      _muted = false;
      _applyVolume();
    }
    _keepVolume = _volume;
    _keepMuted = false;
  }

  // ------------------------------------------------------------------ swipes

  void _hud3(IconData icon, String text, double? value) {
    _hudTimer?.cancel();
    setState(() {
      _hudIcon = icon;
      _hudText = text;
      _hudValue = value;
    });
  }

  void _hudHideSoon() {
    _hudTimer?.cancel();
    _hudTimer = Timer(const Duration(milliseconds: 700), () {
      if (mounted) setState(() => _hudText = null);
    });
  }

  void _swDown(PointerDownEvent e) {
    _pointers++;
    if (_pointers == 1) {
      _swStart = e.localPosition;
      _swAxis = null;
      if (_curIsVideo) _readSysVol(); // the volume keys may have changed it
    } else {
      _swCancel(); // second finger = pinch zoom, not a swipe
    }
  }

  void _swUp() {
    _pointers = (_pointers - 1).clamp(0, 10);
    if (_swAxis == 'h') {
      _call('seekTo', {'ms': _swTarget, 'exact': true});
      _dragging = false;
    }
    if (_swAxis == 'v' && _swLeft) _keepBright = _bright;
    if (_swAxis != null) _hudHideSoon();
    _swAxis = null;
    _swStart = null;
  }

  void _swCancel() {
    if (_swAxis == 'h') _dragging = false;
    if (_swAxis != null) _hudHideSoon();
    _swAxis = null;
    _swStart = null;
  }

  void _swMove(PointerMoveEvent e, Size box) {
    final start = _swStart;
    if (start == null || _pointers != 1 || !_curIsVideo || _zoom > 1.05 || _holdRestoreSpeed != null) return;
    final d = e.localPosition - start;
    if (_swAxis == null) {
      if (d.distance < 18) return;
      _swAxis = d.dx.abs() > d.dy.abs() ? 'h' : 'v';
      _swLeft = start.dx < box.width / 2;
      if (_swAxis == 'h') {
        _swBase = _posMs.toDouble();
        _dragging = true;
      } else {
        _swBase = _swLeft ? _bright : _level();
      }
      _kickHide();
    }
    if (_swAxis == 'h') {
      // Full width = up to 3 minutes (less for short videos), finger right = forward.
      final span = _durMs > 0 ? _durMs.clamp(20000, 180000) : 60000;
      final t = (_swBase + d.dx / box.width * span).round().clamp(0, _durMs > 0 ? _durMs : 1 << 30);
      _swTarget = t;
      _call('seekTo', {'ms': t, 'exact': false});
      final delta = ((t - _swBase) / 1000).round();
      setState(() => _posMs = t);
      _hud3(delta >= 0 ? Icons.fast_forward : Icons.fast_rewind,
          '${delta >= 0 ? '+' : '-'}${_fmtMs(delta.abs() * 1000)}   ${_fmtMs(t)}', _durMs > 0 ? t / _durMs : null);
    } else {
      final frac = -d.dy / (box.height * 0.85);
      if (_swLeft) {
        final b = (_swBase + frac * 1.6).clamp(-0.6, 1.0);
        setState(() => _bright = b);
        _hud3(b >= 0 ? Icons.wb_sunny : Icons.nights_stay, 'الإضاءة ${b >= 0 ? '+' : ''}${(b * 100).round()}%', (b + 0.6) / 1.6);
      } else {
        _setLevel(_swBase + frac * 2.0);
        final l = _level();
        setState(() {});
        _hud3(l == 0 ? Icons.volume_off : Icons.volume_up,
            l > 1.0 ? 'الصوت ${(l * 100).round()}% (تعلية زيادة)' : 'الصوت ${(l * 100).round()}%', l / 2);
      }
    }
  }

  ColorFilter _lightFilter(double b) {
    final g = b >= 0 ? 1 + b * 1.3 : 1 + b * 0.8;
    final o = b >= 0 ? b * 28 : 0.0;
    return ColorFilter.matrix(<double>[g, 0, 0, 0, o, 0, g, 0, 0, o, 0, 0, g, 0, o, 0, 0, 0, 1, 0]);
  }

  Future<void> _setSpeed(double s, {bool remember = true}) async {
    setState(() => _speed = s);
    if (remember) _keepSpeed = s;
    await _call('setSpeed', {'speed': s});
  }

  Future<void> _togglePlay() async {
    final r = await _call('togglePlayPause');
    if (mounted && r is bool) setState(() => _isPlaying = r);
    _kickHide();
  }

  void _seekBy(int ms) {
    _call('seekBy', {'deltaMs': ms});
    setState(() => _posMs = (_posMs + ms).clamp(0, _durMs > 0 ? _durMs : 1 << 30));
    _kickHide();
  }

  void _frame(int dir) {
    _call('frameStep', {'dir': dir});
    setState(() => _isPlaying = false);
    _kickHide();
  }

  // ------------------------------------------------------- screen & gestures

  Future<void> _setFull(bool on) async {
    setState(() {
      _full = on;
      _controls = true;
    });
    await SystemChrome.setEnabledSystemUIMode(on ? SystemUiMode.immersiveSticky : SystemUiMode.edgeToEdge);
    _kickHide();
  }

  Future<void> _cycleOrientation() async {
    final next = (_orientMode + 1) % 4;
    setState(() => _orientMode = next);
    final list = switch (next) {
      1 => const [DeviceOrientation.landscapeLeft],
      2 => const [DeviceOrientation.landscapeRight],
      3 => const [DeviceOrientation.portraitUp],
      _ => const [
        DeviceOrientation.portraitUp,
        DeviceOrientation.landscapeLeft,
        DeviceOrientation.landscapeRight,
        DeviceOrientation.portraitDown,
      ],
    };
    await SystemChrome.setPreferredOrientations(list);
    final label = switch (next) {
      1 => '📱↔ بالعرض يمين',
      2 => '📱↔ بالعرض شمال',
      3 => '📱 طولي',
      _ => '🔄 دوران تلقائي (يمين وشمال)',
    };
    _showToast(label);
    _kickHide();
  }

  void _kickHide() {
    _hideTimer?.cancel();
    if (!_full) return;
    _hideTimer = Timer(const Duration(milliseconds: 3500), () {
      if (mounted && _full && _isPlaying && !_dragging) setState(() => _controls = false);
    });
  }

  void _showFlash(String s) {
    _flashTimer?.cancel();
    setState(() => _flash = s);
    _flashTimer = Timer(const Duration(milliseconds: 700), () {
      if (mounted) setState(() => _flash = null);
    });
  }

  void _onTap() {
    if (_full) {
      setState(() => _controls = !_controls);
      if (_controls) _kickHide();
    } else if (_curIsVideo) {
      _togglePlay();
    }
  }

  void _onDoubleTap(Size box) {
    final p = _doubleTapPos ?? box.center(Offset.zero);
    if (_zoom > 1.05) {
      _tc.value = Matrix4.identity();
      return;
    }
    final fx = p.dx / box.width;
    if (_curIsVideo && fx < 0.33) {
      _seekBy(-10000);
      _showFlash('⏪ 10ث');
    } else if (_curIsVideo && fx > 0.67) {
      _seekBy(10000);
      _showFlash('10ث ⏩');
    } else {
      const s = 2.5;
      _tc.value = Matrix4.identity()
        ..translateByDouble(-p.dx * (s - 1), -p.dy * (s - 1), 0, 1)
        ..scaleByDouble(s, s, 1, 1);
    }
  }

  void _holdStart() {
    if (!_curIsVideo || _zoom > 1.05) return;
    _holdRestoreSpeed = _speed;
    final s = _speed < 2 ? 2.0 : (_speed * 2).clamp(2.0, 16.0);
    _setSpeed(s, remember: false);
  }

  void _holdEnd() {
    final r = _holdRestoreSpeed;
    if (r == null) return;
    _holdRestoreSpeed = null;
    _setSpeed(r, remember: false);
  }

  // ------------------------------------------------------------------ misc

  void _showToast(String msg) {
    if (!mounted) return;
    setState(() => _toastMsg = msg);
    Future.delayed(const Duration(seconds: 2), () {
      if (mounted && _toastMsg == msg) setState(() => _toastMsg = null);
    });
  }

  Future<void> _loadPhoto() async {
    setState(() => _loadingImage = true);
    final bytes = await HubBridge.instance.getMediaBytes(_curUri);
    if (mounted) {
      setState(() {
        _imageBytes = bytes;
        _loadingImage = false;
      });
    }
  }

  String _fmtMs(int ms) {
    final totalSec = (ms / 1000).floor().clamp(0, 359999);
    final h = totalSec ~/ 3600;
    final m = ((totalSec % 3600) ~/ 60).toString().padLeft(2, '0');
    final s = (totalSec % 60).toString().padLeft(2, '0');
    return h > 0 ? '$h:$m:$s' : '$m:$s';
  }

  String _fmtSpeed(double s) => s == s.roundToDouble() ? '${s.toInt()}x' : '${s}x';

  Future<void> _takeSnapshot() async {
    final res = await HubBridge.instance.saveVideoSnapshot(_curUri, _posMs);
    _showToast(res.startsWith('OK:') ? 'تم حفظ اللقطة في الاستوديو' : 'تعذر حفظ اللقطة: $res');
  }

  Future<void> _toggleClipRecord() async {
    if (_busyClip) return;
    if (_clipStartMs == null) {
      setState(() => _clipStartMs = _posMs);
      _showToast('بدأ قص المقطع من ${_fmtMs(_posMs)} — اضغط تاني للحفظ');
    } else {
      final start = _clipStartMs!;
      final end = _posMs;
      setState(() {
        _clipStartMs = null;
        _busyClip = true;
      });
      final res = await HubBridge.instance.clipVideoSegment(
        _curUri,
        start < end ? start : end,
        end > start ? end : start + 1000,
      );
      if (mounted) {
        setState(() => _busyClip = false);
        _showToast(res.startsWith('OK:') ? 'تم حفظ المقطع المسجل في الاستوديو' : 'فشل القص: $res');
      }
    }
  }

  // ----------------------------------------------------------------- build

  @override
  Widget build(BuildContext context) {
    final overlay = _full;
    final showBars = !overlay || _controls || !_curIsVideo;
    return PopScope(
      canPop: false,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop) Navigator.of(context).pop(_anyDeleted);
      },
      child: Directionality(
        textDirection: TextDirection.rtl,
        child: Scaffold(
          backgroundColor: Colors.black,
          body: overlay
              ? Stack(children: [
                  Positioned.fill(child: _viewer()),
                  if (showBars) Positioned(top: 0, left: 0, right: 0, child: SafeArea(bottom: false, child: _topBar(true))),
                  if (showBars && _curIsVideo)
                    Positioned(left: 0, right: 0, bottom: 0, child: SafeArea(top: false, child: _bottomPanel(true))),
                  ..._hud(),
                ])
              : SafeArea(
                  child: Stack(children: [
                    Column(children: [
                      _topBar(false),
                      Expanded(child: Stack(children: [Positioned.fill(child: _viewer()), ..._hud()])),
                      if (_curIsVideo) _bottomPanel(false),
                    ]),
                  ]),
                ),
        ),
      ),
    );
  }

  List<Widget> _hud() {
    return [
      if (_hudText != null)
        Center(
          child: IgnorePointer(
            child: Container(
              width: 210,
              padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
              decoration: BoxDecoration(color: Colors.black.withValues(alpha: 0.72), borderRadius: BorderRadius.circular(18)),
              child: Column(
                mainAxisSize: MainAxisSize.min,
                children: [
                  Icon(_hudIcon, size: 30, color: Colors.white),
                  const SizedBox(height: 6),
                  Text(_hudText!,
                      textDirection: TextDirection.rtl,
                      textAlign: TextAlign.center,
                      style: const TextStyle(fontSize: 14, color: Colors.white, fontWeight: FontWeight.w600)),
                  if (_hudValue != null) ...[
                    const SizedBox(height: 8),
                    ClipRRect(
                      borderRadius: BorderRadius.circular(4),
                      child: LinearProgressIndicator(
                        value: _hudValue!.clamp(0.0, 1.0),
                        minHeight: 5,
                        color: Fg.pinkOnVideo,
                        backgroundColor: Colors.white24,
                      ),
                    ),
                  ],
                ],
              ),
            ),
          ),
        ),
      if (_flash != null)
        Center(
          child: Container(
            padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
            decoration: BoxDecoration(color: Colors.black54, borderRadius: BorderRadius.circular(20)),
            child: Text(_flash!, style: const TextStyle(fontSize: 18, color: Colors.white)),
          ),
        ),
      if (_holdRestoreSpeed != null)
        Positioned(
          top: 56,
          left: 0,
          right: 0,
          child: Center(child: _pill('⏩ ${_fmtSpeed(_speed)} طول ما صباعك دايس')),
        ),
      if (_zoom > 1.05)
        Positioned(
          top: _full ? 60 : 8,
          left: 8,
          child: GestureDetector(
            onTap: () => _tc.value = Matrix4.identity(),
            child: _pill('🔍 ${_zoom.toStringAsFixed(1)}x  ✕'),
          ),
        ),
      if (_curIsVideo && _vid != null && _vw == 0 && _error == null)
        const Center(child: CircularProgressIndicator()),
      if (_error != null)
        Center(child: _pill('تعذر تشغيل الفيديو: $_error')),
      if (_toastMsg != null)
        Positioned(
          top: 46,
          left: 16,
          right: 16,
          child: Center(child: _pill(_toastMsg!, border: true)),
        ),
    ];
  }

  Widget _pill(String s, {bool border = false}) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
        decoration: BoxDecoration(
          color: Colors.black87,
          borderRadius: BorderRadius.circular(12),
          border: border ? Border.all(color: Fg.pinkOnVideo) : null,
        ),
        child: Text(s, style: const TextStyle(fontSize: 12, color: Colors.white)),
      );

  Widget _viewer() {
    Widget content;
    if (_curIsVideo) {
      final id = _vid;
      if (id == null) {
        content = const SizedBox.shrink();
      } else {
        final w = _vw > 0 ? _vw.toDouble() : 16.0;
        final h = _vh > 0 ? _vh.toDouble() : 9.0;
        content = RotatedBox(
          quarterTurns: (_rot ~/ 90) % 4,
          child: SizedBox(
            width: w,
            height: h,
            child: _bright.abs() < 0.01
                ? Texture(textureId: id)
                : ColorFiltered(colorFilter: _lightFilter(_bright), child: Texture(textureId: id)),
          ),
        );
      }
    } else {
      content = _loadingImage
          ? const CircularProgressIndicator()
          : (_imageBytes != null
              ? Image.memory(_imageBytes!, fit: _fillCrop ? BoxFit.cover : BoxFit.contain)
              : (_curPath.isNotEmpty && File(_curPath).existsSync()
                  ? Image.file(File(_curPath), fit: _fillCrop ? BoxFit.cover : BoxFit.contain)
                  : const Icon(Icons.broken_image, size: 48, color: Colors.white54)));
    }
    return LayoutBuilder(builder: (context, c) {
      final box = Size(c.maxWidth, c.maxHeight);
      final rotatedChild = RotatedBox(quarterTurns: _quarterTurns, child: content);
      final fitted = (_curIsVideo && _vid != null)
          ? SizedBox.expand(
              child: FittedBox(
                fit: _fillCrop ? BoxFit.cover : BoxFit.contain,
                clipBehavior: Clip.hardEdge,
                child: rotatedChild,
              ),
            )
          : SizedBox(width: box.width, height: box.height, child: Center(child: rotatedChild));
      return ClipRect(
        child: Listener(
          // Raw pointers: watching doesn't steal anything from zoom/tap/double-tap.
          onPointerDown: _swDown,
          onPointerMove: (e) => _swMove(e, box),
          onPointerUp: (_) => _swUp(),
          onPointerCancel: (_) => _swUp(),
          child: GestureDetector(
            behavior: HitTestBehavior.opaque,
            onTap: _onTap,
            onDoubleTapDown: (d) => _doubleTapPos = d.localPosition,
            onDoubleTap: () => _onDoubleTap(box),
            onLongPressStart: (_) => _holdStart(),
            onLongPressEnd: (_) => _holdEnd(),
            child: InteractiveViewer(
              transformationController: _tc,
              minScale: 1.0,
              maxScale: 10.0,
              child: SizedBox(width: box.width, height: box.height, child: fitted),
            ),
          ),
        ),
      );
    });
  }

  Widget _iconBtn(IconData icon, VoidCallback onTap, {Color? color, String? tip, double size = 20}) => IconButton(
        icon: Icon(icon, size: size, color: color),
        padding: EdgeInsets.zero,
        constraints: const BoxConstraints(minWidth: 34, minHeight: 34),
        tooltip: tip,
        onPressed: onTap,
      );

  Widget _topBar(bool overlay) {
    final posTag = _items.length > 1 ? '[${_curIdx + 1}/${_items.length}] ' : '';
    return Container(
      height: 44,
      padding: const EdgeInsets.symmetric(horizontal: 4),
      color: overlay ? Colors.black.withValues(alpha: 0.65) : const Color(0xFF101316),
      child: Row(
        children: [
          _iconBtn(Icons.arrow_back, () => Navigator.of(context).pop(_anyDeleted), tip: 'رجوع'),
          Expanded(
            child: Text(
              _curW > 0 && _curH > 0 ? '$posTag$_curName (${_curW}x$_curH)' : '$posTag$_curName',
              style: const TextStyle(fontSize: 10),
              textDirection: TextDirection.ltr,
              textAlign: TextAlign.right,
              overflow: TextOverflow.ellipsis,
            ),
          ),
          if (_curIsVideo) ...[
            _iconBtn(Icons.camera_alt_outlined, _takeSnapshot, color: Fg.pinkOnVideo, tip: 'لقطة صورة'),
            _iconBtn(
              Icons.content_cut,
              () async {
                final src = _curUri.isNotEmpty ? _curUri : widget.path;
                if (src.isEmpty) return;
                ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('✂️ جاري قص 30 ثانية للمشاركة واتساب...')));
                final start = (_posMs - 5000).clamp(0, (_durMs > 30000 ? _durMs - 30000 : 0));
                final res = await HubBridge.instance.myCloudTrimShare(
                  source: src,
                  isCloudId: false,
                  fileName: _curName,
                  startMs: start,
                  endMs: start + 30000,
                );
                if (!mounted) return;
                if (res['ok'] != true) {
                  ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('❌ ${(res['error'] as String?) ?? 'تعذّر القص'}')));
                }
              },
              color: Colors.cyanAccent,
              tip: 'قص 30 ث واتساب',
            ),
            _iconBtn(
              _clipStartMs != null ? Icons.stop_circle : Icons.fiber_manual_record,
              _toggleClipRecord,
              color: _clipStartMs != null ? Colors.redAccent : Colors.amberAccent,
              tip: 'تسجيل مقطع من الفيديو',
            ),
          ],
          _iconBtn(Icons.rotate_left, () {
            setState(() => _quarterTurns = (_quarterTurns + 3) % 4);
            _kickHide();
          }, tip: 'لف شمال 90°'),
          _iconBtn(Icons.rotate_right, () {
            setState(() => _quarterTurns = (_quarterTurns + 1) % 4);
            _kickHide();
          }, tip: 'لف يمين 90°'),
          if (_curUri.startsWith('content://')) ...[
            _iconBtn(
              Icons.bolt,
              () => HubBridge.instance.quickShareMedia([_curUri], video: _curIsVideo),
              tip: 'Quick Share',
              color: Colors.lightBlueAccent,
            ),
            _iconBtn(
              Icons.cloud_upload,
              () async {
                final res = await HubBridge.instance.shareToMyCloud([_curUri], video: _curIsVideo);
                if (!mounted) return;
                final msg = (res['note'] as String?) ?? (res['error'] as String?) ?? 'My Cloud Home';
                ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(msg)));
              },
              tip: 'My Cloud Home',
            ),
            _iconBtn(Icons.send, () => HubBridge.instance.shareMedia([_curUri], video: _curIsVideo), tip: 'مشاركة'),
            _iconBtn(Icons.delete_outline, () async {
              final ok = await HubBridge.instance.deleteMedia(_curUri);
              if (!mounted || !ok) return;
              _anyDeleted = true;
              if (_items.length <= 1) {
                Navigator.of(context).pop(true);
                return;
              }
              setState(() => _items.removeAt(_curIdx));
              final nextIdx = _curIdx.clamp(0, _items.length - 1);
              await _openClipAt(nextIdx);
            }, color: Colors.redAccent, tip: 'حذف'),
          ],
          if (!_curIsVideo && _items.length > 1) ...[
            _iconBtn(Icons.chevron_left, () { if (_hasPrev) _openClipAt(_curIdx - 1); },
                color: _hasPrev ? Colors.white : Colors.white24, tip: 'السابق'),
            _iconBtn(Icons.chevron_right, () { if (_hasNext) _openClipAt(_curIdx + 1); },
                color: _hasNext ? Colors.white : Colors.white24, tip: 'التالي'),
          ],
        ],
      ),
    );
  }

  Widget _bottomPanel(bool overlay) {
    final slow = (_speed - 0.25).abs() < 0.01;
    final volIcon = (_muted || _volume == 0)
        ? Icons.volume_off
        : (_volume < 0.5 ? Icons.volume_down : Icons.volume_up);
    final orientLabel = switch (_orientMode) {
      1 => '📱 يمين',
      2 => '📱 شمال',
      3 => '📱 طولي',
      _ => '🔄 تلقائي',
    };
    return Container(
      color: overlay ? Colors.black.withValues(alpha: 0.65) : const Color(0xFF101316),
      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
      child: Directionality(
        textDirection: TextDirection.ltr,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Row(
              children: [
                Text(_fmtMs(_posMs), style: const TextStyle(fontSize: 11, color: Colors.white70)),
                Expanded(
                  child: SliderTheme(
                    data: SliderTheme.of(context).copyWith(
                      trackHeight: 3,
                      thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 7),
                    ),
                    child: Slider(
                      value: _durMs > 0 ? _posMs.clamp(0, _durMs).toDouble() : 0.0,
                      min: 0.0,
                      max: _durMs > 0 ? _durMs.toDouble() : 1.0,
                      onChangeStart: (_) => _dragging = true,
                      onChanged: (v) {
                        setState(() => _posMs = v.round());
                        _call('seekTo', {'ms': v.round(), 'exact': false});
                      },
                      onChangeEnd: (v) {
                        _dragging = false;
                        _call('seekTo', {'ms': v.round(), 'exact': true});
                        _kickHide();
                      },
                    ),
                  ),
                ),
                Text(_fmtMs(_durMs), style: const TextStyle(fontSize: 11, color: Colors.white70)),
              ],
            ),
            // Transport row: prev/next clip switch between recordings cleanly!
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceEvenly,
              children: [
                _iconBtn(volIcon, () async {
                  setState(() => _muted = !_muted);
                  _keepMuted = _muted;
                  await _applyVolume();
                  _kickHide();
                }, color: _muted ? Colors.redAccent : Colors.white, tip: 'كتم', size: 22),
                _seekBtn(Icons.replay_10, null, () => _seekBy(-10000)),
                _seekBtn(
                  Icons.skip_previous,
                  null,
                  () {
                    if (_hasPrev) {
                      _openClipAt(_curIdx - 1);
                    } else {
                      _showToast('ده أول مقطع');
                    }
                  },
                ),
                IconButton.filled(
                  visualDensity: VisualDensity.compact,
                  onPressed: _togglePlay,
                  icon: Icon(_ended ? Icons.replay : (_isPlaying ? Icons.pause : Icons.play_arrow), size: 26),
                ),
                _seekBtn(
                  Icons.skip_next,
                  null,
                  () {
                    if (_hasNext) {
                      _openClipAt(_curIdx + 1);
                    } else {
                      _showToast('ده آخر مقطع');
                    }
                  },
                ),
                _seekBtn(Icons.forward_10, null, () => _seekBy(10000)),
                _iconBtn(_fillCrop ? Icons.fit_screen : Icons.aspect_ratio, () {
                  setState(() => _fillCrop = !_fillCrop);
                  _showToast(_fillCrop ? 'ملء الشاشة كامل (تكبير)' : 'عرض الصورة بالكامل');
                  _kickHide();
                }, color: _fillCrop ? Fg.pinkOnVideo : Colors.white, tip: 'ملء / احتواء', size: 22),
              ],
            ),
            if (!_hasAudio || _speed > 4.01)
              Text(
                !_hasAudio ? 'الفيديو ده من غير صوت' : 'السرعة العالية من غير صوت',
                textDirection: TextDirection.rtl,
                style: const TextStyle(fontSize: 9, color: Colors.white38),
              ),
            const SizedBox(height: 4),
            Wrap(
              alignment: WrapAlignment.center,
              spacing: 6,
              runSpacing: 6,
              children: [
                PopupMenuButton<double>(
                  tooltip: 'السرعة',
                  initialValue: _speed,
                  onSelected: (s) => _setSpeed(s),
                  itemBuilder: (_) => [
                    for (final s in _speeds)
                      PopupMenuItem(value: s, height: 34, child: Text(_fmtSpeed(s), style: const TextStyle(fontSize: 13))),
                  ],
                  child: _chip('⚡ ${_fmtSpeed(_speed)}', active: _speed != 1.0),
                ),
                GestureDetector(
                  onTap: () => _setSpeed(slow ? 1.0 : 0.25),
                  child: _chip('🐢 بطيء', active: slow),
                ),
                GestureDetector(
                  onTap: _cycleOrientation,
                  child: _chip(orientLabel, active: _orientMode != 0),
                ),
                GestureDetector(
                  onTap: () {
                    setState(() => _fillCrop = !_fillCrop);
                    _kickHide();
                  },
                  child: _chip(_fillCrop ? '⛶ ملء كامل' : '⛶ ملائم', active: _fillCrop),
                ),
                if (_items.length > 1)
                  GestureDetector(
                    onTap: () {
                      setState(() => _autoNext = !_autoNext);
                      _showToast(_autoNext ? '⏭ تشغيل متواصل بين المقاطع: شغال' : 'تشغيل متواصل: مقفول');
                      _kickHide();
                    },
                    child: _chip('⏭ متواصل', active: _autoNext),
                  ),
                GestureDetector(
                  onTap: () => _frame(1),
                  child: _chip('⏭ +فريم'),
                ),
                GestureDetector(
                  onTap: () => _setFull(!_full),
                  child: _chip(_full ? '🗗 شريط ثابت' : '⛶ ملء الشاشة', active: _full),
                ),
                GestureDetector(
                  onTap: _toggleClipRecord,
                  child: _chip(
                    _busyClip ? 'جاري الحفظ...' : (_clipStartMs != null ? '⏹ حفظ' : '✂ مقطع'),
                    active: _clipStartMs != null,
                  ),
                ),
                if (_bright.abs() >= 0.01)
                  GestureDetector(
                    onTap: () {
                      setState(() => _bright = 0);
                      _keepBright = 0;
                    },
                    child: _chip('☀️ ${(_bright * 100).round()}% ✕', active: true),
                  ),
              ],
            ),
            if (!overlay)
              const Padding(
                padding: EdgeInsets.only(top: 5),
                child: Text(
                  'اسحب على الفيديو:  ↕ يمين الصوت  •  ↕ شمال الإضاءة  •  ↔ تقديم وتأخير',
                  textDirection: TextDirection.rtl,
                  style: TextStyle(fontSize: 9.5, color: Colors.white38),
                ),
              ),
          ],
        ),
      ),
    );
  }

  Widget _chip(String label, {bool active = false}) => Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(
          color: active ? Fg.pinkOnVideo.withValues(alpha: 0.35) : Colors.white10,
          borderRadius: BorderRadius.circular(14),
          border: Border.all(color: active ? Fg.pinkOnVideo : Colors.white24),
        ),
        child: Text(label, style: const TextStyle(fontSize: 11, color: Colors.white)),
      );

  Widget _seekBtn(IconData icon, String? label, VoidCallback onTap) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(10),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 9, vertical: 5),
        decoration: BoxDecoration(color: Colors.white10, borderRadius: BorderRadius.circular(10)),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 22, color: Colors.white),
            if (label != null) Text(label, style: const TextStyle(fontSize: 9, color: Colors.white70)),
          ],
        ),
      ),
    );
  }
}
