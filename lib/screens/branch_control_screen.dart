import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';

import '../services/hub_bridge.dart';
import '../theme.dart';

/// Owner → one branch: orders (photo, 20 s video, recording on/off, siren, status, open/closed)
/// with their results, and the branch's open/close plan (kept on the branch, works offline).
/// Photos and videos go to Telegram from the branch; only the short result text comes back here.
class BranchControlScreen extends StatefulWidget {
  final String id;
  final String place;
  const BranchControlScreen({super.key, required this.id, required this.place});

  @override
  State<BranchControlScreen> createState() => _BranchControlScreenState();
}

class _BranchControlScreenState extends State<BranchControlScreen> {
  final bridge = HubBridge.instance;
  List<Map<String, dynamic>> cmds = [];
  String? err;
  bool sending = false;
  Timer? poll;

  // plan
  bool planLoaded = false;
  bool planOn = false;
  TimeOfDay openAt = const TimeOfDay(hour: 10, minute: 0);
  TimeOfDay closeAt = const TimeOfDay(hour: 23, minute: 0);
  bool planDirty = false;
  late String _placeName;
  String? _watchId;

  static const _labels = {
    'snap': '📸 صورة',
    'clip': '🎥 فيديو 20 ثانية',
    'rec_off': '⏸️ وقّف التسجيل',
    'rec_on': '▶️ شغّل التسجيل',
    'siren': '🚨 سرينة',
    'siren_off': '🔇 وقّف السرينة',
    'status': '📊 حدّث الحالة',
    'lens_flip': '🔄 تبديل الكاميرا',
    'flash_on': '🔦 تشغيل الكشاف',
    'flash_off': '🔦 إطفاء الكشاف',
    'face_snap': '👤 لقطة وش فورية',
    'rename': '✏️ تغيير الاسم',
    'qual_fhd': '🎬 جودة 1080p',
    'qual_hd': '🎥 جودة 720p',
    'mode_av': '🎬 صوت وصورة',
    'mode_audio': '🎧 صوت بس',
    'mode_video': '🎥 صورة بس',
  };

  @override
  void initState() {
    super.initState();
    _placeName = widget.place;
    _loadCmds();
    _loadPlan();
    _findWatchId();
    // Results come back within ~10 s (the branch checks every 10 s).
    poll = Timer.periodic(const Duration(seconds: 4), (_) => _loadCmds());
  }

  Future<void> _findWatchId() async {
    try {
      final list = await bridge.cloudWatchSync();
      for (final c in list) {
        if ('${c['branchId'] ?? ''}' == widget.id) {
          if (mounted) setState(() => _watchId = '${c['id']}');
          return;
        }
      }
    } catch (_) {}
  }

  @override
  void dispose() {
    poll?.cancel();
    super.dispose();
  }

  Future<void> _loadCmds() async {
    final r = await bridge.cloudCommands(widget.id);
    if (!mounted) return;
    setState(() {
      if (r['ok'] == true) {
        cmds = ((r['list'] as List?) ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
        err = null;
      } else {
        err = '${r['msg'] ?? 'مش قادر يجيب الأوامر'}';
      }
    });
  }

  Future<void> _loadPlan() async {
    final r = await bridge.cloudSchedule(widget.id);
    if (!mounted || r['ok'] != true) return;
    final text = (r['plan'] as String?) ?? '';
    setState(() {
      planLoaded = true;
      if (text.isEmpty) return;
      try {
        final p = jsonDecode(text) as Map<String, dynamic>;
        planOn = p['on'] == true;
        for (final it in (p['items'] as List? ?? [])) {
          final m = Map<String, dynamic>.from(it as Map);
          final t = '${m['t']}'.split(':');
          if (t.length != 2) continue;
          final tod = TimeOfDay(hour: int.tryParse(t[0]) ?? 0, minute: int.tryParse(t[1]) ?? 0);
          if (m['p'] == 'open') openAt = tod;
          if (m['p'] == 'closed') closeAt = tod;
        }
      } catch (_) {}
    });
  }

  void _snack(String m) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(m, style: const TextStyle(fontSize: 16))));
  }

  Future<void> _send(String cmd, [String arg = '']) async {
    if (sending) return;
    setState(() => sending = true);
    final r = await bridge.cloudSendCommand(widget.id, cmd, arg);
    if (!mounted) return;
    setState(() => sending = false);
    if (r['ok'] == true) {
      _snack('اتبعت للفرع. النتيجة هتظهر تحت خلال ثواني');
      _loadCmds();
    } else {
      _snack('${r['msg'] ?? 'ما اتبعتش'}');
    }
  }

  String _two(int v) => v.toString().padLeft(2, '0');
  String _hm(TimeOfDay t) => '${_two(t.hour)}:${_two(t.minute)}';

  Future<void> _savePlan() async {
    final plan = jsonEncode({
      'on': planOn,
      'items': [
        {'t': _hm(openAt), 'p': 'open'},
        {'t': _hm(closeAt), 'p': 'closed'},
      ],
    });
    setState(() => sending = true);
    final r = await bridge.cloudSetSchedule(widget.id, plan);
    if (!mounted) return;
    setState(() {
      sending = false;
      if (r['ok'] == true) planDirty = false;
    });
    _snack(r['ok'] == true ? 'الجدول اتحفظ، والفرع هيشيله عنده خلال ثواني' : '${r['msg']}');
  }

  Future<void> _pick(bool open) async {
    final t = await showTimePicker(context: context, initialTime: open ? openAt : closeAt);
    if (t == null) return;
    setState(() {
      if (open) {
        openAt = t;
      } else {
        closeAt = t;
      }
      planDirty = true;
    });
  }

  String _cmdName(Map<String, dynamic> c) {
    if (c['cmd'] == 'preset') return c['arg'] == 'open' ? '🏪 فتحنا الشغل' : '🔒 قفلنا المحلات';
    return _labels[c['cmd']] ?? '${c['cmd']}';
  }

  (String, Color) _state(Map<String, dynamic> c) {
    switch (c['status']) {
      case 'pending':
        return ('⏳ مستني الفرع', const Color(0xFF6B7280));
      case 'running':
        return ('⚙️ بيتنفّذ', const Color(0xFF2563EB));
      case 'done':
        return ('✅ ${c['result']}', const Color(0xFF16A34A));
      case 'failed':
        return ('❌ ${c['result']}', const Color(0xFFDC2626));
      case 'expired':
        return ('⌛ الفرع ما ردّش خلال دقيقتين', const Color(0xFFD97706));
    }
    return ('${c['status']}', const Color(0xFF6B7280));
  }

  Future<void> _rename() async {
    final ctrl = TextEditingController(text: _placeName);
    final newName = await showDialog<String>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: AlertDialog(
          title: const Text('تغيير اسم الفرع'),
          content: TextField(
            controller: ctrl,
            autofocus: true,
            maxLength: 40,
            decoration: const InputDecoration(labelText: 'الاسم الجديد', border: OutlineInputBorder()),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إلغاء')),
            FilledButton(onPressed: () => Navigator.pop(ctx, ctrl.text.trim()), child: const Text('حفظ')),
          ],
        ),
      ),
    );
    if (newName == null || newName.isEmpty || newName == _placeName) return;
    setState(() => sending = true);
    final r = await bridge.cloudRenameBranch(widget.id, newName);
    if (!mounted) return;
    setState(() {
      sending = false;
      if (r['ok'] == true) _placeName = newName;
    });
    _snack(r['ok'] == true ? '✓ اتغيّر الاسم إلى $newName' : '${r['msg']}');
  }

  Future<void> _lanOrCloud(String lanCmd, String cloudCmd, String label) async {
    if (sending) return;
    final wid = _watchId;
    if (wid != null && wid.isNotEmpty) {
      setState(() => sending = true);
      _snack('⚡ $label عبر الواي فاي...');
      final r = await bridge.remoteOneTap(wid, lanCmd, timeoutMs: 10000);
      if (!mounted) return;
      setState(() => sending = false);
      if (r['ok'] == true) {
        _snack('${r['msg'] ?? '✓ تم'}');
        return;
      }
    }
    await _send(cloudCmd);
  }

  Widget _btn(String label, VoidCallback onTap, {Color? color}) => SizedBox(
        height: 64,
        child: FilledButton(
          style: FilledButton.styleFrom(
            backgroundColor: color,
            shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
          ),
          onPressed: sending ? null : onTap,
          child: Text(label, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w800), textAlign: TextAlign.center),
        ),
      );

  @override
  Widget build(BuildContext context) {
    final s = FgStyle.current;
    Widget grid(List<Widget> kids) => GridView.count(
          crossAxisCount: 2,
          shrinkWrap: true,
          physics: const NeverScrollableScrollPhysics(),
          mainAxisSpacing: 10,
          crossAxisSpacing: 10,
          childAspectRatio: 2.6,
          children: kids,
        );
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(
          title: Text('🎛️ $_placeName', style: const TextStyle(fontWeight: FontWeight.w900)),
          actions: [
            IconButton(
              onPressed: sending ? null : _rename,
              tooltip: 'تغيير الاسم',
              icon: const Icon(Icons.edit),
            ),
          ],
        ),
        body: ListView(padding: const EdgeInsets.all(14), children: [
          if (_watchId != null && _watchId!.isNotEmpty) ...[
            Text('⚡ تحكم فوري (واي فاي)', style: TextStyle(fontSize: 18, fontWeight: FontWeight.w900, color: s.primary)),
            const SizedBox(height: 8),
            grid([
              _btn('🎥 الكاميرا لايف', () => bridge.watchOpen(_watchId!), color: s.primary),
              _btn('📱 شاشة وتحكم', () => bridge.remoteOpen(_watchId!), color: s.secondary),
              _btn('🎧 مايك مباشر', () => bridge.remoteOpen(_watchId!, audioOnly: true), color: const Color(0xFF0F766E)),
              _btn('👤 لقطة وش', () => _lanOrCloud('rmt:face_snap', 'face_snap', 'لقطة وش'), color: const Color(0xFF7C3AED)),
              _btn('🔄 اقلب الكاميرا', () => _lanOrCloud('rmt:surv:lens:flip', 'lens_flip', 'تبديل الكاميرا'), color: const Color(0xFF0284C7)),
              _btn('🔦 فلاش / كشاف', () => _lanOrCloud('rmt:surv:torch:toggle', 'flash_on', 'الكشاف'), color: const Color(0xFFD97706)),
              _btn('🎬 جودة 1080p', () => _lanOrCloud('rmt:surv:qual:FHD', 'qual_fhd', '1080p FHD'), color: const Color(0xFF6D28D9)),
              _btn('🎥 جودة 720p', () => _lanOrCloud('rmt:surv:qual:HD', 'qual_hd', '720p HD'), color: const Color(0xFF0369A1)),
              _btn('🎧 صوت بس', () => _lanOrCloud('rmt:surv:mode:audio', 'mode_audio', 'صوت بس'), color: const Color(0xFF0D9488)),
              _btn('🎥 صورة بس', () => _lanOrCloud('rmt:surv:mode:video', 'mode_video', 'صورة بس'), color: const Color(0xFF4338CA)),
              _btn('🎬 صوت وصورة', () => _lanOrCloud('rmt:surv:mode:av', 'mode_av', 'صوت وصورة'), color: const Color(0xFF15803D)),
            ]),
            const SizedBox(height: 16),
          ],
          const Text('الصورة والفيديو بيوصلوا على تليجرام من الفرع نفسه.', style: TextStyle(fontSize: 15)),
          const SizedBox(height: 12),
          grid([
            _btn('📸 صورة', () => _send('snap')),
            _btn('🎥 فيديو 20 ثانية', () => _send('clip', '20')),
            _btn('⏸️ وقّف التسجيل', () => _send('rec_off'), color: const Color(0xFF6B7280)),
            _btn('▶️ شغّل التسجيل', () => _send('rec_on'), color: const Color(0xFF16A34A)),
            _btn('🚨 سرينة', () => _send('siren', '15'), color: const Color(0xFFDC2626)),
            _btn('🔇 وقّف السرينة', () => _send('siren_off'), color: const Color(0xFF6B7280)),
          ]),
          const SizedBox(height: 10),
          _btn('📊 حدّث الحالة دلوقتي', () => _send('status')),
          const SizedBox(height: 20),
          Text('الوضع', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w900, color: s.primary)),
          const SizedBox(height: 4),
          const Text('«فتحنا الشغل»: إنذار الحركة يتقفل (الناس داخلة وخارجة) والتسجيل شغال.\n'
              '«قفلنا المحلات»: أي حركة توصلك فوراً.', style: TextStyle(fontSize: 15)),
          const SizedBox(height: 10),
          grid([
            _btn('🏪 فتحنا الشغل', () => _send('preset', 'open'), color: const Color(0xFF0891B2)),
            _btn('🔒 قفلنا المحلات', () => _send('preset', 'closed'), color: const Color(0xFF1F2937)),
          ]),
          const SizedBox(height: 20),
          Text('الجدول', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w900, color: s.primary)),
          const Text('بيتحفظ على موبايل الفرع، ويشتغل بساعته حتى لو النت فصل.', style: TextStyle(fontSize: 15)),
          if (!planLoaded) const Padding(padding: EdgeInsets.all(8), child: LinearProgressIndicator()),
          SwitchListTile(
            contentPadding: EdgeInsets.zero,
            title: const Text('الجدول شغال', style: TextStyle(fontSize: 18, fontWeight: FontWeight.w700)),
            value: planOn,
            onChanged: (v) => setState(() {
              planOn = v;
              planDirty = true;
            }),
          ),
          ListTile(
            contentPadding: EdgeInsets.zero,
            leading: const Text('🏪', style: TextStyle(fontSize: 28)),
            title: const Text('فتحنا الشغل الساعة', style: TextStyle(fontSize: 17)),
            trailing: Text(openAt.format(context), style: const TextStyle(fontSize: 22, fontWeight: FontWeight.w900)),
            onTap: () => _pick(true),
          ),
          ListTile(
            contentPadding: EdgeInsets.zero,
            leading: const Text('🔒', style: TextStyle(fontSize: 28)),
            title: const Text('قفلنا المحلات الساعة', style: TextStyle(fontSize: 17)),
            trailing: Text(closeAt.format(context), style: const TextStyle(fontSize: 22, fontWeight: FontWeight.w900)),
            onTap: () => _pick(false),
          ),
          FilledButton(
            onPressed: sending || !planDirty ? null : _savePlan,
            child: const Padding(padding: EdgeInsets.all(12), child: Text('احفظ الجدول', style: TextStyle(fontSize: 18))),
          ),
          const SizedBox(height: 22),
          Text('آخر الأوامر', style: TextStyle(fontSize: 20, fontWeight: FontWeight.w900, color: s.primary)),
          if (err != null) Text('⚠️ $err', style: const TextStyle(fontSize: 15, color: Colors.red)),
          if (cmds.isEmpty && err == null) const Text('لسه مفيش', style: TextStyle(fontSize: 15)),
          for (final c in cmds)
            Builder(builder: (_) {
              final (txt, col) = _state(c);
              final at = DateTime.tryParse('${c['at']}')?.toLocal();
              return Card(
                margin: const EdgeInsets.only(top: 8),
                child: ListTile(
                  title: Text(_cmdName(c), style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w800)),
                  subtitle: Text(txt, style: TextStyle(fontSize: 15, color: col, fontWeight: FontWeight.w700)),
                  trailing: at == null ? null : Text('${_two(at.hour)}:${_two(at.minute)}', style: const TextStyle(fontSize: 14)),
                ),
              );
            }),
        ]),
      ),
    );
  }
}
