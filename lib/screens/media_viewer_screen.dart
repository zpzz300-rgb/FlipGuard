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

  const MediaViewerScreen({
    super.key,
    required this.uri,
    required this.path,
    required this.name,
    required this.isVideo,
    required this.width,
    required this.height,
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

  bool _full = false;
  bool _landscape = false;
  bool _controls = true;
  double? _holdRestoreSpeed;
  double _zoom = 1.0;
  Offset? _doubleTapPos;
  String? _flash;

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
    _tc.addListener(() {
      final z = _tc.value.getMaxScaleOnAxis();
      if ((z - _zoom).abs() > 0.01 && mounted) setState(() => _zoom = z);
    });
    if (widget.isVideo) {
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
    final id = _vid;
    if (id != null) _ch.invokeMethod('dispose', {'id': id});
    if (_full || _landscape) {
      SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
      SystemChrome.setPreferredOrientations(const []);
    }
    _tc.dispose();
    super.dispose();
  }

  // ---------------------------------------------------------------- player

  Future<void> _openVideo() async {
    if (defaultTargetPlatform != TargetPlatform.android) return;
    try {
      final r = await _ch.invokeMethod<Map>('create', {'uri': widget.uri});
      final id = (r?['id'] as num?)?.toInt();
      if (id == null || !mounted) {
        if (id != null) _ch.invokeMethod('dispose', {'id': id});
        return;
      }
      setState(() {
        _vid = id;
        _volume = _keepVolume;
        _muted = _keepMuted;
        _speed = _keepSpeed;
      });
      await _applyVolume();
      if (_speed != 1.0) await _call('setSpeed', {'speed': _speed});
      _pollTimer = Timer.periodic(const Duration(milliseconds: 250), (_) => _poll());
    } catch (e) {
      if (mounted) setState(() => _error = '$e');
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
    setState(() {
      if (!_dragging) _posMs = (st['positionMs'] as num?)?.toInt() ?? 0;
      _durMs = (st['durationMs'] as num?)?.toInt() ?? 0;
      _isPlaying = st['playWhenReady'] == true && st['ended'] != true;
      _ended = st['ended'] == true;
      _vw = (st['width'] as num?)?.toInt() ?? 0;
      _vh = (st['height'] as num?)?.toInt() ?? 0;
      _rot = (st['rotation'] as num?)?.toInt() ?? 0;
      _hasAudio = st['hasAudio'] != false;
      _error = st['error'] as String?;
    });
  }

  Future<void> _applyVolume() => _call('setVolume', {'volume': _muted ? 0.0 : _volume});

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
    if (!on && _landscape) {
      setState(() => _landscape = false);
      await SystemChrome.setPreferredOrientations(const []);
    }
    _kickHide();
  }

  Future<void> _toggleLandscape() async {
    final on = !_landscape;
    setState(() => _landscape = on);
    await SystemChrome.setPreferredOrientations(on
        ? const [DeviceOrientation.landscapeLeft, DeviceOrientation.landscapeRight]
        : const []);
    if (on && !_full) {
      await _setFull(true);
    } else if (!on && _full) {
      await _setFull(false);
    }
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
    if (!widget.isVideo) return;
    if (_full) {
      setState(() => _controls = !_controls);
      if (_controls) _kickHide();
    } else {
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
    if (widget.isVideo && fx < 0.33) {
      _seekBy(-10000);
      _showFlash('⏪ 10ث');
    } else if (widget.isVideo && fx > 0.67) {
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
    if (!widget.isVideo || _zoom > 1.05) return;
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
    final bytes = await HubBridge.instance.getMediaBytes(widget.uri);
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
    final res = await HubBridge.instance.saveVideoSnapshot(widget.uri, _posMs);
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
        widget.uri,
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
    final showBars = !overlay || _controls;
    return PopScope(
      canPop: !_full,
      onPopInvokedWithResult: (didPop, _) {
        if (!didPop && _full) _setFull(false);
      },
      child: Directionality(
        textDirection: TextDirection.rtl,
        child: Scaffold(
          backgroundColor: Colors.black,
          body: overlay
              ? Stack(children: [
                  Positioned.fill(child: _viewer()),
                  if (showBars) Positioned(top: 0, left: 0, right: 0, child: SafeArea(bottom: false, child: _topBar(true))),
                  if (showBars && widget.isVideo)
                    Positioned(left: 0, right: 0, bottom: 0, child: SafeArea(top: false, child: _bottomPanel(true))),
                  ..._hud(),
                ])
              : SafeArea(
                  child: Stack(children: [
                    Column(children: [
                      _topBar(false),
                      Expanded(child: Stack(children: [Positioned.fill(child: _viewer()), ..._hud()])),
                      if (widget.isVideo) _bottomPanel(false),
                    ]),
                  ]),
                ),
        ),
      ),
    );
  }

  List<Widget> _hud() {
    return [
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
      if (widget.isVideo && _vid != null && _vw == 0 && _error == null)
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
    if (widget.isVideo) {
      final id = _vid;
      if (id == null) {
        content = const SizedBox.shrink();
      } else {
        final ar = (_vw > 0 && _vh > 0) ? _vw / _vh : 16 / 9;
        content = RotatedBox(
          quarterTurns: (_rot ~/ 90) % 4,
          child: AspectRatio(aspectRatio: ar, child: Texture(textureId: id)),
        );
      }
    } else {
      content = _loadingImage
          ? const CircularProgressIndicator()
          : (_imageBytes != null
              ? Image.memory(_imageBytes!, fit: BoxFit.contain)
              : (widget.path.isNotEmpty && File(widget.path).existsSync()
                  ? Image.file(File(widget.path), fit: BoxFit.contain)
                  : const Icon(Icons.broken_image, size: 48, color: Colors.white54)));
    }
    return LayoutBuilder(builder: (context, c) {
      final box = Size(c.maxWidth, c.maxHeight);
      return ClipRect(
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
            child: SizedBox(
              width: box.width,
              height: box.height,
              child: Center(child: RotatedBox(quarterTurns: _quarterTurns, child: content)),
            ),
          ),
        ),
      );
    });
  }

  Widget _iconBtn(IconData icon, VoidCallback onTap, {Color? color, String? tip, double size = 20}) => IconButton(
        icon: Icon(icon, size: size, color: color),
        padding: EdgeInsets.zero,
        constraints: const BoxConstraints(minWidth: 36, minHeight: 36),
        tooltip: tip,
        onPressed: onTap,
      );

  Widget _topBar(bool overlay) {
    return Container(
      height: 42,
      padding: const EdgeInsets.symmetric(horizontal: 6),
      color: overlay ? Colors.black54 : const Color(0xFF101316),
      child: Row(
        children: [
          _iconBtn(Icons.arrow_back, () {
            if (_full) {
              _setFull(false);
            } else {
              Navigator.of(context).pop(false);
            }
          }),
          Expanded(
            child: Text(
              widget.width > 0 && widget.height > 0 ? '${widget.name} (${widget.width}x${widget.height})' : widget.name,
              style: const TextStyle(fontSize: 10),
              textDirection: TextDirection.ltr,
              textAlign: TextAlign.right,
              overflow: TextOverflow.ellipsis,
            ),
          ),
          if (widget.isVideo) ...[
            _iconBtn(Icons.camera_alt_outlined, _takeSnapshot, color: Fg.pinkOnVideo, tip: 'لقطة صورة'),
            _iconBtn(
              _clipStartMs != null ? Icons.stop_circle : Icons.fiber_manual_record,
              _toggleClipRecord,
              color: _clipStartMs != null ? Colors.redAccent : Colors.amberAccent,
              tip: 'تسجيل مقطع من الفيديو',
            ),
          ],
          _iconBtn(Icons.rotate_right, () => setState(() => _quarterTurns = (_quarterTurns + 1) % 4), tip: 'لف الصورة'),
          if (!_full)
            _iconBtn(Icons.delete_outline, () async {
              final ok = await HubBridge.instance.deleteMedia(widget.uri);
              if (mounted) Navigator.of(context).pop(ok);
            }, color: Colors.redAccent),
        ],
      ),
    );
  }

  Widget _bottomPanel(bool overlay) {
    final slow = (_speed - 0.25).abs() < 0.01;
    final volIcon = (_muted || _volume == 0)
        ? Icons.volume_off
        : (_volume < 0.5 ? Icons.volume_down : Icons.volume_up);
    return Container(
      color: overlay ? Colors.black54 : const Color(0xFF101316),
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
            Row(
              mainAxisAlignment: MainAxisAlignment.spaceEvenly,
              children: [
                _seekBtn(Icons.replay_10, null, () => _seekBy(-10000)),
                _seekBtn(Icons.skip_previous, 'فريم', () => _frame(-1)),
                IconButton.filled(
                  visualDensity: VisualDensity.compact,
                  onPressed: _togglePlay,
                  icon: Icon(_ended ? Icons.replay : (_isPlaying ? Icons.pause : Icons.play_arrow), size: 24),
                ),
                _seekBtn(Icons.skip_next, 'فريم', () => _frame(1)),
                _seekBtn(Icons.forward_10, null, () => _seekBy(10000)),
              ],
            ),
            const SizedBox(height: 2),
            // Volume gets its own full-width row: inside the old sideways-scrolling row the
            // scroll stole the slider's drag, so the volume barely moved.
            Row(
              children: [
                  _iconBtn(volIcon, () async {
                    setState(() => _muted = !_muted);
                    _keepMuted = _muted;
                    await _applyVolume();
                    _kickHide();
                  }, color: _muted ? Colors.redAccent : Colors.white, tip: 'كتم'),
                  Expanded(
                    child: SliderTheme(
                      data: SliderTheme.of(context).copyWith(
                        trackHeight: 3,
                        thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 8),
                      ),
                      child: Slider(
                        value: _muted ? 0 : _volume,
                        min: 0,
                        max: 2,
                        divisions: 20,
                        onChanged: (v) {
                          setState(() {
                            _volume = v;
                            _muted = false;
                          });
                          _keepVolume = v;
                          _keepMuted = false;
                          _applyVolume();
                        },
                        onChangeEnd: (_) => _kickHide(),
                      ),
                    ),
                  ),
                  SizedBox(
                    width: 40,
                    child: Text(
                      _muted ? 'صامت' : '${(_volume * 100).round()}%',
                      style: TextStyle(fontSize: 10, color: _volume > 1 && !_muted ? Colors.amberAccent : Colors.white70),
                    ),
                  ),
              ],
            ),
            if (!_hasAudio || _speed > 4.01)
              Text(
                !_hasAudio ? 'الفيديو ده من غير صوت' : 'السرعة العالية من غير صوت',
                textDirection: TextDirection.rtl,
                style: const TextStyle(fontSize: 9, color: Colors.white38),
              ),
            const SizedBox(height: 2),
            // Every button visible at once (wraps to a second line), no sideways scrolling.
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
                    onTap: () => _setFull(!_full),
                    child: _chip(_full ? '⤡ خروج' : '⛶ ملء الشاشة', active: _full),
                  ),
                  GestureDetector(
                    onTap: _toggleLandscape,
                    child: _chip('📱↔ بالعرض', active: _landscape),
                  ),
                  GestureDetector(
                    onTap: _toggleClipRecord,
                    child: _chip(
                      _busyClip ? 'جاري الحفظ...' : (_clipStartMs != null ? '⏹ حفظ المقطع' : '✂ تسجيل مقطع'),
                      active: _clipStartMs != null,
                    ),
                  ),
              ],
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
