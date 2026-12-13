import 'package:flutter/material.dart';
import '../services/hub_bridge.dart';
import '../theme.dart';
import 'branch_auto_setup_screen.dart';

/// First-run wizard: what the app does, the permissions it needs, Gemini (optional),
/// and start watching. Shown once; "تخطّي" works at any step.
class OnboardingScreen extends StatefulWidget {
  final VoidCallback onDone;
  const OnboardingScreen({super.key, required this.onDone});

  @override
  State<OnboardingScreen> createState() => _OnboardingScreenState();
}

class _OnboardingScreenState extends State<OnboardingScreen> with WidgetsBindingObserver {
  final _bridge = HubBridge.instance;
  final _pages = PageController();
  final _keyCtl = TextEditingController();
  int _page = 0;
  Map<String, bool> _perm = {};
  bool _basicOk = false;
  bool _savingKey = false;
  String? _keyMsg;
  bool _keyOk = false;
  bool _pairingBranch = false;

  static const _count = 4;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _refresh();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _pages.dispose();
    _keyCtl.dispose();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // Back from a system settings screen: show the new state.
    if (state == AppLifecycleState.resumed) _refresh();
  }

  Future<void> _refresh() async {
    try {
      final p = await _bridge.getAutomationPermissions();
      final ok = await _bridge.checkPermissions();
      if (mounted) {
        setState(() {
          _perm = p;
          _basicOk = ok;
        });
      }
    } catch (_) {}
  }

  void _go(int i) {
    _pages.animateToPage(i, duration: const Duration(milliseconds: 280), curve: Curves.easeOut);
  }

  Future<void> _saveKey() async {
    final k = _keyCtl.text.trim();
    if (k.isEmpty) return;
    setState(() {
      _savingKey = true;
      _keyMsg = 'بيجرّب المفتاح...';
    });
    final res = await _bridge.geminiSaveKey(k);
    if (!mounted) return;
    setState(() {
      _savingKey = false;
      _keyOk = res['ok'] == true;
      _keyMsg = (res['msg'] as String?) ?? (_keyOk ? '✓ المفتاح شغّال واتحفظ' : 'المفتاح ما اشتغلش');
    });
  }

  Future<void> _finish({bool start = false}) async {
    if (!_basicOk) await _bridge.requestPermissions();
    if (start) {
      try {
        await _bridge.startCctvService();
      } catch (_) {}
    }
    widget.onDone();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      body: SafeArea(
        child: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 10, 8, 0),
              child: Row(
                children: [
                  for (var i = 0; i < _count; i++)
                    AnimatedContainer(
                      duration: const Duration(milliseconds: 200),
                      margin: const EdgeInsetsDirectional.only(end: 6),
                      width: i == _page ? 26 : 9,
                      height: 9,
                      decoration: BoxDecoration(
                        color: i <= _page ? Fg.accent : Fg.line,
                        borderRadius: BorderRadius.circular(9),
                      ),
                    ),
                  const Spacer(),
                  TextButton(onPressed: () => _finish(), child: const Text('تخطّي', style: TextStyle(fontSize: 16))),
                ],
              ),
            ),
            Expanded(
              child: PageView(
                controller: _pages,
                onPageChanged: (i) => setState(() => _page = i),
                children: [_welcome(), _permissions(), _gemini(), _ready()],
              ),
            ),
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 6, 16, 14),
              child: Row(
                children: [
                  if (_page > 0)
                    OutlinedButton(
                      style: OutlinedButton.styleFrom(minimumSize: const Size(96, 52)),
                      onPressed: () => _go(_page - 1),
                      child: const Text('رجوع', style: TextStyle(fontSize: 16)),
                    ),
                  const Spacer(),
                  if (_page < _count - 1)
                    FilledButton(
                      style: FilledButton.styleFrom(minimumSize: const Size(140, 52)),
                      onPressed: () => _go(_page + 1),
                      child: const Text('اللي بعده', style: TextStyle(fontSize: 17)),
                    ),
                ],
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _pageBody(IconData icon, String title, List<Widget> children) {
    return ListView(
      padding: const EdgeInsets.fromLTRB(20, 18, 20, 10),
      children: [
        Center(
          child: Container(
            width: 84,
            height: 84,
            decoration: const BoxDecoration(color: Fg.accentSoft, shape: BoxShape.circle),
            child: Icon(icon, size: 42, color: Fg.accent),
          ),
        ),
        const SizedBox(height: 16),
        Text(
          title,
          textAlign: TextAlign.center,
          style: const TextStyle(fontSize: 24, fontWeight: FontWeight.w800, color: Fg.text, height: 1.3),
        ),
        const SizedBox(height: 14),
        ...children,
      ],
    );
  }

  Widget _line(String emoji, String text) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 6),
    child: Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(emoji, style: const TextStyle(fontSize: 22)),
        const SizedBox(width: 10),
        Expanded(
          child: Text(text, style: const TextStyle(fontSize: 17, color: Fg.text, height: 1.5)),
        ),
      ],
    ),
  );

  Future<void> _scanBranchQrFromStart() async {
    if (_pairingBranch) return;
    setState(() => _pairingBranch = true);
    try {
      // Request camera permission if not granted yet so QR scanner opens cleanly.
      var ok = await _bridge.checkPermissions();
      if (!ok) ok = await _bridge.requestPermissions();
      final r = await _bridge.scanQr();
      if (!mounted) return;
      if (r['ok'] == true && r['branch'] == true) {
        final started = await Navigator.of(context).push<bool>(
          MaterialPageRoute(
            builder: (_) => BranchAutoSetupScreen(
              place: '${r['place'] ?? ''}',
              summary: '${r['summary'] ?? ''}',
            ),
          ),
        );
        if (started == true && mounted) {
          widget.onDone();
        }
      } else if (r['ok'] == true) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('ده مش كود فرع من حساب المالك (الفروع ← ضيف فرع)')),
        );
      } else if (r['msg'] != null) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('${r['msg']}')));
      }
    } finally {
      if (mounted) setState(() => _pairingBranch = false);
    }
  }

  Future<void> _enterBranchCodeFromStart() async {
    final ctl = TextEditingController();
    final entered = await showDialog<String>(
      context: context,
      builder: (ctx) => Directionality(
        textDirection: TextDirection.rtl,
        child: AlertDialog(
          title: const Text('اربط فرع بالكود'),
          content: TextField(
            controller: ctl,
            textDirection: TextDirection.ltr,
            textCapitalization: TextCapitalization.characters,
            decoration: const InputDecoration(hintText: 'ABCD1234', border: OutlineInputBorder()),
          ),
          actions: [
            TextButton(onPressed: () => Navigator.pop(ctx), child: const Text('إلغاء')),
            FilledButton(onPressed: () => Navigator.pop(ctx, ctl.text.trim()), child: const Text('اربط')),
          ],
        ),
      ),
    );
    ctl.dispose();
    if (entered == null || entered.isEmpty) return;
    setState(() => _pairingBranch = true);
    try {
      final r = await _bridge.cloudPair(entered);
      if (!mounted) return;
      if (r['ok'] == true) {
        final started = await Navigator.of(context).push<bool>(
          MaterialPageRoute(
            builder: (_) => BranchAutoSetupScreen(
              place: '${r['place'] ?? ''}',
              summary: '${r['summary'] ?? ''}',
            ),
          ),
        );
        if (started == true && mounted) widget.onDone();
      } else {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('${r['msg'] ?? 'ما اتربطش'}')));
      }
    } finally {
      if (mounted) setState(() => _pairingBranch = false);
    }
  }

  Widget _welcome() => _pageBody(Icons.shield_outlined, 'أهلاً بيك في FlipGuard', [
    const Text(
      'الموبايل ده هيبقى كاميرا مراقبة للمحل أو البيت.',
      textAlign: TextAlign.center,
      style: TextStyle(fontSize: 17, color: Fg.soft, height: 1.5),
    ),
    const SizedBox(height: 14),
    Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: Fg.accentSoft.withValues(alpha: 0.65),
        borderRadius: BorderRadius.circular(18),
        border: Border.all(color: Fg.accent.withValues(alpha: 0.45)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          const Text(
            '⚡ تظبيط فوري بـ QR الفرع',
            style: TextStyle(fontSize: 17, fontWeight: FontWeight.w900, color: Fg.accent),
          ),
          const SizedBox(height: 4),
          const Text(
            'امسح كود الفرع من موبايل المالك: هينقل إعدادات البطارية والحرارة والجودة والجدول ويفتح المراقبة أوتوماتيك!',
            style: TextStyle(fontSize: 13, height: 1.45),
          ),
          const SizedBox(height: 10),
          FilledButton.icon(
            onPressed: _pairingBranch ? null : _scanBranchQrFromStart,
            style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(50)),
            icon: _pairingBranch
                ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2, color: Colors.white))
                : const Icon(Icons.qr_code_scanner, size: 24),
            label: const Text('امسح QR المالك واتظبّط أوتوماتيك', style: TextStyle(fontSize: 15, fontWeight: FontWeight.w800)),
          ),
          TextButton(
            onPressed: _pairingBranch ? null : _enterBranchCodeFromStart,
            child: const Text('أو اكتب كود الفرع (8 حروف)', style: TextStyle(fontSize: 13)),
          ),
        ],
      ),
    ),
    const SizedBox(height: 12),
    _line('🎥', 'بيسجّل على طول، وعلى كل فيديو التاريخ والساعة.'),
    _line('🚶', 'لما يدخل بني آدم يبعتلك صورة على تليجرام.'),
    _line('📺', 'تتفرج لايف وتتكلم في المكان من أي حتة.'),
    _line('🌡️', 'لو سخن بيقلل الجودة لوحده بدل ما يقف.'),
  ]);

  Widget _permRow(String title, String sub, bool ok, VoidCallback onFix) {
    return Card(
      margin: const EdgeInsets.only(bottom: 10),
      child: ListTile(
        contentPadding: const EdgeInsets.symmetric(horizontal: 14, vertical: 4),
        leading: Icon(ok ? Icons.check_circle : Icons.error_outline, color: ok ? Fg.ok : Fg.warn, size: 30),
        title: Text(title, style: const TextStyle(fontSize: 17, fontWeight: FontWeight.w700)),
        subtitle: Text(sub, style: const TextStyle(fontSize: 14, color: Fg.soft)),
        trailing: ok
            ? null
            : FilledButton.tonal(onPressed: onFix, child: const Text('اسمح', style: TextStyle(fontSize: 15))),
      ),
    );
  }

  Widget _permissions() {
    final battery = _perm['batteryIgnored'] == true;
    final alarm = _perm['exactAlarm'] != false;
    return _pageBody(Icons.verified_user_outlined, 'الأذونات اللي محتاجها', [
      const Text(
        'من غيرها التسجيل ممكن يقف لوحده.',
        textAlign: TextAlign.center,
        style: TextStyle(fontSize: 16, color: Fg.soft),
      ),
      const SizedBox(height: 14),
      _permRow('الكاميرا والمايك والإشعارات', 'عشان يسجّل ويبعتلك', _basicOk, () async {
        await _bridge.requestPermissions();
        _refresh();
      }),
      _permRow('يشتغل في الخلفية', 'أندرويد ما يقفلوش عشان يوفّر بطارية', battery, () => _bridge.requestIgnoreBattery()),
      _permRow('المواعيد بالظبط', 'عشان المراقبة اللي بالمعاد تبدأ في وقتها', alarm, () => _bridge.openExactAlarmSettings()),
    ]);
  }

  Widget _gemini() => _pageBody(Icons.auto_awesome_outlined, 'وصف الإنذار بالكلام (اختياري)', [
    const Text(
      'Gemini يكتبلك تحت صورة الإنذار مثلاً: "راجل لابس جاكت أسود واقف قدام الكاشير". المفتاح مجاني.',
      textAlign: TextAlign.center,
      style: TextStyle(fontSize: 16, color: Fg.soft, height: 1.5),
    ),
    const SizedBox(height: 12),
    OutlinedButton.icon(
      onPressed: () => _bridge.openUrl('https://aistudio.google.com/apikey'),
      icon: const Icon(Icons.open_in_new),
      label: const Text('هات مفتاح من Google', style: TextStyle(fontSize: 16)),
    ),
    const SizedBox(height: 12),
    TextField(
      controller: _keyCtl,
      textDirection: TextDirection.ltr,
      style: const TextStyle(fontSize: 15),
      decoration: const InputDecoration(labelText: 'الصق المفتاح هنا'),
    ),
    const SizedBox(height: 10),
    FilledButton(
      style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(50)),
      onPressed: _savingKey ? null : _saveKey,
      child: Text(_savingKey ? 'بيجرّب...' : 'جرّب واحفظ', style: const TextStyle(fontSize: 16)),
    ),
    if (_keyMsg != null) ...[
      const SizedBox(height: 8),
      Text(
        _keyMsg!,
        textAlign: TextAlign.center,
        style: TextStyle(fontSize: 15, color: _keyOk ? Fg.ok : Fg.warn),
      ),
    ],
    const SizedBox(height: 8),
    const Text(
      'ممكن تسيبها دلوقتي وتحطه بعدين من الإعدادات.',
      textAlign: TextAlign.center,
      style: TextStyle(fontSize: 14, color: Fg.faint),
    ),
  ]);

  Widget _ready() => _pageBody(Icons.check_rounded, 'كده جاهز', [
    _line('📱', 'حط الموبايل في مكان عالي وشايف الباب، وخليه على الشاحن.'),
    _line('🤖', 'عشان الإنذارات توصلك: ⚙️ الإعدادات ← تليجرام.'),
    _line('✋', 'تقدر ترسم بصباعك المكان اللي يهمك من الإعدادات ← الذكاء.'),
    const SizedBox(height: 16),
    FilledButton.icon(
      style: FilledButton.styleFrom(minimumSize: const Size.fromHeight(56)),
      onPressed: () => _finish(start: true),
      icon: const Icon(Icons.play_arrow_rounded, size: 28),
      label: const Text('شغّل المراقبة دلوقتي', style: TextStyle(fontSize: 18)),
    ),
    const SizedBox(height: 10),
    TextButton(
      onPressed: () => _finish(),
      child: const Text('بعدين، ودّيني للتطبيق', style: TextStyle(fontSize: 16)),
    ),
  ]);
}
