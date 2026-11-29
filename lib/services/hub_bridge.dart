import 'dart:async';
import 'package:flutter/services.dart';

class HubBridge {
  HubBridge._();
  static final HubBridge instance = HubBridge._();

  static const MethodChannel _methods = MethodChannel('flip_cover_hub/methods');
  static const EventChannel _events = EventChannel('flip_cover_hub/events');

  Stream<Map<String, dynamic>>? _eventStream;

  Stream<Map<String, dynamic>> get events {
    _eventStream ??= _events
        .receiveBroadcastStream()
        .map((e) => Map<String, dynamic>.from(e as Map));
    return _eventStream!;
  }

  Future<bool> checkPermissions() async {
    return await _methods.invokeMethod<bool>('checkPermissions') ?? false;
  }

  Future<bool> requestPermissions() async {
    return await _methods.invokeMethod<bool>('requestPermissions') ?? false;
  }

  // Camera
  Future<void> configureCamera({
    bool? isVideoMode,
    String? aspectMode,
    String? videoQuality,
    bool? lowBitrate,
    int? videoFps,
    bool? eisEnabled,
    String? wbMode,
    int? manualIso,
    String? extensionMode,
    String? lensKey,
    String? orientationPolicy,
    String? flashMode,
  }) async {
    final payload = <String, dynamic>{};
    if (isVideoMode != null) payload['isVideoMode'] = isVideoMode;
    if (aspectMode != null) payload['aspectMode'] = aspectMode;
    if (videoQuality != null) payload['videoQuality'] = videoQuality;
    if (lowBitrate != null) payload['lowBitrate'] = lowBitrate;
    if (videoFps != null) payload['videoFps'] = videoFps;
    if (eisEnabled != null) payload['eisEnabled'] = eisEnabled;
    if (wbMode != null) payload['wbMode'] = wbMode;
    if (manualIso != null) payload['manualIso'] = manualIso;
    if (extensionMode != null) payload['extensionMode'] = extensionMode;
    if (lensKey != null) payload['lensKey'] = lensKey;
    if (orientationPolicy != null) payload['orientationPolicy'] = orientationPolicy;
    if (flashMode != null) payload['flashMode'] = flashMode;
    await _methods.invokeMethod('cameraConfigure', payload);
  }

  Future<void> setZoom(double ratio) async {
    await _methods.invokeMethod('cameraZoom', {'ratio': ratio});
  }

  Future<void> setExposure(int index) async {
    await _methods.invokeMethod('cameraExposure', {'index': index});
  }

  Future<Map<String, dynamic>> takePhoto() async {
    final res = await _methods.invokeMethod<Map>('cameraTakePhoto');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<bool> startRecording({bool withAudio = true, bool surveillance = false}) async {
    return await _methods.invokeMethod<bool>(
          'cameraStartRecording',
          {'withAudio': withAudio, 'surveillance': surveillance},
        ) ??
        false;
  }

  Future<bool> pauseOrResumeRecording() async {
    return await _methods.invokeMethod<bool>('cameraPauseResume') ?? false;
  }

  Future<bool> stopRecording() async {
    return await _methods.invokeMethod<bool>('cameraStopRecording') ?? false;
  }

  Future<void> refreshCameraState() async {
    await _methods.invokeMethod('cameraRefreshState');
  }

  // Voice recorder
  Future<Map<String, dynamic>> startVoice() async {
    final res = await _methods.invokeMethod<Map>('voiceStart');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<Map<String, dynamic>> stopVoice() async {
    final res = await _methods.invokeMethod<Map>('voiceStop');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<List<Map<String, dynamic>>> listVoice() async {
    final res = await _methods.invokeMethod<List>('voiceList') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  Future<bool> playOrStopVoice(String uri) async {
    return await _methods.invokeMethod<bool>('voicePlayOrStop', {'uri': uri}) ?? false;
  }

  // System controls
  Future<Map<String, dynamic>> getSystemStatus() async {
    final res = await _methods.invokeMethod<Map>('systemStatus');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<String> setWifi(bool enable) async {
    return await _methods.invokeMethod<String>('setWifi', {'enable': enable}) ?? '';
  }

  Future<String> setBluetooth(bool enable) async {
    return await _methods.invokeMethod<String>('setBluetooth', {'enable': enable}) ?? '';
  }

  Future<String> setMobileData(bool enable) async {
    return await _methods.invokeMethod<String>('setMobileData', {'enable': enable}) ?? '';
  }

  Future<String> setRingerMode(String mode) async {
    return await _methods.invokeMethod<String>('setRingerMode', {'mode': mode}) ?? '';
  }

  Future<String> setDnd(bool enable) async {
    return await _methods.invokeMethod<String>('setDnd', {'enable': enable}) ?? '';
  }

  Future<String> setTorch(bool enable) async {
    return await _methods.invokeMethod<String>('setTorch', {'enable': enable}) ?? '';
  }

  Future<String> setBrightness(double value) async {
    return await _methods.invokeMethod<String>('setBrightness', {'value': value}) ?? '';
  }

  Future<String> setMediaVolume(double value) async {
    return await _methods.invokeMethod<String>('setMediaVolume', {'value': value}) ?? '';
  }

  Future<String> requestShizuku() async {
    return await _methods.invokeMethod<String>('requestShizuku') ?? '';
  }

  Future<bool> launchApp(String packageName) async {
    return await _methods.invokeMethod<bool>('launchApp', {'package': packageName}) ?? false;
  }

  Future<bool> openSettings(String action) async {
    return await _methods.invokeMethod<bool>('openSettings', {'action': action}) ?? false;
  }

  Future<List<Map<String, dynamic>>> getRecentMedia() async {
    final res = await _methods.invokeMethod<List>('recentMedia') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  Future<bool> openMedia(String uri, bool isVideo) async {
    return await _methods.invokeMethod<bool>('openMedia', {'uri': uri, 'isVideo': isVideo}) ?? false;
  }

  Future<bool> deleteMedia(String uri) async {
    return await _methods.invokeMethod<bool>('deleteMedia', {'uri': uri}) ?? false;
  }

  // Scheduler & Surveillance
  Future<bool> scheduleRecording({
    required int delaySeconds,
    required int durationMin,
    bool surveillance = false,
    bool lowBitrate = false,
  }) async {
    return await _methods.invokeMethod<bool>('scheduleRecording', {
          'delaySeconds': delaySeconds,
          'durationMin': durationMin,
          'surveillance': surveillance,
          'lowBitrate': lowBitrate,
        }) ??
        false;
  }

  Future<void> cancelSchedule() async {
    await _methods.invokeMethod('cancelSchedule');
  }

  Future<Map<String, bool>> getAutomationPermissions() async {
    final res = await _methods.invokeMethod<Map>('automationPermissions') ?? {};
    return res.map((k, v) => MapEntry(k.toString(), v == true));
  }

  Future<void> requestOverlay() async {
    await _methods.invokeMethod('requestOverlay');
  }

  Future<void> requestIgnoreBattery() async {
    await _methods.invokeMethod('requestIgnoreBattery');
  }

  Future<Map<String, dynamic>> getStorageStats() async {
    final res = await _methods.invokeMethod<Map>('storageStats') ?? {};
    return Map<String, dynamic>.from(res);
  }

  Future<int> enforceQuota({double maxSurvGb = 350.0, double minFreeGb = 25.0}) async {
    return await _methods.invokeMethod<int>('enforceQuota', {
          'maxSurvGb': maxSurvGb,
          'minFreeGb': minFreeGb,
        }) ??
        0;
  }

  Future<void> setWindowBlackout(bool enable) async {
    await _methods.invokeMethod('setWindowBlackout', {'enable': enable});
  }

  Future<void> setVolumeShutter(bool enable) async {
    await _methods.invokeMethod('setVolumeShutter', {'enable': enable});
  }

  Future<void> setHorizonEnabled(bool enable) async {
    await _methods.invokeMethod('setHorizonEnabled', {'enable': enable});
  }

  Future<void> openExactAlarmSettings() async {
    await _methods.invokeMethod('openExactAlarmSettings');
  }

  Future<void> openAutoStartSettings() async {
    await _methods.invokeMethod('openAutoStartSettings');
  }

  Future<Map<String, dynamic>> getCctvState() async {
    final res = await _methods.invokeMethod<Map>('cctvGetState') ?? {};
    return Map<String, dynamic>.from(res);
  }

  Future<void> saveCctvConfig(Map<String, dynamic> config) async {
    await _methods.invokeMethod('cctvSaveConfig', config);
  }

  Future<void> saveCctvWindows(List<Map<String, dynamic>> windows) async {
    await _methods.invokeMethod('cctvSaveWindows', {'windows': windows});
  }

  Future<void> startCctvService() async {
    await _methods.invokeMethod('cctvStartService');
  }

  Future<void> stopCctvService() async {
    await _methods.invokeMethod('cctvStopService');
  }

  Future<String?> toggleFileServer(bool enable) async {
    return await _methods.invokeMethod<String>('toggleFileServer', {'enable': enable});
  }
}
