import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import '../theme.dart';
import 'package:flutter/services.dart';
import '../services/hub_bridge.dart';
import 'cover_browser_screen.dart';

class CameraTab extends StatefulWidget {
  final VoidCallback? onOpenGallery;
  final void Function(bool locked)? onLockChanged;

  const CameraTab({super.key, this.onOpenGallery, this.onLockChanged});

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
  String _extensionMode = 'AUTO';
  List<String> _availableExt = const ['NONE', 'AUTO'];
  String _lensKey = 'back_main';
  String _orientationPolicy = 'AUTO';
  int _effectiveRotDeg = 0;
  String _flashMode = 'AUTO';

  bool _isRecording = false;
  bool _isPaused = false;
  bool _isMuted = false;
  int _recordSec = 0;
  double _audioAmp = 0.0;
  int _timerSec = 0;
  int _countdown = 0;
  Timer? _countdownTimer;
  bool _videoTimedEnabled = false;
  int _videoAutoStopSec = 0;
  Timer? _videoAutoStopTimer;

  // Pocket Touch Lock
  bool _touchLocked = false;

  // AI Smart Target Zoom
  bool _aiAutoZoom = false;
  bool _showAiPanel = false;
  String _aiTargets = 'person, ball';
  String? _aiStatusText;
  final _aiTargetsCtrl = TextEditingController();
  final _geminiKeyCtrl = TextEditingController();

  bool _scannerEnabled = false;
  String? _scannedValue;
  String? _scannedFormat;

  bool _showGrid = true;
  bool _cctvBusy = false;
  int _previewGen = 0;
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
  bool _showSettingsPanel = false;
  Timer? _panelAutoCollapseTimer;
  String? _statusBanner;

  void _touchPanelActivity() {
    _panelAutoCollapseTimer?.cancel();
    if (!_showSettingsPanel && !_showAiPanel) return;
    _panelAutoCollapseTimer = Timer(const Duration(seconds: 8), () {
      if (!mounted) return;
      setState(() {
        _showSettingsPanel = false;
        _showAiPanel = false;
      });
    });
  }

  @override
  void initState() {
    super.initState();
    _bridge.setHorizonEnabled(_showGrid);
    _bridge.refreshCameraState();
    _loadAiPrefs();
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
          _extensionMode = (event['extensionMode'] as String?) ?? _extensionMode;
          final exts = event['availableExtensions'];
          if (exts is List) _availableExt = exts.map((e) => e.toString()).toList();
          _lensKey = (event['lensKey'] as String?) ?? _lensKey;
          _orientationPolicy = (event['orientationPolicy'] as String?) ?? _orientationPolicy;
          _effectiveRotDeg = (event['effectiveRotationDeg'] as int?) ?? 0;
          _isRecording = event['isRecording'] == true;
          _isPaused = event['isPaused'] == true;
          _isMuted = event['isMuted'] == true;
          _scannerEnabled = event['scannerEnabled'] == true;
          _aiAutoZoom = event['aiAutoZoomEnabled'] == true;
          _recordSec = (event['recordingSeconds'] as int?) ?? _recordSec;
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
      } else if (type == 'ai_status') {
        setState(() => _aiStatusText = event['text']?.toString());
      } else if (type == 'barcode') {
        final val = (event['value'] as String?) ?? '';
        final fmt = (event['format'] as String?) ?? 'QR';
        if (val.isNotEmpty) {
          HapticFeedback.mediumImpact();
          setState(() {
            _scannedValue = val;
            _scannedFormat = fmt;
          });
        }
      } else if (type == 'volume_shutter') {
        if (!_touchLocked) _onShutterPressed();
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
      } else if (type == 'camera_busy_cctv') {
        setState(() => _cctvBusy = true);
      } else if (type == 'error') {
        _showToast(event['message']?.toString() ?? 'خطأ بالكاميرا');
      }
    });
  }

  Future<void> _loadAiPrefs() async {
    final p = await _bridge.getAiSettings();
    if (!mounted) return;
    setState(() {
      _aiTargets = p['aiTargets'] ?? 'person, ball';
      _aiTargetsCtrl.text = _aiTargets;
      _geminiKeyCtrl.text = p['geminiApiKey'] ?? '';
    });
  }

  @override
  void dispose() {
    _bridge.setHorizonEnabled(false);
    _sub?.cancel();
    _countdownTimer?.cancel();
    _videoAutoStopTimer?.cancel();
    _timeLapseTimer?.cancel();
    _panelAutoCollapseTimer?.cancel();
    _aiTargetsCtrl.dispose();
    _geminiKeyCtrl.dispose();
    super.dispose();
  }

  void _showToast(String msg) {
    if (!mounted) return;
    setState(() => _statusBanner = msg);
    Future.delayed(const Duration(seconds: 2), () {
      if (mounted && _statusBanner == msg) setState(() => _statusBanner = null);
    });
  }

  void _setLocked(bool locked) {
    setState(() {
      _touchLocked = locked;
      if (locked) {
        _showSettingsPanel = false;
        _showAiPanel = false;
      }
    });
    widget.onLockChanged?.call(locked);
  }

  String _formatDuration(int sec) {
    final m = (sec ~/ 60).toString().padLeft(2, '0');
    final s = (sec % 60).toString().padLeft(2, '0');
    return '$m:$s';
  }

  void _cycleAspect() => _bridge.configureCamera(aspectMode: _aspectMode == '4:3' ? '16:9' : '4:3');

  void _cycleOrientation() {
    final next = switch (_orientationPolicy) {
      'AUTO' => 'PORTRAIT',
      'PORTRAIT' => 'LANDSCAPE',
      'LANDSCAPE' => 'FLIP180',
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
    if (_isVideoMode) {
      if (!_videoTimedEnabled) {
        setState(() {
          _videoTimedEnabled = true;
          _timerSec = 3;
          _videoAutoStopSec = 300; // 5m default when activated
        });
        _showToast('⏱️ تم تفعيل مؤقت الفيديو: يبدأ بعد 3ث ولمدة 5د');
      } else if (_videoAutoStopSec == 300) {
        setState(() {
          _timerSec = 10;
          _videoAutoStopSec = 900; // 15m
        });
        _showToast('⏱️ مؤقت الفيديو: يبدأ بعد 10ث ولمدة 15د');
      } else {
        setState(() {
          _videoTimedEnabled = false;
          _timerSec = 0;
          _videoAutoStopSec = 0;
          _countdown = 0;
        });
        _countdownTimer?.cancel();
        _videoAutoStopTimer?.cancel();
        _showToast('تم إلغاء تفعيل مؤقت التسجيل');
      }
      return;
    }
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

  void _stepZoom(double delta) {
    final target = (_currentZoom + delta).clamp(_minZoom, _maxZoom);
    setState(() => _currentZoom = target);
    _bridge.setZoom(target);
  }

  Future<void> _startVideoNowWithOptionalStop() async {
    await _bridge.startRecording(withAudio: true);
    _videoAutoStopTimer?.cancel();
    if (_videoTimedEnabled && _videoAutoStopSec > 0) {
      _videoAutoStopTimer = Timer(Duration(seconds: _videoAutoStopSec), () async {
        if (!mounted) return;
        await _bridge.stopRecording();
        _showToast('⏱️ انتهى مؤقت التسجيل وتوقف الفيديو تلقائياً');
      });
    }
  }

  Future<void> _onShutterPressed() async {
    if (_isVideoMode) {
      if (_isRecording) {
        _videoAutoStopTimer?.cancel();
        await _bridge.stopRecording();
      } else if (_countdown > 0) {
        _countdownTimer?.cancel();
        setState(() => _countdown = 0);
        _showToast('تم إلغاء عدّاد البدء');
      } else if (_videoTimedEnabled && _timerSec > 0) {
        setState(() => _countdown = _timerSec);
        _countdownTimer?.cancel();
        _countdownTimer = Timer.periodic(const Duration(seconds: 1), (t) async {
          if (!mounted || !_videoTimedEnabled) {
            t.cancel();
            return;
          }
          if (_countdown <= 1) {
            t.cancel();
            setState(() => _countdown = 0);
            await _startVideoNowWithOptionalStop();
          } else {
            setState(() => _countdown -= 1);
          }
        });
      } else {
        await _startVideoNowWithOptionalStop();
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
      'PORTRAIT' => 'مقفول طولي',
      'LANDSCAPE' => 'مقفول عرضي',
      'FLIP180' => 'عكس 180°',
      _ => 'تلقائي',
    };
  }

  @override
  Widget build(BuildContext context) {
    final isLevel = _horizonDeg.abs() <= 2.5 || (_horizonDeg.abs() - 90).abs() <= 2.5;
    return LayoutBuilder(
      builder: (ctx, constraints) {
        return Stack(
          children: [
            // Full CameraX Preview
            Positioned.fill(
              child: Container(
                color: Colors.black,
                child: defaultTargetPlatform == TargetPlatform.android
                    ? AndroidView(
                        key: ValueKey(_previewGen),
                        viewType: 'flip_cover_hub/camera_preview',
                        creationParamsCodec: const StandardMessageCodec(),
                      )
                    : const Center(child: Text('Android CameraX Preview')),
              ),
            ),

            // The background surveillance owns the camera: say so instead of a black screen.
            if (_cctvBusy)
              Positioned.fill(
                child: Container(
                  color: Colors.black87,
                  padding: const EdgeInsets.all(20),
                  alignment: Alignment.center,
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      const Icon(Icons.videocam, size: 40, color: Colors.white70),
                      const SizedBox(height: 10),
                      const Text(
                        'الكاميرا شغالة دلوقتي في المراقبة\nعشان كده الصورة مش ظاهرة هنا',
                        textAlign: TextAlign.center,
                        style: TextStyle(fontSize: 16, color: Colors.white, height: 1.5),
                      ),
                      const SizedBox(height: 6),
                      const Text(
                        'وقّف المراقبة من تبويب "مراقبة" وبعدين ارجع هنا',
                        textAlign: TextAlign.center,
                        style: TextStyle(fontSize: 13, color: Colors.white70),
                      ),
                      const SizedBox(height: 14),
                      FilledButton.icon(
                        onPressed: () => setState(() {
                          _cctvBusy = false;
                          _previewGen++;
                        }),
                        icon: const Icon(Icons.refresh),
                        label: const Text('حاول تاني'),
                      ),
                    ],
                  ),
                ),
              ),

            if (_showGrid)
              Positioned.fill(
                child: IgnorePointer(child: CustomPaint(painter: _GridPainter())),
              ),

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
                        color: isLevel ? Fg.pinkOnVideo : Colors.amberAccent.withValues(alpha: 0.7),
                      ),
                    ),
                  ),
                ),
              ),

            if (_scannerEnabled)
              Center(
                child: IgnorePointer(
                  child: Container(
                    width: 170,
                    height: 170,
                    decoration: BoxDecoration(
                      border: Border.all(color: Fg.pinkOnVideo, width: 2),
                      borderRadius: BorderRadius.circular(14),
                    ),
                    alignment: Alignment.bottomCenter,
                    padding: const EdgeInsets.only(bottom: 6),
                    child: const Text(
                      'وجّه الكاميرا للباركود / QR',
                      style: TextStyle(fontSize: 10, color: Fg.pinkOnVideo, backgroundColor: Colors.black54),
                    ),
                  ),
                ),
              ),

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

            // Tap outside any popup panel to close it!
            if (_showSettingsPanel || _showAiPanel)
              Positioned.fill(
                child: GestureDetector(
                  behavior: HitTestBehavior.translucent,
                  onTap: () => setState(() {
                    _showSettingsPanel = false;
                    _showAiPanel = false;
                  }),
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
                    _pillButton(
                      Icons.lock_outline,
                      'قفل',
                      _touchLocked,
                      () => _setLocked(true),
                    ),
                    const SizedBox(width: 4),
                    _pillButton(
                      Icons.psychology,
                      'AI زوم',
                      _aiAutoZoom || _showAiPanel,
                      () {
                        setState(() {
                          _showAiPanel = !_showAiPanel;
                          _showSettingsPanel = false;
                        });
                        _touchPanelActivity();
                      },
                    ),
                    const SizedBox(width: 4),
                    _pillButton(
                      Icons.qr_code_scanner,
                      _scannerEnabled ? 'إغلاق باركود' : 'باركود',
                      _scannerEnabled,
                      _isRecording ? null : () => _bridge.configureCamera(scannerEnabled: !_scannerEnabled),
                    ),
                    const SizedBox(width: 4),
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
                    _pillButton(
                      Icons.timer,
                      _isVideoMode
                          ? (_videoTimedEnabled ? '${_timerSec}s/${_videoAutoStopSec ~/ 60}m' : 'مؤقت: لا')
                          : (_timerSec == 0 ? '0s' : '${_timerSec}s'),
                      _isVideoMode ? _videoTimedEnabled : _timerSec > 0,
                      _cycleTimer,
                    ),
                    const SizedBox(width: 4),
                    _pillButton(Icons.tune, 'إعدادات', _showSettingsPanel, () {
                      setState(() {
                        _showSettingsPanel = !_showSettingsPanel;
                        _showAiPanel = false;
                      });
                      _touchPanelActivity();
                    }),
                  ],
                ),
              ),
            ),

            // Recording + AI live badge
            if (_isRecording || (_aiAutoZoom && _aiStatusText != null))
              Positioned(
                top: 42,
                left: 0,
                right: 0,
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    if (_isRecording)
                      Container(
                        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
                        decoration: BoxDecoration(
                          color: Colors.red.withValues(alpha: 0.88),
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
                                value: _isMuted ? 0.0 : _audioAmp.clamp(0.08, 1.0),
                                color: Fg.pinkOnVideo,
                                backgroundColor: Colors.black38,
                              ),
                            ),
                          ],
                        ),
                      ),
                    if (_aiAutoZoom && _aiStatusText != null)
                      Container(
                        margin: const EdgeInsets.only(top: 4),
                        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                        decoration: BoxDecoration(
                          color: Colors.black87,
                          borderRadius: BorderRadius.circular(10),
                          border: Border.all(color: Fg.pinkOnVideo.withValues(alpha: 0.6)),
                        ),
                        child: Text(_aiStatusText!, style: const TextStyle(fontSize: 10, color: Fg.pinkOnVideo)),
                      ),
                  ],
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
                      border: Border.all(color: Fg.pinkOnVideo.withValues(alpha: 0.5)),
                    ),
                    child: Text(_statusBanner!, style: const TextStyle(fontSize: 12, color: Colors.white), textAlign: TextAlign.center),
                  ),
                ),
              ),

            // Scanned QR / Barcode card
            if (_scannedValue != null)
              Positioned(
                top: 44,
                left: 8,
                right: 8,
                child: Container(
                  padding: const EdgeInsets.all(10),
                  decoration: BoxDecoration(
                    color: const Color(0xFF131A21).withValues(alpha: 0.96),
                    borderRadius: BorderRadius.circular(14),
                    border: Border.all(color: Fg.pinkOnVideo),
                  ),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Row(
                        children: [
                          const Icon(Icons.qr_code_2, size: 16, color: Fg.pinkOnVideo),
                          const SizedBox(width: 6),
                          Expanded(
                            child: Text('تم المسح ($_scannedFormat)',
                                style: const TextStyle(fontSize: 11, fontWeight: FontWeight.bold, color: Fg.pinkOnVideo)),
                          ),
                          IconButton(
                            icon: const Icon(Icons.close, size: 16),
                            padding: EdgeInsets.zero,
                            constraints: const BoxConstraints(minWidth: 26, minHeight: 26),
                            onPressed: () => setState(() => _scannedValue = null),
                          ),
                        ],
                      ),
                      SelectableText(_scannedValue!, style: const TextStyle(fontSize: 11, color: Colors.white), maxLines: 3),
                      const SizedBox(height: 6),
                      Wrap(
                        spacing: 6,
                        children: [
                          ActionChip(
                            label: const Text('نسخ', style: TextStyle(fontSize: 10)),
                            visualDensity: VisualDensity.compact,
                            onPressed: () {
                              Clipboard.setData(ClipboardData(text: _scannedValue!));
                              _showToast('تم نسخ الكود');
                            },
                          ),
                          if (_scannedValue!.startsWith('http://') || _scannedValue!.startsWith('https://'))
                            ActionChip(
                              label: const Text('فتح داخل الغلاف', style: TextStyle(fontSize: 10)),
                              visualDensity: VisualDensity.compact,
                              onPressed: () {
                                final u = _scannedValue!;
                                Navigator.of(context).push(MaterialPageRoute(builder: (_) => CoverBrowserScreen(initialUrl: u)));
                              },
                            ),
                          if (_scannedValue!.startsWith('tel:') || RegExp(r'^\+?[0-9]{6,}$').hasMatch(_scannedValue!.trim()))
                            ActionChip(
                              label: const Text('اتصال مباشر', style: TextStyle(fontSize: 10)),
                              visualDensity: VisualDensity.compact,
                              onPressed: () => _bridge.dialNumber(_scannedValue!.replaceFirst('tel:', '')),
                            ),
                        ],
                      ),
                    ],
                  ),
                ),
              ),

            // AI Target Tracking & Gemini API Panel
            if (_showAiPanel)
              Positioned(
                top: 44,
                left: 8,
                right: 8,
                child: Listener(
                  onPointerDown: (_) => _touchPanelActivity(),
                  child: Container(
                  padding: const EdgeInsets.all(10),
                  decoration: BoxDecoration(
                    color: const Color(0xFF12181E).withValues(alpha: 0.96),
                    borderRadius: BorderRadius.circular(14),
                    border: Border.all(color: Fg.pinkOnVideo),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      SwitchListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        title: const Text('تفعيل الزوم التلقائي بالذكاء الاصطناعي', style: TextStyle(fontSize: 11, fontWeight: FontWeight.bold)),
                        subtitle: const Text('يقرب تلقائياً على الهدف البعيد ويرجع 1x لما يقرب', style: TextStyle(fontSize: 9)),
                        value: _aiAutoZoom,
                        onChanged: _isRecording
                            ? null
                            : (v) async {
                                if (v && !_isVideoMode) {
                                  await _bridge.configureCamera(isVideoMode: true, aspectMode: '16:9');
                                }
                                await _bridge.configureCamera(aiAutoZoomEnabled: v);
                              },
                      ),
                      Wrap(
                        spacing: 4,
                        children: [
                          for (final t in [
                            ('كورة', 'ball'),
                            ('شخص / لاعب', 'person'),
                            ('كورة + لاعب', 'person, ball'),
                          ])
                            ChoiceChip(
                              label: Text(t.$1, style: const TextStyle(fontSize: 9)),
                              selected: _aiTargets == t.$2,
                              visualDensity: VisualDensity.compact,
                              onSelected: (_) {
                                setState(() {
                                  _aiTargets = t.$2;
                                  _aiTargetsCtrl.text = t.$2;
                                });
                                _bridge.saveAiSettings(_geminiKeyCtrl.text.trim(), t.$2);
                              },
                            ),
                        ],
                      ),
                      const SizedBox(height: 6),
                      TextField(
                        controller: _aiTargetsCtrl,
                        style: const TextStyle(fontSize: 10),
                        decoration: const InputDecoration(
                          labelText: 'أو اكتب الهدف (مثال: اللاعب رقم 10 والكورة)',
                          isDense: true,
                        ),
                      ),
                      const SizedBox(height: 6),
                      Row(
                        children: [
                          Expanded(
                            child: TextField(
                              controller: _geminiKeyCtrl,
                              obscureText: true,
                              style: const TextStyle(fontSize: 10),
                              decoration: const InputDecoration(
                                labelText: 'Gemini API Key (اختياري لذكاء أعمق)',
                                isDense: true,
                              ),
                            ),
                          ),
                          const SizedBox(width: 6),
                          FilledButton.tonal(
                            onPressed: () async {
                              await _bridge.saveAiSettings(_geminiKeyCtrl.text.trim(), _aiTargetsCtrl.text.trim());
                              setState(() {
                                _aiTargets = _aiTargetsCtrl.text.trim();
                                _showAiPanel = false;
                              });
                              _showToast('تم حفظ إعدادات الذكاء الاصطناعي');
                            },
                            child: const Text('حفظ', style: TextStyle(fontSize: 10)),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
                ),
              ),

            // Settings Menu (tapping outside closes it)
            if (_showSettingsPanel)
              Positioned(
                bottom: 122,
                left: 10,
                right: 10,
                child: Listener(
                  onPointerDown: (_) => _touchPanelActivity(),
                  child: Container(
                  padding: const EdgeInsets.all(10),
                  decoration: BoxDecoration(
                    color: const Color(0xFF12181E).withValues(alpha: 0.94),
                    borderRadius: BorderRadius.circular(14),
                    border: Border.all(color: Fg.pinkOnVideo.withValues(alpha: 0.5)),
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      if (_expMax > _expMin)
                        Row(
                          children: [
                            const Text('إضاءة الصورة:', style: TextStyle(fontSize: 11)),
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
                            Text('$_expIndex', style: const TextStyle(fontSize: 11)),
                          ],
                        ),
                      SwitchListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        title: const Text('تثبيت الاهتزاز في الفيديو', style: TextStyle(fontSize: 11)),
                        value: _eisEnabled,
                        onChanged: _isRecording ? null : (v) => _bridge.configureCamera(eisEnabled: v),
                      ),
                      SwitchListTile(
                        dense: true,
                        contentPadding: EdgeInsets.zero,
                        title: const Text('شبكة التصوير وميزان الأفق', style: TextStyle(fontSize: 11)),
                        value: _showGrid,
                        onChanged: (v) {
                          setState(() => _showGrid = v);
                          _bridge.setHorizonEnabled(v);
                        },
                      ),
                    ],
                  ),
                ),
                ),
              ),

            // Always-Visible On-Screen Zoom Bar + Bottom Capture Bar
            Positioned(
              bottom: 4,
              left: 6,
              right: 6,
              child: Container(
                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
                decoration: BoxDecoration(
                  color: Colors.black.withValues(alpha: 0.78),
                  borderRadius: BorderRadius.circular(16),
                ),
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Row(
                      children: [
                        _zoomStepBtn(Icons.remove, () => _stepZoom(-0.5)),
                        Expanded(
                          child: SliderTheme(
                            data: SliderTheme.of(context).copyWith(
                              trackHeight: 2.5,
                              thumbShape: const RoundSliderThumbShape(enabledThumbRadius: 7),
                              overlayShape: const RoundSliderOverlayShape(overlayRadius: 12),
                            ),
                            child: Slider(
                              value: _currentZoom.clamp(_minZoom, _maxZoom.clamp(1.1, 10.0)),
                              min: _minZoom,
                              max: _maxZoom.clamp(1.1, 10.0),
                              onChanged: (v) {
                                setState(() => _currentZoom = v);
                                _bridge.setZoom(v);
                              },
                            ),
                          ),
                        ),
                        _zoomStepBtn(Icons.add, () => _stepZoom(0.5)),
                        const SizedBox(width: 4),
                        Text(
                          '${_currentZoom.toStringAsFixed(1)}x',
                          style: const TextStyle(fontSize: 11, fontWeight: FontWeight.bold, color: Fg.pinkOnVideo),
                        ),
                      ],
                    ),
                    SingleChildScrollView(
                      scrollDirection: Axis.horizontal,
                      child: Row(
                        mainAxisAlignment: MainAxisAlignment.center,
                        children: [
                          _lensChip('0.5x واسعة', 'back_wide'),
                          const SizedBox(width: 4),
                          _lensChip('1x أساسية', 'back_main'),
                          const SizedBox(width: 4),
                          for (final z in [2.0, 3.0, 5.0])
                            if (z <= _maxZoom)
                              Padding(
                                padding: const EdgeInsets.only(right: 4),
                                child: _zoomPresetChip(z),
                              ),
                          const SizedBox(width: 4),
                          _lensChip('داخلية', 'front'),
                        ],
                      ),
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
                            width: 46,
                            height: 46,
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
                          Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              IconButton.filledTonal(
                                onPressed: () => _bridge.pauseOrResumeRecording(),
                                icon: Icon(_isPaused ? Icons.play_arrow : Icons.pause, size: 18),
                                visualDensity: VisualDensity.compact,
                              ),
                              const SizedBox(width: 4),
                              IconButton.filledTonal(
                                onPressed: () => _bridge.toggleMuteRecording(),
                                icon: Icon(_isMuted ? Icons.mic_off : Icons.mic, size: 18, color: _isMuted ? Colors.redAccent : null),
                                visualDensity: VisualDensity.compact,
                              ),
                            ],
                          )
                        else
                          IconButton.filledTonal(
                            onPressed: widget.onOpenGallery,
                            icon: const Icon(Icons.photo_library, size: 18),
                            tooltip: 'الاستوديو',
                          ),
                      ],
                    ),
                  ],
                ),
              ),
            ),

            // Pocket / Touch Lock Shield (prevents accidental stops/edits in pocket)
            if (_touchLocked)
              Positioned.fill(
                child: AbsorbPointer(
                  absorbing: false,
                  child: GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTap: () => _showToast('الشاشة مقفولة — اضغط مطولاً على القفل لفتحه'),
                    child: Container(
                      color: Colors.black.withValues(alpha: 0.25),
                      alignment: Alignment.center,
                      child: GestureDetector(
                        onLongPress: () => _setLocked(false),
                        child: Container(
                          padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
                          decoration: BoxDecoration(
                            color: Colors.black87,
                            borderRadius: BorderRadius.circular(18),
                            border: Border.all(color: Colors.amberAccent, width: 1.5),
                          ),
                          child: Column(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              const Icon(Icons.lock, color: Colors.amberAccent, size: 26),
                              const SizedBox(height: 4),
                              Text(
                                _isRecording ? 'يسجل محمي (${_formatDuration(_recordSec)})' : 'الشاشة مقفولة للحماية',
                                style: const TextStyle(fontSize: 12, fontWeight: FontWeight.bold),
                              ),
                              const Text('اضغط مطولاً هنا لفك القفل', style: TextStyle(fontSize: 10, color: Colors.white70)),
                            ],
                          ),
                        ),
                      ),
                    ),
                  ),
                ),
              ),
          ],
        );
      },
    );
  }

  Widget _zoomStepBtn(IconData icon, VoidCallback onTap) {
    return InkWell(
      onTap: onTap,
      borderRadius: BorderRadius.circular(10),
      child: Container(
        padding: const EdgeInsets.all(4),
        decoration: BoxDecoration(color: Colors.white12, borderRadius: BorderRadius.circular(10)),
        child: Icon(icon, size: 15, color: Colors.white),
      ),
    );
  }

  Widget _zoomPresetChip(double z) {
    final active = (_currentZoom - z).abs() < 0.2 && _lensKey == 'back_main';
    return InkWell(
      onTap: () {
        if (_lensKey != 'back_main' && !_isRecording) {
          _bridge.configureCamera(lensKey: 'back_main');
        }
        setState(() => _currentZoom = z);
        _bridge.setZoom(z);
      },
      borderRadius: BorderRadius.circular(12),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
        decoration: BoxDecoration(
          color: active ? Fg.pinkOnVideo.withValues(alpha: 0.25) : Colors.white10,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: active ? Fg.pinkOnVideo : Colors.white24),
        ),
        child: Text('${z.toInt()}x', style: TextStyle(fontSize: 10, color: active ? Fg.pinkOnVideo : Colors.white70)),
      ),
    );
  }

  Widget _lensChip(String label, String key) {
    final selected = _lensKey == key;
    return InkWell(
      onTap: _isRecording ? null : () => _bridge.configureCamera(lensKey: key),
      borderRadius: BorderRadius.circular(12),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
        decoration: BoxDecoration(
          color: selected ? Fg.pinkOnVideo.withValues(alpha: 0.25) : Colors.white10,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: selected ? Fg.pinkOnVideo : Colors.white24),
        ),
        child: Text(
          label,
          style: TextStyle(fontSize: 10, color: selected ? Fg.pinkOnVideo : Colors.white70, fontWeight: selected ? FontWeight.bold : FontWeight.normal),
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
          color: active ? Fg.accent.withValues(alpha: 0.78) : Colors.black.withValues(alpha: 0.65),
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: active ? Fg.pinkOnVideo : Colors.white24),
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
