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
  MethodChannel? _playerChannel;
  Timer? _pollTimer;

  bool _isPlaying = true;
  int _posMs = 0;
  int _durMs = 0;
  double _speed = 1.0;
  int _quarterTurns = 0;
  Uint8List? _imageBytes;
  bool _loadingImage = false;
  int? _clipStartMs;
  bool _busyClip = false;
  String? _toastMsg;

  static const _speeds = [0.25, 0.5, 1.0, 2.0, 3.0, 4.0];

  @override
  void initState() {
    super.initState();
    if (!widget.isVideo) {
      _loadPhoto();
    }
  }

  @override
  void dispose() {
    _pollTimer?.cancel();
    super.dispose();
  }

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

  void _onPlatformViewCreated(int viewId) {
    _playerChannel = MethodChannel('flip_cover_hub/video_player_$viewId');
    _pollTimer?.cancel();
    _pollTimer = Timer.periodic(const Duration(milliseconds: 300), (_) async {
      final ch = _playerChannel;
      if (ch == null || !mounted) return;
      try {
        final st = await ch.invokeMethod<Map>('getState');
        if (st != null && mounted) {
          setState(() {
            _posMs = (st['positionMs'] as int?) ?? 0;
            _durMs = (st['durationMs'] as int?) ?? 0;
            _isPlaying = st['isPlaying'] == true;
          });
        }
      } catch (_) {
      }
    });
  }

  String _fmtMs(int ms) {
    final totalSec = (ms / 1000).floor().clamp(0, 359999);
    final m = (totalSec ~/ 60).toString().padLeft(2, '0');
    final s = (totalSec % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  Future<void> _takeSnapshot() async {
    final res = await HubBridge.instance.saveVideoSnapshot(widget.uri, _posMs);
    if (res.startsWith('OK:')) {
      _showToast('تم حفظ اللقطة في الاستوديو');
    } else {
      _showToast('تعذر حفظ اللقطة: $res');
    }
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

  @override
  Widget build(BuildContext context) {
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        backgroundColor: Colors.black,
        body: SafeArea(
          child: Stack(
            children: [
              Column(
                children: [
                  // Top bar
                  Container(
                    height: 40,
                    padding: const EdgeInsets.symmetric(horizontal: 6),
                    color: const Color(0xFF101316),
                    child: Row(
                      children: [
                        IconButton(
                          icon: const Icon(Icons.arrow_back, size: 18),
                          padding: EdgeInsets.zero,
                          constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                          onPressed: () => Navigator.of(context).pop(false),
                        ),
                        Expanded(
                          child: Text(
                            widget.width > 0 && widget.height > 0
                                ? '${widget.name} (${widget.width}x${widget.height})'
                                : widget.name,
                            style: const TextStyle(fontSize: 10),
                            overflow: TextOverflow.ellipsis,
                          ),
                        ),
                        if (widget.isVideo) ...[
                          IconButton(
                            icon: const Icon(Icons.camera_alt_outlined, size: 18, color: Fg.pinkOnVideo),
                            padding: EdgeInsets.zero,
                            constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                            tooltip: 'لقطة صورة',
                            onPressed: _takeSnapshot,
                          ),
                          IconButton(
                            icon: Icon(
                              _clipStartMs != null ? Icons.stop_circle : Icons.fiber_manual_record,
                              size: 18,
                              color: _clipStartMs != null ? Colors.redAccent : Colors.amberAccent,
                            ),
                            padding: EdgeInsets.zero,
                            constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                            tooltip: 'تسجيل مقطع من الفيديو',
                            onPressed: _toggleClipRecord,
                          ),
                        ],
                        IconButton(
                          icon: const Icon(Icons.rotate_right, size: 18),
                          padding: EdgeInsets.zero,
                          constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                          onPressed: () => setState(() => _quarterTurns = (_quarterTurns + 1) % 4),
                        ),
                        IconButton(
                          icon: const Icon(Icons.delete_outline, size: 18, color: Colors.redAccent),
                          padding: EdgeInsets.zero,
                          constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                          onPressed: () async {
                            final ok = await HubBridge.instance.deleteMedia(widget.uri);
                            if (context.mounted) Navigator.of(context).pop(ok);
                          },
                        ),
                      ],
                    ),
                  ),

                  // Main viewer
                  Expanded(
                    child: RotatedBox(
                      quarterTurns: _quarterTurns,
                      child: widget.isVideo
                          ? (defaultTargetPlatform == TargetPlatform.android
                              ? AndroidView(
                                  viewType: 'flip_cover_hub/video_player',
                                  creationParams: {'uri': widget.uri},
                                  creationParamsCodec: const StandardMessageCodec(),
                                  onPlatformViewCreated: _onPlatformViewCreated,
                                )
                              : const Center(child: Text('Video Player')))
                          : InteractiveViewer(
                              minScale: 0.8,
                              maxScale: 5.0,
                              child: Center(
                                child: _loadingImage
                                    ? const CircularProgressIndicator()
                                    : (_imageBytes != null
                                        ? Image.memory(_imageBytes!, fit: BoxFit.contain)
                                        : (widget.path.isNotEmpty && File(widget.path).existsSync()
                                            ? Image.file(File(widget.path), fit: BoxFit.contain)
                                            : const Icon(Icons.broken_image, size: 48, color: Colors.white54))),
                              ),
                            ),
                    ),
                  ),

                  // Enhanced Seek (-10 / -5 / +5 / +10) & Speed (0.25x..4x) + Clip HUD
                  if (widget.isVideo)
                    Container(
                      color: const Color(0xFF101316),
                      padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Row(
                            children: [
                              Text(_fmtMs(_posMs), style: const TextStyle(fontSize: 10, color: Colors.white70)),
                              Expanded(
                                child: SliderTheme(
                                  data: SliderTheme.of(context).copyWith(
                                    trackHeight: 2.5,
                                    thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 6),
                                  ),
                                  child: Slider(
                                    value: _durMs > 0 ? _posMs.clamp(0, _durMs).toDouble() : 0.0,
                                    min: 0.0,
                                    max: _durMs > 0 ? _durMs.toDouble() : 1.0,
                                    onChanged: (v) async {
                                      setState(() => _posMs = v.round());
                                      await _playerChannel?.invokeMethod('seekTo', {'ms': v.round()});
                                    },
                                  ),
                                ),
                              ),
                              Text(_fmtMs(_durMs), style: const TextStyle(fontSize: 10, color: Colors.white70)),
                            ],
                          ),
                          Row(
                            mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                            children: [
                              _seekBtn('-10ث', -10000),
                              _seekBtn('-5ث', -5000),
                              IconButton.filled(
                                visualDensity: VisualDensity.compact,
                                onPressed: () async {
                                  final playing = await _playerChannel?.invokeMethod<bool>('togglePlayPause');
                                  if (mounted && playing != null) setState(() => _isPlaying = playing);
                                },
                                icon: Icon(_isPlaying ? Icons.pause : Icons.play_arrow, size: 22),
                              ),
                              _seekBtn('+5ث', 5000),
                              _seekBtn('+10ث', 10000),
                            ],
                          ),
                          const SizedBox(height: 4),
                          SingleChildScrollView(
                            scrollDirection: Axis.horizontal,
                            child: Row(
                              children: [
                                for (final s in _speeds)
                                  Padding(
                                    padding: const EdgeInsets.only(right: 4),
                                    child: ChoiceChip(
                                      label: Text('${s}x', style: const TextStyle(fontSize: 9)),
                                      selected: (_speed - s).abs() < 0.05,
                                      visualDensity: VisualDensity.compact,
                                      onSelected: (_) async {
                                        setState(() => _speed = s);
                                        await _playerChannel?.invokeMethod('setSpeed', {'speed': s});
                                      },
                                    ),
                                  ),
                                const SizedBox(width: 4),
                                ActionChip(
                                  avatar: Icon(
                                    _clipStartMs != null ? Icons.stop : Icons.content_cut,
                                    size: 13,
                                    color: _clipStartMs != null ? Colors.redAccent : Colors.amberAccent,
                                  ),
                                  label: Text(
                                    _busyClip
                                        ? 'جاري الحفظ...'
                                        : (_clipStartMs != null ? 'حفظ المقطع' : 'تسجيل مقطع'),
                                    style: const TextStyle(fontSize: 9),
                                  ),
                                  visualDensity: VisualDensity.compact,
                                  onPressed: _toggleClipRecord,
                                ),
                              ],
                            ),
                          ),
                        ],
                      ),
                    ),
                ],
              ),
              if (_toastMsg != null)
                Positioned(
                  top: 46,
                  left: 16,
                  right: 16,
                  child: Center(
                    child: Container(
                      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
                      decoration: BoxDecoration(
                        color: Colors.black87,
                        borderRadius: BorderRadius.circular(12),
                        border: Border.all(color: Fg.pinkOnVideo),
                      ),
                      child: Text(_toastMsg!, style: const TextStyle(fontSize: 11, color: Colors.white)),
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _seekBtn(String label, int deltaMs) {
    return InkWell(
      onTap: () => _playerChannel?.invokeMethod('seekBy', {'deltaMs': deltaMs}),
      borderRadius: BorderRadius.circular(10),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 5),
        decoration: BoxDecoration(color: Colors.white10, borderRadius: BorderRadius.circular(10)),
        child: Text(label, style: const TextStyle(fontSize: 10, color: Colors.white)),
      ),
    );
  }
}
