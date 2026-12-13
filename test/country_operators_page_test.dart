import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite/sqflite.dart' as sqflite;
import 'package:sqflite_common_ffi/sqflite_ffi.dart' as ffi;

import 'package:call_guard/data/database_helper.dart';
import 'package:call_guard/data/country_text_utils.dart';
import 'package:call_guard/data/world_countries.dart';
import 'package:call_guard/l10n/app_strings.dart';
import 'package:call_guard/models/country_models.dart';
import 'package:call_guard/screens/country_operators_page.dart';

void main() {
  late DatabaseHelper database;

  setUpAll(() {
    ffi.sqfliteFfiInit();
    sqflite.databaseFactory = ffi.databaseFactoryFfi;
  });

  setUp(() async {
    database = DatabaseHelper.forTesting();
    await tester_runAsyncInit(database);
  });
  tearDown(() => database.close());

  Future<GlobalKey<CountryOperatorsPageState>> pump(
    WidgetTester tester,
    AppLanguage language,
  ) async {
    tester.view.physicalSize = const Size(420, 1600);
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.resetPhysicalSize);
    addTearDown(tester.view.resetDevicePixelRatio);
    final key = GlobalKey<CountryOperatorsPageState>();
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: CountryOperatorsPage(
            key: key,
            database: database,
            strings: AppStrings(language),
            onCountriesUnavailable: () {},
          ),
        ),
      ),
    );
    for (var i = 0; i < 20; i++) {
      await tester.runAsync(
        () => Future<void>.delayed(const Duration(milliseconds: 50)),
      );
      await tester.pump(const Duration(milliseconds: 50));
    }
    return key;
  }

  testWidgets('world country row offers 3 states and allowed is an active '
      'filter', (tester) async {
    await tester.runAsync(() => database.updateCountryAction('JP', 'allow'));
    await pump(tester, AppLanguage.english);

    expect(find.text('ACTIVE COUNTRY FILTERS'), findsOneWidget);
    expect(find.byKey(const Key('world-country-JP-active')), findsOneWidget);
    expect(find.byKey(const Key('world-country-JP-all')), findsNothing);
    // No two-position Switch remains for world countries.
    expect(find.byType(Switch), findsNothing);
  });

  testWidgets('world country popup lists default, allow and block', (
    tester,
  ) async {
    await pump(tester, AppLanguage.english);
    final row = find.byKey(const Key('world-country-JP-all'));
    await tester.scrollUntilVisible(
      row,
      300,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(
      find.descendant(
        of: row,
        matching: find.byType(PopupMenuButton<RuleState>),
      ),
    );
    await tester.pumpAndSettle();
    expect(find.byType(PopupMenuItem<RuleState>), findsNWidgets(3));
    expect(find.text('Allow the whole country'), findsOneWidget);
    expect(find.text('Block the whole country'), findsOneWidget);
  });

  testWidgets('add dialog country picker is searchable and sorted for uk', (
    tester,
  ) async {
    final key = await pump(tester, AppLanguage.ukrainian);
    unawaited_(key.currentState!.showAddOperatorDialog());
    await tester.pumpAndSettle();

    await tester.tap(find.byKey(const Key('add-operator-country-field')));
    await tester.pumpAndSettle();
    final pickerTiles = tester
        .widgetList<ListTile>(
          find.byWidgetPredicate(
            (widget) =>
                widget is ListTile &&
                widget.key.toString().contains('country-picker-'),
          ),
        )
        .toList();
    expect(pickerTiles.length, greaterThan(10));
    // Rendered order must equal the Ukrainian alphabetical order.
    final shown = pickerTiles
        .map((tile) => (tile.key! as ValueKey<String>).value.split('-').last)
        .toList();
    final byIso = {for (final c in worldCountries) c.isoCode: c};
    final expectedIsoOrder = [...shown]
      ..sort(
        (a, b) => compareLocalizedNames(
          byIso[a]!.nameFor(AppLanguage.ukrainian),
          byIso[b]!.nameFor(AppLanguage.ukrainian),
          'uk',
        ),
      );
    expect(shown.take(30).toList(), expectedIsoOrder.take(30).toList());

    await tester.enterText(
      find.byKey(const Key('country-picker-search')),
      '+81',
    );
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('country-picker-JP')), findsOneWidget);
    expect(find.byKey(const Key('country-picker-UA')), findsNothing);
  });

  testWidgets('invalid or duplicate prefixes are rejected in the add dialog', (
    tester,
  ) async {
    final key = await pump(tester, AppLanguage.english);
    unawaited_(key.currentState!.showAddOperatorDialog());
    await tester.pumpAndSettle();

    final fields = find.byType(TextField);
    await tester.enterText(fields.at(0), 'Custom');
    await tester.enterText(
      find.byKey(const Key('add-operator-prefixes-field')),
      '73, +380 73',
    );
    await tester.tap(find.byType(FilledButton));
    await tester.pumpAndSettle();
    expect(find.text('Prefixes must not repeat'), findsOneWidget);

    await tester.enterText(
      find.byKey(const Key('add-operator-prefixes-field')),
      '7x',
    );
    await tester.tap(find.byType(FilledButton));
    await tester.pumpAndSettle();
    expect(
      find.text('Enter digits only, for example 73 or +380 73'),
      findsOneWidget,
    );
  });

  testWidgets('added +380 73 block shows on the lifecell prefix chip', (
    tester,
  ) async {
    await tester.runAsync(
      () => database.insertOperator(
        countryIso: 'UA',
        name: 'Custom 73',
        prefixes: const ['73'],
        action: 'block',
      ),
    );
    await pump(tester, AppLanguage.english);
    await tester.tap(find.text('Ukraine').first);
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('prefix-chip-UA-73-blocked')), findsWidgets);
    expect(find.byKey(const Key('prefix-chip-UA-63-neutral')), findsWidgets);
  });

  testWidgets('changing an individual prefix rule refreshes chips instantly', (
    tester,
  ) async {
    await tester.runAsync(
      () => database.insertOperator(
        countryIso: 'UA',
        name: 'Custom 73',
        prefixes: const ['73'],
        action: 'block',
      ),
    );
    await pump(tester, AppLanguage.english);
    await tester.tap(find.text('Ukraine').first);
    await tester.pumpAndSettle();

    final blockedChip = find.byKey(const Key('prefix-chip-UA-73-blocked'));
    final neutralChip = find.byKey(const Key('prefix-chip-UA-73-neutral'));
    final allowedChip = find.byKey(const Key('prefix-chip-UA-73-allowed'));
    // lifecell chip and the custom rule's own chip are both red.
    expect(blockedChip, findsNWidgets(2));
    expect(neutralChip, findsNothing);

    final customRow = find
        .ancestor(of: find.text('Custom 73'), matching: find.byType(Row))
        .first;
    final menu = find.descendant(
      of: customRow,
      matching: find.byType(PopupMenuButton<RuleState>),
    );

    Future<void> choose(String label) async {
      await tester.tap(menu);
      await tester.pumpAndSettle();
      await tester.tap(find.text(label).last);
      await tester.pump();
    }

    // blocked -> neutral: no reload, no extra await on the database.
    await choose('Neutral');
    expect(blockedChip, findsNothing);
    expect(neutralChip, findsNWidgets(2));
    expect(
      find.descendant(of: customRow, matching: find.text('Neutral')),
      findsOneWidget,
    );
    expect(
      find.descendant(
        of: neutralChip.first,
        matching: find.byIcon(Icons.block_rounded),
      ),
      findsNothing,
    );

    // neutral -> allowed turns both chips green with the allowed icon.
    await choose('Allowed');
    expect(neutralChip, findsNothing);
    expect(allowedChip, findsNWidgets(2));
    expect(
      find.descendant(
        of: allowedChip.first,
        matching: find.byIcon(Icons.check_circle_outline_rounded),
      ),
      findsOneWidget,
    );

    // allowed -> blocked returns to red; persisted value matches the UI.
    await choose('Blocked');
    expect(blockedChip, findsNWidgets(2));
    expect(allowedChip, findsNothing);
    await tester.runAsync(() async {
      await Future<void>.delayed(const Duration(milliseconds: 100));
      final row = (await database.getOperators('UA'))
          .singleWhere((r) => r['operator_name'] == 'Custom 73');
      expect(row['action'], 'block');
    });
  });
}

void unawaited_(Future<void> future) {}

Future<void> tester_runAsyncInit(DatabaseHelper database) =>
    database.initialize();
