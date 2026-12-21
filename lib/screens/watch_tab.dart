import 'dart:async';
import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../services/hub_bridge.dart';
import '../theme.dart';
import 'branches_screen.dart';
import 'multi_dvr_screen.dart';
import 'my_cloud_browser_screen.dart';

/// "مشاهدة": watch the cameras linked to this phone, link a new one (QR or 6-digit code),
/// or show this phone's own code when it is the camera.
class WatchTab extends StatefulWidget {
  final bool active;
  const WatchTab({super.key, required this.active});

  @override
  State<WatchTab> createState() => _WatchTabState();
}

class _WatchTabState extends State<WatchTab> {
  final bridge = HubBridge.instance;
  List<Map<String, dynamic>> cams = [];
  bool loaded = false;
  bool probing = false;
  bool a11yOn = true;
  String? busyOp;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void didUpdateWidget(covariant WatchTab old) {
    super.didUpdateWidget(old);
    if (widget.active && !old.active) _load();
  }

  Future<void> _load() async {
    try {
      final l = await bridge.watchList();
      final a11y = await bridge.isRemoteAccessibilityOn();
      l.sort((a, b) => ((b['opened'] ?? b['added'] ?? 0) as int).compareTo((a['opened'] ?? a['added'] ?? 0) as int));
      if (mounted) {
        setState(() {
          cams = l;
          a11yOn = a11y;
          loaded = true;
        });
      }
      _syncCloudAndProbe();
    } catch (_) {
      if (mounted) setState(() => loaded = true);
    }
  }

  Future<void> _syncCloudAndProbe() async {
    try {
      final synced = await bridge.cloudWatchSync();
      synced.sort((a, b) => ((b['opened'] ?? b['added'] ?? 0) as int).compareTo((a['opened'] ?? a['added'] ?? 0) as int));
      if (mounted) setState(() => cams = synced);
    } catch (_) {}
    await _probeLan();
  }

  Future<void> _probeLan() async {
    if (probing) return;
    if (mounted) setState(() => probing = true);
    try {
      final updated = await bridge.watchProbeLan();
      updated.sort((a, b) => ((b['opened'] ?? b['added'] ?? 0) as int).compareTo((a['opened'] ?? a['added'] ?? 0) as int));
      if (mounted) setState(() => cams = updated);
    } catch (_) {
    } finally {
      if (mounted) setState(() => probing = false);
    }
  }

  Future<void> _runOneTap(String id, String name, String cmd, {int timeoutMs = 12000, String label = ''}) async {
    if (busyOp != null) {
      _snack('في أمر شغال حالياً، استنى ثانية...');
      return;
    }
    setState(() => busyOp = label.isNotEmpty ? label : cmd);
    _snack('⏳ $label ($name)...');
    try {
      final r = await bridge.remoteOneTap(id, cmd, timeoutMs: timeoutMs);
      if (!mounted) return;
      final msg = '${r['msg'] ?? ''}';
      if (r['ok'] == true && (r['path'] ?? '').toString().isNotEmpty) {
        await _showReceivedPreview(
          path: '${r['path']}',
          kind: '${r['kind'] ?? ''}',
          name: '${r['name'] ?? name}',
        );
      } else if (msg.isNotEmpty) {
        _snack(msg);
      }
      await _probeLan();
    } catch (e) {
      if (mounted) _snack('تعذر التنفيذ: $e');
    } finally {
      if (mounted) setState(() => busyOp = null);
    }
  }

  Future<void> _showReceivedPreview({required String path, required String kind, required String name}) async {
    String? aiText;
    bool aiBusy = false;
    bool playing = false;
    await showDialog<void>(
      context: context,
      builder: (ctx) => StatefulBuilder(
        builder: (ctx, setS) => AlertDialog(
          title: Text(kind == 'image' ? '📸 لقطة مستلمة' : '🎙️ تسجيل صوتي جاهز'),
          content: SingleChildScrollView(
            child: Column(
              mainAxisSize: MainAxisSize.min,
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(name, style: const TextStyle(fontSize: 12, color: Fg.soft)),
                const SizedBox(height: 8),
                if (kind == 'image' && File(path).existsSync())
                  ClipRRect(
                    borderRadius: BorderRadius.circular(12),
                    child: Image.file(File(path), fit: BoxFit.contain, height: 260),
                  ),
                if (kind == 'audio')
                  FilledButton.icon(
                    onPressed: () async {
                      final p = await bridge.receivedPlayAudio(path);
                      setS(() => playing = p);
                    },
                    icon: Icon(playing ? Icons.stop : Icons.play_arrow),
                    label: Text(playing ? 'إيقاف التشغيل' : 'تشغيل التسجيل الصوتي'),
                  ),
                const SizedBox(height: 8),
                OutlinedButton.icon(
                  onPressed: aiBusy
                      ? null
                      : () async {
                          setS(() {
                            aiBusy = true;
                            aiText = '🤖 جاري التحليل بـ Gemini...';
                          });
                          final r = await bridge.receivedAnalyzeGemini(path);
                          setS(() {
                            aiBusy = false;
                            aiText = r['ok'] == true ? '${r['text']}' : '⚠️ ${r['msg']}';
                          });
                        },
                  icon: aiBusy
                      ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.auto_awesome),
                  label: const Text('🤖 تحليل / تفريغ بـ Gemini'),
                ),
                if (aiText != null) ...[
                  const SizedBox(height: 8),
                  Container(
                    padding: const EdgeInsets.all(10),
                    decoration: BoxDecoration(color: Fg.tint, borderRadius: BorderRadius.circular(10)),
                    child: SelectableText(aiText!, style: const TextStyle(fontSize: 13, height: 1.5)),
                  ),
                ],
              ],
            ),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إغلاق')),
          ],
        ),
      ),
    );
  }

  Future<void> _openInbox() async {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      builder: (ctx) => _ReceivedInboxSheet(
        bridge: bridge,
        onPreview: (p, k, n) {
          Navigator.pop(ctx);
          _showReceivedPreview(path: p, kind: k, name: n);
        },
      ),
    );
  }

  void _snack(String t) => ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(t)));

  Future<void> _added(Map<String, dynamic> r) async {
    if (r['ok'] != true) {
      final m = '${r['msg'] ?? ''}';
      if (m.isNotEmpty) _snack(m);
      return;
    }
    _snack('✓ اتضافت: ${r['name']}');
    await _load();
    final id = '${r['id'] ?? ''}';
    if (id.isNotEmpty) await bridge.watchOpen(id);
  }

  Future<void> _scan() async => _added(await bridge.scanQr());

  Future<void> _enterCode() async {
    final r = await showDialog<Map<String, dynamic>>(context: context, builder: (_) => const _CodeDialog());
    if (r != null) await _added(r);
  }

  Future<void> _pasteLink() async {
    final clip = await Clipboard.getData(Clipboard.kTextPlain);
    final text = clip?.text ?? '';
    final m = RegExp(r'https://\S+#t=\S+').firstMatch(text);
    if (m == null) {
      _snack('انسخ لينك البث الأول (من تليجرام أو من الموبايل التاني)، وبعدين دوس هنا.');
      return;
    }
    await _added(await bridge.watchAddLink(m.group(0)!));
  }

  Future<void> _camMenu(Map<String, dynamic> c) async {
    final id = '${c['id']}';
    final v = await showModalBottomSheet<String>(
      context: context,
      builder: (ctx) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            ListTile(
              leading: const Icon(Icons.edit),
              title: const Text('غيّر الاسم'),
              onTap: () => Navigator.pop(ctx, 'rename'),
            ),
            ListTile(
              leading: const Icon(Icons.delete_outline, color: Fg.danger),
              title: const Text('شيلها من الموبايل ده'),
              onTap: () => Navigator.pop(ctx, 'remove'),
            ),
          ],
        ),
      ),
    );
    if (!mounted) return;
    if (v == 'rename') {
      await _renameCam(id, '${c['name'] ?? ''}');
    } else if (v == 'remove') {
      await bridge.watchRemove(id);
      await _load();
      _snack('اتشالت. تقدر تضيفها تاني بالكود.');
    }
  }

  Future<void> _renameCam(String id, String currentName) async {
    final ctrl = TextEditingController(text: currentName);
    final name = await showDialog<String>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('تغيير اسم الجهاز'),
        content: TextField(
          controller: ctrl,
          autofocus: true,
          maxLength: 40,
          decoration: const InputDecoration(labelText: 'الاسم الجديد', border: OutlineInputBorder()),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إلغاء')),
          FilledButton(onPressed: () => Navigator.pop(ctx, ctrl.text), child: const Text('حفظ')),
        ],
      ),
    );
    if (name != null && name.trim().isNotEmpty) {
      await bridge.watchRename(id, name.trim());
      _snack('✓ اتغيّر الاسم إلى ${name.trim()}');
      await _load();
    }
  }

  @override
  Widget build(BuildContext context) {
    final s = FgStyle.current;
    return Scaffold(
      body: RefreshIndicator(
        onRefresh: _load,
        child: ListView(
          padding: const EdgeInsets.fromLTRB(14, 14, 14, 24),
          children: [
            // Owner + branches (Supabase: status only, no photos/videos).
            Card(
              margin: const EdgeInsets.only(bottom: 12),
              child: ListTile(
                leading: const Text('🏢', style: TextStyle(fontSize: 30)),
                title: const Text('الفروع', style: TextStyle(fontSize: 19, fontWeight: FontWeight.w900)),
                subtitle: const Text('موبايل المالك يشوف كل الفروع • موبايل الفرع يتربط بـ QR ويتقفل', style: TextStyle(fontSize: 14)),
                trailing: const Icon(Icons.chevron_left),
                onTap: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const BranchesScreen())),
              ),
            ),
            Container(
              padding: const EdgeInsets.all(14),
              decoration: BoxDecoration(
                gradient: LinearGradient(
                  colors: [s.primary, s.secondary],
                  begin: Alignment.topRight,
                  end: Alignment.bottomLeft,
                ),
                borderRadius: BorderRadius.circular(20),
                boxShadow: [BoxShadow(color: s.primary.withValues(alpha: 0.25), blurRadius: 14, offset: const Offset(0, 6))],
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Row(
                    children: [
                      const Expanded(
                        child: Text(
                          '📺 غرفتك للتحكم في كل الموبايلات',
                          style: TextStyle(fontSize: 18, fontWeight: FontWeight.w900, color: Colors.white),
                        ),
                      ),
                      InkWell(
                        onTap: () {
                          final next = FgStyle.cycleNext();
                          _snack('الستايل: ${next.label}');
                        },
                        borderRadius: BorderRadius.circular(14),
                        child: Container(
                          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
                          decoration: BoxDecoration(color: Colors.white24, borderRadius: BorderRadius.circular(14)),
                          child: const Text('🎨 ستايل', style: TextStyle(color: Colors.white, fontSize: 12, fontWeight: FontWeight.w700)),
                        ),
                      ),
                    ],
                  ),
                  const SizedBox(height: 6),
                  const Text(
                    'افتح شاشات موبايلاتك جنب بعض، اسحب النصوص والملفات بين تليفون وتليفون، أو افتح الكاميرا لايف من أي مكان.',
                    style: TextStyle(fontSize: 12, color: Colors.white, height: 1.4),
                  ),
                ],
              ),
            ),
            if (loaded && !a11yOn) ...[
              const SizedBox(height: 10),
              Card(
                color: Fg.tint,
                child: ListTile(
                  leading: const Icon(Icons.touch_app, color: Fg.warn),
                  title: const Text('تفعيل التحكم بالشاشة للموبايل ده', style: TextStyle(fontWeight: FontWeight.w700, fontSize: 14)),
                  subtitle: const Text('لو عايز تتحكم في الموبايل ده من أي تليفون تاني، فعّل خدمة FlipGuard من إمكانية الوصول.', style: TextStyle(fontSize: 12)),
                  trailing: FilledButton(
                    onPressed: () async {
                      await bridge.openRemoteAccessibilitySettings();
                    },
                    child: const Text('تفعيل'),
                  ),
                ),
              ),
            ],
            const SizedBox(height: 12),
            if (loaded && cams.isEmpty)
              Container(
                padding: const EdgeInsets.all(14),
                decoration: BoxDecoration(color: s.tint, borderRadius: BorderRadius.circular(16), border: Border.all(color: s.primary.withValues(alpha: 0.3))),
                child: const Text(
                  'لسه مفيش موبايلات مربوطة هنا على التليفون ده.\n١. على الموبايل التاني (مثلاً الفليب أو التاب): افتح "أجهزتنا" ← "الموبايل ده هو الكاميرا؟" ← هيطلع كود ٦ أرقام.\n٢. هنا على الفولد: اضغط "امسح الكود" أو "اكتب الرقم" وبعدها هيظهر هنا فوراً!',
                  style: TextStyle(fontSize: 14, height: 1.6),
                ),
              ),
            if (cams.isNotEmpty) ...[
              if (cams.length >= 2)
                Padding(
                  padding: const EdgeInsets.only(bottom: 8),
                  child: FilledButton.icon(
                    onPressed: () async {
                      await bridge.watchOpenAll();
                      await _load();
                    },
                    style: FilledButton.styleFrom(
                      minimumSize: const Size.fromHeight(56),
                      backgroundColor: s.primary,
                    ),
                    icon: const Icon(Icons.grid_view_rounded, size: 22),
                    label: Text(
                      '🎥 شاشة DVR: كل الكاميرات لايف مع بعض (${cams.length > 6 ? 6 : cams.length})',
                      style: const TextStyle(fontSize: 14, fontWeight: FontWeight.w900),
                    ),
                  ),
                ),
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: FilledButton.icon(
                  onPressed: () async {
                    await bridge.remoteOpenAll();
                    await _load();
                  },
                  style: FilledButton.styleFrom(
                    minimumSize: const Size.fromHeight(48),
                    backgroundColor: s.secondary,
                  ),
                  icon: const Icon(Icons.phonelink_setup),
                  label: Text('🧱 شاشات الأجهزة جنب بعض + سحب بينهم (${cams.length > 4 ? 4 : cams.length})', style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w800)),
                ),
              ),
              Padding(
                padding: const EdgeInsets.only(bottom: 8),
                child: Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: [
                    ActionChip(
                      avatar: const Icon(Icons.grid_view_rounded, size: 17),
                      label: const Text('🎬 مراجعة DVR (كاميرتين مع بعض)'),
                      onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const MultiDvrScreen())),
                    ),
                    ActionChip(
                      avatar: const Icon(Icons.cloud_outlined, size: 17),
                      label: const Text('☁️ خزنة الكلاود'),
                      onPressed: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const MyCloudBrowserScreen())),
                    ),
                    ActionChip(
                      avatar: const Icon(Icons.inbox_outlined, size: 17),
                      label: const Text('📥 المستلمات (الصوت واللقطات)'),
                      onPressed: _openInbox,
                    ),
                    ActionChip(
                      avatar: const Icon(Icons.auto_awesome, size: 17),
                      label: const Text('🤖 توزيع الإعدادات (Gemini + TURN + Cloud)'),
                      onPressed: () async {
                        _snack('🤖 جاري توزيع Gemini + TURN + My Cloud على الأجهزة...');
                        final r = await bridge.geminiDistributeAll();
                        if (mounted) _snack('${r['msg'] ?? ''}');
                        _probeLan();
                      },
                    ),
                    ActionChip(
                      avatar: probing
                          ? const SizedBox(width: 14, height: 14, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Icon(Icons.wifi_find, size: 17),
                      label: const Text('🔄 تحديث الحالة'),
                      onPressed: probing ? null : _probeLan,
                    ),
                  ],
                ),
              ),
            ] else ...[
              Align(
                alignment: AlignmentDirectional.centerStart,
                child: Padding(
                  padding: const EdgeInsets.only(bottom: 8),
                  child: ActionChip(
                    avatar: const Icon(Icons.inbox_outlined, size: 17),
                    label: const Text('📥 المستلمات (الصوت واللقطات)'),
                    onPressed: _openInbox,
                  ),
                ),
              ),
            ],
            for (final c in cams) _camCard(c),
            const SizedBox(height: 10),
            const Text('ضيف كاميرا', style: TextStyle(fontSize: 15, fontWeight: FontWeight.w700)),
            const SizedBox(height: 8),
            Row(
              children: [
                Expanded(child: _bigButton(Icons.qr_code_scanner, 'امسح الكود', _scan, filled: true)),
                const SizedBox(width: 8),
                Expanded(child: _bigButton(Icons.pin, 'اكتب الرقم', _enterCode)),
              ],
            ),
            Align(
              alignment: AlignmentDirectional.centerStart,
              child: TextButton.icon(
                onPressed: _pasteLink,
                icon: const Icon(Icons.content_paste, size: 18),
                label: const Text('عندي لينك منسوخ'),
              ),
            ),
            const SizedBox(height: 10),
            Card(
              child: ListTile(
                leading: const Icon(Icons.videocam, color: Fg.accent),
                title: const Text('الموبايل ده هو الكاميرا؟', style: TextStyle(fontWeight: FontWeight.w700)),
                subtitle: const Text('اعرض كود الربط عشان تتفرج عليه من موبايل تاني'),
                trailing: const Icon(Icons.chevron_left),
                onTap: () => Navigator.of(context).push(MaterialPageRoute(builder: (_) => const PairScreen())),
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _bigButton(IconData icon, String label, VoidCallback onTap, {bool filled = false}) {
    final child = Padding(
      padding: const EdgeInsets.symmetric(vertical: 14),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [Icon(icon, size: 28), const SizedBox(height: 4), Text(label, style: const TextStyle(fontSize: 15))],
      ),
    );
    return filled
        ? FilledButton(onPressed: onTap, child: child)
        : OutlinedButton(onPressed: onTap, child: child);
  }

  Widget _camCard(Map<String, dynamic> c) {
    final s = FgStyle.current;
    final id = '${c['id']}';
    final name = '${c['name'] ?? 'موبايل'}';
    final opened = (c['opened'] ?? 0) as int;
    final bat = (c['battery'] ?? -1) as int;
    final charging = c['charging'] == true;
    final temp = ((c['temp'] ?? -1.0) as num).toDouble();
    final survOn = c['survOn'] == true;
    final torchOn = c['torchOn'] == true;
    final frontLens = c['frontLens'] == true;
    final quality = '${c['quality'] ?? ''}';
    final lockQuality = c['lockQuality'] == true;
    final captureMode = '${c['captureMode'] ?? 'av'}';
    final geminiReady = c['geminiReady'] == true;
    final lastSeen = (c['lastSeen'] ?? 0) as int;
    final onlineLan = lastSeen > 0 && DateTime.now().millisecondsSinceEpoch - lastSeen < 180000;
    final sub = opened > 0 ? 'آخر مرة اتفرجت: ${_ago(opened)}' : 'لسه ما اتفرجتش عليها';
    return Card(
      margin: const EdgeInsets.only(bottom: 10),
      child: InkWell(
        borderRadius: BorderRadius.circular(16),
        onTap: () async {
          await bridge.watchOpen(id);
          await _load();
        },
        onLongPress: () => _camMenu(c),
        child: Padding(
          padding: const EdgeInsets.all(14),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(
                children: [
                  Container(
                    width: 50,
                    height: 50,
                    decoration: BoxDecoration(color: Fg.accentSoft, borderRadius: BorderRadius.circular(14)),
                    child: Icon(
                      onlineLan ? Icons.phonelink_ring : Icons.devices,
                      color: onlineLan ? Colors.green.shade700 : Fg.accent,
                      size: 28,
                    ),
                  ),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            Expanded(
                              child: Text(name, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w800)),
                            ),
                            if (onlineLan)
                              Container(
                                padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 2),
                                decoration: BoxDecoration(color: Colors.green.withValues(alpha: 0.14), borderRadius: BorderRadius.circular(10)),
                                child: Text('🟢 واي فاي', style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700, color: Colors.green.shade800)),
                              ),
                          ],
                        ),
                        Text(sub, style: const TextStyle(fontSize: 12, color: Fg.soft)),
                        if (bat >= 0)
                          Padding(
                            padding: const EdgeInsets.only(top: 4),
                            child: Wrap(
                              spacing: 6,
                              runSpacing: 4,
                              children: [
                                _pill('${charging ? '⚡' : '🔋'} $bat%', bat <= 15 && !charging ? Fg.danger : s.primary),
                                if (temp > 0) _pill('🌡️ ${temp.round()}°', s.secondary),
                                _pill(survOn ? '📹 شغالة' : '⏸️ متوقفة', survOn ? Colors.green.shade700 : Fg.soft),
                                if (survOn && quality.isNotEmpty)
                                  _pill(
                                    '${lockQuality ? '🔒 ' : ''}${quality == 'FHD' ? '1080p' : (quality == 'SD' ? '480p' : '720p')}',
                                    quality == 'FHD' ? const Color(0xFF7C3AED) : s.primary,
                                  ),
                                if (captureMode == 'audio')
                                  _pill('🎧 صوت بس', const Color(0xFF0F766E))
                                else if (captureMode == 'video')
                                  _pill('🎥 صورة بس', s.secondary),
                                if (survOn) _pill(frontLens ? '🤳 أمامية' : '📷 خلفية', s.primary),
                                if (torchOn) _pill('🔦 فلاش', Colors.amber.shade800),
                                if (geminiReady) _pill('🤖 AI', s.secondary),
                              ],
                            ),
                          ),
                      ],
                    ),
                  ),
                  IconButton(
                    onPressed: () => _renameCam(id, name),
                    tooltip: 'غيّر الاسم',
                    icon: const Icon(Icons.edit_outlined, size: 20),
                  ),
                  IconButton(onPressed: () => _camMenu(c), icon: const Icon(Icons.more_vert)),
                ],
              ),
              const SizedBox(height: 10),
              Row(
                children: [
                  Expanded(
                    child: FilledButton.icon(
                      onPressed: () async {
                        await bridge.watchOpen(id);
                        await _load();
                      },
                      icon: const Icon(Icons.videocam, size: 18),
                      label: const Text('الكاميرا'),
                    ),
                  ),
                  const SizedBox(width: 8),
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: () async {
                        await bridge.remoteOpen(id);
                        await _load();
                      },
                      icon: const Icon(Icons.phonelink, size: 18),
                      label: const Text('شاشة وتحكم'),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 8),
              Wrap(
                spacing: 6,
                runSpacing: 6,
                children: [
                  ActionChip(
                    avatar: const Icon(Icons.headphones, size: 16),
                    label: const Text('🎧 مايك مباشر'),
                    onPressed: () async {
                      await bridge.remoteOpen(id, audioOnly: true);
                      await _load();
                    },
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.mic, size: 16),
                    label: const Text('🎙️ 20ث'),
                    onPressed: () => _runOneTap(id, name, 'rmt:rec_audio:20', timeoutMs: 28000, label: 'تسجيل صوت 20 ثانية'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.mic_none, size: 16),
                    label: const Text('🎙️ 1د'),
                    onPressed: () => _runOneTap(id, name, 'rmt:rec_audio:60', timeoutMs: 70000, label: 'تسجيل صوت دقيقة'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.camera_alt_outlined, size: 16),
                    label: const Text('📸 لقطة'),
                    onPressed: () => _runOneTap(id, name, 'rmt:snap_cam', timeoutMs: 14000, label: 'التقاط صورة صامتة'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.face_retouching_natural, size: 16),
                    label: const Text('👤 لقطة وش'),
                    onPressed: () => _runOneTap(id, name, 'rmt:face_snap', timeoutMs: 14000, label: 'التقاط لقطة وش'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.flip_camera_android, size: 16),
                    label: Text(frontLens ? '🔄 للخلفية' : '🔄 للأمامية'),
                    onPressed: () => _runOneTap(id, name, 'rmt:surv:lens:flip', timeoutMs: 10000, label: 'تبديل الكاميرا'),
                  ),
                  ActionChip(
                    avatar: Icon(torchOn ? Icons.flashlight_on : Icons.flashlight_off, size: 16, color: torchOn ? Colors.amber.shade800 : null),
                    label: Text(torchOn ? '🔦 اطفي الفلاش' : '🔦 فلاش'),
                    onPressed: () => _runOneTap(id, name, 'rmt:surv:torch:toggle', timeoutMs: 10000, label: 'الكشاف'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.notifications_active_outlined, size: 16),
                    label: const Text('🚨 سرينة'),
                    onPressed: () => _runOneTap(id, name, 'rmt:siren:10', timeoutMs: 10000, label: 'تشغيل سرينة'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.hd, size: 16),
                    label: Text(quality == 'FHD' ? '🎬 1080p ✓' : '🎬 1080p'),
                    onPressed: () async {
                      final pick = await showModalBottomSheet<String>(
                        context: context,
                        builder: (ctx) => Directionality(
                          textDirection: TextDirection.rtl,
                          child: SafeArea(
                            child: Column(
                              mainAxisSize: MainAxisSize.min,
                              children: [
                                ListTile(
                                  leading: const Icon(Icons.timer, color: Color(0xFF7C3AED)),
                                  title: const Text('1080p لمدة 8 دقائق (مؤقت)', style: TextStyle(fontWeight: FontWeight.w700)),
                                  subtitle: const Text('يرجع تلقائي بعد 8 دقائق عشان الحرارة والباقة'),
                                  onTap: () => Navigator.pop(ctx, 'rmt:surv:qual:boost:8'),
                                ),
                                ListTile(
                                  leading: const Icon(Icons.timer_outlined, color: Color(0xFF7C3AED)),
                                  title: const Text('1080p لمدة 15 دقيقة (ربع ساعة)', style: TextStyle(fontWeight: FontWeight.w700)),
                                  subtitle: const Text('مناسب لتصوير موقف أو حدث في المحل'),
                                  onTap: () => Navigator.pop(ctx, 'rmt:surv:qual:boost:15'),
                                ),
                                ListTile(
                                  leading: const Icon(Icons.schedule, color: Color(0xFF6D28D9)),
                                  title: const Text('1080p لمدة 30 دقيقة', style: TextStyle(fontWeight: FontWeight.w700)),
                                  onTap: () => Navigator.pop(ctx, 'rmt:surv:qual:boost:30'),
                                ),
                                ListTile(
                                  leading: const Icon(Icons.lock, color: Color(0xFF0284C7)),
                                  title: const Text('1080p دائم (مثبّت)', style: TextStyle(fontWeight: FontWeight.w700)),
                                  onTap: () => Navigator.pop(ctx, 'rmt:surv:qual:FHD'),
                                ),
                                ListTile(
                                  leading: const Icon(Icons.restore),
                                  title: const Text('الرجوع إلى 720p HD'),
                                  onTap: () => Navigator.pop(ctx, 'rmt:surv:qual:HD'),
                                ),
                              ],
                            ),
                          ),
                        ),
                      );
                      if (pick != null) {
                        await _runOneTap(id, name, pick, timeoutMs: 10000, label: 'ضبط الجودة');
                      }
                    },
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.sd, size: 16),
                    label: Text(quality == 'SD' ? '📱 480p ✓' : '📱 480p'),
                    onPressed: () => _runOneTap(id, name, 'rmt:surv:qual:SD', timeoutMs: 10000, label: 'تحويل إلى 480p'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.sd, size: 16),
                    label: Text(quality == 'HD' ? '🎥 720p ✓' : '🎥 720p'),
                    onPressed: () => _runOneTap(id, name, 'rmt:surv:qual:HD', timeoutMs: 10000, label: 'تحويل إلى 720p'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.hearing, size: 16),
                    label: Text(captureMode == 'audio' ? '🎧 صوت بس ✓' : '🎧 صوت بس'),
                    onPressed: () => _runOneTap(id, name, 'rmt:surv:mode:audio', timeoutMs: 10000, label: 'تسجيل صوت بس'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.videocam_off_outlined, size: 16),
                    label: Text(captureMode == 'video' ? '🎥 صورة بس ✓' : '🎥 صورة بس'),
                    onPressed: () => _runOneTap(id, name, 'rmt:surv:mode:video', timeoutMs: 10000, label: 'تسجيل صورة بس'),
                  ),
                  ActionChip(
                    avatar: const Icon(Icons.movie_creation_outlined, size: 16),
                    label: Text(captureMode == 'av' ? '🎬 صوت+صورة ✓' : '🎬 صوت+صورة'),
                    onPressed: () => _runOneTap(id, name, 'rmt:surv:mode:av', timeoutMs: 10000, label: 'تسجيل صوت وصورة'),
                  ),
                  ActionChip(
                    avatar: Icon(survOn ? Icons.stop_circle_outlined : Icons.play_circle_outline, size: 16),
                    label: Text(survOn ? '⏹️ أوقف' : '▶️ شغّل المراقبة'),
                    onPressed: () => _runOneTap(
                      id,
                      name,
                      survOn ? 'rmt:surv:stop' : 'rmt:surv:start',
                      timeoutMs: 10000,
                      label: survOn ? 'إيقاف المراقبة' : 'تشغيل المراقبة',
                    ),
                  ),
                ],
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _pill(String txt, Color col) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
      decoration: BoxDecoration(color: col.withValues(alpha: 0.12), borderRadius: BorderRadius.circular(8)),
      child: Text(txt, style: TextStyle(fontSize: 11, fontWeight: FontWeight.w700, color: col)),
    );
  }

  String _ago(int ms) {
    final d = DateTime.now().difference(DateTime.fromMillisecondsSinceEpoch(ms));
    if (d.inMinutes < 1) return 'دلوقتي';
    if (d.inMinutes < 60) return 'من ${d.inMinutes} دقيقة';
    if (d.inHours < 24) return 'من ${d.inHours} ساعة';
    return 'من ${d.inDays} يوم';
  }
}

/// Type the 6 digits shown on the camera phone.
class _CodeDialog extends StatefulWidget {
  const _CodeDialog();

  @override
  State<_CodeDialog> createState() => _CodeDialogState();
}

class _CodeDialogState extends State<_CodeDialog> {
  final ctrl = TextEditingController();
  bool busy = false;
  String? msg;

  @override
  void dispose() {
    ctrl.dispose();
    super.dispose();
  }

  Future<void> _go() async {
    final code = ctrl.text.replaceAll(RegExp(r'\D'), '');
    if (code.length != 6 || busy) return;
    setState(() {
      busy = true;
      msg = null;
    });
    final r = await HubBridge.instance.pairJoin(code);
    if (!mounted) return;
    if (r['ok'] == true) {
      Navigator.pop(context, r);
    } else {
      setState(() {
        busy = false;
        msg = '${r['msg'] ?? 'ما نفعش، جرّب تاني'}';
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('اكتب الرقم'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          const Text('الرقم اللي ظاهر على موبايل الكاميرا (6 أرقام)', style: TextStyle(fontSize: 13, color: Fg.soft)),
          const SizedBox(height: 10),
          TextField(
            controller: ctrl,
            autofocus: true,
            enabled: !busy,
            keyboardType: TextInputType.number,
            textAlign: TextAlign.center,
            textDirection: TextDirection.ltr,
            maxLength: 6,
            inputFormatters: [FilteringTextInputFormatter.digitsOnly],
            style: const TextStyle(fontSize: 34, fontWeight: FontWeight.w800, letterSpacing: 8),
            decoration: const InputDecoration(counterText: '', hintText: '000000'),
            onChanged: (v) {
              if (v.length == 6) _go();
            },
          ),
          if (busy) ...[
            const SizedBox(height: 14),
            const LinearProgressIndicator(),
            const SizedBox(height: 8),
            const Text('بيكلّم الكاميرا...', style: TextStyle(fontSize: 13)),
          ],
          if (msg != null) ...[
            const SizedBox(height: 10),
            Text(msg!, style: const TextStyle(fontSize: 13, color: Fg.danger)),
          ],
        ],
      ),
      actions: [
        TextButton(onPressed: busy ? null : () => Navigator.pop(context), child: const Text('إلغاء')),
        FilledButton(onPressed: busy ? null : _go, child: const Text('اربط')),
      ],
    );
  }
}

/// Camera phone: a QR code and a 6-digit code for the phone that will watch.
class PairScreen extends StatefulWidget {
  const PairScreen({super.key});

  @override
  State<PairScreen> createState() => _PairScreenState();
}

class _PairScreenState extends State<PairScreen> {
  final bridge = HubBridge.instance;
  Map<String, dynamic> st = {};
  Uint8List? qr;
  String qrFor = '';
  Timer? timer;
  bool starting = false;

  @override
  void initState() {
    super.initState();
    _start();
    timer = Timer.periodic(const Duration(seconds: 1), (_) => _poll());
  }

  @override
  void dispose() {
    timer?.cancel();
    // The code only works while this screen shows it.
    bridge.pairHostStop();
    super.dispose();
  }

  Future<void> _start() async {
    final s = await bridge.pairHostStart();
    await _apply(s);
  }

  Future<void> _poll() async {
    try {
      await _apply(await bridge.pairHostStatus());
    } catch (_) {}
  }

  Future<void> _apply(Map<String, dynamic> s) async {
    // The QR carries the code (not a key): it stops working with the code.
    final q = '${s['qr'] ?? ''}';
    if (q != qrFor) {
      qrFor = q;
      qr = q.isEmpty ? null : await bridge.qrPng(q);
    }
    if (mounted) setState(() => st = s);
  }

  void _snack(String t) => ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(t)));

  Future<void> _removeViewer(Map<String, dynamic> v) async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: Text('تفصل «${v['name']}»؟'),
        content: const Text('الموبايل ده مش هيقدر يتفرج تاني، ولو بيتفرج دلوقتي البث هيقف عنده. لو عايزه يرجع: اربطه من جديد بكود.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('لأ')),
          FilledButton(
            style: FilledButton.styleFrom(backgroundColor: Fg.danger),
            onPressed: () => Navigator.pop(ctx, true),
            child: const Text('افصله'),
          ),
        ],
      ),
    );
    if (ok != true) return;
    await bridge.viewerRemove('${v['id']}');
    await _poll();
    _snack('اتفصل: ${v['name']}');
  }

  Future<void> _resetLink() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => AlertDialog(
        title: const Text('تغيّر لينك البث؟'),
        content: const Text('أي حد معاه اللينك القديم (تليجرام أو اتبعتله) مش هيقدر يتفرج تاني.\nالموبايلات المربوطة بالكود مش هتتأثر.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('لأ')),
          FilledButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('غيّره')),
        ],
      ),
    );
    if (ok != true) return;
    await bridge.liveReset();
    await _poll();
    _snack('اتغيّر. اللينك القديم مبقاش شغال.');
  }

  String _ago(int ms) {
    if (ms <= 0) return 'لسه ما اتفرجش';
    final d = DateTime.now().difference(DateTime.fromMillisecondsSinceEpoch(ms));
    if (d.inMinutes < 1) return 'آخر مرة: دلوقتي';
    if (d.inMinutes < 60) return 'آخر مرة: من ${d.inMinutes} دقيقة';
    if (d.inHours < 24) return 'آخر مرة: من ${d.inHours} ساعة';
    return 'آخر مرة: من ${d.inDays} يوم';
  }

  Widget _viewers() {
    final list = ((st['viewers'] as List?) ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
    final linkWatching = (st['linkWatching'] ?? 0) as int;
    return Card(
      child: Padding(
        padding: const EdgeInsets.fromLTRB(14, 12, 6, 6),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text('📱 الموبايلات اللي ليها إذن (${list.length})',
                style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800)),
            const SizedBox(height: 2),
            const Text('كل موبايل اتربط بالكود يفضل يقدر يتفرج لحد ما تفصله.',
                style: TextStyle(fontSize: 12, color: Fg.soft)),
            if (list.isEmpty)
              const Padding(
                padding: EdgeInsets.symmetric(vertical: 10),
                child: Text('لسه مفيش. اربط موبايل بالكود اللي فوق.', style: TextStyle(fontSize: 14)),
              ),
            for (final v in list)
              ListTile(
                contentPadding: EdgeInsets.zero,
                leading: Icon(Icons.smartphone, color: v['watching'] == true ? Fg.ok : Fg.soft),
                title: Text('${v['name']}', style: const TextStyle(fontWeight: FontWeight.w700)),
                subtitle: Text(
                  v['watching'] == true ? '🟢 بيتفرج دلوقتي' : _ago((v['last'] ?? 0) as int),
                  style: TextStyle(fontSize: 12, color: v['watching'] == true ? Fg.ok : Fg.soft),
                ),
                trailing: TextButton(
                  onPressed: () => _removeViewer(v),
                  style: TextButton.styleFrom(foregroundColor: Fg.danger),
                  child: const Text('افصله'),
                ),
              ),
            const Divider(),
            ListTile(
              contentPadding: EdgeInsets.zero,
              leading: Icon(Icons.link, color: linkWatching > 0 ? Fg.ok : Fg.soft),
              title: const Text('لينك البث (تليجرام / اللي اتبعت)', style: TextStyle(fontWeight: FontWeight.w700)),
              subtitle: Text(
                linkWatching > 0 ? '🟢 $linkWatching بيتفرج باللينك دلوقتي' : 'محدش بيتفرج باللينك دلوقتي',
                style: TextStyle(fontSize: 12, color: linkWatching > 0 ? Fg.ok : Fg.soft),
              ),
              trailing: TextButton(onPressed: _resetLink, child: const Text('غيّر اللينك')),
            ),
          ],
        ),
      ),
    );
  }

  Future<void> _startMonitoring() async {
    setState(() => starting = true);
    await bridge.startCctvService();
    await Future.delayed(const Duration(seconds: 2));
    await _poll();
    if (mounted) setState(() => starting = false);
  }

  @override
  Widget build(BuildContext context) {
    final code = '${st['code'] ?? ''}';
    final left = (st['leftSec'] ?? 0) as int;
    final paired = '${st['paired'] ?? ''}';
    final running = st['running'] == true;
    return Scaffold(
      appBar: AppBar(title: const Text('اربط موبايل تاني')),
      body: ListView(
        padding: const EdgeInsets.all(16),
        children: [
          if (paired.isNotEmpty)
            Container(
              padding: const EdgeInsets.all(12),
              margin: const EdgeInsets.only(bottom: 12),
              decoration: BoxDecoration(color: Fg.ok.withValues(alpha: 0.10), borderRadius: BorderRadius.circular(14)),
              child: Text('✓ اتربط مع $paired. دلوقتي يقدر يتفرج من "مشاهدة".',
                  style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w700, color: Fg.ok)),
            ),
          const Text('على الموبايل التاني: افتح التطبيق، وبعدين «مشاهدة»', textAlign: TextAlign.center, style: TextStyle(fontSize: 14)),
          const SizedBox(height: 12),
          const Text('اكتب الرقم ده', textAlign: TextAlign.center, style: TextStyle(fontSize: 13, color: Fg.soft)),
          Text(
            code.length == 6 ? '${code.substring(0, 3)} ${code.substring(3)}' : '— — —',
            textAlign: TextAlign.center,
            textDirection: TextDirection.ltr,
            style: const TextStyle(fontSize: 46, fontWeight: FontWeight.w900, letterSpacing: 6, color: Fg.accent),
          ),
          Text(
            code.isEmpty ? 'الرقم خلص' : 'شغال ${left ~/ 60}:${(left % 60).toString().padLeft(2, '0')} دقيقة وإنت فاتح الشاشة دي',
            textAlign: TextAlign.center,
            style: const TextStyle(fontSize: 12, color: Fg.soft),
          ),
          if (code.isEmpty)
            Center(
              child: TextButton.icon(onPressed: _start, icon: const Icon(Icons.refresh), label: const Text('رقم جديد')),
            ),
          const SizedBox(height: 16),
          const Text('أو امسح الكود', textAlign: TextAlign.center, style: TextStyle(fontSize: 13, color: Fg.soft)),
          const SizedBox(height: 8),
          Center(
            child: Container(
              width: 230,
              height: 230,
              padding: const EdgeInsets.all(8),
              color: Colors.white,
              alignment: Alignment.center,
              child: qr != null
                  ? Image.memory(qr!, filterQuality: FilterQuality.none)
                  : code.isEmpty
                      ? const Text('دوس «رقم جديد»', style: TextStyle(color: Colors.black54))
                      : const CircularProgressIndicator(),
            ),
          ),
          const SizedBox(height: 6),
          const Text(
            'بالتطبيق أو بكاميرا أي موبايل (يفتح في المتصفح). الموبايل اللي يربط بياخد إذن دايم وبيظهر تحت باسمه.',
            textAlign: TextAlign.center,
            style: TextStyle(fontSize: 12, color: Fg.soft),
          ),
          const SizedBox(height: 14),
          _viewers(),
          const SizedBox(height: 16),
          if (!running)
            Container(
              padding: const EdgeInsets.all(12),
              decoration: BoxDecoration(color: Fg.warn.withValues(alpha: 0.10), borderRadius: BorderRadius.circular(14)),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  const Text(
                    '⚠️ المراقبة مش شغالة دلوقتي على الموبايل ده، فالبث مش هيفتح غير لما تشتغل (أو في ميعادها).',
                    style: TextStyle(fontSize: 13),
                  ),
                  const SizedBox(height: 8),
                  FilledButton.icon(
                    onPressed: starting ? null : _startMonitoring,
                    icon: const Icon(Icons.fiber_manual_record),
                    label: Text(starting ? 'بيشغّل...' : 'شغّل المراقبة دلوقتي'),
                  ),
                ],
              ),
            )
          else
            const Text('🟢 المراقبة شغالة: البث جاهز', textAlign: TextAlign.center, style: TextStyle(fontSize: 14, color: Fg.ok)),
          const SizedBox(height: 10),
          Center(
            child: TextButton.icon(
              onPressed: st['url'] == null
                  ? null
                  : () => bridge.shareText('بث مباشر لكاميرا FlipGuard (متبعتش اللينك ده لحد):\n${st['url']}'),
              icon: const Icon(Icons.share, size: 18),
              label: const Text('ابعت اللينك بدل الكود'),
            ),
          ),
        ],
      ),
    );
  }
}

class _ReceivedInboxSheet extends StatefulWidget {
  final HubBridge bridge;
  final void Function(String path, String kind, String name) onPreview;
  const _ReceivedInboxSheet({required this.bridge, required this.onPreview});

  @override
  State<_ReceivedInboxSheet> createState() => _ReceivedInboxSheetState();
}

class _ReceivedInboxSheetState extends State<_ReceivedInboxSheet> {
  List<Map<String, dynamic>> items = [];
  bool loading = true;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final l = await widget.bridge.receivedList();
    if (mounted) {
      setState(() {
        items = l;
        loading = false;
      });
    }
  }

  @override
  Widget build(BuildContext context) {
    return SafeArea(
      child: DraggableScrollableSheet(
        expand: false,
        initialChildSize: 0.65,
        minChildSize: 0.4,
        maxChildSize: 0.92,
        builder: (ctx, sc) => Padding(
          padding: const EdgeInsets.fromLTRB(16, 14, 16, 20),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Row(
                children: [
                  const Expanded(
                    child: Text('📥 المستلمات (الصوت واللقطات)', style: TextStyle(fontSize: 17, fontWeight: FontWeight.w800)),
                  ),
                  IconButton(onPressed: _load, icon: const Icon(Icons.refresh)),
                ],
              ),
              const SizedBox(height: 8),
              if (loading)
                const Expanded(child: Center(child: CircularProgressIndicator()))
              else if (items.isEmpty)
                const Expanded(
                  child: Center(
                    child: Text('لسه مفيش لقطات أو تسجيلات مستلمة هنا.\nاستخدم أزرار 🎙️ 20ث / 🎙️ 1د / 📸 لقطة على أي جهاز.', textAlign: TextAlign.center, style: TextStyle(color: Fg.soft)),
                  ),
                )
              else
                Expanded(
                  child: ListView.separated(
                    controller: sc,
                    itemCount: items.length,
                    separatorBuilder: (_, _) => const Divider(height: 1),
                    itemBuilder: (_, idx) {
                      final m = items[idx];
                      final path = '${m['path'] ?? ''}';
                      final name = '${m['name'] ?? ''}';
                      final kind = '${m['kind'] ?? 'file'}';
                      final sizeKb = (((m['size'] ?? 0) as int) / 1024).round();
                      return ListTile(
                        leading: Icon(
                          kind == 'audio'
                              ? Icons.audiotrack
                              : kind == 'image'
                                  ? Icons.image
                                  : Icons.insert_drive_file,
                          color: Fg.accent,
                        ),
                        title: Text(name, maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.w700)),
                        subtitle: Text('$sizeKb KB', style: const TextStyle(fontSize: 11, color: Fg.soft)),
                        onTap: () => widget.onPreview(path, kind, name),
                        trailing: IconButton(
                          icon: const Icon(Icons.delete_outline, color: Fg.danger),
                          onPressed: () async {
                            await widget.bridge.receivedDelete(path);
                            _load();
                          },
                        ),
                      );
                    },
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}
