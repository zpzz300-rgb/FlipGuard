import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/hub_bridge.dart';

class CameraTab extends StatefulWidget {
  const CameraTab({super.key});

  @override
  State<CameraTab> createState() => _CameraTabState();
}

class _CameraTabState extends State<CameraTab> {
  final _bridge = HubBridge.instance;
  StreamSubscription<Map<String, dynamic>>? _sub;

  bool _isVideoMode = false;
  String _aspectMode = '4:3';
  String _videoQuality = 'FHD';
  int _videoFps = 30;
  bool _eisEnabled = true;
  String _wbMode = 'AUTO';
  int _manualIso = 0;
  String _extensionMode = 'AUTO';
  List<String> _availableExt = const ['NONE', 'AUTO'];
  String _lensKey = 'back_main';
  String _orientationPolicy = 'AUTO';
  int _effectiveRotDeg = 0;
  String _flashMode = 'AUTO';

  bool _isRecording = false;
  bool _isPaused = false;
  int _recordSec = 0;
  double _audioAmp = 0.0;
  int _timerSec = 0;
  int _countdown = 0;
  Timer? _countdownTimer;

  // Features #3, #7, #10
  bool _showGrid = true;
  double _horizonDeg = 0.0;
  int _timeLapseSec = 0;
  Timer? _timeLapseTimer;
  int _timeLapseCount = 0;
  Offset? _focusPoint;

  double _minZoom = 1.0;
  double _maxZoom = 8.0;
  double _currentZoom = 1.0;
  int _expMin = -4;
  int _expMax = 4;
  int _expIndex = 0;
  bool _showProPanel = false;
  String? _statusBanner;

  @override
  void initState() {
    super.initState();
    _bridge.setHorizonEnabled(_showGrid);
    _sub = _bridge.events.listen((event) {
      if (!mounted) return;
      final type = event['type'];
      if (type == 'camera_state') {
        setState(() {
          _isVideoMode = event['isVideoMode'] == true;
          _aspectMode = (event['aspectMode'] as String?) ?? _aspectMode;
          _videoQuality = (event['videoQuality'] as String?) ?? _videoQuality;
          _videoFps = (event['videoFps'] as int?) ?? _videoFps;
          _eisEnabled = event['eisEnabled'] != false;
          _wbMode = (event['wbMode'] as String?) ?? _wbMode;
          _manualIso = (event['manualIso'] as int?) ?? 0;
          _extensionMode = (event['extensionMode'] as String?) ?? _extensionMode;
          final exts = event['availableExtensions'];
          if (exts is List) {
            _availableExt = exts.map((e) => e.toString()).toList();
          }
          _lensKey = (event['lensKey'] as String?) ?? _lensKey;
          _orientationPolicy = (event['orientationPolicy'] as String?) ?? _orientationPolicy;
          _effectiveRotDeg = (event['effectiveRotationDeg'] as int?) ?? 0;
          _isRecording = event['isRecording'] == true;
          _isPaused = event['isPaused'] == true;
          _minZoom = ((event['minZoom'] as num?) ?? 1.0).toDouble();
          _maxZoom = ((event['maxZoom'] as num?) ?? 8.0).toDouble();
          _currentZoom = ((event['currentZoom'] as num?) ?? 1.0).toDouble();
          _expMin = (event['exposureMin'] as int?) ?? 0;
          _expMax = (event['exposureMax'] as int?) ?? 0;
          _expIndex = (event['exposureIndex'] as int?) ?? 0;
        });
      } else if (type == 'record_tick') {
        setState(() {
          _recordSec = (event['seconds'] as int?) ?? 0;
          _audioAmp = ((event['audioAmp'] as num?) ?? 0.0).toDouble().clamp(0.0, 1.0);
        });
      } else if (type == 'record_saved') {
        final hasErr = event['hasError'] == true;
        _showToast(hasErr ? 'تعذر حفظ الفيديو' : 'تم حفظ الفيديو في الاستوديو');
      } else if (type == 'volume_shutter') {
        _onShutterPressed();
      } else if (type == 'horizon_tilt') {
        if (_showGrid) {
          setState(() => _horizonDeg = ((event['angle'] as num?) ?? 0.0).toDouble());
        }
      } else if (type == 'focus') {
        final fx = ((event['x'] as num?) ?? 0.5).toDouble();
        final fy = ((event['y'] as num?) ?? 0.5).toDouble();
        setState(() => _focusPoint = Offset(fx, fy));
        Future.delayed(const Duration(seconds: 2), () {
          if (mounted) setState(() => _focusPoint = null);
        });
      } else if (type == 'error') {
        _showToast(event['message']?.toString() ?? 'خطأ بالكاميرا');
      }
    });
  }

  @override
  void dispose() {
    _bridge.setHorizonEnabled(false);
    _sub?.cancel();
    _countdownTimer?.cancel();
    _timeLapseTimer?.cancel();
    super.dispose();
  }

  void _showToast(String msg) {
    if (!mounted) return;
    setState(() => _statusBanner = msg);
    Future.delayed(const Duration(seconds: 2), () {
      if (mounted && _statusBanner == msg) setState(() => _statusBanner = null);
    });
  }

  String _formatDuration(int sec) {
    final m = (sec ~/ 60).toString().padLeft(2, '0');
    final s = (sec % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  void _cycleAspect() => _bridge.configureCamera(aspectMode: _aspectMode == '4:3' ? '16:9' : '4:3');

  void _cycleOrientation() {
    final next = switch (_orientationPolicy) {
      'AUTO' => 'LANDSCAPE',
      'LANDSCAPE' => 'PORTRAIT',
      _ => 'AUTO',
    };
    _bridge.configureCamera(orientationPolicy: next);
  }

  void _cycleFlash() {
    final next = switch (_flashMode) {
      'AUTO' => 'ON',
      'ON' => 'TORCH',
      'TORCH' => 'OFF',
      _ => 'AUTO',
    };
    setState(() => _flashMode = next);
    _bridge.configureCamera(flashMode: next);
  }

  void _cycleQuality() {
    final next = switch (_videoQuality) {
      'FHD' => 'UHD',
      'UHD' => 'HD',
      _ => 'FHD',
    };
    _bridge.configureCamera(videoQuality: next);
  }

  void _cycleFps() {
    final next = switch (_videoFps) {
      15 => 30,
      30 => 60,
      _ => 15,
    };
    _bridge.configureCamera(videoFps: next);
  }

  void _cycleExtension() {
    if (_availableExt.isEmpty) return;
    final idx = _availableExt.indexOf(_extensionMode);
    _bridge.configureCamera(extensionMode: _availableExt[(idx + 1) % _availableExt.length]);
  }

  void _cycleTimer() {
    setState(() => _timerSec = _timerSec == 0 ? 3 : (_timerSec == 3 ? 10 : 0));
  }

  void _toggleTimeLapse() {
    if (_timeLapseTimer != null) {
      _timeLapseTimer?.cancel();
      _timeLapseTimer = null;
      setState(() => _timeLapseCount = 0);
      _showToast('تم إيقاف Time-Lapse');
      return;
    }
    setState(() => _timeLapseSec = _timeLapseSec == 0 ? 3 : (_timeLapseSec == 3 ? 5 : 0));
  }

  Future<void> _onShutterPressed() async {
    if (_isVideoMode) {
      if (_isRecording) {
        await _bridge.stopRecording();
      } else {
        await _bridge.startRecording(withAudio: true);
      }
      return;
    }

    if (_timeLapseSec > 0) {
      if (_timeLapseTimer != null) {
        _timeLapseTimer?.cancel();
        _timeLapseTimer = null;
        setState(() => _timeLapseCount = 0);
        _showToast('انتهى Time-Lapse');
      } else {
        await _capturePhotoNow();
        setState(() => _timeLapseCount = 1);
        _timeLapseTimer = Timer.periodic(Duration(seconds: _timeLapseSec), (_) async {
          if (!mounted) return;
          await _capturePhotoNow();
          setState(() => _timeLapseCount++);
        });
      }
      return;
    }

    if (_timerSec > 0 && _countdown == 0) {
      setState(() => _countdown = _timerSec);
      _countdownTimer?.cancel();
      _countdownTimer = Timer.periodic(const Duration(seconds: 1), (t) async {
        if (!mounted) {
          t.cancel();
          return;
        }
        if (_countdown <= 1) {
          t.cancel();
          setState(() => _countdown = 0);
          await _capturePhotoNow();
        } else {
          setState(() => _countdown -= 1);
        }
      });
    } else {
      await _capturePhotoNow();
    }
  }

  Future<void> _capturePhotoNow() async {
    try {
      await _bridge.takePhoto();
      if (_timeLapseTimer == null) _showToast('تم حفظ الصورة في الاستوديو');
    } catch (e) {
      _showToast('فشل التصوير: $e');
    }
  }

  String _orientationLabel() {
    final rotTag = (_effectiveRotDeg == 90 || _effectiveRotDeg == 270) ? 'عرضي' : 'طولي';
    return switch (_orientationPolicy) {
      'AUTO' => 'تلقائي ($rotTag)',
      'LANDSCAPE' => 'عرضي ثابت',
      _ => 'طولي ثابت',
    };
  }

  @override
  Widget build(BuildContext context) {
    final isLevel = _horizonDeg.abs() <= 2.5 || (_horizonDeg.abs() - 90).abs() <= 2.5;
    return LayoutBuilder(
      builder: (ctx, constraints) {
        return Stack(
          children: [
            Positioned.fill(
              child: Container(
                color: Colors.black,
                child: defaultTargetPlatform == TargetPlatform.android
                    ? const AndroidView(
                        viewType: 'flip_cover_hub/camera_preview',
                        creationParamsCodec: StandardMessageCodec(),
                      )
                    : const Center(child: Text('Android CameraX Preview')),
              ),
            ),

            // 3x3 Grid Overlay (#3)
            if (_showGrid)
              Positioned.fill(
                child: IgnorePointer(
                  child: CustomPaint(painter: _GridPainter()),
                ),
              ),

            // Horizon Leveler (#3)
            if (_showGrid)
              Positioned(
                top: 38,
                left: 0,
                right: 0,
                child: IgnorePointer(
                  child: Center(
                    child: Transform.rotate(
                      angle: -_horizonDeg * 3.14159 / 180.0,
                      child: Container(
                        width: 44,
                        height: 2,
                        color: isLevel ? Colors.tealAccent : Colors.amberAccent.withValues(alpha: 0.7),
                      ),
                    ),
                  ),
                ),
              ),

            // Tap-to-focus ring (#10)
            if (_focusPoint != null)
              Positioned(
                left: (_focusPoint!.dx * constraints.maxWidth) - 22,
                top: (_focusPoint!.dy * constraints.maxHeight) - 22,
                child: IgnorePointer(
                  child: Container(
                    width: 44,
                    height: 44,
                    decoration: BoxDecoration(
                      shape: BoxShape.circle,
                      border: Border.all(color: Colors.amberAccent, width: 2),
                    ),
                  ),
                ),
              ),

            // Top bar
            Positioned(
              top: 4,
              left: 6,
              right: 6,
              child: SingleChildScrollView(
                scrollDirection: Axis.horizontal,
                child: Row(
                  children: [
                    _pillButton(Icons.aspect_ratio, _aspectMode, true, _isRecording ? null : _cycleAspect),
                    const SizedBox(width: 4),
                    _pillButton(
                      _orientationPolicy == 'LANDSCAPE'
                          ? Icons.stay_current_landscape
                          : (_orientationPolicy == 'PORTRAIT' ? Icons.stay_current_portrait : Icons.screen_rotation),
                      _orientationLabel(),
                      _orientationPolicy != 'AUTO',
                      _cycleOrientation,
                    ),
                    const SizedBox(width: 4),
                    if (_isVideoMode) ...[
                      _pillButton(Icons.high_quality, _videoQuality == 'UHD' ? '4K' : _videoQuality, _videoQuality == 'UHD', _isRecording ? null : _cycleQuality),
                      const SizedBox(width: 4),
                      _pillButton(Icons.speed, '${_videoFps}fps', _videoFps != 30, _isRecording ? null : _cycleFps),
                      const SizedBox(width: 4),
                      _pillButton(Icons.videocam_outlined, _eisEnabled ? 'EIS' : 'NoEIS', _eisEnabled, _isRecording ? null : () => _bridge.configureCamera(eisEnabled: !_eisEnabled)),
                    ] else ...[
                      _pillButton(Icons.auto_awesome, _extensionMode, _extensionMode != 'NONE', _cycleExtension),
                      const SizedBox(width: 4),
                      _pillButton(Icons.timelapse, _timeLapseSec == 0 ? 'TL' : '${_timeLapseSec}s', _timeLapseSec > 0, _toggleTimeLapse),
                    ],
                    const SizedBox(width: 4),
                    _pillButton(
                      _flashMode == 'TORCH' ? Icons.flashlight_on : (_flashMode == 'OFF' ? Icons.flash_off : Icons.flash_on),
                      _flashMode,
                      _flashMode == 'ON' || _flashMode == 'TORCH',
                      _cycleFlash,
                    ),
                    const SizedBox(width: 4),
                    if (!_isVideoMode)
                      _pillButton(Icons.timer, _timerSec == 0 ? '0s' : '${_timerSec}s', _timerSec > 0, _cycleTimer),
                    const SizedBox(width: 4),
                    _pillButton(Icons.grid_on, 'شبكة', _showGrid, () {
                      setState(() => _showGrid = !_showGrid);
                      _bridge.setHorizonEnabled(_showGrid);
                    }),
                    const SizedBox(width: 4),
                    _pillButton(Icons.tune, 'Pro', _showProPanel, () => setState(() => _showProPanel = !_showProPanel)),
                  ],
                ),
              ),
            ),

            // Recording badge + Live Audio VU Meter (#12)
            if (_isRecording)
              Positioned(
                top: 44,
                left: 0,
                right: 0,
                child: Center(
                  child: Container(
                    padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                    decoration: BoxDecoration(
                      color: Colors.red.withValues(alpha: 0.85),
                      borderRadius: BorderRadius.circular(14),
                    ),
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Text(
                          '${_isPaused ? "موقوف" : "REC"} ${_formatDuration(_recordSec)}',
                          style: const TextStyle(fontSize: 11, fontWeight: FontWeight.bold, color: Colors.white),
                        ),
                        const SizedBox(width: 6),
                        SizedBox(
                          width: 36,
                          height: 6,
                          child: LinearProgressIndicator(
                            value: _audioAmp.clamp(0.08, 1.0),
                            color: Colors.tealAccent,
                            backgroundColor: Colors.black38,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),

            if (_timeLapseTimer != null)
              Positioned(
                top: 44,
                left: 0,
                right: 0,
                child: Center(
                  child: Chip(
                    label: Text('Time-Lapse: $_timeLapseCount صورة', style: const TextStyle(fontSize: 11)),
                    backgroundColor: Colors.amber.withValues(alpha: 0.85),
                  ),
                ),
              ),

            if (_countdown > 0)
              Center(
                child: Container(
                  padding: const EdgeInsets.all(20),
                  decoration: const BoxDecoration(color: Colors.black54, shape: BoxShape.circle),
                  child: Text('$_countdown', style: const TextStyle(fontSize: 42, fontWeight: FontWeight.bold, color: Colors.amber)),
                ),
              ),

            if (_statusBanner != null)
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
                      border: Border.all(color: Colors.tealAccent.withValues(alpha: 0.5)),
                    ),
                    child: Text(_statusBanner!, style: const TextStyle(fontSize: 12, color: Colors.white), textAlign: TextAlign.center),
                  ),
                ),
              ),

            // Pro Manual Panel (#1 Zoom, Exposure, WB, ISO)
            if (_showProPanel)
              Positioned(
                bottom: 84,
                left: 8,
                right: 8,
                child: Container(
                  padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                  decoration: BoxDecoration(
                    color: Colors.black.withValues(alpha: 0.82),
                    borderRadius: BorderRadius.circular(12),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Row(
                        children: [
                          const Text('زوم', style: TextStyle(fontSize: 10)),
                          Expanded(
                            child: Slider(
                              value: _currentZoom.clamp(_minZoom, _maxZoom),
                              min: _minZoom,
                              max: _maxZoom.clamp(1.1, 10.0),
                              onChanged: (v) {
                                setState(() => _currentZoom = v);
                                _bridge.setZoom(v);
                              },
                            ),
                          ),
                          Text('${_currentZoom.toStringAsFixed(1)}x', style: const TextStyle(fontSize: 10)),
                        ],
                      ),
                      if (_expMax > _expMin)
                        Row(
                          children: [
                            const Text('EV', style: TextStyle(fontSize: 10)),
                            Expanded(
                              child: Slider(
                                value: _expIndex.toDouble().clamp(_expMin.toDouble(), _expMax.toDouble()),
                                min: _expMin.toDouble(),
                                max: _expMax.toDouble(),
                                divisions: (_expMax - _expMin).clamp(1, 20),
                                onChanged: (v) {
                                  final idx = v.round();
                                  setState(() => _expIndex = idx);
                                  _bridge.setExposure(idx);
                                },
                              ),
                            ),
                            Text('$_expIndex', style: const TextStyle(fontSize: 10)),
                          ],
                        ),
                      SingleChildScrollView(
                        scrollDirection: Axis.horizontal,
                        child: Row(
                          children: [
                            for (final wb in ['AUTO', 'DAYLIGHT', 'CLOUDY', 'TUNGSTEN'])
                              Padding(
                                padding: const EdgeInsets.only(right: 4),
                                child: ChoiceChip(
                                  label: Text(wb, style: const TextStyle(fontSize: 9)),
                                  selected: _wbMode == wb,
                                  visualDensity: VisualDensity.compact,
                                  onSelected: (_) => _bridge.configureCamera(wbMode: wb),
                                ),
                              ),
                            for (final iso in [0, 100, 400, 800, 1600])
                              Padding(
                                padding: const EdgeInsets.only(right: 4),
                                child: ChoiceChip(
                                  label: Text(iso == 0 ? 'ISO Auto' : 'ISO $iso', style: const TextStyle(fontSize: 9)),
                                  selected: _manualIso == iso,
                                  visualDensity: VisualDensity.compact,
                                  onSelected: (_) => _bridge.configureCamera(manualIso: iso),
                                ),
                              ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              ),

            // Bottom Controls
            Positioned(
              bottom: 4,
              left: 6,
              right: 6,
              child: Container(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                decoration: BoxDecoration(
                  color: Colors.black.withValues(alpha: 0.72),
                  borderRadius: BorderRadius.circular(16),
                ),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Row(
                      mainAxisAlignment: MainAxisAlignment.center,
                      children: [
                        _lensChip('0.5x واسعة', 'back_wide'),
                        const SizedBox(width: 6),
                        _lensChip('1x أساسية', 'back_main'),
                        const SizedBox(width: 6),
                        _lensChip('داخلية', 'front'),
                      ],
                    ),
                    const SizedBox(height: 6),
                    Row(
                      mainAxisAlignment: MainAxisAlignment.spaceBetween,
                      children: [
                        SegmentedButton<bool>(
                          showSelectedIcon: false,
                          style: ButtonStyle(
                            visualDensity: VisualDensity.compact,
                            tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                            padding: WidgetStateProperty.all(const EdgeInsets.symmetric(horizontal: 8)),
                          ),
                          segments: const [
                            ButtonSegment(value: false, label: Text('صورة', style: TextStyle(fontSize: 11))),
                            ButtonSegment(value: true, label: Text('فيديو', style: TextStyle(fontSize: 11))),
                          ],
                          selected: {_isVideoMode},
                          onSelectionChanged: _isRecording
                              ? null
                              : (s) {
                                  final vid = s.first;
                                  _bridge.configureCamera(isVideoMode: vid, aspectMode: vid ? '16:9' : '4:3');
                                },
                        ),
                        GestureDetector(
                          onTap: _onShutterPressed,
                          child: Container(
                            width: 48,
                            height: 48,
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              border: Border.all(color: Colors.white, width: 3),
                            ),
                            padding: const EdgeInsets.all(4),
                            child: Container(
                              decoration: BoxDecoration(
                                color: (_isVideoMode || _timeLapseTimer != null)
                                    ? ((_isRecording || _timeLapseTimer != null) ? Colors.redAccent : Colors.red)
                                    : Colors.white,
                                borderRadius: BorderRadius.circular((_isRecording || _timeLapseTimer != null) ? 6 : 24),
                              ),
                            ),
                          ),
                        ),
                        if (_isRecording)
                          IconButton.filledTonal(
                            onPressed: () => _bridge.pauseOrResumeRecording(),
                            icon: Icon(_isPaused ? Icons.play_arrow : Icons.pause, size: 20),
                          )
                        else
                          IconButton.filledTonal(
                            onPressed: () => _bridge.launchApp('com.sec.android.app.camera'),
                            icon: const Icon(Icons.camera_enhance, size: 18),
                            tooltip: 'كاميرا سامسونج',
                          ),
                      ],
                    ),
                  ],
                ),
              ),
            ),
          ],
        );
      },
    );
  }

  Widget _lensChip(String label, String key) {
    final selected = _lensKey == key;
    return InkWell(
      onTap: _isRecording ? null : () => _bridge.configureCamera(lensKey: key),
      borderRadius: BorderRadius.circular(12),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 3),
        decoration: BoxDecoration(
          color: selected ? Colors.tealAccent.withValues(alpha: 0.25) : Colors.white10,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: selected ? Colors.tealAccent : Colors.white24),
        ),
        child: Text(
          label,
          style: TextStyle(fontSize: 10, color: selected ? Colors.tealAccent : Colors.white70, fontWeight: selected ? FontWeight.bold : FontWeight.normal),
        ),
      ),
    );
  }

  Widget _pillButton(IconData icon, String label, bool active, VoidCallback? onTap) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(12),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        decoration: BoxDecoration(
          color: active ? Colors.teal.withValues(alpha: 0.78) : Colors.black.withValues(alpha: 0.65),
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: active ? Colors.tealAccent : Colors.white24),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(icon, size: 13, color: Colors.white),
            const SizedBox(width: 4),
            Text(label, style: const TextStyle(fontSize: 10, color: Colors.white)),
          ],
        ),
      ),
    );
  }
}

class _GridPainter extends CustomPainter {
  @override
  void paint(Canvas canvas, Size size) {
    final paint = Paint()
      ..color = Colors.white.withValues(alpha: 0.22)
      ..strokeWidth = 0.8;
    for (var i = 1; i <= 2; i++) {
      final dx = size.width * i / 3;
      final dy = size.height * i / 3;
      canvas.drawLine(Offset(dx, 0), Offset(dx, size.height), paint);
      canvas.drawLine(Offset(0, dy), Offset(size.width, dy), paint);
    }
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}
