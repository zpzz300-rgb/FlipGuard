import 'dart:async';
import 'package:flutter/services.dart';

class HubBridge {
  HubBridge._();
  static final HubBridge instance = HubBridge._();

  static const MethodChannel _methods = MethodChannel('flip_cover_hub/methods');
  static const EventChannel _events = EventChannel('flip_cover_hub/events');

  Stream<Map<String, dynamic>>? _eventStream;

  Stream<Map<String, dynamic>> get events {
    _eventStream ??= _events.receiveBroadcastStream().map((e) => Map<String, dynamic>.from(e as Map));
    return _eventStream!;
  }

  Future<bool> checkPermissions() async {
    return await _methods.invokeMethod<bool>('checkPermissions') ?? false;
  }

  Future<bool> requestPermissions() async {
    return await _methods.invokeMethod<bool>('requestPermissions') ?? false;
  }

  Future<String> getAppVersion() async {
    return await _methods.invokeMethod<String>('getAppVersion') ?? '';
  }

  // Camera
  Future<void> configureCamera({
    bool? isVideoMode,
    String? aspectMode,
    String? videoQuality,
    int? videoFps,
    bool? eisEnabled,
    String? extensionMode,
    String? lensKey,
    String? orientationPolicy,
    String? flashMode,
    bool? scannerEnabled,
    bool? aiAutoZoomEnabled,
    String? aiTargets,
    String? geminiApiKey,
  }) async {
    final payload = <String, dynamic>{};
    if (isVideoMode != null) payload['isVideoMode'] = isVideoMode;
    if (aspectMode != null) payload['aspectMode'] = aspectMode;
    if (videoQuality != null) payload['videoQuality'] = videoQuality;
    if (videoFps != null) payload['videoFps'] = videoFps;
    if (eisEnabled != null) payload['eisEnabled'] = eisEnabled;
    if (extensionMode != null) payload['extensionMode'] = extensionMode;
    if (lensKey != null) payload['lensKey'] = lensKey;
    if (orientationPolicy != null) payload['orientationPolicy'] = orientationPolicy;
    if (flashMode != null) payload['flashMode'] = flashMode;
    if (scannerEnabled != null) payload['scannerEnabled'] = scannerEnabled;
    if (aiAutoZoomEnabled != null) payload['aiAutoZoomEnabled'] = aiAutoZoomEnabled;
    if (aiTargets != null) payload['aiTargets'] = aiTargets;
    if (geminiApiKey != null) payload['geminiApiKey'] = geminiApiKey;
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
    return await _methods.invokeMethod<bool>('cameraStartRecording', {
          'withAudio': withAudio,
          'surveillance': surveillance,
        }) ??
        false;
  }

  Future<bool> pauseOrResumeRecording() async {
    return await _methods.invokeMethod<bool>('cameraPauseResume') ?? false;
  }

  Future<bool> toggleMuteRecording() async {
    return await _methods.invokeMethod<bool>('cameraToggleMute') ?? false;
  }

  Future<bool> stopRecording() async {
    return await _methods.invokeMethod<bool>('cameraStopRecording') ?? false;
  }

  Future<void> refreshCameraState() async {
    await _methods.invokeMethod('cameraRefreshState');
  }

  Future<void> bindUiCamera() async {
    await _methods.invokeMethod('cameraBindUi');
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

  Future<String> setHotspot(bool enable) async {
    return await _methods.invokeMethod<String>('setHotspot', {'enable': enable}) ?? '';
  }

  Future<String> setPowerSave(bool enable) async {
    return await _methods.invokeMethod<String>('setPowerSave', {'enable': enable}) ?? '';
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

  Future<String> setRingVolume(double value) async {
    return await _methods.invokeMethod<String>('setRingVolume', {'value': value}) ?? '';
  }

  Future<void> openWriteSettings() async {
    await _methods.invokeMethod('openWriteSettings');
  }

  Future<String> requestShizuku() async {
    return await _methods.invokeMethod<String>('requestShizuku') ?? '';
  }

  Future<bool> launchApp(String packageName) async {
    return await _methods.invokeMethod<bool>('launchApp', {'package': packageName}) ?? false;
  }

  Future<List<Map<String, String>>> getLaunchableApps() async {
    final res = await _methods.invokeMethod<List>('getLaunchableApps') ?? [];
    return res.map((e) => Map<String, String>.from(e as Map)).toList();
  }

  Future<bool> openUrl(String url) async {
    return await _methods.invokeMethod<bool>('openUrl', {'url': url}) ?? false;
  }

  Future<bool> openSettings(String action) async {
    return await _methods.invokeMethod<bool>('openSettings', {'action': action}) ?? false;
  }

  // Dual SIM & Dialer
  Future<Map<String, dynamic>> getSimStatus() async {
    final res = await _methods.invokeMethod<Map>('simStatus');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<String> switchSimData(int subId) async {
    return await _methods.invokeMethod<String>('switchSimData', {'subId': subId}) ?? '';
  }

  Future<String> switchSimVoice(int subId) async {
    return await _methods.invokeMethod<String>('switchSimVoice', {'subId': subId}) ?? '';
  }

  Future<String> openSimManager() async {
    return await _methods.invokeMethod<String>('openSimManager') ?? '';
  }

  Future<bool> dialNumber(String number, {int? slot}) async {
    return await _methods.invokeMethod<bool>('dialNumber', {'number': number, 'slot': slot}) ?? false;
  }

  Future<bool> acceptCall() async {
    return await _methods.invokeMethod<bool>('acceptCall') ?? false;
  }

  Future<bool> endCall() async {
    return await _methods.invokeMethod<bool>('endCall') ?? false;
  }

  Future<bool> setSpeakerphone(bool enable) async {
    return await _methods.invokeMethod<bool>('setSpeakerphone', {'enable': enable}) ?? false;
  }

  Future<List<Map<String, String>>> getContacts([String query = '']) async {
    final res = await _methods.invokeMethod<List>('getContacts', {'query': query}) ?? [];
    return res.map((e) => Map<String, String>.from(e as Map)).toList();
  }

  Future<List<Map<String, dynamic>>> getRecentCalls() async {
    final res = await _methods.invokeMethod<List>('getRecentCalls') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  // Media Gallery
  /// [kind]: 'video' (recordings), 'app' (made by FlipGuard) or 'all'.
  Future<List<Map<String, dynamic>>> getRecentMedia({String kind = 'all', int limit = 20}) async {
    final res = await _methods.invokeMethod<List>('recentMedia', {'kind': kind, 'limit': limit}) ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  Future<Uint8List?> getMediaThumbnail(String uri) async {
    return await _methods.invokeMethod<Uint8List>('mediaThumb', {'uri': uri});
  }

  Future<Uint8List?> getMediaBytes(String uri) async {
    return await _methods.invokeMethod<Uint8List>('mediaBytes', {'uri': uri});
  }

  Future<bool> deleteMedia(String uri) async {
    return await _methods.invokeMethod<bool>('deleteMedia', {'uri': uri}) ?? false;
  }

  // Updater (GitHub releases — logic lives natively in UpdateManager.kt)
  Future<String> downloadAndInstallApk() async {
    return await _methods.invokeMethod<String>('downloadAndInstallApk') ?? '';
  }

  /// Last known update state, no network. Used to light the red dot instantly.
  Future<Map<String, dynamic>> getUpdateState() async {
    final res = await _methods.invokeMethod<Map>('updateState');
    return Map<String, dynamic>.from(res ?? {});
  }

  /// Asks GitHub for the latest release.
  Future<Map<String, dynamic>> checkUpdate() async {
    final res = await _methods.invokeMethod<Map>('checkUpdate');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<void> setAutoUpdate(bool enable) async {
    await _methods.invokeMethod('setAutoUpdate', {'enable': enable});
  }

  Future<Uint8List?> qrPng(String text) async {
    return await _methods.invokeMethod<Uint8List>('qrPng', {'text': text});
  }

  Future<bool> shareText(String text) async {
    return await _methods.invokeMethod<bool>('shareText', {'text': text}) ?? false;
  }

  /// Share sheet with gallery items (content:// URIs): Quick Share to a phone nearby, WhatsApp...
  Future<bool> shareMedia(List<String> uris, {bool video = false}) async {
    return await _methods.invokeMethod<bool>('shareMedia', {'uris': uris, 'video': video}) ?? false;
  }

  // Scheduler & CCTV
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

  Future<double> clearAppCache() async {
    return await _methods.invokeMethod<double>('clearAppCache') ?? 0.0;
  }

  Future<int> enforceQuota({double maxSurvGb = 350.0, double minFreeGb = 25.0}) async {
    return await _methods.invokeMethod<int>('enforceQuota', {'maxSurvGb': maxSurvGb, 'minFreeGb': minFreeGb}) ?? 0;
  }

  Future<void> setKeepScreenOn(bool enable) async {
    await _methods.invokeMethod('setKeepScreenOn', {'enable': enable});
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

  /// Finds the owner's Telegram chat id after they messaged the bot once.
  Future<Map<String, dynamic>> tgDetectChat(String token) async {
    final res = await _methods.invokeMethod<Map>('tgDetectChat', {'token': token});
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<Map<String, dynamic>> tgTest() async {
    final res = await _methods.invokeMethod<Map>('tgTest');
    return Map<String, dynamic>.from(res ?? {});
  }

  /// Plays the shop bell ('bell') or reads text aloud ('say') on this phone, to test the speaker.
  Future<void> speakerTest(String kind, {String? text}) async {
    await _methods.invokeMethod('speakerTest', {'kind': kind, 'text': text});
  }

  /// Tries the TURN relay settings now; a short Arabic result.
  Future<String> turnTest() async {
    return (await _methods.invokeMethod<String>('turnTest')) ?? '';
  }

  /// Today's prayer times for the chosen city, as ready text.
  Future<String> prayerTimes() async {
    return await _methods.invokeMethod<String>('prayerTimes') ?? '';
  }

  /// Live view link (WebRTC viewer page): {enabled, url, running}.
  Future<Map<String, dynamic>> liveInfo() async {
    final res = await _methods.invokeMethod<Map>('liveInfo');
    return Map<String, dynamic>.from(res ?? {});
  }

  /// Makes a new live link; the old one stops working. Returns the new link.
  Future<String?> liveReset() async {
    return await _methods.invokeMethod<String>('liveReset');
  }

  // ── Watch another camera (v2.3) ──

  Map<String, dynamic> _map(Object? r) => Map<String, dynamic>.from((r as Map?) ?? {});

  // ── Owner + branches over Supabase (text/numbers only) ──

  /// {role: ''|'owner'|'node', paired, place, locked, email, signedIn, lastBeatMs, lastBeatOk, lastBeatMsg}
  Future<Map<String, dynamic>> cloudState() async => _map(await _methods.invokeMethod('cloudState'));

  Future<bool> cloudSetRole(String role) async =>
      await _methods.invokeMethod<bool>('cloudSetRole', {'role': role}) ?? false;

  Future<Map<String, dynamic>> cloudOwnerSignIn(String email, String pass, {bool create = false}) async =>
      _map(await _methods.invokeMethod('cloudOwnerSignIn', {'email': email, 'pass': pass, 'create': create}));

  Future<void> cloudOwnerSignOut() async => _methods.invokeMethod('cloudOwnerSignOut');

  /// {ok, code, qr} for a new branch at [place].
  Future<Map<String, dynamic>> cloudCreatePairing(String place, {String mode = 'safe'}) async =>
      _map(await _methods.invokeMethod('cloudCreatePairing', {'place': place, 'mode': mode}));

  /// {ok, list: [{id, place, model, created, status}]} or {ok:false, login?, msg}.
  Future<Map<String, dynamic>> cloudBranches() async => _map(await _methods.invokeMethod('cloudBranches'));

  Future<Map<String, dynamic>> cloudRemoveBranch(String id) async =>
      _map(await _methods.invokeMethod('cloudRemoveBranch', {'id': id}));

  Future<Map<String, dynamic>> cloudRenameBranch(String id, String name) async =>
      _map(await _methods.invokeMethod('cloudRenameBranch', {'id': id, 'name': name}));

  Future<List<Map<String, dynamic>>> cloudWatchSync() async {
    final res = await _methods.invokeMethod<List>('cloudWatchSync') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  /// Owner → branch order: snap, clip, rec_on, rec_off, siren, siren_off, status, preset (arg open/closed).
  Future<Map<String, dynamic>> cloudSendCommand(String id, String cmd, [String arg = '']) async =>
      _map(await _methods.invokeMethod('cloudSendCommand', {'id': id, 'cmd': cmd, 'arg': arg}));

  Future<Map<String, dynamic>> cloudCommands(String id) async =>
      _map(await _methods.invokeMethod('cloudCommands', {'id': id}));

  Future<Map<String, dynamic>> cloudSchedule(String id) async =>
      _map(await _methods.invokeMethod('cloudSchedule', {'id': id}));

  Future<Map<String, dynamic>> cloudSetSchedule(String id, String planJson) async =>
      _map(await _methods.invokeMethod('cloudSetSchedule', {'id': id, 'plan': planJson}));

  Future<Map<String, dynamic>> cloudSetLockPassword(String pass) async =>
      _map(await _methods.invokeMethod('cloudSetLockPassword', {'pass': pass}));

  Future<Map<String, dynamic>> cloudPair(String code) async =>
      _map(await _methods.invokeMethod('cloudPair', {'code': code}));

  Future<bool> cloudUnpair() async => await _methods.invokeMethod<bool>('cloudUnpair') ?? false;

  Future<Map<String, dynamic>> cloudCheckPassword(String pass) async =>
      _map(await _methods.invokeMethod('cloudCheckPassword', {'pass': pass}));

  Future<Map<String, dynamic>> cloudSetLocked(bool on, String pass) async =>
      _map(await _methods.invokeMethod('cloudSetLocked', {'on': on, 'pass': pass}));

  /// Screen pinning on/off (Android asks once to confirm pinning).
  Future<bool> lockTask(bool on) async => await _methods.invokeMethod<bool>('lockTask', {'on': on}) ?? false;

  /// Camera phone: show a 6-digit code for 10 minutes: {code, leftSec, paired, url, name, running}.
  Future<Map<String, dynamic>> pairHostStart() async => _map(await _methods.invokeMethod('pairHostStart'));

  Future<Map<String, dynamic>> pairHostStatus() async => _map(await _methods.invokeMethod('pairHostStatus'));

  Future<void> pairHostStop() async => _methods.invokeMethod('pairHostStop');

  /// Watching phone: link with the code the camera shows: {ok, name, id} or {ok:false, msg}.
  Future<Map<String, dynamic>> pairJoin(String code) async =>
      _map(await _methods.invokeMethod('pairJoin', {'code': code}));

  /// Scans the camera's QR code: {ok, name, id}.
  Future<Map<String, dynamic>> scanQr() async => _map(await _methods.invokeMethod('scanQr'));

  /// Adds a camera from a pasted live link: {ok, name, id} or {ok:false, msg}.
  Future<Map<String, dynamic>> watchAddLink(String text) async =>
      _map(await _methods.invokeMethod('watchAddLink', {'text': text}));

  /// Cameras this phone can watch: [{id, name, url, added, opened}].
  Future<List<Map<String, dynamic>>> watchList() async {
    final res = await _methods.invokeMethod<List>('watchList') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  Future<void> watchRemove(String id) async => _methods.invokeMethod('watchRemove', {'id': id});

  Future<void> watchRename(String id, String name) async =>
      _methods.invokeMethod('watchRename', {'id': id, 'name': name});

  Future<bool> watchOpen(String id) async => await _methods.invokeMethod<bool>('watchOpen', {'id': id}) ?? false;

  Future<bool> remoteOpen(String id, {bool audioOnly = false}) async =>
      await _methods.invokeMethod<bool>('remoteOpen', {'id': id, 'audioOnly': audioOnly}) ?? false;

  Future<List<Map<String, dynamic>>> watchProbeLan() async {
    final res = await _methods.invokeMethod<List>('watchProbeLan') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  Future<Map<String, dynamic>> remoteOneTap(String id, String cmd, {int timeoutMs = 12000}) async =>
      _map(await _methods.invokeMethod('remoteOneTap', {'id': id, 'cmd': cmd, 'timeoutMs': timeoutMs}));

  Future<Map<String, dynamic>> geminiDistributeAll() async =>
      _map(await _methods.invokeMethod('geminiDistributeAll'));

  Future<List<Map<String, dynamic>>> receivedList() async {
    final res = await _methods.invokeMethod<List>('receivedList') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  Future<bool> receivedDelete(String path) async =>
      await _methods.invokeMethod<bool>('receivedDelete', {'path': path}) ?? false;

  Future<bool> receivedPlayAudio(String path) async =>
      await _methods.invokeMethod<bool>('receivedPlayAudio', {'path': path}) ?? false;

  Future<Map<String, dynamic>> receivedAnalyzeGemini(String path, {String? prompt}) async =>
      _map(await _methods.invokeMethod('receivedAnalyzeGemini', {'path': path, 'prompt': prompt}));

  Future<bool> remoteOpenAll([List<String>? ids]) async =>
      await _methods.invokeMethod<bool>('remoteOpenAll', {'ids': ids}) ?? false;

  Future<bool> isRemoteAccessibilityOn() async =>
      await _methods.invokeMethod<bool>('isRemoteAccessibilityOn') ?? false;

  Future<void> openRemoteAccessibilitySettings() async => _methods.invokeMethod('openRemoteAccessibilitySettings');

  /// All saved cameras side by side (or only [ids]).
  Future<bool> watchOpenAll([List<String>? ids]) async =>
      await _methods.invokeMethod<bool>('watchOpenAll', {'ids': ids}) ?? false;

  /// Camera phone: take the permission away from one linked phone.
  Future<void> viewerRemove(String id) async => _methods.invokeMethod('viewerRemove', {'id': id});

  /// Photo for the zone editor: {jpeg (bytes or null), fresh, running}.
  Future<Map<String, dynamic>> zoneSnapshot() async {
    final res = await _methods.invokeMethod<Map>('cctvZoneSnapshot');
    return Map<String, dynamic>.from(res ?? {});
  }

  /// Has the first-run wizard been finished (or skipped) on this phone?
  Future<bool> onboardingDone() async {
    return await _methods.invokeMethod<bool>('onboardingDone') ?? true;
  }

  Future<void> setOnboardingDone() async {
    await _methods.invokeMethod('setOnboardingDone');
  }

  /// Gemini key state: {hasKey, used, cap}.
  Future<Map<String, dynamic>> geminiInfo() async {
    final res = await _methods.invokeMethod<Map>('geminiInfo');
    return Map<String, dynamic>.from(res ?? {});
  }

  /// Tests and saves a Gemini key ('' removes it): {ok, msg}.
  Future<Map<String, dynamic>> geminiSaveKey(String key) async {
    final res = await _methods.invokeMethod<Map>('geminiSaveKey', {'key': key});
    return Map<String, dynamic>.from(res ?? {});
  }

  /// Saved best-face crops, newest first: [{uri, name, date}].
  Future<List<Map<String, dynamic>>> facesList() async {
    final res = await _methods.invokeMethod<List>('facesList') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  /// The people the owner named: [{id, name, alert, samples, shots, lastShot}].
  Future<List<Map<String, dynamic>>> facePeople() async {
    final res = await _methods.invokeMethod<List>('facePeople') ?? [];
    return res.map((e) => Map<String, dynamic>.from(e as Map)).toList();
  }

  /// "This shot is [person]": learns the face and tags the same face in other shots. {ok, msg, found}.
  Future<Map<String, dynamic>> faceName(String file, String uri, String person, {bool? alert}) async {
    final res = await _methods.invokeMethod<Map>('faceName', {'file': file, 'uri': uri, 'person': person, 'alert': alert});
    return Map<String, dynamic>.from(res ?? {});
  }

  /// A shot was deleted: drop its name and its archive copy too.
  Future<void> faceForget(String file) async {
    await _methods.invokeMethod('faceForget', {'file': file});
  }

  Future<void> faceClear(String file) async {
    await _methods.invokeMethod('faceClear', {'file': file});
  }

  Future<bool> facePersonUpdate(String id, {String? person, bool? alert, String? short}) async {
    return await _methods.invokeMethod<bool>('facePersonUpdate', {'id': id, 'person': person, 'alert': alert, 'short': short}) ?? false;
  }

  Future<bool> facePersonDelete(String id) async {
    return await _methods.invokeMethod<bool>('facePersonDelete', {'id': id}) ?? false;
  }

  /// Captures and saves a face shot right now from running surveillance (-1=not running, 0=no face, 1=saved).
  Future<int> captureFaceNow() async {
    return await _methods.invokeMethod<int>('captureFaceNow') ?? -1;
  }

  Future<bool> openFacesFolder([String sub = 'faces']) async {
    return await _methods.invokeMethod<bool>('openFacesFolder', {'sub': sub}) ?? false;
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

  // Google Drive backup
  Future<Map<String, dynamic>> driveStatus() async {
    final res = await _methods.invokeMethod<Map>('driveStatus');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<Map<String, dynamic>> driveConnect() async {
    final res = await _methods.invokeMethod<Map>('driveConnect');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<Map<String, dynamic>> driveDisconnect() async {
    final res = await _methods.invokeMethod<Map>('driveDisconnect');
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<Map<String, dynamic>> driveSaveSettings(Map<String, dynamic> settings) async {
    final res = await _methods.invokeMethod<Map>('driveSaveSettings', settings);
    return Map<String, dynamic>.from(res ?? {});
  }

  Future<void> driveUploadNow() async {
    await _methods.invokeMethod('driveUploadNow');
  }

  // My Cloud Home backup & quick share / Smart View
  Future<Map<String, dynamic>> myCloudStatus() async =>
      _map(await _methods.invokeMethod('myCloudStatus'));

  Future<Map<String, dynamic>> myCloudConnect({String? localIp}) async =>
      _map(await _methods.invokeMethod('myCloudConnect', {'localIp': localIp}));

  Future<Map<String, dynamic>> myCloudDisconnect() async =>
      _map(await _methods.invokeMethod('myCloudDisconnect'));

  Future<Map<String, dynamic>> myCloudSaveSettings(Map<String, dynamic> settings) async =>
      _map(await _methods.invokeMethod('myCloudSaveSettings', settings));

  Future<void> myCloudUploadNow() async {
    await _methods.invokeMethod('myCloudUploadNow');
  }

  Future<Map<String, dynamic>> myCloudList({String? folderId, String filter = 'all', String query = ''}) async =>
      _map(await _methods.invokeMethod('myCloudList', {'folderId': folderId, 'filter': filter, 'query': query}));

  Future<Map<String, dynamic>> myCloudPinImportant(String uri, String label) async =>
      _map(await _methods.invokeMethod('myCloudPinImportant', {'uri': uri, 'label': label}));

  Future<Map<String, dynamic>> myCloudStreamInfo(String fileId) async =>
      _map(await _methods.invokeMethod('myCloudStreamInfo', {'fileId': fileId}));

  Future<Map<String, dynamic>> myCloudDownloadPlay(String fileId, String fileName) async =>
      _map(await _methods.invokeMethod('myCloudDownloadPlay', {'fileId': fileId, 'fileName': fileName}));

  Future<Map<String, dynamic>> myCloudTrimShare({
    required String source,
    required bool isCloudId,
    required String fileName,
    int startMs = 0,
    int endMs = 30000,
  }) async =>
      _map(await _methods.invokeMethod('myCloudTrimShare', {
        'source': source,
        'isCloudId': isCloudId,
        'fileName': fileName,
        'startMs': startMs,
        'endMs': endMs,
      }));

  Future<Map<String, dynamic>> myCloudDelete(String fileId, {String pin = ''}) async =>
      _map(await _methods.invokeMethod('myCloudDelete', {'fileId': fileId, 'pin': pin}));

  Future<bool> myCloudSetPin(String oldPin, String newPin) async =>
      await _methods.invokeMethod<bool>('myCloudSetPin', {'oldPin': oldPin, 'newPin': newPin}) ?? false;

  Future<Map<String, dynamic>> myCloudAnalyzeGemini(String fileId, String fileName) async =>
      _map(await _methods.invokeMethod('myCloudAnalyzeGemini', {'fileId': fileId, 'fileName': fileName}));

  Future<Map<String, dynamic>> myCloudRadarCheck() async =>
      _map(await _methods.invokeMethod('myCloudRadarCheck'));

  Future<Map<String, dynamic>> shareToMyCloud(List<String> uris, {bool video = false}) async =>
      _map(await _methods.invokeMethod('shareToMyCloud', {'uris': uris, 'video': video}));

  Future<bool> quickShareMedia(List<String> uris, {bool video = false}) async {
    return await _methods.invokeMethod<bool>('quickShareMedia', {'uris': uris, 'video': video}) ?? false;
  }

  Future<bool> openSmartView() async {
    return await _methods.invokeMethod<bool>('openSmartView') ?? false;
  }

  Future<String?> toggleFileServer(bool enable) async {
    return await _methods.invokeMethod<String>('toggleFileServer', {'enable': enable});
  }

  Future<Map<String, dynamic>> dayActivity(String day) async =>
      _map(await _methods.invokeMethod('dayActivity', {'day': day}));

  /// Makes "today so far" pack (summary video + report) now.
  Future<void> packToday() async {
    await _methods.invokeMethod('packToday');
  }

  /// Today's pack status and the PC archiver link.
  Future<Map<String, dynamic>> packStatus() async {
    final r = await _methods.invokeMethod<Map>('packStatus');
    return Map<String, dynamic>.from(r ?? {});
  }

  // Active tasks, Force Stop, Media Clipping & AI
  Future<Map<String, dynamic>> getActiveTasks() async {
    final res = await _methods.invokeMethod<Map>('getActiveTasks') ?? {};
    return Map<String, dynamic>.from(res);
  }

  Future<List<Map<String, String>>> getRunningApps() async {
    final res = await _methods.invokeMethod<List>('getRunningApps') ?? [];
    return res.map((e) => Map<String, String>.from(e as Map)).toList();
  }

  Future<String> forceStopApp(String packageName) async {
    return await _methods.invokeMethod<String>('forceStopApp', {'package': packageName}) ?? '';
  }

  Future<String> saveVideoSnapshot(String uri, int positionMs) async {
    return await _methods.invokeMethod<String>('saveVideoSnapshot', {'uri': uri, 'positionMs': positionMs}) ?? '';
  }

  Future<String> clipVideoSegment(String uri, int startMs, int endMs) async {
    return await _methods.invokeMethod<String>('clipVideoSegment', {'uri': uri, 'startMs': startMs, 'endMs': endMs}) ??
        '';
  }

  Future<void> saveAiSettings(String geminiApiKey, String aiTargets) async {
    await _methods.invokeMethod('saveAiSettings', {'geminiApiKey': geminiApiKey, 'aiTargets': aiTargets});
  }

  Future<Map<String, String>> getAiSettings() async {
    final res = await _methods.invokeMethod<Map>('getAiSettings') ?? {};
    return res.map((k, v) => MapEntry(k.toString(), v.toString()));
  }
}
