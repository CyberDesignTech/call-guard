import 'dart:async';

import 'package:call_guard/data/database_helper.dart';
import 'package:call_guard/l10n/app_strings.dart';
import 'package:call_guard/screens/lists_page.dart';
import 'package:call_guard/screens/more_page.dart';
import 'package:call_guard/widgets/common/journal_card.dart';
import 'package:call_guard/widgets/reminder_card.dart';
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';

class _Database implements DatabaseHelper {
  List<Map<String, Object?>> logs = [];
  List<Map<String, Object?>> reminders = [];
  List<Map<String, Object?>> white = [];
  List<Map<String, Object?>> black = [];
  int logReads = 0;
  int reminderReads = 0;
  int ruleReads = 0;
  int countryReads = 0;
  Completer<void>? logGate;

  List<Map<String, Object?>> _copy(List<Map<String, Object?>> rows) =>
      rows.map((row) => Map<String, Object?>.of(row)).toList();

  @override
  Future<List<Map<String, Object?>>> getCallLogs({
    int limit = DatabaseHelper.callLogRetentionLimit,
  }) async {
    logReads++;
    final snapshot = _copy(logs);
    final gate = logGate;
    if (gate != null) await gate.future;
    return snapshot;
  }

  @override
  Future<List<Map<String, Object?>>> getReminders() async {
    reminderReads++;
    return _copy(reminders);
  }

  @override
  Future<List<Map<String, Object?>>> getPhoneRules(String listType) async {
    ruleReads++;
    return _copy(listType == 'white' ? white : black);
  }

  @override
  Future<List<Map<String, Object?>>> getCountries() async {
    countryReads++;
    return [];
  }

  @override
  Future<List<Map<String, Object?>>> getAllOperators() async => [];

  @override
  dynamic noSuchMethod(Invocation invocation) => super.noSuchMethod(invocation);
}

Map<String, Object?> _log(int id, {String name = ''}) => {
  'id': id,
  'phone': '123$id',
  'contact_name': name,
  'reason': 'blacklist',
  'timestamp': 1700000000000 - id,
};

Map<String, Object?> _reminder(int id) => {
  'id': id,
  'phone': '456$id',
  'contact_name': 'Reminder $id',
  'remind_at': 1800000000000 + id,
  'note': '',
  'is_done': 0,
};

void main() {
  const strings = AppStrings(AppLanguage.english);

  Widget more(_Database database, {int handled = 0, int journal = 0}) =>
      MaterialApp(
        home: MorePage(
          database: database,
          onSystemActionError: () {},
          strings: strings,
          isActive: true,
          statusIndicatorEnabled: false,
          onStatusIndicatorChanged: (_) {},
          callHandledRequest: handled,
          journalOpenRequest: journal,
        ),
      );

  testWidgets('call events refresh reminders and journal and coalesce reads', (
    tester,
  ) async {
    final database = _Database()
      ..logs = [_log(1, name: 'Before')]
      ..logGate = Completer<void>();
    await tester.pumpWidget(more(database, journal: 1));
    await tester.pump();
    expect(database.logReads, 1);
    database.logs = [_log(1, name: 'After')];
    database.reminders = [_reminder(1)];
    await tester.pumpWidget(more(database, journal: 1, handled: 1));
    await tester.pumpWidget(more(database, journal: 1, handled: 2));
    database.logGate!.complete();
    database.logGate = null;
    await tester.pump();
    await tester.pump();
    expect(database.logReads, 2);
    expect(find.text('After'), findsOneWidget);
    expect(database.reminderReads, greaterThanOrEqualTo(2));
    await tester.pumpWidget(more(database, handled: 2));
    await tester.tap(find.text(strings.call('remindersSegment')));
    await tester.pumpAndSettle();
    await tester.scrollUntilVisible(
      find.text('Reminder 1'),
      200,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.text('Reminder 1'), findsOneWidget);
  });

  testWidgets('foreground polling observes journal edits and deletions', (
    tester,
  ) async {
    final database = _Database()
      ..logs = [_log(1, name: 'First'), _log(2, name: 'Before')];
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpWidget(more(database, journal: 1));
    await tester.pumpAndSettle();
    expect(find.text('Before'), findsOneWidget);

    database.logs = [_log(1, name: 'First'), _log(2, name: 'Edited')];
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    expect(find.text('Edited'), findsOneWidget);

    database.logs = [_log(1, name: 'First')];
    await tester.pump(const Duration(seconds: 2));
    await tester.pumpAndSettle();
    expect(find.text('Edited'), findsNothing);
  });

  testWidgets('journal and reminder cards are built lazily', (tester) async {
    final database = _Database()
      ..logs = List.generate(100, (index) => _log(index))
      ..reminders = List.generate(100, _reminder);
    await tester.pumpWidget(more(database, journal: 1));
    await tester.pumpAndSettle();
    expect(find.byType(JournalCard).evaluate().length, lessThan(100));
    await tester.scrollUntilVisible(
      find.text('12399'),
      500,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.text('12399'), findsOneWidget);

    await tester.pumpWidget(more(database));
    await tester.scrollUntilVisible(
      find.text(strings.call('remindersSegment')),
      -500,
      scrollable: find.byType(Scrollable).first,
    );
    await tester.tap(find.text(strings.call('remindersSegment')));
    await tester.pumpAndSettle();
    expect(find.byType(ReminderCard).evaluate().length, lessThan(100));
    await tester.scrollUntilVisible(
      find.text('Reminder 99'),
      500,
      scrollable: find.byType(Scrollable).first,
    );
    expect(find.text('Reminder 99'), findsOneWidget);
  });

  testWidgets('list call event reloads rules without refreshing countries', (
    tester,
  ) async {
    final database = _Database();
    Widget page(int handled) => MaterialApp(
      home: ListsPage(
        database: database,
        onCountriesUnavailable: () {},
        strings: strings,
        isActive: true,
        protectionEnabled: true,
        callHandledRequest: handled,
      ),
    );
    await tester.pumpWidget(page(0));
    await tester.pumpAndSettle();
    final countryReads = database.countryReads;
    final ruleReads = database.ruleReads;
    database.white = [
      {
        'id': 1,
        'phone': '555123',
        'label': 'Native action',
        'list_type': 'white',
        'expires_at': null,
      },
    ];
    await tester.pumpWidget(page(1));
    await tester.pumpAndSettle();
    expect(database.ruleReads, greaterThan(ruleReads));
    expect(database.countryReads, countryReads);
    expect(find.text('Native action'), findsOneWidget);
  });
}
