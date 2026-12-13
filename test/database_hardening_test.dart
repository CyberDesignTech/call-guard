import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:sqflite/sqflite.dart' as sqflite;
import 'package:sqflite_common_ffi/sqflite_ffi.dart' as ffi;

import 'package:call_guard/data/database_helper.dart';

void main() {
  setUpAll(() {
    ffi.sqfliteFfiInit();
    sqflite.databaseFactory = ffi.databaseFactoryFfi;
  });

  test('deleted seed operator is not restored and WAL is enabled', () async {
    // sqflite_common_ffi resolves relative paths under .dart_tool, so use an
    // absolute temp directory that the cleanup really owns.
    final directory = Directory.systemTemp.createTempSync('callgate_db_');
    final path = '${directory.path}/call_guard.db';
    Future<void> cleanup() async {
      if (directory.existsSync()) directory.deleteSync(recursive: true);
    }

    await cleanup();
    addTearDown(cleanup);

    var database = DatabaseHelper.forTesting(databasePath: path);
    await database.initialize();
    final operators = await database.getOperators('UA');
    final kyivstar = operators.singleWhere(
      (row) => row['operator_name'] == '@operatorKyivstar',
    );
    await database.deleteOperator(kyivstar['id'] as int);
    await database.close();

    database = DatabaseHelper.forTesting(databasePath: path);
    await database.initialize();
    final reopened = await database.getOperators('UA');
    expect(
      reopened.where((row) => row['operator_name'] == '@operatorKyivstar'),
      isEmpty,
    );
    expect(
      reopened.where((row) => row['operator_name'] == '@operatorLifecell'),
      hasLength(1),
    );
    await database.close();

    final raw = await sqflite.openDatabase(path);
    final mode = await raw.rawQuery('PRAGMA journal_mode');
    expect((mode.first.values.first as String).toLowerCase(), 'wal');
    await raw.close();
  });
}
