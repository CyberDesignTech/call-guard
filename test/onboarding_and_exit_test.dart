import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite/sqflite.dart' as sqflite;
import 'package:sqflite_common_ffi/sqflite_ffi.dart' as ffi;

import 'package:call_guard/app/app.dart';
import 'package:call_guard/data/database_helper.dart';
import 'package:call_guard/l10n/strings_de.dart';
import 'package:call_guard/l10n/strings_en.dart';
import 'package:call_guard/l10n/strings_es.dart';
import 'package:call_guard/l10n/strings_fr.dart';
import 'package:call_guard/l10n/strings_pl.dart';
import 'package:call_guard/l10n/strings_uk.dart';

void main() {
  late DatabaseHelper database;
  late List<String> platformCalls;

  setUpAll(() {
    ffi.sqfliteFfiInit();
    sqflite.databaseFactory = ffi.databaseFactoryFfi;
  });

  setUp(() async {
    database = DatabaseHelper.forTesting();
    await database.initialize();
    platformCalls = [];
  });

  tearDown(() async {
    await database.getSettings();
    await database.close();
  });

  Future<void> settle(WidgetTester tester) async {
    for (var i = 0; i < 12; i++) {
      await tester.runAsync(
        () => Future<void>.delayed(const Duration(milliseconds: 60)),
      );
      await tester.pump(const Duration(milliseconds: 100));
    }
  }

  Future<void> pumpApp(
    WidgetTester tester, {
    bool onboardingDone = false,
  }) async {
    tester.view.physicalSize = const Size(420, 900);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
      SystemChannels.platform,
      (call) async {
        platformCalls.add(call.method);
        return null;
      },
    );
    addTearDown(
      () => tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(
        SystemChannels.platform,
        null,
      ),
    );
    await tester.runAsync(() async {
      await database.setSetting(DatabaseHelper.settingTermsAcceptedV1, true);
      if (onboardingDone) {
        await database.setSetting(DatabaseHelper.settingOnboardingCompleted, 1);
      }
    });
    await tester.pumpWidget(CallGuardApp(database: database));
    await settle(tester);
  }

  Future<String?> stored(WidgetTester tester, String key) async =>
      (await tester.runAsync(database.getSettings))?[key];

  Future<void> openSettingsSheet(WidgetTester tester) async {
    await tester.tap(find.byTooltip('Налаштування, мова та тема'));
    await tester.pumpAndSettle();
  }

  testWidgets('first launch shows the guide, pages through 4 steps and '
      'remembers completion', (tester) async {
    await pumpApp(tester);

    expect(find.byKey(const Key('onboarding-guide')), findsOneWidget);
    expect(find.text('100% офлайн-приватність'), findsOneWidget);
    expect(find.byKey(const Key('onboarding-skip')), findsOneWidget);
    expect(find.text('Далі'), findsOneWidget);

    for (var step = 1; step <= 3; step++) {
      await tester.tap(find.byKey(const Key('onboarding-next')));
      await tester.pumpAndSettle();
      expect(find.byKey(Key('onboarding-step-$step')), findsOneWidget);
    }
    // Last card: no "Skip", the primary button becomes "Get started".
    expect(find.text('Почати роботу'), findsOneWidget);
    expect(find.text('Пропустити'), findsNothing);

    await tester.tap(find.byKey(const Key('onboarding-next')));
    await settle(tester);
    expect(find.byKey(const Key('onboarding-guide')), findsNothing);
    expect(await stored(tester, 'onboarding_completed'), '1');

    // A new launch does not show the guide again.
    await tester.pumpWidget(const SizedBox.shrink());
    await tester.pumpWidget(CallGuardApp(database: database));
    await settle(tester);
    expect(find.byKey(const Key('onboarding-guide')), findsNothing);
  });

  testWidgets('skipping the guide also marks it completed', (tester) async {
    await pumpApp(tester);
    await tester.tap(find.byKey(const Key('onboarding-skip')));
    await settle(tester);
    expect(find.byKey(const Key('onboarding-guide')), findsNothing);
    expect(await stored(tester, 'onboarding_completed'), '1');
  });

  testWidgets('guide can be reopened from the settings menu', (tester) async {
    await pumpApp(tester, onboardingDone: true);
    expect(find.byKey(const Key('onboarding-guide')), findsNothing);

    await openSettingsSheet(tester);
    final tile = find.byKey(const Key('onboarding-menu-tile'));
    await tester.ensureVisible(tile);
    await tester.pumpAndSettle();
    expect(find.text('Короткий гід / Знайомство з додатком'), findsOneWidget);
    await tester.tap(tile);
    await tester.pumpAndSettle();

    expect(find.byKey(const Key('onboarding-guide')), findsOneWidget);
    expect(find.text('100% офлайн-приватність'), findsOneWidget);
  });

  testWidgets('system Back on the root screen asks before exiting', (
    tester,
  ) async {
    await pumpApp(tester, onboardingDone: true);

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('exit-confirm-dialog')), findsOneWidget);
    expect(find.text('Вийти з CallGate?'), findsOneWidget);
    expect(find.text('Залишитися'), findsOneWidget);
    expect(platformCalls, isNot(contains('SystemNavigator.pop')));

    await tester.tap(find.byKey(const Key('exit-dialog-stay')));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('exit-confirm-dialog')), findsNothing);
    expect(platformCalls, isNot(contains('SystemNavigator.pop')));

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    await tester.tap(find.byKey(const Key('exit-dialog-leave')));
    await tester.pumpAndSettle();
    expect(platformCalls, contains('SystemNavigator.pop'));
  });

  testWidgets('exit confirmation can be switched off in settings', (
    tester,
  ) async {
    await pumpApp(tester, onboardingDone: true);

    await openSettingsSheet(tester);
    final toggle = find.byKey(const Key('confirm-exit-switch'));
    await tester.ensureVisible(toggle);
    await tester.pumpAndSettle();
    expect(tester.widget<SwitchListTile>(toggle).value, isTrue);
    await tester.tap(toggle);
    await settle(tester);
    expect(tester.widget<SwitchListTile>(toggle).value, isFalse);
    expect(await stored(tester, 'confirm_exit_enabled'), '0');

    // Close the sheet, then Back leaves without the dialog.
    await tester.tapAt(const Offset(10, 10));
    await tester.pumpAndSettle();
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('exit-confirm-dialog')), findsNothing);
    expect(platformCalls, contains('SystemNavigator.pop'));
  });

  test('all 6 languages define the same keys, incl. the new UX strings', () {
    final dictionaries = <String, Map<String, String>>{
      'uk': stringsUk,
      'en': stringsEn,
      'pl': stringsPl,
      'de': stringsDe,
      'es': stringsEs,
      'fr': stringsFr,
    };
    final reference = stringsUk.keys.toSet();
    const newKeys = <String>[
      'onboardingSkip',
      'onboardingNext',
      'onboardingStart',
      'onboardingStep1Title',
      'onboardingStep1Body',
      'onboardingStep2Title',
      'onboardingStep2Body',
      'onboardingStep3Title',
      'onboardingStep3Body',
      'onboardingStep4Title',
      'onboardingStep4Body',
      'onboardingMenuTitle',
      'exitDialogTitle',
      'exitDialogBody',
      'exitDialogStay',
      'exitDialogLeave',
      'confirmExitTitle',
      'confirmExitSubtitle',
    ];
    dictionaries.forEach((language, strings) {
      expect(strings.keys.toSet(), reference, reason: '$language key set');
      expect(strings.length, stringsUk.length, reason: '$language count');
      for (final key in newKeys) {
        expect(strings[key], isNotNull, reason: '$language is missing $key');
        expect(strings[key]!.trim(), isNotEmpty, reason: '$language.$key');
      }
    });
  });
}
