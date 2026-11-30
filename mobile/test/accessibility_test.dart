import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:mara/app/root.dart';
import 'package:mara/l10n/gen/app_localizations.dart';

import 'support/fakes.dart';

/// MARA Stage 11 (M-NF-11): the main screens meet Flutter's accessibility guidelines (tap targets
/// of at least 48 × 48 dp on Android and 44 × 44 pt on iOS, every tappable element labelled for
/// TalkBack and VoiceOver, text contrast) and stay usable with the system font at 200 %.
/// The manual TalkBack/VoiceOver pass on the reference devices is in docs/mara/go-live.md.
void main() {
  late TestDevice device;
  final me = FakeServer.user['userId']!;
  const wo = '0193a5f0-0000-7000-8000-00000000b001';

  setUp(() => device = TestDevice());
  tearDown(() => device.files.dir.deleteSync(recursive: true));

  Widget app(double textScale) => ProviderScope(
    overrides: device.overrides,
    retry: (_, _) => null,
    child: MediaQuery(
      data: MediaQueryData(textScaler: TextScaler.linear(textScale), size: const Size(400, 1600)),
      child: MaterialApp(
        locale: const Locale('de'),
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        builder: (context, child) => MediaQuery(
          data: MediaQuery.of(context).copyWith(textScaler: TextScaler.linear(textScale)),
          child: child!,
        ),
        home: const MaraRoot(),
      ),
    ),
  );

  void officeData() {
    final today = DateTime.now();
    device.syncServer
      ..officeWrite('customer', 'c1', {
        'name': 'Familie Brandt',
        'street': 'Lindenweg 3',
        'postalCode': '04109',
        'city': 'Leipzig',
        'phone': '+49 341 123456',
      })
      ..officeWrite('staff_member', me, {'displayName': 'Anna Geselle', 'role': 'TECHNICIAN'})
      ..officeWrite('checklist_template', 't1', {
        'name': 'Wartung',
        'items': [
          {'key': 'wasser', 'label': 'Wasser abgestellt', 'kind': 'YES_NO', 'required': true},
        ],
        'archived': false,
      })
      ..officeWrite('work_order', wo, {
        'title': 'Heizung warten',
        'status': 'PLANNED',
        'customerId': 'c1',
        'assigneeIds': [me],
        'checklistTemplateId': 't1',
        'plannedFrom': DateTime(today.year, today.month, today.day, 9).toUtc().toIso8601String(),
      });
  }

  Future<void> signIn(WidgetTester tester, double textScale) async {
    await tester.binding.setSurfaceSize(const Size(400, 1600));
    addTearDown(() => tester.binding.setSurfaceSize(null));
    officeData();
    await tester.pumpWidget(app(textScale));
    await tester.pumpAndSettle();
    device.server.routes['POST /api/v1/mobile/auth/device-login'] = (_) =>
        FakeServer.json(FakeServer.session());
    await tester.enterText(find.byKey(const Key('email')), 'anna@example.test');
    await tester.enterText(find.byKey(const Key('password')), 'ein langer Satz');
    await tester.tap(find.text('Weiter'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('pin')), '482913');
    await tester.enterText(find.byKey(const Key('pin-repeat')), '482913');
    await tester.tap(find.text('PIN speichern'));
    await tester.pumpAndSettle();
  }

  Future<void> meetsGuidelines(WidgetTester tester, String screen) async {
    for (final (name, guideline) in [
      ('Android tap targets', androidTapTargetGuideline),
      ('iOS tap targets', iOSTapTargetGuideline),
      ('labelled tap targets', labeledTapTargetGuideline),
      ('text contrast', textContrastGuideline),
    ]) {
      await expectLater(tester, meetsGuideline(guideline), reason: '$screen: $name');
    }
  }

  testWidgets('work order list, work order and report meet the guidelines', (tester) async {
    final semantics = tester.ensureSemantics();
    await signIn(tester, 1);
    await meetsGuidelines(tester, 'work order list');
    await tester.tap(find.text('Heizung warten'));
    await tester.pumpAndSettle();
    await meetsGuidelines(tester, 'work order');
    await tester.tap(find.byKey(const Key('open-report')));
    await tester.pumpAndSettle();
    await meetsGuidelines(tester, 'report');
    await tester.pump(const Duration(seconds: 3));
    await tester.pumpAndSettle();
    semantics.dispose();
  });

  testWidgets('with the system font at 200 % nothing overflows', (tester) async {
    await signIn(tester, 2);
    expect(tester.takeException(), isNull, reason: 'sign-in and work order list');
    expect(find.text('Heizung warten'), findsOneWidget);
    await tester.tap(find.text('Heizung warten'));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull, reason: 'work order');
    await tester.tap(find.byKey(const Key('open-report')));
    await tester.pumpAndSettle();
    expect(tester.takeException(), isNull, reason: 'report');
    await tester.pump(const Duration(seconds: 3));
    await tester.pumpAndSettle();
  });
}
