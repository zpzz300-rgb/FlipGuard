import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../theme.dart';
import '../services/hub_bridge.dart';
import 'faces_screen.dart';
import 'my_cloud_browser_screen.dart';
import 'protection_screen.dart';
import 'zones_screen.dart';

/// Where a setting is stored.
enum SStore { cctv, drive, mycloud, update }

enum SKind { group, toggle, choice, text, action, info, custom }

/// One node of the settings tree: a group (opens a page) or a leaf (a control).
class SNode {
  final String title;
  final String? sub;
  final IconData? icon;
  final SKind kind;
  final List<SNode> children;
  final String? key;
  final dynamic def;
  final List<(dynamic, String)> options;
  final SStore store;
  final Future<void> Function(BuildContext, SettingsModel)? onTap;
  final Widget Function(BuildContext, SettingsModel)? builder;
  final bool Function(SettingsModel)? visible;

  const SNode._(
    this.title,
    this.kind, {
    this.sub,
    this.icon,
    this.children = const [],
    this.key,
    this.def,
    this.options = const [],
    this.store = SStore.cctv,
    this.onTap,
    this.builder,
    this.visible,
  });

  factory SNode.group(String title, IconData icon, List<SNode> children, {String? sub}) =>
      SNode._(title, SKind.group, icon: icon, children: children, sub: sub);
  factory SNode.toggle(
    String title,
    String key,
    bool def, {
    String? sub,
    SStore store = SStore.cctv,
    bool Function(SettingsModel)? visible,
  }) => SNode._(title, SKind.toggle, key: key, def: def, sub: sub, store: store, visible: visible);
  factory SNode.choice(
    String title,
    String key,
    dynamic def,
    List<(dynamic, String)> options, {
    String? sub,
    SStore store = SStore.cctv,
    bool Function(SettingsModel)? visible,
  }) => SNode._(title, SKind.choice, key: key, def: def, options: options, sub: sub, store: store, visible: visible);
  factory SNode.text(String title, String key, {String? sub, SStore store = SStore.cctv, dynamic def = ''}) =>
      SNode._(title, SKind.text, key: key, def: def, sub: sub, store: store);
  factory SNode.action(
    String title,
    IconData icon,
    Future<void> Function(BuildContext, SettingsModel) onTap, {
    String? sub,
    bool Function(SettingsModel)? visible,
  }) => SNode._(title, SKind.action, icon: icon, onTap: onTap, sub: sub, visible: visible);
  factory SNode.info(String title, {String? sub}) => SNode._(title, SKind.info, sub: sub);
  factory SNode.custom(String title, Widget Function(BuildContext, SettingsModel) builder) =>
      SNode._(title, SKind.custom, builder: builder);
}

/// Holds every value shown in the tree and saves changes right away.
class SettingsModel extends ChangeNotifier {
  final bridge = HubBridge.instance;
  Map<String, dynamic> cctv = {};
  Map<String, dynamic> drive = {};
  Map<String, dynamic> mycloud = {};
  Map<String, dynamic> update = {};
  bool serverRunning = false;
  String? serverUrl;
  bool loaded = false;

  Future<void> load() async {
    final st = await bridge.getCctvState();
    cctv = Map<String, dynamic>.from((st['config'] as Map?) ?? {});
    serverRunning = st['serverRunning'] == true;
    serverUrl = st['serverUrl'] as String?;
    try {
      drive = await bridge.driveStatus();
    } catch (_) {}
    try {
      mycloud = await bridge.myCloudStatus();
    } catch (_) {}
    try {
      update = await bridge.getUpdateState();
    } catch (_) {}
    loaded = true;
    notifyListeners();
  }

  dynamic get(SNode n) {
    final src = switch (n.store) {
      SStore.cctv => cctv,
      SStore.drive => drive,
      SStore.mycloud => mycloud,
      SStore.update => update,
    };
    return src[n.key] ?? n.def;
  }

  Future<void> set(SNode n, dynamic v) => setKey(n.store, n.key!, v);

  Future<void> setKey(SStore store, String key, dynamic v) async {
    switch (store) {
      case SStore.cctv:
        cctv[key] = v;
        notifyListeners();
        await bridge.saveCctvConfig({key: v});
      case SStore.drive:
        drive[key] = v;
        notifyListeners();
        drive = await bridge.driveSaveSettings({key: v});
        notifyListeners();
      case SStore.mycloud:
        mycloud[key] = v;
        notifyListeners();
        mycloud = await bridge.myCloudSaveSettings({key: v});
        notifyListeners();
      case SStore.update:
        update[key] = v;
        notifyListeners();
        if (key == 'autoUpdate') await bridge.setAutoUpdate(v == true);
    }
  }

  void changed() => notifyListeners();

  bool get telegramReady =>
      ((cctv['tgToken'] as String?) ?? '').trim().isNotEmpty && ((cctv['tgChatId'] as String?) ?? '').trim().isNotEmpty;
}

void _snack(BuildContext context, String text) {
  ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(text, style: const TextStyle(fontSize: 12))));
}

List<SNode> buildSettingsTree() => [
  SNode.group('المراقبة والتسجيل', Icons.videocam, sub: 'الكاميرا، الجودة، الحركة، المساحة', [
    SNode.choice('بيسجل إيه', 'captureMode', 'av', [
      ('av', '🎬 صوت وصورة'),
      ('audio', '🎧 صوت بس'),
      ('video', '🎥 صورة بس'),
    ], sub: 'الصوت بس: الكاميرا بتتقفل خالص، فالموبايل مش بيسخن والبطارية تقعد أكتر. تقدر تغيّره من تليجرام أو من البث'),
    SNode.choice('الكاميرا', 'lensKey', 'back_main', [('back_main', 'الخلفية'), ('front', 'الأمامية')]),
    SNode.choice('الزاوية', 'camZoom', 1.0, [(0.5, '0.5× واسعة'), (1.0, '1× عادي'), (2.0, '2× أقرب')],
        sub: 'الواسعة بتشوف المكان كله، بس الوشوش اللي بعيد بتبقى أصغر. تقدر تغيّرها كمان من البث'),
    SNode.choice('شكل الصورة', 'frame', 'auto', [('auto', '📱 طولي'), ('wide', '🖼️ بالعرض وهو واقف')],
        sub: 'لو الفليب قاعد على نصه والنص التاني واقف: "بالعرض" بيطلّع الفيديو عريض زي ما تكون ماسك الموبايل بالعرض. '
            'أحسن مع الزاوية 0.5× عشان يبان المكان كله. بيشتغل من أول تشغيلة مراقبة جاية'),
    SNode.choice('الجودة', 'quality', 'HD', [('SD', '480p أوفر'), ('HD', '720p موصى بيه'), ('FHD', '1080p')]),
    SNode.choice('عدد الصور في الثانية', 'fps', 15, [(15, '15 أوفر وأبرد'), (30, '30 أنعم')]),
    SNode.choice('طول كل مقطع', 'chunkMinutes', 30, [(5, '5 دقايق'), (10, '10'), (15, '15'), (30, '30 دقيقة')]),
    SNode.toggle('سجّل لما يحصل حركة بس', 'motionOnly', false, sub: 'يوفّر مساحة وبطارية. لو مقفول بيسجل طول الوقت'),
    SNode.group('المساحة والمسح الدائري', Icons.sd_storage, [
      SNode.choice('أقصى مساحة للتسجيلات', 'maxGb', 350.0, [
        (50.0, '50 GB'),
        (100.0, '100 GB'),
        (200.0, '200 GB'),
        (350.0, '350 GB'),
      ], sub: 'لما توصل للحد ده، الأقدم بيتمسح لوحده'),
    ]),
    SNode.info('مواعيد التشغيل', sub: 'الجداول اليومية موجودة في تبويب "مراقبة" تحت.'),
  ]),
  SNode.group('الذكاء: الأشخاص والوشوش', Icons.person_search, sub: 'إنذار للبني آدمين بس، مناطق بصباعك، أوضح لقطة للوش', [
    SNode.toggle(
      'الإنذار لما يظهر شخص بس',
      'personOnly',
      true,
      sub: 'القطط والستاير والضل والنور ما يعملوش إنذار. بيشتغل على الموبايل من غير نت',
    ),
    SNode.action(
      'حدد مناطق المراقبة بصباعك',
      Icons.gesture,
      (c, m) async {
        final res = await Navigator.of(c).push<String>(
          MaterialPageRoute(
            builder: (_) =>
                Theme(data: Fg.videoTheme(), child: ZonesScreen(initial: (m.cctv['zones'] as String?) ?? '')),
          ),
        );
        if (res != null) {
          m.cctv['zones'] = res;
          m.changed();
        }
      },
      sub: 'مثلاً الباب أو الخزنة: الإنذار يجي لما حد يدخل المكان ده بس',
    ),
    SNode.custom('حالة المناطق', (c, m) => _ZonesSummary(model: m)),
    SNode.toggle(
      'احفظ أوضح لقطة لوش كل حد يدخل',
      'faceShots',
      true,
      sub: 'بياخد كذا صورة وهو داخل ويحتفظ بالأوضح بس',
    ),
    SNode.toggle(
      'ابعتلي لقطة الوش على تليجرام',
      'faceToTelegram',
      true,
      sub: 'لما الإنذار يكون شغّال',
      visible: (m) => m.telegramReady && m.cctv['faceShots'] != false,
    ),
    SNode.choice('إمتى تيجي الوشوش', 'faceTgMode', 'daily', const [
      ('daily', 'ألبوم مع تقرير آخر اليوم'),
      ('visit', 'مع كل زيارة'),
    ], visible: (m) => m.telegramReady && m.cctv['faceShots'] != false && m.cctv['faceToTelegram'] != false),
    SNode.action('الوشوش والأسامي', Icons.face, (c, m) async {
      await Navigator.of(c).push(MaterialPageRoute(builder: (_) => const FacesScreen()));
    }, sub: 'اكتب اسم تحت كل وش، وأنا أعرفه وأحذّرك لما يدخل'),
    SNode.toggle('حذّرني لما حد معلّم عليه يدخل', 'knownAlerts', true, sub: 'للناس اللي فعّلت لهم «حذّرني» في قائمة الوشوش'),
    SNode.choice('دقة التعرّف على الوشوش', 'faceMatchPct', 62, const [
      (55, 'سهل (يعرف أكتر ويغلط أكتر)'),
      (62, 'عادي'),
      (70, 'دقيق (ما يغلطش بس ممكن يفوّت)'),
    ]),
  ]),
  SNode.group('Gemini والتقرير اليومي', Icons.auto_awesome, sub: 'وصف الإنذار بالكلام، وتقرير كل يوم على تليجرام', [
    SNode.custom('مفتاح Gemini', (c, m) => const _GeminiKeyCard()),
    SNode.toggle(
      'اوصفلي الصورة بالكلام مع كل إنذار',
      'geminiDescribe',
      true,
      sub: 'مثلاً: "راجل لابس جاكت أسود واقف قدام الكاشير". محتاج مفتاح Gemini',
    ),
    SNode.choice('أقصى عدد وصف في الشهر', 'geminiCap', 300, [
      (100, '100'),
      (300, '300'),
      (1000, '1000'),
    ], sub: 'عشان ما تتفاجئش بفاتورة. لما يخلص، الإنذار بييجي بالصورة بس'),
    SNode.toggle('ابعتلي تقرير كل يوم على تليجرام', 'dailyReport', true, sub: 'كام حد دخل، كام إنذار، الحرارة، المساحة. ومن تليجرام: /report'),
    SNode.choice('معاد التقرير', 'reportHour', 22, [
      (18, '6 المغرب'),
      (21, '9 بالليل'),
      (22, '10 بالليل'),
      (23, '11 بالليل'),
    ], visible: (m) => m.cctv['dailyReport'] != false),
  ]),
  SNode.group('ملخص اليوم وأرشيف الكمبيوتر', Icons.inventory_2, sub: 'فيديو قصير باللحظات اللي فيها ناس + تقرير، والكمبيوتر ياخده لوحده', [
    SNode.custom('حالة الملخص', (c, m) => const _DayPackCard()),
    SNode.toggle(
      'اعمل ملخص لكل يوم بالليل',
      'dailyPack',
      true,
      sub: 'بيقص اللحظات اللي كان فيها حد ويضغطها (HEVC). بيشتغل وهو على الشاحن بس',
    ),
    SNode.choice('حجم الملخص', 'packQuality', 'balanced', [
      ('small', 'صغير'),
      ('balanced', 'متوازن'),
      ('original', 'جودة عالية'),
    ], sub: 'المتوازن شكله زي الأصل تقريبًا وحجمه أقل كتير', visible: (m) => m.cctv['dailyPack'] != false),
    SNode.toggle(
      'الكمبيوتر ياخد ملف كل يوم لوحده',
      'pcArchive',
      false,
      sub: 'بيسيب سيرفر صغير شغال على الواي فاي بمفتاح سري، وبرنامج الأرشيف على الكمبيوتر يسحب ملف ZIP لكل يوم ويرتبه بالتاريخ',
    ),
  ]),
  SNode.group('الوقت ومؤشر التسجيل', Icons.schedule, sub: 'التاريخ على الفيديو، النقطة الحمرا', [
    SNode.toggle('اطبع التاريخ والوقت على الفيديو', 'stampEnabled', true, sub: 'على الفيديو والصور اللي بتتبعت'),
    SNode.text('اسم الكاميرا', 'camLabel', sub: 'بيظهر جنب الوقت وفي رسائل تليجرام، مثلاً: المحل - المدخل'),
    SNode.choice('إظهار إن الموبايل بيسجل', 'indicatorMode', 'overlay', [
      ('overlay', 'نقطة حمرا'),
      ('notification', 'إشعار بس'),
      ('hidden', 'سرّي'),
    ]),
  ]),
  SNode.group('التحكم من بعيد والإنذارات', Icons.send_to_mobile, sub: 'تليجرام: صورة، جرس، تتكلم في المكان', [
    SNode.custom('ربط تليجرام', (c, m) => _TelegramSetup(model: m)),
    SNode.text('رقم موضوع الفرع ده في الجروب (Topic)', 'tgTopic',
        sub: 'لو الجروب بالمواضيع: كل فرع يبعت في موضوعه. الرقم آخر الرابط بتاع رسالة في الموضوع. فاضي = الشات العادي'),
    SNode.text('رقم موضوع الإنذارات الخطيرة', 'tgAlarmTopic',
        sub: 'العبث بالكاميرا، التسكّع، الشخص اللي عايز تتحذر منه. فاضي = في موضوع الفرع'),
    SNode.toggle(
      'التحكم من تليجرام',
      'remoteEnabled',
      true,
      sub: 'الأوامر بتشتغل طول ما المراقبة شغالة',
      visible: (m) => m.telegramReady,
    ),
    SNode.group('إنذار الحركة', Icons.notifications_active, [
      SNode.toggle('ابعتلي صورة لما يحصل حركة', 'motionAlert', true),
      SNode.toggle(
        'الإنذار شغّال دلوقتي',
        'alertsArmed',
        true,
        sub: 'اقفله وإنت موجود في المكان. من تليجرام: "أنا موجود" و"شغّل الإنذار"',
      ),
      SNode.choice('أقل وقت بين إنذارين', 'alertCooldownSec', 120, [
        (60, 'دقيقة'),
        (120, 'دقيقتين'),
        (300, '5 دقايق'),
        (600, '10 دقايق'),
      ]),
      SNode.choice('الصورة مع الإنذار', 'alertPhotoGapMin', 5, [
        (0, 'كل إنذار'),
        (5, 'مرة كل 5 دقايق'),
        (15, 'مرة كل ربع ساعة'),
        (30, 'مرة كل نص ساعة'),
      ], sub: 'بين الصور بيجيلك كلام بس، وزرار 📸 صورة يجيبلك صورة في أي وقت. وصف Gemini بيتكتب تحت نفس الصورة'),
      SNode.toggle('بلّغني لو الشاحن اتشال أو اتوصل', 'alertPower', true),
      SNode.toggle('خلّي التصحيح اللاسلكي شغال', 'keepAdb', true,
          sub: 'سامسونج بتقفله لما الواي فاي يفصل أو بعد إعادة التشغيل. لما يفضل شغال، الموبايل يرجّعه لوحده عشان الكمبيوتر يتابعه من غير ما تحتاج شاشة'),
      SNode.toggle('مربعات على الناس والوشوش في صورة الإنذار', 'alertBoxes', true,
          sub: 'مربع أخضر على كل شخص وأصفر على وشه'),
      SNode.toggle('بلّغني لما يسخن وينزّل الجودة', 'alertHeat', true,
          sub: 'لو قفلته: رسالة الوقفة الكاملة للتبريد بتيجي برضه، عشان التسجيل بيقف'),
    ]),
    SNode.group('العبث والتسكّع', Icons.shield, [
      SNode.toggle('بلّغني لو الكاميرا اتغطت أو اتحركت', 'tamperAlert', true,
          sub: 'إنذار فوري على تليجرام لو الصورة اسودّت أو العدسة اتغطت أو الموبايل اتحرك فجأة'),
      SNode.choice('إنذار التسكّع (واحد واقف في مكانه)', 'loiterSec', 0, [
        (0, 'مقفول'),
        (30, '30 ثانية'),
        (60, 'دقيقة'),
        (120, 'دقيقتين'),
        (300, '5 دقايق'),
      ], sub: 'شخص غريب يفضل واقف في مكانه المدة دي'),
    ]),
    SNode.group('عدّاد الباب (خط العبور)', Icons.door_front_door, [
      SNode.choice('خط الباب', 'lineMode', 0, [
        (0, 'مقفول'),
        (1, 'خط طولي (الناس بتعدّي يمين وشمال)'),
        (2, 'خط عرضي (الناس بتعدّي لقدام وورا)'),
      ], sub: 'يعدّ اللي دخلوا واللي خرجوا النهارده، والعدد بييجي في تقرير آخر اليوم'),
      SNode.choice('مكان الخط في الصورة', 'linePos', 50, [
        (25, 'ربع الصورة'),
        (40, 'قبل النص شوية'),
        (50, 'النص'),
        (60, 'بعد النص شوية'),
        (75, 'تلات تربع الصورة'),
      ], sub: 'طولي: من الشمال لليمين — عرضي: من فوق لتحت', visible: (m) => (m.cctv['lineMode'] ?? 0) != 0),
      SNode.toggle('اعكس الدخول والخروج', 'lineFlip', false,
          sub: 'لو العدّاد بيحسب الداخل خارج', visible: (m) => (m.cctv['lineMode'] ?? 0) != 0),
    ]),
    SNode.group('زحمة المحل وعدد الناس', Icons.groups, [
      SNode.toggle('ابعتلي لما المحل يزحم', 'crowdAlert', false, sub: 'رسالة لما العدد يوصل للحد اللي تختاره'),
      SNode.choice('العدد اللي يعتبر زحمة', 'crowdThreshold', 6, [
        (4, '4 أشخاص'),
        (5, '5 أشخاص'),
        (6, '6 أشخاص'),
        (8, '8 أشخاص'),
        (10, '10 أشخاص'),
      ], visible: (m) => m.cctv['crowdAlert'] == true),
      SNode.toggle('ابعتلي عدد الناس كل ساعة', 'countReport', false, sub: 'أقصى عدد أشخاص اتشافوا في المحل في الساعة اللي فاتت'),
    ]),
    SNode.group('الصوت في المكان', Icons.campaign, [
      SNode.toggle(
        'اسمح بالكلام والجرس من بعيد',
        'allowTalk',
        true,
        sub: 'الرسالة الصوتية اللي تبعتها للبوت بتتسمع بصوت عالي في المكان',
      ),
      SNode.choice('علوّ الصوت', 'talkVolume', 85, [(50, '50%'), (70, '70%'), (85, '85%'), (100, '100%')]),
      SNode.choice('صوت جيميناي اللي بيتكلم في المحل', 'ttsVoice', 'Charon', const [
        ('Charon', 'راجل هادي'),
        ('Puck', 'راجل مبهج'),
        ('Fenrir', 'راجل تخين'),
        ('Kore', 'ست'),
        ('Aoede', 'ست هادية'),
      ]),
      SNode.toggle('لو جيميناي ما اشتغلش اتكلم بصوت الموبايل', 'phoneVoice', false,
          sub: 'مقفول: لو صوت جيميناي ما اشتغلش مفيش حاجة تتقال، بدل صوت الموبايل الآلي'),
      SNode.toggle('في «كلّمني» قول «صاحب المحل مستني ردك»', 'talkPrompt', false,
          sub: 'مقفول: صفارة بس وبعدين يسجّل الرد'),
      SNode.action('جرّب الجرس هنا', Icons.notifications, (c, m) => m.bridge.speakerTest('bell')),
      SNode.action(
        'جرّب الكلام هنا',
        Icons.record_voice_over,
        (c, m) => m.bridge.speakerTest('say', text: 'أهلاً بيك، المكان ده مراقب بالكاميرات'),
      ),
      SNode.group('صلّوا على النبي والأذان', Icons.mosque, sub: 'بيتقالوا لوحدهم في المحل طول ما المراقبة شغالة', [
        SNode.toggle('ذكّر الناس: صلّوا على النبي', 'salawatOn', false, sub: 'بصوت Gemini الواضح، ومش بيقاطع حد بيتكلم'),
        SNode.choice('كل قد إيه', 'salawatMin', 30, [
          (15, 'ربع ساعة'),
          (30, 'نص ساعة'),
          (60, 'ساعة'),
          (120, 'ساعتين'),
        ], visible: (m) => m.cctv['salawatOn'] == true),
        SNode.text('الكلام اللي يتقال', 'salawatText', sub: 'فاضي = صلّوا على النبي، عليه الصلاة والسلام'),
        SNode.choice('من الساعة', 'salawatFrom', 9, [(7, '7 ص'), (9, '9 ص'), (11, '11 ص'), (13, '1 م')],
            visible: (m) => m.cctv['salawatOn'] == true),
        SNode.choice('لحد الساعة', 'salawatTo', 23, [(21, '9 م'), (22, '10 م'), (23, '11 م'), (24, '12 بالليل')],
            visible: (m) => m.cctv['salawatOn'] == true),
        SNode.action('جرّب التذكير هنا', Icons.volume_up, (c, m) => m.bridge.speakerTest('salawat')),
        SNode.toggle('الأذان في مواعيد الصلاة', 'adhanOn', false,
            sub: 'المواعيد بتتحسب على الموبايل من غير نت (الهيئة المصرية للمساحة). عشان يتشغل صوت أذان حقيقي: ابعت ملف الأذان لبوت تليجرام واكتب عليه "اذان"'),
        SNode.choice('المدينة', 'adhanCity', 'cairo', const [
          ('cairo', 'القاهرة'), ('giza', 'الجيزة'), ('alex', 'الإسكندرية'), ('qalyubia', 'بنها'),
          ('mansoura', 'المنصورة'), ('tanta', 'طنطا'), ('zagazig', 'الزقازيق'), ('shebin', 'شبين الكوم'),
          ('kafr', 'كفر الشيخ'), ('damanhur', 'دمنهور'), ('portsaid', 'بورسعيد'), ('ismailia', 'الإسماعيلية'),
          ('suez', 'السويس'), ('fayoum', 'الفيوم'), ('benisuef', 'بني سويف'), ('minya', 'المنيا'),
          ('assiut', 'أسيوط'), ('sohag', 'سوهاج'), ('qena', 'قنا'), ('luxor', 'الأقصر'),
          ('aswan', 'أسوان'), ('hurghada', 'الغردقة'),
        ]),
        SNode.toggle('أذان الفجر كمان', 'adhanFajr', false, sub: 'مقفول عادةً لأن المحل بيبقى مقفول', visible: (m) => m.cctv['adhanOn'] == true),
        SNode.custom('مواعيد النهارده', (c, m) => _PrayerTimesCard(model: m)),
        SNode.action('جرّب الأذان هنا', Icons.mosque, (c, m) => m.bridge.speakerTest('adhan')),
      ]),
    ]),
    SNode.toggle('اسمح بالفلاش من بعيد', 'allowFlash', true),
    SNode.info(
      'الأوامر في تليجرام',
      sub:
          'الزراير بتظهر تحت في المحادثة. وكمان:\n'
          '📺 /live ← لينك البث المباشر (لو مفعّل)\n'
          '🎤 رسالة صوتية ← تتسمع في المكان\n'
          '/say كلام ← الموبايل يقوله\n'
          '/snap صورة • /flash صورة بالفلاش • /bell جرس\n'
          '/status الحالة • /report تقرير النهارده\n'
          '/light_on و /light_off النور\n'
          '/pause و /resume التسجيل • /arm و /disarm الإنذار',
    ),
  ]),
  SNode.group('البطارية والجهاز', Icons.shield, sub: 'التعتيم، الحرارة، البطارية الضعيفة', [
    SNode.action('شاشة الحماية الكاملة', Icons.health_and_safety, (c, m) async {
      await Navigator.of(c).push(MaterialPageRoute(builder: (_) => const ProtectionScreen()));
      await m.load();
    }, sub: 'الحالة دلوقتي + زرار أقصى حماية + نصايح التركيب'),
    SNode.choice('تعتيم الشاشة لو محدش لمسها', 'autoDimMin', 2, [
      (1, 'دقيقة'),
      (2, 'دقيقتين'),
      (5, '5 دقايق'),
      (0, 'مقفول'),
    ]),
    SNode.toggle('بعد التعتيم اطفي الشاشة خالص', 'screenOffAfterDim', true, sub: 'التسجيل بيكمّل في الخلفية'),
    SNode.toggle(
      'تبريد تلقائي',
      'thermalGuard',
      true,
      sub: 'لما يسخن يكمّل تسجيل بجودة أقل بدل ما يقف. لو سخن جامد (45°C) بس ياخد وقفة قصيرة',
    ),
    SNode.choice('يقلل الجودة لما الحرارة توصل', 'thermalLimit', 43, [
      (40, '40°C'),
      (42, '42°C'),
      (43, '43°C'),
      (45, '45°C'),
    ], visible: (m) => m.cctv['thermalGuard'] != false),
    SNode.toggle('وقفة لو البطارية قليلة ومش على الشاحن', 'lowBatteryStop', true),
    SNode.choice('حد البطارية', 'lowBatteryPct', 15, [
      (10, '10%'),
      (15, '15%'),
      (20, '20%'),
      (30, '30%'),
    ], visible: (m) => m.cctv['lowBatteryStop'] != false),
    SNode.choice(
      'توفير وقت الهدوء',
      'idleSaver',
      'battery',
      [
        ('battery', 'لما يبقى مش على الشاحن'),
        ('always', 'دايماً'),
        ('off', 'مقفول'),
      ],
      sub: 'لو مفيش حركة شوية، يوقف التسجيل والكاميرا تفضل تراقب بأقل استهلاك. أول ما حد يتحرك يرجع يسجل على طول',
    ),
    SNode.choice('بعد هدوء قد إيه', 'idleSaverMin', 10, [
      (5, '5 دقايق'),
      (10, '10 دقايق'),
      (20, '20 دقيقة'),
      (30, 'نص ساعة'),
    ], visible: (m) => m.cctv['idleSaver'] != 'off'),
    SNode.toggle(
      'شغّل توفير الطاقة لما الكهربا تقطع',
      'nightPowerSave',
      true,
      sub: 'لما يقف التسجيل لهدوء أو بطارية قليلة وهو مش على الشاحن، يشغّل توفير الطاقة بتاع الموبايل. بيتقفل لوحده لما الشاحن يتوصل',
    ),
    SNode.toggle(
      'الشاشة تطفي لما الموبايل يدفى',
      'heatScreenOff',
      true,
      sub: 'لما يدفى: الشاشة تطفي، والجودة العالية تقف، والذكاء الاصطناعي يبص أبطأ. كله يرجع بعد 5 دقايق برودة',
    ),
  ]),
  SNode.group('النسخ على Google Drive', Icons.cloud_upload, sub: 'نسخة من التسجيلات برّه الموبايل', [
    SNode.action('اربط حساب جوجل', Icons.login, (c, m) async {
      final res = await m.bridge.driveConnect();
      if (!c.mounted) return;
      if (res['ok'] != true) _snack(c, 'تعذر الربط: ${res['error'] ?? ''}');
      await m.load();
    }, visible: (m) => m.drive['connected'] != true),
    SNode.toggle('الرفع شغال', 'enabled', false, store: SStore.drive, visible: (m) => m.drive['connected'] == true),
    SNode.toggle(
      'على الواي فاي بس',
      'wifiOnly',
      true,
      store: SStore.drive,
      sub: 'عشان ما يصرفش الباقة',
      visible: (m) => m.drive['connected'] == true,
    ),
    SNode.toggle(
      'وهو بيشحن بس',
      'chargingOnly',
      false,
      store: SStore.drive,
      sub: 'أوفر للبطارية والحرارة',
      visible: (m) => m.drive['connected'] == true,
    ),
    SNode.toggle(
      'فيديوهات الكاميرا العادية كمان',
      'includeCamera',
      true,
      store: SStore.drive,
      visible: (m) => m.drive['connected'] == true,
    ),
    SNode.toggle(
      'امسح من الموبايل بعد الرفع',
      'deleteAfter',
      false,
      store: SStore.drive,
      visible: (m) => m.drive['connected'] == true,
    ),
    SNode.action('ارفع دلوقتي', Icons.sync, (c, m) async {
      await m.bridge.driveUploadNow();
      if (c.mounted) _snack(c, 'بدأ الرفع في الخلفية');
    }, visible: (m) => m.drive['connected'] == true && m.drive['enabled'] == true),
    SNode.action('فصل الحساب', Icons.logout, (c, m) async {
      m.drive = await m.bridge.driveDisconnect();
      m.changed();
    }, visible: (m) => m.drive['connected'] == true),
  ]),
  SNode.group('النسخ على My Cloud Home', Icons.storage, sub: 'رفع تلقائي لجهاز البيت (WD My Cloud Home)', [
    SNode.custom('الحالة', (c, m) {
      final mc = m.mycloud;
      final connected = mc['connected'] == true;
      final email = (mc['email'] as String?) ?? '';
      final devName = (mc['deviceName'] as String?) ?? '';
      final count = (mc['uploadedCount'] as num?)?.toInt() ?? 0;
      final mb = ((mc['uploadedMb'] as num?) ?? 0).toStringAsFixed(1);
      final last = (mc['lastResult'] as String?) ?? '';
      return Container(
        padding: const EdgeInsets.all(12),
        decoration: BoxDecoration(color: Fg.tint, borderRadius: BorderRadius.circular(12)),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              connected ? 'متصل ✓ ${email.isNotEmpty ? "($email)" : ""}' : 'مش مربوط لسه — دوس ربط الحساب تحت',
              style: TextStyle(fontSize: 13, fontWeight: FontWeight.bold, color: connected ? Fg.ok : Fg.warn),
            ),
            if (devName.isNotEmpty) Text('الجهاز: $devName', style: const TextStyle(fontSize: 11, color: Fg.soft)),
            if (count > 0 || last.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Text(
                  'مرفوع: $count ملف ($mb MB)${last.isNotEmpty ? "\n$last" : ""}',
                  style: const TextStyle(fontSize: 11, color: Fg.soft),
                ),
              ),
          ],
        ),
      );
    }),
    SNode.text(
      'IP الجهاز على الشبكة المحلية',
      'localIp',
      store: SStore.mycloud,
      def: '192.168.1.107',
      sub: 'الافتراضي 192.168.1.107 — لو اتغيّر اكتبه هنا',
    ),
    SNode.action('ربط حساب My Cloud Home', Icons.login, (c, m) async {
      final ip = (m.mycloud['localIp'] as String?) ?? '192.168.1.107';
      final res = await m.bridge.myCloudConnect(localIp: ip);
      if (!c.mounted) return;
      if (res['ok'] == true) {
        _snack(c, 'اتربط بـ My Cloud Home ✓');
      } else {
        _snack(c, 'تعذر الربط: ${res['error'] ?? ''}');
      }
      await m.load();
    }, visible: (m) => m.mycloud['connected'] != true),
    SNode.toggle('الرفع التلقائي شغال', 'enabled', false, store: SStore.mycloud, visible: (m) => m.mycloud['connected'] == true),
    SNode.toggle(
      'على الواي فاي بس',
      'wifiOnly',
      true,
      store: SStore.mycloud,
      sub: 'عشان ما يسحبش من الباقة',
      visible: (m) => m.mycloud['connected'] == true,
    ),
    SNode.toggle(
      'وهو بيشحن بس',
      'chargingOnly',
      false,
      store: SStore.mycloud,
      sub: 'أوفر للبطارية والحرارة',
      visible: (m) => m.mycloud['connected'] == true,
    ),
    SNode.toggle('فيديوهات الكاميرا العادية كمان', 'includeCamera', true, store: SStore.mycloud, visible: (m) => m.mycloud['connected'] == true),
    SNode.choice(
      'طريقة الرفع والحجم',
      'uploadMode',
      'hybrid',
      [
        ('hybrid', '⚡ هجين ذكي (مباشر بالنهار + ضغط للكبير على الشاحن)'),
        ('direct', '📦 مباشر كامل (أعلى جودة بدون ضغط)'),
        ('compressed', '🗜️ مضغوط دايماً (توفير 4× مساحة)'),
      ],
      store: SStore.mycloud,
      visible: (m) => m.mycloud['connected'] == true,
    ),
    SNode.toggle('🚨 رفع طوارئ لحظي عند الحركة الخطيرة', 'instantEmergency', true, store: SStore.mycloud, visible: (m) => m.mycloud['connected'] == true),
    SNode.toggle(
      '🧹 فرّغ من الموبايل بعد تأكيد وصوله',
      'deleteAfterVerify',
      false,
      store: SStore.mycloud,
      sub: 'بيفحص الحجم على الكلاود الأول قبل المسح',
      visible: (m) => m.mycloud['connected'] == true,
    ),
    SNode.toggle('🧑 ارفع ألبوم الوشوش وملخص اليوم', 'uploadFacesAndPacks', true, store: SStore.mycloud, visible: (m) => m.mycloud['connected'] == true),
    SNode.toggle('🤖 وصف ذكي للبحث بالكلام (Gemini)', 'aiTagging', true, store: SStore.mycloud, visible: (m) => m.mycloud['connected'] == true),
    SNode.toggle('📡 رادار تنبيه تليجرام لو الكلاود فصل', 'radarAlert', true, store: SStore.mycloud, visible: (m) => m.mycloud['connected'] == true),
    SNode.action('☁️ فتح خزنة وفولدرات My Cloud Home', Icons.folder_open, (c, m) async {
      await Navigator.of(c).push(MaterialPageRoute(builder: (_) => const MyCloudBrowserScreen()));
      await m.load();
    }, visible: (m) => m.mycloud['connected'] == true),
    SNode.action('ارفع دلوقتي لـ My Cloud', Icons.sync, (c, m) async {
      await m.bridge.myCloudUploadNow();
      if (c.mounted) _snack(c, 'بدأ الرفع لـ My Cloud Home في الخلفية');
    }, visible: (m) => m.mycloud['connected'] == true),
    SNode.action('فصل My Cloud Home', Icons.logout, (c, m) async {
      m.mycloud = await m.bridge.myCloudDisconnect();
      m.changed();
    }, visible: (m) => m.mycloud['connected'] == true),
  ]),
  SNode.group('المشاهدة من موبايل تاني', Icons.devices, sub: 'بث مباشر + لوحة متابعة من لينك، من أي مكان', [
    SNode.toggle(
      'البث المباشر من لينك',
      'liveEnabled',
      false,
      sub: 'تفتح اللينك من أي موبايل أو كمبيوتر: تشوف وتسمع المكان، وتدوس وتتكلم معاهم. وتحت الفيديو لوحة النهارده: كام حد دخل، اللي حصل، وآخر وشوش',
    ),
    SNode.custom('لينك البث', (c, m) => _LiveLinkCard(model: m)),
    SNode.group('إعدادات البث', Icons.tune, [
      SNode.toggle(
        'اسمع صوت المكان',
        'liveAudio',
        true,
        sub: 'مايك الموبايل يتبعت في البث. على بعض الموبايلات صوت التسجيل نفسه بيتكتم وإنت بتسمع',
      ),
      SNode.toggle('توفير الباقة', 'liveSaver', false, sub: 'صورة أصغر وأبطأ: مناسب لو النت ضعيف أو الباقة محدودة'),
      SNode.choice('البث يقفل لوحده بعد', 'liveMaxMin', 20, [
        (10, '10 دقايق'),
        (20, '20 دقيقة'),
        (30, '30 دقيقة'),
        (60, 'ساعة'),
      ], sub: 'عشان البطارية والحرارة. تقدر تتصل تاني على طول'),
    ]),
    SNode.group('سيرفر TURN (للنت الموبايل)', Icons.hub, sub: 'لو البث مش بيفتح من باقة النت: سيرفر في النص يعدّي الصورة', [
      SNode.choice('السيرفر', 'turnMode', 'off', const [
        ('off', 'مقفول'),
        ('cloudflare', 'Cloudflare'),
        ('static', 'سيرفر تاني'),
      ]),
      SNode.text('Cloudflare: Turn Token ID', 'turnCfKeyId', sub: 'من Cloudflare ← Realtime ← TURN Server'),
      SNode.text('Cloudflare: API Token', 'turnCfToken',
          sub: 'بيتحفظ على الموبايل ده بس. المشاهد بياخد صلاحية 24 ساعة بس، مش التوكن نفسه'),
      SNode.text('سيرفر تاني: العناوين', 'turnUrls', sub: 'مثلاً: turn:example.com:3478, turns:example.com:5349'),
      SNode.text('سيرفر تاني: اسم المستخدم', 'turnUser'),
      SNode.text('سيرفر تاني: الباسورد', 'turnPass'),
      SNode.action('جرّب السيرفر', Icons.network_check, (c, m) async {
        final r = await m.bridge.turnTest();
        if (c.mounted) _snack(c, r.isEmpty ? 'مفيش نتيجة' : r);
      }),
    ]),
    SNode.info(
      'إزاي بيشتغل وهل هو آمن؟',
      sub:
          'الفيديو بيروح من موبايل المحل لموبايلك على طول ومتشفّر، من غير سيرفر بتاعنا.\n'
          'اللينك فيه مفتاح سرّي: اللي معاه اللينك بس يقدر يتفرج، فمتبعتهوش لحد.\n'
          'كل ما حد يفتح البث بيوصلك تنبيه على تليجرام، ولو اللينك وصل لحد غلط دوس "غيّر اللينك".\n'
          'شغال طول ما المراقبة شغالة. اللينك كمان بيوصلك من زرار 📺 في تليجرام.',
    ),
    SNode.custom('سيرفر الواي فاي', (c, m) => _WifiServerTile(model: m)),
  ]),
  SNode.group('التحديثات', Icons.system_update, sub: 'التحديث التلقائي ورقم النسخة', [
    SNode.toggle('نزّل التحديثات لوحده في الخلفية', 'autoUpdate', true, store: SStore.update),
    SNode.info('النسخة الحالية', sub: 'تظهر هنا بعد التحميل'),
  ]),
];

/// Root of the tree: search + the main sections.
class SettingsScreen extends StatefulWidget {
  const SettingsScreen({super.key});

  @override
  State<SettingsScreen> createState() => _SettingsScreenState();
}

class _SettingsScreenState extends State<SettingsScreen> {
  final model = SettingsModel();
  final tree = buildSettingsTree();
  String query = '';

  @override
  void initState() {
    super.initState();
    model.load();
  }

  @override
  void dispose() {
    model.dispose();
    super.dispose();
  }

  /// Every leaf with its path, for search.
  List<(List<String>, SNode)> _leaves(List<SNode> nodes, List<String> path) => [
    for (final n in nodes)
      if (n.kind == SKind.group) ..._leaves(n.children, [...path, n.title]) else (path, n),
  ];

  @override
  Widget build(BuildContext context) {
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(title: const Text('الإعدادات', style: TextStyle(fontSize: 16)), toolbarHeight: 46),
        body: ListenableBuilder(
          listenable: model,
          builder: (context, _) {
            if (!model.loaded) return const Center(child: CircularProgressIndicator());
            final q = query.trim();
            final results = q.isEmpty
                ? const <(List<String>, SNode)>[]
                : _leaves(tree, [])
                      .where(
                        (e) =>
                            e.$2.kind != SKind.custom &&
                            (e.$2.title.contains(q) || (e.$2.sub ?? '').contains(q) || e.$1.any((p) => p.contains(q))),
                      )
                      .toList();
            return ListView(
              padding: const EdgeInsets.fromLTRB(10, 4, 10, 20),
              children: [
                TextField(
                  decoration: const InputDecoration(
                    prefixIcon: Icon(Icons.search),
                    hintText: 'دوّر على أي إعداد… (مثلاً: جرس، حرارة، درايف)',
                    isDense: true,
                    border: OutlineInputBorder(),
                  ),
                  onChanged: (v) => setState(() => query = v),
                ),
                const SizedBox(height: 10),
                if (q.isNotEmpty) ...[
                  if (results.isEmpty)
                    const Padding(
                      padding: EdgeInsets.all(20),
                      child: Text('مفيش إعداد بالاسم ده', textAlign: TextAlign.center),
                    ),
                  for (final r in results)
                    Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Padding(
                          padding: const EdgeInsets.only(top: 6, right: 4),
                          child: Text(r.$1.join(' › '), style: const TextStyle(fontSize: 11, color: Fg.accent)),
                        ),
                        SettingTile(node: r.$2, model: model, path: r.$1),
                      ],
                    ),
                ] else ...[
                  _StatusStrip(model: model),
                  const SizedBox(height: 8),
                  for (final n in tree)
                    if (n.visible?.call(model) ?? true) SettingTile(node: n, model: model, path: const []),
                ],
              ],
            );
          },
        ),
      ),
    );
  }
}

/// A short "what is on" summary at the top of the root page.
class _StatusStrip extends StatelessWidget {
  final SettingsModel model;
  const _StatusStrip({required this.model});

  @override
  Widget build(BuildContext context) {
    final c = model.cctv;
    Widget chip(String t, bool on) => Container(
      padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 4),
      decoration: BoxDecoration(
        color: on ? Fg.accentSoft : Fg.tint,
        borderRadius: BorderRadius.circular(20),
      ),
      child: Text(
        '${on ? '✓' : '✗'} $t',
        style: TextStyle(fontSize: 11, color: on ? Fg.accent : Fg.soft),
      ),
    );
    return Wrap(
      spacing: 6,
      runSpacing: 6,
      children: [
        chip('تليجرام', model.telegramReady),
        chip('إنذار الحركة', c['motionAlert'] != false && c['alertsArmed'] != false && model.telegramReady),
        chip('أشخاص بس', c['personOnly'] != false),
        chip('التاريخ على الفيديو', c['stampEnabled'] != false),
        chip('تبريد تلقائي', c['thermalGuard'] != false),
        chip('Google Drive', model.drive['enabled'] == true),
        chip('My Cloud Home', model.mycloud['enabled'] == true),
      ],
    );
  }
}

/// A page of the tree (one group).
class SettingsPage extends StatelessWidget {
  final SNode node;
  final SettingsModel model;
  final List<String> path;
  const SettingsPage({super.key, required this.node, required this.model, required this.path});

  @override
  Widget build(BuildContext context) {
    return Directionality(
      textDirection: TextDirection.rtl,
      child: Scaffold(
        appBar: AppBar(
          toolbarHeight: 52,
          title: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(node.title, style: const TextStyle(fontSize: 16)),
              Text(['الإعدادات', ...path].join(' › '), style: const TextStyle(fontSize: 11, color: Fg.soft)),
            ],
          ),
        ),
        body: ListenableBuilder(
          listenable: model,
          builder: (context, _) => ListView(
            padding: const EdgeInsets.fromLTRB(10, 6, 10, 20),
            children: [
              for (final n in node.children)
                if (n.visible?.call(model) ?? true) SettingTile(node: n, model: model, path: [...path, node.title]),
            ],
          ),
        ),
      ),
    );
  }
}

/// Renders any node: a group row that opens its page, or the control itself.
class SettingTile extends StatelessWidget {
  final SNode node;
  final SettingsModel model;
  final List<String> path;
  const SettingTile({super.key, required this.node, required this.model, required this.path});

  @override
  Widget build(BuildContext context) {
    final n = node;
    final subStyle = const TextStyle(fontSize: 11, color: Fg.soft);
    switch (n.kind) {
      case SKind.group:
        final count = n.children.where((c) => c.kind != SKind.info).length;
        return Card(
          margin: const EdgeInsets.only(bottom: 8),
          child: ListTile(
            leading: CircleAvatar(
              backgroundColor: Fg.accentSoft,
              child: Icon(n.icon, color: Fg.accent, size: 20),
            ),
            title: Text(n.title, style: const TextStyle(fontSize: 14, fontWeight: FontWeight.bold)),
            subtitle: Text(n.sub ?? '$count إعداد', style: subStyle),
            trailing: const Icon(Icons.chevron_left),
            onTap: () => Navigator.of(context).push(
              MaterialPageRoute(
                builder: (_) => SettingsPage(node: n, model: model, path: path),
              ),
            ),
          ),
        );
      case SKind.toggle:
        final v = model.get(n) == true;
        return Card(
          margin: const EdgeInsets.only(bottom: 6),
          child: SwitchListTile(
            title: Text(n.title, style: const TextStyle(fontSize: 13)),
            subtitle: n.sub == null ? null : Text(n.sub!, style: subStyle),
            value: v,
            onChanged: (x) => model.set(n, x),
          ),
        );
      case SKind.choice:
        final cur = model.get(n);
        return Card(
          margin: const EdgeInsets.only(bottom: 6),
          child: Padding(
            padding: const EdgeInsets.fromLTRB(14, 10, 14, 10),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(n.title, style: const TextStyle(fontSize: 13)),
                if (n.sub != null) Text(n.sub!, style: subStyle),
                const SizedBox(height: 6),
                Wrap(
                  spacing: 6,
                  runSpacing: 6,
                  children: [
                    for (final o in n.options)
                      ChoiceChip(
                        label: Text(o.$2, style: const TextStyle(fontSize: 12)),
                        selected: '$cur' == '${o.$1}',
                        onSelected: (_) => model.set(n, o.$1),
                      ),
                  ],
                ),
              ],
            ),
          ),
        );
      case SKind.text:
        return Card(
          margin: const EdgeInsets.only(bottom: 6),
          child: Padding(
            padding: const EdgeInsets.fromLTRB(14, 8, 14, 10),
            child: _TextSetting(node: n, model: model),
          ),
        );
      case SKind.action:
        return Card(
          margin: const EdgeInsets.only(bottom: 6),
          child: ListTile(
            leading: Icon(n.icon, color: Fg.accent),
            title: Text(n.title, style: const TextStyle(fontSize: 13)),
            subtitle: n.sub == null ? null : Text(n.sub!, style: subStyle),
            trailing: const Icon(Icons.chevron_left, size: 18),
            onTap: () => n.onTap!(context, model),
          ),
        );
      case SKind.info:
        final sub = n.title == 'النسخة الحالية' ? 'v${model.update['current'] ?? ''}' : n.sub;
        return Container(
          margin: const EdgeInsets.only(bottom: 6),
          padding: const EdgeInsets.all(12),
          decoration: BoxDecoration(color: Fg.tint, borderRadius: BorderRadius.circular(12)),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  const Icon(Icons.info_outline, size: 16, color: Fg.soft),
                  const SizedBox(width: 6),
                  Expanded(
                    child: Text(n.title, style: const TextStyle(fontSize: 13, fontWeight: FontWeight.bold)),
                  ),
                ],
              ),
              if (sub != null)
                Padding(
                  padding: const EdgeInsets.only(top: 4),
                  child: Text(sub, style: subStyle),
                ),
            ],
          ),
        );
      case SKind.custom:
        return Padding(padding: const EdgeInsets.only(bottom: 6), child: n.builder!(context, model));
    }
  }
}

class _TextSetting extends StatefulWidget {
  final SNode node;
  final SettingsModel model;
  const _TextSetting({required this.node, required this.model});

  @override
  State<_TextSetting> createState() => _TextSettingState();
}

class _TextSettingState extends State<_TextSetting> {
  late final ctrl = TextEditingController(text: '${widget.model.get(widget.node) ?? ''}');

  @override
  void dispose() {
    ctrl.dispose();
    super.dispose();
  }

  void _save() {
    widget.model.set(widget.node, ctrl.text.trim());
    FocusScope.of(context).unfocus();
    _snack(context, 'اتحفظ ✓');
  }

  @override
  Widget build(BuildContext context) {
    return Row(
      children: [
        Expanded(
          child: TextField(
            controller: ctrl,
            maxLength: 40,
            style: const TextStyle(fontSize: 13),
            decoration: InputDecoration(
              labelText: widget.node.title,
              helperText: widget.node.sub,
              helperMaxLines: 2,
              counterText: '',
              isDense: true,
            ),
            onSubmitted: (_) => _save(),
          ),
        ),
        IconButton(icon: const Icon(Icons.check), onPressed: _save),
      ],
    );
  }
}

/// Step-by-step Telegram connection: token → message the bot → auto-detect chat → test.
class _TelegramSetup extends StatefulWidget {
  final SettingsModel model;
  const _TelegramSetup({required this.model});

  @override
  State<_TelegramSetup> createState() => _TelegramSetupState();
}

class _TelegramSetupState extends State<_TelegramSetup> {
  late final tokenCtrl = TextEditingController(text: (widget.model.cctv['tgToken'] as String?) ?? '');
  late final chatCtrl = TextEditingController(text: (widget.model.cctv['tgChatId'] as String?) ?? '');
  bool busy = false;
  String? msg;
  String? botName;
  bool editing = false;

  @override
  void dispose() {
    tokenCtrl.dispose();
    chatCtrl.dispose();
    super.dispose();
  }

  Future<void> _detect() async {
    setState(() {
      busy = true;
      msg = null;
    });
    final token = tokenCtrl.text.trim();
    final res = await widget.model.bridge.tgDetectChat(token);
    if (!mounted) return;
    botName = res['bot'] as String?;
    if (res['ok'] == true) {
      chatCtrl.text = '${res['chatId']}';
      await widget.model.bridge.saveCctvConfig({'tgToken': token, 'tgChatId': chatCtrl.text});
      widget.model.cctv['tgToken'] = token;
      widget.model.cctv['tgChatId'] = chatCtrl.text;
      final t = await widget.model.bridge.tgTest();
      msg = t['ok'] == true
          ? '✓ اتربط مع ${res['name']}. بصّ على تليجرام، هتلاقي رسالة تجربة والزراير.'
          : 'اتربط، بس رسالة التجربة ما وصلتش: ${t['error']}';
      editing = false;
      widget.model.changed();
    } else {
      msg = '${res['error']}';
    }
    setState(() => busy = false);
  }

  @override
  Widget build(BuildContext context) {
    final ready = widget.model.telegramReady && !editing;
    final small = const TextStyle(fontSize: 12, color: Fg.soft);
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(
                  ready ? Icons.check_circle : Icons.telegram,
                  color: ready ? Fg.accent : Fg.info,
                ),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    ready ? 'تليجرام مربوط' : 'اربط تليجرام في دقيقتين',
                    style: const TextStyle(fontSize: 14, fontWeight: FontWeight.bold),
                  ),
                ),
                if (ready) TextButton(onPressed: () => setState(() => editing = true), child: const Text('تغيير')),
              ],
            ),
            if (ready) ...[
              const SizedBox(height: 6),
              Text('رقم المحادثة: ${widget.model.cctv['tgChatId']}', style: small),
              const SizedBox(height: 6),
              OutlinedButton.icon(
                icon: const Icon(Icons.send, size: 16),
                label: const Text('ابعت رسالة تجربة'),
                onPressed: () async {
                  final t = await widget.model.bridge.tgTest();
                  if (context.mounted) _snack(context, t['ok'] == true ? 'اتبعتت ✓' : 'ما اتبعتتش: ${t['error']}');
                },
              ),
            ] else ...[
              const SizedBox(height: 8),
              Text('١. افتح @BotFather في تليجرام، ابعتله /newbot، واختار أي اسم. هيديك "توكن".', style: small),
              Align(
                alignment: AlignmentDirectional.centerStart,
                child: TextButton.icon(
                  icon: const Icon(Icons.open_in_new, size: 16),
                  label: const Text('افتح BotFather'),
                  onPressed: () => widget.model.bridge.openUrl('https://t.me/BotFather'),
                ),
              ),
              TextField(
                controller: tokenCtrl,
                style: const TextStyle(fontSize: 12),
                textDirection: TextDirection.ltr,
                decoration: const InputDecoration(labelText: '٢. الصق التوكن هنا', isDense: true),
              ),
              const SizedBox(height: 10),
              Text('٣. افتح البوت بتاعك في تليجرام وابعتله أي رسالة (مثلاً: أهلاً).', style: small),
              if (botName != null && botName!.isNotEmpty)
                Align(
                  alignment: AlignmentDirectional.centerStart,
                  child: TextButton.icon(
                    icon: const Icon(Icons.open_in_new, size: 16),
                    label: Text('افتح @$botName'),
                    onPressed: () => widget.model.bridge.openUrl('https://t.me/$botName'),
                  ),
                ),
              const SizedBox(height: 6),
              Text('٤. ارجع هنا واضغط:', style: small),
              const SizedBox(height: 6),
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  icon: busy
                      ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.link),
                  label: const Text('اربط دلوقتي'),
                  onPressed: busy ? null : _detect,
                ),
              ),
            ],
            if (msg != null)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  msg!,
                  style: TextStyle(fontSize: 12, color: msg!.startsWith('✓') ? Fg.accent : Fg.warn),
                ),
              ),
          ],
        ),
      ),
    );
  }
}

/// The live-view link: QR to scan from the other phone, share, test, or replace it.
class _LiveLinkCard extends StatefulWidget {
  final SettingsModel model;
  const _LiveLinkCard({required this.model});

  @override
  State<_LiveLinkCard> createState() => _LiveLinkCardState();
}

class _LiveLinkCardState extends State<_LiveLinkCard> {
  String? url;
  Uint8List? qr;
  bool running = false;
  bool loading = false;

  bool get enabled => widget.model.cctv['liveEnabled'] == true;

  @override
  void initState() {
    super.initState();
    if (enabled) _load();
  }

  @override
  void didUpdateWidget(covariant _LiveLinkCard old) {
    super.didUpdateWidget(old);
    if (enabled && url == null && !loading) _load();
  }

  Future<void> _load() async {
    loading = true;
    try {
      final info = await widget.model.bridge.liveInfo();
      final u = info['url'] as String?;
      final png = u == null ? null : await widget.model.bridge.qrPng(u);
      if (!mounted) return;
      setState(() {
        url = u;
        qr = png;
        running = info['running'] == true;
      });
    } catch (_) {
    } finally {
      loading = false;
    }
  }

  Future<void> _reset() async {
    final ok = await showDialog<bool>(
      context: context,
      builder: (c) => AlertDialog(
        title: const Text('تغيير لينك البث؟'),
        content: const Text('اللينك القديم هيبطل يشتغل عند أي حد معاه، ولازم تفتح اللينك الجديد.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(c, false), child: const Text('لأ')),
          FilledButton(onPressed: () => Navigator.pop(c, true), child: const Text('غيّره')),
        ],
      ),
    );
    if (ok != true) return;
    await widget.model.bridge.liveReset();
    setState(() {
      url = null;
      qr = null;
    });
    await _load();
    if (mounted) _snack(context, 'اتعمل لينك جديد');
  }

  @override
  Widget build(BuildContext context) {
    if (!enabled) return const SizedBox.shrink();
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            const Text(
              'امسح الكود من الموبايل التاني',
              textAlign: TextAlign.center,
              style: TextStyle(fontSize: 16, fontWeight: FontWeight.bold),
            ),
            const SizedBox(height: 4),
            const Text(
              'أو ابعت اللينك لنفسك. بيفتح في المتصفح من غير ما تنزّل حاجة.',
              textAlign: TextAlign.center,
              style: TextStyle(fontSize: 12, color: Fg.soft),
            ),
            const SizedBox(height: 10),
            Center(
              child: Container(
                width: 210,
                height: 210,
                padding: const EdgeInsets.all(8),
                color: Colors.white,
                alignment: Alignment.center,
                child: qr == null
                    ? const CircularProgressIndicator()
                    : Image.memory(qr!, filterQuality: FilterQuality.none),
              ),
            ),
            if (!running) ...[
              const SizedBox(height: 10),
              Container(
                padding: const EdgeInsets.all(10),
                decoration: BoxDecoration(
                  color: Fg.warn.withValues(alpha: 0.10),
                  borderRadius: BorderRadius.circular(10),
                ),
                child: const Text(
                  '⚠️ البث بيشتغل طول ما المراقبة شغالة. شغّل المراقبة من تبويب "مراقبة" الأول.',
                  style: TextStyle(fontSize: 13),
                ),
              ),
            ],
            const SizedBox(height: 10),
            Wrap(
              alignment: WrapAlignment.center,
              spacing: 8,
              runSpacing: 6,
              children: [
                FilledButton.icon(
                  onPressed: url == null
                      ? null
                      : () => widget.model.bridge.shareText('بث مباشر لكاميرا FlipGuard (متبعتش اللينك ده لحد):\n$url'),
                  icon: const Icon(Icons.share, size: 18),
                  label: const Text('ابعت اللينك'),
                ),
                OutlinedButton.icon(
                  onPressed: url == null ? null : () => widget.model.bridge.openUrl(url!),
                  icon: const Icon(Icons.open_in_browser, size: 18),
                  label: const Text('جرّبه هنا'),
                ),
                TextButton.icon(
                  onPressed: _reset,
                  icon: const Icon(Icons.autorenew, size: 18),
                  label: const Text('غيّر اللينك'),
                ),
              ],
            ),
          ],
        ),
      ),
    );
  }
}

/// Paste / test / remove the owner's Gemini API key.
/// Today's numbers, "make today's summary now", and the link for the PC archiver.
class _DayPackCard extends StatefulWidget {
  const _DayPackCard();

  @override
  State<_DayPackCard> createState() => _DayPackCardState();
}

class _DayPackCardState extends State<_DayPackCard> {
  final bridge = HubBridge.instance;
  Map<String, dynamic> st = {};
  Timer? _timer;

  @override
  void initState() {
    super.initState();
    _load();
    // Follow the encoder while it works.
    _timer = Timer.periodic(const Duration(seconds: 4), (_) => _load());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _load() async {
    try {
      final s = await bridge.packStatus();
      if (mounted) setState(() => st = s);
    } catch (_) {}
  }

  @override
  Widget build(BuildContext context) {
    final making = (st['making'] as String?) ?? '';
    final at = (st['todayPackAt'] as num?)?.toInt() ?? 0;
    final err = st['todayPackError'] as String?;
    final url = (st['pcUrl'] as String?) ?? '';
    String last = 'لسه ما اتعملش ملخص النهارده';
    if (at > 0) {
      final t = DateTime.fromMillisecondsSinceEpoch(at);
      final mb = ((st['todayPackMb'] as num?) ?? 0).toStringAsFixed(0);
      last = 'آخر ملخص ${t.hour}:${t.minute.toString().padLeft(2, '0')}: ${st['todayPackMin']} دقيقة، $mb ميجا';
      if (err != null) last += '\nمشكلة: $err';
    }
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text('النهارده: ${st['todayVisits'] ?? 0} زيارة، ${st['todayStretches'] ?? 0} مرة حد ظهر',
                style: const TextStyle(fontSize: 15, fontWeight: FontWeight.w600)),
            const SizedBox(height: 6),
            Text(making.isNotEmpty ? making : last, style: const TextStyle(fontSize: 13, color: Fg.soft)),
            const SizedBox(height: 10),
            FilledButton.icon(
              onPressed: making.isNotEmpty
                  ? null
                  : () async {
                      await bridge.packToday();
                      await Future.delayed(const Duration(milliseconds: 600));
                      _load();
                    },
              icon: making.isNotEmpty
                  ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Icon(Icons.movie_creation_outlined),
              label: Text(making.isNotEmpty ? 'بيجهز…' : 'اعمل ملخص النهارده دلوقتي'),
            ),
            if (url.isNotEmpty) ...[
              const SizedBox(height: 14),
              const Text('لينك برنامج الأرشيف على الكمبيوتر:', style: TextStyle(fontSize: 13)),
              const SizedBox(height: 4),
              Row(
                children: [
                  Expanded(
                    child: SelectableText(url, textDirection: TextDirection.ltr, style: const TextStyle(fontSize: 13)),
                  ),
                  IconButton(
                    tooltip: 'انسخ',
                    icon: const Icon(Icons.copy, size: 20),
                    onPressed: () {
                      Clipboard.setData(ClipboardData(text: url));
                      _snack(context, 'اتنسخ اللينك');
                    },
                  ),
                ],
              ),
              Text(st['serverOn'] == true ? '🟢 السيرفر شغال' : '⚪ السيرفر مقفول (شغّل "الكمبيوتر ياخد ملف كل يوم")',
                  style: const TextStyle(fontSize: 12, color: Fg.soft)),
            ],
          ],
        ),
      ),
    );
  }
}

class _GeminiKeyCard extends StatefulWidget {
  const _GeminiKeyCard();

  @override
  State<_GeminiKeyCard> createState() => _GeminiKeyCardState();
}

class _GeminiKeyCardState extends State<_GeminiKeyCard> {
  final bridge = HubBridge.instance;
  final ctrl = TextEditingController();
  Map<String, dynamic> info = {};
  bool busy = false;
  String? msg;

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    ctrl.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    final i = await bridge.geminiInfo();
    if (mounted) setState(() => info = i);
  }

  Future<void> _save(String key) async {
    setState(() {
      busy = true;
      msg = null;
    });
    final r = await bridge.geminiSaveKey(key);
    if (!mounted) return;
    msg = '${r['msg'] ?? ''}';
    if (r['ok'] == true) ctrl.clear();
    await _load();
    if (mounted) setState(() => busy = false);
  }

  @override
  Widget build(BuildContext context) {
    final has = info['hasKey'] == true;
    final small = const TextStyle(fontSize: 12, color: Fg.soft);
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(14),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Row(
              children: [
                Icon(has ? Icons.check_circle : Icons.key, color: has ? Fg.accent : Fg.warn),
                const SizedBox(width: 8),
                Expanded(
                  child: Text(
                    has ? 'مفتاح Gemini شغال' : 'حط مفتاح Gemini (مجاني)',
                    style: const TextStyle(fontSize: 14, fontWeight: FontWeight.bold),
                  ),
                ),
                if (has) TextButton(onPressed: busy ? null : () => _save(''), child: const Text('شيله')),
              ],
            ),
            if (has) ...[
              Padding(
                padding: const EdgeInsets.only(top: 4),
                child: Text('استخدمت الشهر ده: ${info['used'] ?? 0} من ${info['cap'] ?? 300}', style: small),
              ),
              const SizedBox(height: 8),
              OutlinedButton.icon(
                icon: const Icon(Icons.share_arrival_time_outlined, size: 17),
                label: const Text('توزيع المفتاح على كل الأجهزة المربوطة'),
                onPressed: busy
                    ? null
                    : () async {
                        setState(() => busy = true);
                        final d = await bridge.geminiDistributeAll();
                        if (!mounted) return;
                        setState(() {
                          busy = false;
                          msg = '${d['msg'] ?? ''}';
                        });
                      },
              ),
            ]
            else ...[
              const SizedBox(height: 6),
              Text('١. افتح Google AI Studio واعمل "Create API key".', style: small),
              Align(
                alignment: AlignmentDirectional.centerStart,
                child: TextButton.icon(
                  icon: const Icon(Icons.open_in_new, size: 16),
                  label: const Text('افتح AI Studio'),
                  onPressed: () => bridge.openUrl('https://aistudio.google.com/apikey'),
                ),
              ),
              TextField(
                controller: ctrl,
                style: const TextStyle(fontSize: 12),
                textDirection: TextDirection.ltr,
                decoration: const InputDecoration(labelText: '٢. الصق المفتاح هنا', isDense: true),
              ),
              const SizedBox(height: 8),
              SizedBox(
                width: double.infinity,
                child: FilledButton.icon(
                  icon: busy
                      ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.check),
                  label: const Text('جرّبه واحفظه'),
                  onPressed: busy ? null : () => _save(ctrl.text),
                ),
              ),
            ],
            if (msg != null && msg!.isNotEmpty)
              Padding(
                padding: const EdgeInsets.only(top: 8),
                child: Text(
                  msg!,
                  style: TextStyle(fontSize: 12, color: msg!.startsWith('✓') ? Fg.accent : Fg.warn),
                ),
              ),
          ],
        ),
      ),
    );
  }
}

/// One line saying what the zones are now.
/// Today's prayer times for the chosen city (worked out on the phone).
class _PrayerTimesCard extends StatelessWidget {
  final SettingsModel model;
  const _PrayerTimesCard({required this.model});

  @override
  Widget build(BuildContext context) {
    return FutureBuilder<String>(
      // Keyed by city so a new choice shows its own times.
      key: ValueKey(model.cctv['adhanCity']),
      future: model.bridge.prayerTimes(),
      builder: (c, snap) => Container(
        width: double.infinity,
        padding: const EdgeInsets.all(12),
        decoration: BoxDecoration(color: Fg.tint, borderRadius: BorderRadius.circular(12)),
        child: Text(snap.data ?? '...', style: const TextStyle(fontSize: 15, height: 1.6)),
      ),
    );
  }
}

class _ZonesSummary extends StatelessWidget {
  final SettingsModel model;
  const _ZonesSummary({required this.model});

  @override
  Widget build(BuildContext context) {
    final z = (model.cctv['zones'] as String?) ?? '';
    final n = z.split('').where((ch) => ch == '1').length;
    return Container(
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(color: Fg.tint, borderRadius: BorderRadius.circular(12)),
      child: Row(
        children: [
          Icon(n == 0 ? Icons.crop_free : Icons.grid_on, color: n == 0 ? Fg.soft : Fg.ok),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              n == 0 ? 'دلوقتي بيراقب الصورة كلها' : 'دلوقتي بيراقب $n مربع بس من الصورة',
              style: const TextStyle(fontSize: 13),
            ),
          ),
          if (n > 0)
            TextButton(
              onPressed: () => model.setKey(SStore.cctv, 'zones', ''),
              child: const Text('رجّعها الصورة كلها'),
            ),
        ],
      ),
    );
  }
}

class _WifiServerTile extends StatelessWidget {
  final SettingsModel model;
  const _WifiServerTile({required this.model});

  @override
  Widget build(BuildContext context) {
    return Card(
      child: SwitchListTile(
        title: const Text('افتح التسجيلات من المتصفح (نفس الواي فاي)', style: TextStyle(fontSize: 13)),
        subtitle: Text(
          model.serverRunning ? (model.serverUrl ?? '') : 'أي موبايل أو كمبيوتر على نفس الشبكة يفتح اللينك ويتفرج',
          style: const TextStyle(fontSize: 11, color: Fg.soft),
        ),
        value: model.serverRunning,
        onChanged: (v) async {
          final url = await model.bridge.toggleFileServer(v);
          model.serverRunning = v && url != null;
          model.serverUrl = url;
          model.changed();
        },
      ),
    );
  }
}
