import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../services/hub_bridge.dart';
import '../theme.dart';
import 'branch_auto_setup_screen.dart';
import 'branch_control_screen.dart';

/// «الفروع»: owner + branch phones over Supabase (text and numbers only, never photos/videos).
///
/// - Owner (the Fold): signs in, adds a place (المحل، المخزن، البيت) → QR, sees every branch
///   as a coloured card: green fine, yellow heat/charger/space, red silent > 3 minutes.
/// - Branch (the Flip and the others): scans the owner's QR once, then sends a heartbeat every
///   minute from the camera service; can be locked behind the owner's password.
class BranchesScreen extends StatefulWidget {
  const BranchesScreen({super.key});

  @override
  State<BranchesScreen> createState() => _BranchesScreenState();
}

class _BranchesScreenState extends State<BranchesScreen> {
  final bridge = HubBridge.instance;
  Map<String, dynamic> st = {};
  bool loading = true;
  bool busy = false;

  // owner
  final email = TextEditingController();
  final pass = TextEditingController();
  List<Map<String, dynamic>> branches = [];
  String? listError;
  DateTime? listAt;
  Timer? refresh;

  // branch
  final code = TextEditingController();

  String get role => (st['role'] as String?) ?? '';

  @override
  void initState() {
    super.initState();
    _load();
    // Owner screen: cards refresh every 20 s; branch screen: the heartbeat line.
    refresh = Timer.periodic(const Duration(seconds: 20), (_) {
      if (role == 'owner' && st['signedIn'] == true) {
        _loadBranches();
      } else if (role == 'node') {
        _load();
      }
    });
  }

  @override
  void dispose() {
    refresh?.cancel();
    email.dispose();
    pass.dispose();
    code.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    final s = await bridge.cloudState();
    if (!mounted) return;
    setState(() {
      st = s;
      loading = false;
      if ((email.text).isEmpty) email.text = (s['email'] as String?) ?? '';
    });
    if (role == 'owner' && s['signedIn'] == true) _loadBranches();
  }

  Future<void> _loadBranches() async {
    final r = await bridge.cloudBranches();
    if (!mounted) return;
    if (r['login'] == true) {
      await _load();
      return;
    }
    setState(() {
      if (r['ok'] == true) {
        branches = ((r['list'] as List?) ?? []).map((e) => Map<String, dynamic>.from(e as Map)).toList();
        listError = null;
        listAt = DateTime.now();
      } else {
        listError = (r['msg'] as String?) ?? 'مش قادر يجيب الفروع';
      }
    });
  }

  void _snack(String m) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(m, style: const TextStyle(fontSize: 16))));
  }

  Future<void> _run(Future<void> Function() f) async {
    if (busy) return;
    setState(() => busy = true);
    try {
      await f();
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  // ───────────── choose ─────────────

  Widget _chooseRole() {
    final s = FgStyle.current;
    Widget card(String emoji, String title, String sub, String r) => Card(
          margin: const EdgeInsets.only(bottom: 14),
          child: InkWell(
            borderRadius: BorderRadius.circular(16),
            onTap: () => _run(() async {
              await bridge.cloudSetRole(r);
              await _load();
            }),
            child: Padding(
              padding: const EdgeInsets.all(18),
              child: Row(children: [
                Text(emoji, style: const TextStyle(fontSize: 40)),
                const SizedBox(width: 14),
                Expanded(
                  child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                    Text(title, style: TextStyle(fontSize: 20, fontWeight: FontWeight.w900, color: s.primary)),
                    const SizedBox(height: 4),
                    Text(sub, style: const TextStyle(fontSize: 15)),
                  ]),
                ),
              ]),
            ),
          ),
        );
    return ListView(padding: const EdgeInsets.all(16), children: [
      const Text('الموبايل ده هيبقى إيه؟', style: TextStyle(fontSize: 22, fontWeight: FontWeight.w900)),
      const SizedBox(height: 6),
      const Text('السيرفر بيشيل كلام وأرقام بس (حالة الأجهزة). الصور والفيديو بيفضلوا على الموبايل وبيتبعتوا على تليجرام.',
          style: TextStyle(fontSize: 15)),
      const SizedBox(height: 16),
      card('👑', 'موبايل المالك', 'تشوف كل الفروع، تضيف فرع جديد بـ QR، وتحط باسورد القفل', 'owner'),
      card('📷', 'موبايل فرع (كاميرا)', 'بيصوّر في مكانه، وبيبعت حالته كل دقيقة لموبايل المالك', 'node'),
    ]);
  }

  // ───────────── owner ─────────────

  Widget _ownerLogin() {
    return ListView(padding: const EdgeInsets.all(16), children: [
      const Text('👑 دخول المالك', style: TextStyle(fontSize: 22, fontWeight: FontWeight.w900)),
      const SizedBox(height: 6),
      const Text('أول مرة: اكتب إيميلك وباسورد جديد واضغط «حساب جديد». بعد كده: «ادخل».', style: TextStyle(fontSize: 15)),
      const SizedBox(height: 16),
      TextField(
        controller: email,
        keyboardType: TextInputType.emailAddress,
        textDirection: TextDirection.ltr,
        style: const TextStyle(fontSize: 18),
        decoration: const InputDecoration(labelText: 'الإيميل', border: OutlineInputBorder()),
      ),
      const SizedBox(height: 12),
      TextField(
        controller: pass,
        obscureText: true,
        textDirection: TextDirection.ltr,
        style: const TextStyle(fontSize: 18),
        decoration: const InputDecoration(labelText: 'الباسورد (6 حروف أو أكتر)', border: OutlineInputBorder()),
      ),
      const SizedBox(height: 16),
      Row(children: [
        Expanded(
          child: FilledButton(
            onPressed: busy ? null : () => _signIn(false),
            child: const Padding(padding: EdgeInsets.all(12), child: Text('ادخل', style: TextStyle(fontSize: 18))),
          ),
        ),
        const SizedBox(width: 10),
        Expanded(
          child: OutlinedButton(
            onPressed: busy ? null : () => _signIn(true),
            child: const Padding(padding: EdgeInsets.all(12), child: Text('حساب جديد', style: TextStyle(fontSize: 18))),
          ),
        ),
      ]),
      const SizedBox(height: 24),
      TextButton(onPressed: busy ? null : _changeRole, child: const Text('ده مش موبايل المالك؟ غيّر', style: TextStyle(fontSize: 15))),
    ]);
  }

  Future<void> _signIn(bool create) => _run(() async {
        if (email.text.trim().isEmpty || pass.text.length < 6) {
          _snack('اكتب الإيميل وباسورد 6 حروف أو أكتر');
          return;
        }
        final r = await bridge.cloudOwnerSignIn(email.text.trim(), pass.text, create: create);
        if (r['ok'] == true) {
          pass.clear();
          _snack('أهلاً! دلوقتي ضيف الفروع');
          await _load();
        } else {
          _snack((r['msg'] as String?) ?? 'مدخلش');
        }
      });

  Future<void> _changeRole() => _run(() async {
        await bridge.cloudSetRole('');
        await _load();
      });

  /// green / yellow / red with the reasons, from a branch's latest heartbeat.
  (Color, String, List<String>) _health(Map<String, dynamic> b) {
    final stt = b['status'] == null ? null : Map<String, dynamic>.from(b['status'] as Map);
    if (stt == null) return (const Color(0xFFDC2626), 'لسه ما بعتش حالته', ['افتح المراقبة على الموبايل ده']);
    final upd = DateTime.tryParse((stt['updated'] as String?) ?? '');
    final age = upd == null ? 9999 : DateTime.now().difference(upd.toLocal()).inSeconds;
    if (age > 180) {
      return (const Color(0xFFDC2626), 'ساكت من ${_ago(age)}', ['يا النت فاصل، يا الموبايل طفى، يا المراقبة وقفت']);
    }
    final warn = <String>[];
    final temp = (stt['temp'] as num?)?.toDouble();
    if (temp != null && temp >= 42) warn.add('سخن: ${temp.toStringAsFixed(1)}°');
    if (stt['charging'] == false) warn.add('الشاحن مش متوصل');
    final free = (stt['freeMb'] as num?)?.toInt();
    if (free != null && free >= 0 && free < 5 * 1024) warn.add('المساحة قليلة: ${(free / 1024).toStringAsFixed(1)} GB');
    if (stt['recording'] == false && (stt['activity'] as String? ?? '') != 'مستني حركة') warn.add('مش بيسجل دلوقتي');
    if (warn.isNotEmpty) return (const Color(0xFFD97706), 'محتاج نظرة', warn);
    return (const Color(0xFF16A34A), 'تمام', []);
  }

  String _ago(int sec) {
    if (sec < 90) return '$sec ثانية';
    final m = sec ~/ 60;
    if (m < 90) return '$m دقيقة';
    final h = m ~/ 60;
    if (h < 48) return '$h ساعة';
    return '${h ~/ 24} يوم';
  }

  Widget _branchCard(Map<String, dynamic> b) {
    final (color, title, notes) = _health(b);
    final stt = b['status'] == null ? <String, dynamic>{} : Map<String, dynamic>.from(b['status'] as Map);
    final batt = stt['battery'];
    final temp = (stt['temp'] as num?)?.toDouble();
    final free = (stt['freeMb'] as num?)?.toInt();
    final actAt = DateTime.tryParse((stt['activityAt'] as String?) ?? '');
    final upd = DateTime.tryParse((stt['updated'] as String?) ?? '');
    Widget chip(String t) => Container(
          margin: const EdgeInsetsDirectional.only(end: 6, bottom: 6),
          padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
          decoration: BoxDecoration(color: Colors.white.withValues(alpha: 0.22), borderRadius: BorderRadius.circular(12)),
          child: Text(t, style: const TextStyle(fontSize: 15, color: Colors.white, fontWeight: FontWeight.w700)),
        );
    return Container(
      margin: const EdgeInsets.only(bottom: 12),
      decoration: BoxDecoration(color: color, borderRadius: BorderRadius.circular(18)),
      child: InkWell(
        borderRadius: BorderRadius.circular(18),
        onTap: () => Navigator.of(context).push(MaterialPageRoute(
              builder: (_) => BranchControlScreen(id: '${b['id']}', place: '${b['place']}'),
            )),
        onLongPress: () => _branchMenu(b),
        child: Padding(
          padding: const EdgeInsets.all(14),
          child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
            Row(children: [
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('${b['place']}',
                        style: const TextStyle(fontSize: 24, fontWeight: FontWeight.w900, color: Colors.white)),
                    if ('${b['model'] ?? ''}'.isNotEmpty)
                      Text('${b['model']}', style: TextStyle(fontSize: 12, color: Colors.white.withValues(alpha: 0.85))),
                  ],
                ),
              ),
              IconButton(
                onPressed: () => _renameBranch(b),
                tooltip: 'غيّر الاسم',
                icon: const Icon(Icons.edit, color: Colors.white, size: 22),
              ),
              Text(title, style: const TextStyle(fontSize: 16, fontWeight: FontWeight.w800, color: Colors.white)),
            ]),
            if (notes.isNotEmpty) ...[
              const SizedBox(height: 4),
              Text(notes.join(' • '), style: const TextStyle(fontSize: 15, color: Colors.white)),
            ],
            const SizedBox(height: 8),
            Wrap(children: [
              if (batt != null) chip('🔋 $batt%${stt['charging'] == true ? ' ⚡' : ''}'),
              if (temp != null) chip('🌡️ ${temp.toStringAsFixed(1)}°'),
              if (stt['recording'] != null) chip(stt['recording'] == true ? '🔴 بيسجل' : '⏸️ مش بيسجل'),
              if (free != null && free >= 0) chip('💾 ${(free / 1024).toStringAsFixed(1)} GB'),
              if ((stt['activity'] as String? ?? '').isNotEmpty)
                chip('👀 ${stt['activity']}${actAt != null ? ' (${_ago(DateTime.now().difference(actAt.toLocal()).inSeconds.abs())})' : ''}'),
            ]),
            if (upd != null)
              Text('آخر نبضة من ${_ago(DateTime.now().difference(upd.toLocal()).inSeconds.abs())} • ${b['model'] ?? ''}',
                  style: TextStyle(fontSize: 13, color: Colors.white.withValues(alpha: 0.9))),
          ]),
        ),
      ),
    );
  }

  Future<void> _renameBranch(Map<String, dynamic> b) async {
    final ctrl = TextEditingController(text: '${b['place'] ?? ''}');
    final newName = await showDialog<String>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: AlertDialog(
          title: Text('تغيير اسم «${b['place']}»'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if ('${b['model'] ?? ''}'.isNotEmpty)
                Padding(
                  padding: const EdgeInsets.only(bottom: 8),
                  child: Text('الجهاز: ${b['model']}', style: const TextStyle(fontSize: 13, color: Fg.soft)),
                ),
              TextField(
                controller: ctrl,
                autofocus: true,
                maxLength: 40,
                decoration: const InputDecoration(labelText: 'الاسم الجديد (مثلاً: كاميرا الباب / S10)', border: OutlineInputBorder()),
              ),
            ],
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إلغاء')),
            FilledButton(onPressed: () => Navigator.pop(ctx, ctrl.text.trim()), child: const Text('حفظ')),
          ],
        ),
      ),
    );
    if (newName == null || newName.isEmpty) return;
    await _run(() async {
      final r = await bridge.cloudRenameBranch('${b['id']}', newName);
      _snack(r['ok'] == true ? '✓ اتغيّر الاسم إلى $newName' : '${r['msg']}');
      await _loadBranches();
    });
  }

  Future<void> _branchMenu(Map<String, dynamic> b) async {
    final choice = await showModalBottomSheet<String>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: SafeArea(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              ListTile(
                leading: const Icon(Icons.edit),
                title: Text('تغيير اسم «${b['place']}»'),
                onTap: () => Navigator.pop(ctx, 'rename'),
              ),
              ListTile(
                leading: const Icon(Icons.delete_outline, color: Colors.red),
                title: const Text('شيل الفرع من الحساب', style: TextStyle(color: Colors.red)),
                onTap: () => Navigator.pop(ctx, 'remove'),
              ),
            ],
          ),
        ),
      ),
    );
    if (!mounted) return;
    if (choice == 'rename') {
      await _renameBranch(b);
      return;
    }
    if (choice != 'remove') return;
    final ok = await showDialog<bool>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: AlertDialog(
          title: Text('فرع «${b['place']}»'),
          content: const Text('تشيل الفرع ده من حسابك؟ الموبايل هيبطّل يبعت حالته لحد ما تربطه تاني.', style: TextStyle(fontSize: 16)),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx, false), child: const Text('لأ')),
            TextButton(onPressed: () => Navigator.pop(ctx, true), child: const Text('شيله', style: TextStyle(color: Colors.red))),
          ],
        ),
      ),
    );
    if (ok != true) return;
    await _run(() async {
      final r = await bridge.cloudRemoveBranch('${b['id']}');
      _snack(r['ok'] == true ? 'اتشال' : '${r['msg']}');
      await _loadBranches();
    });
  }

  Future<void> _addBranch() async {
    final place = TextEditingController();
    String mode = 'safe';
    final resDialog = await showDialog<(String, String)>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: StatefulBuilder(
          builder: (ctx, setD) => AlertDialog(
            title: const Text('فرع جديد'),
            content: Column(mainAxisSize: MainAxisSize.min, crossAxisAlignment: CrossAxisAlignment.start, children: [
              const Text('اسم المكان:', style: TextStyle(fontSize: 16)),
              const SizedBox(height: 8),
              Wrap(spacing: 8, children: [
                for (final p in ['المحل', 'المخزن', 'البيت'])
                  ChoiceChip(label: Text(p, style: const TextStyle(fontSize: 16)), selected: place.text == p, onSelected: (_) => setD(() => place.text = p)),
              ]),
              const SizedBox(height: 8),
              TextField(
                controller: place,
                onChanged: (_) => setD(() {}),
                style: const TextStyle(fontSize: 18),
                decoration: const InputDecoration(hintText: 'أو اكتب اسم تاني', border: OutlineInputBorder()),
              ),
              const SizedBox(height: 12),
              const Text('إعدادات تتبعت في الـ QR تلقائياً:', style: TextStyle(fontSize: 13, fontWeight: FontWeight.w700)),
              const SizedBox(height: 6),
              Wrap(spacing: 6, runSpacing: 6, children: [
                ChoiceChip(
                  label: const Text('🛡️ أقصى حماية (720p/15 + تبريد 42° + جدول)', style: TextStyle(fontSize: 12)),
                  selected: mode == 'safe',
                  onSelected: (_) => setD(() => mode = 'safe'),
                ),
                ChoiceChip(
                  label: const Text('📱 انسخ إعدادات الموبايل ده', style: TextStyle(fontSize: 12)),
                  selected: mode == 'copy',
                  onSelected: (_) => setD(() => mode = 'copy'),
                ),
              ]),
            ]),
            actions: [
              TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إلغاء')),
              FilledButton(
                onPressed: place.text.trim().isEmpty ? null : () => Navigator.pop(ctx, (place.text.trim(), mode)),
                child: const Text('اعمل QR'),
              ),
            ],
          ),
        ),
      ),
    );
    place.dispose();
    if (resDialog == null || resDialog.$1.isEmpty) return;
    final name = resDialog.$1;
    final cfgMode = resDialog.$2;
    Map<String, dynamic> r = {};
    Uint8List? png;
    await _run(() async {
      r = await bridge.cloudCreatePairing(name, mode: cfgMode);
      if (r['ok'] == true) png = await bridge.qrPng('${r['qr']}');
    });
    if (!mounted) return;
    if (r['ok'] != true) {
      if (r['login'] == true) await _load();
      _snack('${r['msg'] ?? 'معرفش يعمل كود'}');
      return;
    }
    await showDialog<void>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: AlertDialog(
          title: Text('اربط «$name»'),
          content: Column(mainAxisSize: MainAxisSize.min, children: [
            const Text('على موبايل الفرع: الفروع ← موبايل فرع ← امسح الكود', style: TextStyle(fontSize: 16)),
            const SizedBox(height: 12),
            if (png != null)
              Container(
                color: Colors.white,
                padding: const EdgeInsets.all(8),
                child: Image.memory(png!, width: 240, height: 240, filterQuality: FilterQuality.none),
              ),
            const SizedBox(height: 10),
            const Text('أو اكتب الكود ده:', style: TextStyle(fontSize: 15)),
            SelectableText('${r['code']}',
                style: const TextStyle(fontSize: 32, fontWeight: FontWeight.w900, letterSpacing: 4), textDirection: TextDirection.ltr),
            const Text('الكود شغال 10 دقايق ولمرة واحدة', style: TextStyle(fontSize: 14)),
          ]),
          actions: [
            TextButton(
              onPressed: () => Clipboard.setData(ClipboardData(text: '${r['code']}')),
              child: const Text('انسخ الكود'),
            ),
            FilledButton(onPressed: () => Navigator.pop(ctx), child: const Text('خلاص')),
          ],
        ),
      ),
    );
    _loadBranches();
  }

  Future<void> _setLockPassword() async {
    final p1 = TextEditingController();
    final res = await showDialog<String>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: AlertDialog(
          title: const Text('باسورد قفل الفروع'),
          content: Column(mainAxisSize: MainAxisSize.min, children: [
            const Text('بيه بس تفتح موبايل الفرع المقفول، أو توقف التسجيل، أو تغيّر إعداداته.', style: TextStyle(fontSize: 16)),
            const SizedBox(height: 10),
            TextField(
              controller: p1,
              obscureText: true,
              textDirection: TextDirection.ltr,
              style: const TextStyle(fontSize: 20),
              decoration: const InputDecoration(labelText: '4 حروف أو أرقام أو أكتر', border: OutlineInputBorder()),
            ),
          ]),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إلغاء')),
            FilledButton(onPressed: () => Navigator.pop(ctx, p1.text), child: const Text('احفظ')),
          ],
        ),
      ),
    );
    p1.dispose();
    if (res == null) return;
    if (res.length < 4) {
      _snack('الباسورد قصير');
      return;
    }
    await _run(() async {
      final r = await bridge.cloudSetLockPassword(res);
      _snack(r['ok'] == true ? 'اتحفظ. استخدمه عشان تقفل الفروع' : '${r['msg']}');
    });
  }

  Widget _ownerHome() {
    final s = FgStyle.current;
    final red = branches.where((b) => _health(b).$1 == const Color(0xFFDC2626)).length;
    return RefreshIndicator(
      onRefresh: _loadBranches,
      child: ListView(padding: const EdgeInsets.fromLTRB(14, 14, 14, 90), children: [
        Row(children: [
          Expanded(
            child: Text(
              branches.isEmpty ? 'مفيش فروع لسه' : '${branches.length} فرع${red > 0 ? ' • $red ساكت' : ''}',
              style: const TextStyle(fontSize: 20, fontWeight: FontWeight.w900),
            ),
          ),
          if (busy) const SizedBox(width: 22, height: 22, child: CircularProgressIndicator(strokeWidth: 2)),
        ]),
        if (listError != null)
          Padding(
            padding: const EdgeInsets.only(top: 8),
            child: Text('⚠️ $listError', style: const TextStyle(fontSize: 16, color: Colors.red)),
          ),
        if (listAt != null)
          Text('اتحدّث الساعة ${TimeOfDay.fromDateTime(listAt!).format(context)} • بيتحدّث كل 20 ثانية',
              style: const TextStyle(fontSize: 13)),
        const SizedBox(height: 12),
        if (branches.isEmpty)
          Text('اضغط «ضيف فرع» تحت، واعرض الـ QR لموبايل الفرع.', style: TextStyle(fontSize: 17, color: s.primary)),
        for (final b in branches) _branchCard(b),
        if (branches.isNotEmpty)
          const Text('دوس على الكارت = تتحكم في الفرع • دوسة طويلة = تشيله', style: TextStyle(fontSize: 13)),
        const SizedBox(height: 16),
        OutlinedButton.icon(
          onPressed: busy ? null : _setLockPassword,
          icon: const Icon(Icons.lock),
          label: const Text('باسورد قفل الفروع', style: TextStyle(fontSize: 16)),
        ),
        const SizedBox(height: 8),
        TextButton(
          onPressed: busy
              ? null
              : () => _run(() async {
                    await bridge.cloudOwnerSignOut();
                    await _load();
                  }),
          child: Text('خروج من حساب ${st['email'] ?? ''}', style: const TextStyle(fontSize: 14)),
        ),
      ]),
    );
  }

  // ───────────── branch ─────────────

  Widget _nodePair() {
    return ListView(padding: const EdgeInsets.all(16), children: [
      const Text('📷 اربط الموبايل ده كفرع', style: TextStyle(fontSize: 22, fontWeight: FontWeight.w900)),
      const SizedBox(height: 6),
      const Text('على موبايل المالك: الفروع ← ضيف فرع. بعدين امسح الـ QR من هنا.', style: TextStyle(fontSize: 16)),
      const SizedBox(height: 16),
      FilledButton.icon(
        onPressed: busy ? null : _scan,
        icon: const Icon(Icons.qr_code_scanner, size: 28),
        label: const Padding(padding: EdgeInsets.all(12), child: Text('امسح الـ QR', style: TextStyle(fontSize: 20))),
      ),
      const SizedBox(height: 20),
      const Text('أو اكتب الكود:', style: TextStyle(fontSize: 16)),
      const SizedBox(height: 6),
      Row(children: [
        Expanded(
          child: TextField(
            controller: code,
            textDirection: TextDirection.ltr,
            textCapitalization: TextCapitalization.characters,
            style: const TextStyle(fontSize: 22, letterSpacing: 3),
            decoration: const InputDecoration(border: OutlineInputBorder(), hintText: 'ABCD1234'),
          ),
        ),
        const SizedBox(width: 8),
        FilledButton(
          onPressed: busy
              ? null
              : () => _run(() async {
                    final r = await bridge.cloudPair(code.text);
                    _afterPair(r);
                  }),
          child: const Padding(padding: EdgeInsets.all(12), child: Text('اربط', style: TextStyle(fontSize: 18))),
        ),
      ]),
      const SizedBox(height: 24),
      TextButton(onPressed: busy ? null : _changeRole, child: const Text('ده مش موبايل فرع؟ غيّر', style: TextStyle(fontSize: 15))),
    ]);
  }

  Future<void> _scan() => _run(() async {
        final r = await bridge.scanQr();
        if (r['branch'] == true) {
          _afterPair(r);
        } else if (r['ok'] == true || r.isNotEmpty && r['msg'] != null) {
          _snack('ده مش كود فرع من موبايل المالك');
        }
      });

  Future<void> _afterPair(Map<String, dynamic> r) async {
    if (r['ok'] == true) {
      code.clear();
      await Navigator.of(context).push<bool>(
        MaterialPageRoute(
          builder: (_) => BranchAutoSetupScreen(
            place: '${r['place'] ?? ''}',
            summary: '${r['summary'] ?? ''}',
          ),
        ),
      );
      _load();
    } else {
      _snack('${r['msg'] ?? 'ما اتربطش'}');
    }
  }

  Widget _nodeHome() {
    final s = FgStyle.current;
    final beatMs = (st['lastBeatMs'] as num?)?.toInt() ?? 0;
    final beatOk = st['lastBeatOk'] == true;
    final locked = st['locked'] == true;
    final ago = beatMs == 0 ? null : DateTime.now().difference(DateTime.fromMillisecondsSinceEpoch(beatMs)).inSeconds;
    return ListView(padding: const EdgeInsets.all(16), children: [
      Text('📷 فرع «${st['place'] ?? ''}»', style: TextStyle(fontSize: 24, fontWeight: FontWeight.w900, color: s.primary)),
      const SizedBox(height: 10),
      Card(
        child: Padding(
          padding: const EdgeInsets.all(14),
          child: Text(
            ago == null
                ? '⏳ لسه ما بعتش نبضة. شغّل المراقبة وهيبعت كل دقيقة.'
                : beatOk
                    ? '🟢 آخر نبضة وصلت من ${_ago(ago)}'
                    : '🔴 آخر نبضة ما وصلتش (${st['lastBeatMsg'] ?? ''}) من ${_ago(ago)}',
            style: const TextStyle(fontSize: 18),
          ),
        ),
      ),
      const SizedBox(height: 16),
      FilledButton.icon(
        onPressed: busy ? null : () => _lockFlow(!locked),
        icon: Icon(locked ? Icons.lock_open : Icons.lock, size: 26),
        label: Padding(
          padding: const EdgeInsets.all(12),
          child: Text(locked ? 'إلغاء القفل خالص' : 'اقفل الجهاز', style: const TextStyle(fontSize: 20)),
        ),
      ),
      const SizedBox(height: 8),
      const Text(
        'القفل: شاشة سودا فيها الساعة، ومحدش يقدر يوقف التسجيل أو يغيّر الإعدادات غير بباسورد المالك. '
        'المالك بيحط الباسورد من موبايله (الفروع ← باسورد قفل الفروع).',
        style: TextStyle(fontSize: 15),
      ),
      const SizedBox(height: 24),
      if (!locked)
        TextButton(
          onPressed: busy
              ? null
              : () => _run(() async {
                    await bridge.cloudUnpair();
                    await _load();
                  }),
          child: const Text('افصل الموبايل ده عن حساب المالك', style: TextStyle(fontSize: 15, color: Colors.red)),
        ),
    ]);
  }

  Future<void> _lockFlow(bool on) async {
    final p = TextEditingController();
    final res = await showDialog<String>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: AlertDialog(
          title: Text(on ? 'اقفل الجهاز' : 'إلغاء القفل'),
          content: TextField(
            controller: p,
            obscureText: true,
            autofocus: true,
            textDirection: TextDirection.ltr,
            style: const TextStyle(fontSize: 22),
            decoration: const InputDecoration(labelText: 'باسورد المالك', border: OutlineInputBorder()),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إلغاء')),
            FilledButton(onPressed: () => Navigator.pop(ctx, p.text), child: const Text('تمام')),
          ],
        ),
      ),
    );
    p.dispose();
    if (res == null || res.isEmpty) return;
    await _run(() async {
      final r = await bridge.cloudSetLocked(on, res);
      if (r['ok'] != true) {
        _snack('${r['msg']}');
        return;
      }
      await BranchLock.refresh();
      if (on) {
        BranchLock.relockNow();
        await bridge.lockTask(true);
      } else {
        await bridge.lockTask(false);
      }
      await _load();
    });
  }

  @override
  Widget build(BuildContext context) {
    Widget body;
    if (loading) {
      body = const Center(child: CircularProgressIndicator());
    } else if (role == 'owner') {
      body = st['signedIn'] == true ? _ownerHome() : _ownerLogin();
    } else if (role == 'node') {
      body = st['paired'] == true ? _nodeHome() : _nodePair();
    } else {
      body = _chooseRole();
    }
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(title: const Text('🏢 الفروع', style: TextStyle(fontWeight: FontWeight.w900))),
        body: body,
        floatingActionButton: role == 'owner' && st['signedIn'] == true
            ? FloatingActionButton.extended(
                onPressed: busy ? null : _addBranch,
                icon: const Icon(Icons.add),
                label: const Text('ضيف فرع', style: TextStyle(fontSize: 18)),
              )
            : null,
      ),
    );
  }
}

/// The branch lock state shared by the gate and the branches screen.
class BranchLock {
  static final locked = ValueNotifier<bool>(false);
  static final place = ValueNotifier<String>('');
  static DateTime _openUntil = DateTime.fromMillisecondsSinceEpoch(0);
  static final openNow = ValueNotifier<bool>(false);
  static Timer? _relock;

  static Future<void> refresh() async {
    try {
      final s = await HubBridge.instance.cloudState();
      locked.value = s['locked'] == true;
      place.value = (s['place'] as String?) ?? '';
    } catch (_) {}
    _sync();
  }

  /// Opened with the owner's password: the app is usable for 10 minutes, then locks again.
  static void openFor(Duration d) {
    _openUntil = DateTime.now().add(d);
    _relock?.cancel();
    _relock = Timer(d, _sync);
    _sync();
  }

  static void relockNow() {
    _openUntil = DateTime.fromMillisecondsSinceEpoch(0);
    _relock?.cancel();
    _sync();
  }

  static void _sync() {
    openNow.value = DateTime.now().isBefore(_openUntil);
  }
}

/// Wraps the whole app: on a locked branch, a black clock screen covers everything
/// (settings, the camera tab's stop button, every dialog) until the owner's password is given.
class BranchLockGate extends StatefulWidget {
  final Widget child;
  const BranchLockGate({super.key, required this.child});

  @override
  State<BranchLockGate> createState() => _BranchLockGateState();
}

class _BranchLockGateState extends State<BranchLockGate> with WidgetsBindingObserver {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    BranchLock.refresh();
    BranchLock.locked.addListener(_changed);
    BranchLock.openNow.addListener(_changed);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    BranchLock.locked.removeListener(_changed);
    BranchLock.openNow.removeListener(_changed);
    super.dispose();
  }

  void _changed() {
    if (mounted) setState(() {});
  }

  bool get _showLock => BranchLock.locked.value && !BranchLock.openNow.value;

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) BranchLock.refresh();
  }

  /// Back does nothing while the lock screen is up.
  @override
  Future<bool> didPopRoute() async => _showLock;

  @override
  Widget build(BuildContext context) {
    return Stack(children: [
      widget.child,
      if (_showLock) const Positioned.fill(child: _LockLayer()),
    ]);
  }
}

class _LockLayer extends StatefulWidget {
  const _LockLayer();

  @override
  State<_LockLayer> createState() => _LockLayerState();
}

class _LockLayerState extends State<_LockLayer> {
  // Its own Overlay: the text field needs one, and the app's Navigator is underneath.
  late final OverlayEntry _entry = OverlayEntry(builder: (_) => const _LockScreen());

  @override
  Widget build(BuildContext context) => Overlay(initialEntries: [_entry]);
}

class _LockScreen extends StatefulWidget {
  const _LockScreen();

  @override
  State<_LockScreen> createState() => _LockScreenState();
}

class _LockScreenState extends State<_LockScreen> {
  Timer? _tick;
  DateTime _now = DateTime.now();
  bool _asking = false;
  bool _busy = false;
  String? _msg;
  final _pass = TextEditingController();

  @override
  void initState() {
    super.initState();
    _tick = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted) setState(() => _now = DateTime.now());
    });
  }

  @override
  void dispose() {
    _tick?.cancel();
    _pass.dispose();
    super.dispose();
  }

  Future<void> _open() async {
    if (_busy) return;
    setState(() {
      _busy = true;
      _msg = null;
    });
    final r = await HubBridge.instance.cloudCheckPassword(_pass.text);
    if (!mounted) return;
    setState(() => _busy = false);
    if (r['ok'] == true) {
      _pass.clear();
      _asking = false;
      BranchLock.openFor(const Duration(minutes: 10));
    } else {
      setState(() => _msg = '${r['msg'] ?? 'الباسورد غلط'}');
    }
  }

  String _two(int v) => v.toString().padLeft(2, '0');

  @override
  Widget build(BuildContext context) {
    const days = ['الاتنين', 'التلات', 'الأربع', 'الخميس', 'الجمعة', 'السبت', 'الحد'];
    final h12 = _now.hour % 12 == 0 ? 12 : _now.hour % 12;
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Material(
        color: Colors.black,
        child: GestureDetector(
          behavior: HitTestBehavior.opaque,
          onTap: () => setState(() => _asking = true),
          child: SafeArea(
            child: Center(
              child: SingleChildScrollView(
                padding: const EdgeInsets.all(24),
                child: Column(mainAxisSize: MainAxisSize.min, children: [
                  Text('$h12:${_two(_now.minute)}',
                      textDirection: TextDirection.ltr,
                      style: const TextStyle(fontSize: 96, fontWeight: FontWeight.w200, color: Color(0xFF9CA3AF))),
                  Text('${days[_now.weekday - 1]} ${_now.day}/${_now.month} • ${_now.hour < 12 ? 'الصبح' : _now.hour < 17 ? 'الضهر' : 'بالليل'}',
                      style: const TextStyle(fontSize: 20, color: Color(0xFF6B7280))),
                  const SizedBox(height: 28),
                  ValueListenableBuilder<String>(
                    valueListenable: BranchLock.place,
                    builder: (_, p, _) => Text('🔒 ${p.isEmpty ? 'الجهاز' : p} مقفول • المراقبة شغالة',
                        style: const TextStyle(fontSize: 17, color: Color(0xFF4B5563))),
                  ),
                  const SizedBox(height: 24),
                  if (!_asking)
                    const Text('المس الشاشة لو انت المالك', style: TextStyle(fontSize: 14, color: Color(0xFF374151)))
                  else
                    ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 360),
                      child: Column(children: [
                        TextField(
                          controller: _pass,
                          obscureText: true,
                          autofocus: true,
                          textDirection: TextDirection.ltr,
                          style: const TextStyle(fontSize: 22, color: Colors.white),
                          onSubmitted: (_) => _open(),
                          decoration: const InputDecoration(
                            labelText: 'باسورد المالك',
                            labelStyle: TextStyle(color: Color(0xFF9CA3AF)),
                            enabledBorder: OutlineInputBorder(borderSide: BorderSide(color: Color(0xFF4B5563))),
                            focusedBorder: OutlineInputBorder(borderSide: BorderSide(color: Colors.white)),
                          ),
                        ),
                        const SizedBox(height: 12),
                        Row(children: [
                          Expanded(
                            child: FilledButton(
                              onPressed: _busy ? null : _open,
                              child: Padding(
                                padding: const EdgeInsets.all(10),
                                child: Text(_busy ? '...' : 'افتح 10 دقايق', style: const TextStyle(fontSize: 18)),
                              ),
                            ),
                          ),
                          const SizedBox(width: 8),
                          TextButton(
                            onPressed: () => setState(() {
                              _asking = false;
                              _msg = null;
                              _pass.clear();
                            }),
                            child: const Text('رجوع', style: TextStyle(fontSize: 16)),
                          ),
                        ]),
                        if (_msg != null)
                          Padding(
                            padding: const EdgeInsets.only(top: 10),
                            child: Text(_msg!, style: const TextStyle(fontSize: 16, color: Color(0xFFF87171))),
                          ),
                      ]),
                    ),
                ]),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
