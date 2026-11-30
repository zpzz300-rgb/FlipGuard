import 'dart:async';
import 'dart:io';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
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
    _pollTimer = Timer.periodic(const Duration(milliseconds: 350), (_) async {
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

  @override
  Widget build(BuildContext context) {
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        backgroundColor: Colors.black,
        body: SafeArea(
          child: Column(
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
                    IconButton(
                      icon: const Icon(Icons.rotate_right, size: 18),
                      padding: EdgeInsets.zero,
                      constraints: const BoxConstraints(minWidth: 32, minHeight: 32),
                      tooltip: 'تدوير',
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

              // Custom Video Seek / Forward / Rewind / Speed HUD
              if (widget.isVideo)
                Container(
                  color: const Color(0xFF101316),
                  padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Row(
                        children: [
                          Text(_fmtMs(_posMs), style: const TextStyle(fontSize: 10, color: Colors.white70)),
                          Expanded(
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
                          Text(_fmtMs(_durMs), style: const TextStyle(fontSize: 10, color: Colors.white70)),
                        ],
                      ),
                      Row(
                        mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                        children: [
                          TextButton.icon(
                            onPressed: () => _playerChannel?.invokeMethod('seekBy', {'deltaMs': -10000}),
                            icon: const Icon(Icons.replay_10, size: 20),
                            label: const Text('-10ث', style: TextStyle(fontSize: 11)),
                          ),
                          IconButton.filled(
                            onPressed: () async {
                              final playing = await _playerChannel?.invokeMethod<bool>('togglePlayPause');
                              if (mounted && playing != null) setState(() => _isPlaying = playing);
                            },
                            icon: Icon(_isPlaying ? Icons.pause : Icons.play_arrow, size: 24),
                          ),
                          TextButton.icon(
                            onPressed: () => _playerChannel?.invokeMethod('seekBy', {'deltaMs': 10000}),
                            icon: const Icon(Icons.forward_10, size: 20),
                            label: const Text('+10ث', style: TextStyle(fontSize: 11)),
                          ),
                          ActionChip(
                            label: Text('${_speed}x', style: const TextStyle(fontSize: 10)),
                            visualDensity: VisualDensity.compact,
                            onPressed: () async {
                              final next = _speed == 1.0 ? 1.5 : (_speed == 1.5 ? 2.0 : 1.0);
                              setState(() => _speed = next);
                              await _playerChannel?.invokeMethod('setSpeed', {'speed': next});
                            },
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}
