package com.wepr.callguard

import android.content.Context
import android.database.sqlite.SQLiteDatabase

/**
 * Process-wide singleton for the SQLite file shared with Flutter's sqflite layer.
 *
 * The database stays open for the lifetime of the process so call screening,
 * reminders and notifications do not reopen it for every read/write.
 */
object CallGuardDatabase {
    private const val NATIVE_MIGRATION_VERSION = 1
    private const val MIGRATION_TABLE = "call_guard_native_migrations"
    @Volatile
    private var instance: SQLiteDatabase? = null

    /** Opens the shared database and applies idempotent native compatibility work. */
    fun open(context: Context): SQLiteDatabase {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: openDatabase(context.applicationContext).also { instance = it }
        }
    }

    /** Runs a block against the process-wide database connection. */
    fun <T> withDatabase(context: Context, block: (SQLiteDatabase) -> T): T =
        block(open(context))

    /** Closes the process singleton so database tests can isolate their fixtures. */
    internal fun closeForTesting() {
        synchronized(this) {
            instance?.close()
            instance = null
        }
    }

    /** Reads settings once so one screening pass can share a consistent snapshot. */
    fun readSettings(context: Context): Map<String, String> =
        withDatabase(context) { database ->
            val settings = HashMap<String, String>()
            database.rawQuery(
                "SELECT `${DbContract.AppSettings.KEY}`, `${DbContract.AppSettings.VALUE}` " +
                    "FROM ${DbContract.AppSettings.TABLE}",
                null,
            ).use { cursor ->
                val keyColumn = cursor.getColumnIndexOrThrow(DbContract.AppSettings.KEY)
                val valueColumn = cursor.getColumnIndexOrThrow(DbContract.AppSettings.VALUE)
                while (cursor.moveToNext()) {
                    settings[cursor.getString(keyColumn)] =
                        cursor.getString(valueColumn).orEmpty()
                }
            }
            settings
        }

    private fun openDatabase(appContext: Context): SQLiteDatabase {
        // sqflite's Android getDatabasesPath() resolves to Context.getDatabasePath().
        val databaseFile = appContext.getDatabasePath(DbContract.DATABASE_NAME)
        check(databaseFile.isFile) { "Call Guard database does not exist" }
        val database = SQLiteDatabase.openDatabase(
            databaseFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        try {
            database.rawQuery("PRAGMA busy_timeout = ${DbContract.BUSY_TIMEOUT_MS}", null).use { }
            if (!migrationsCurrent(database)) {
                // Flutter owns user_version. The native marker is committed only
                // after all compatibility work, and invalidated by schema changes.
                database.beginTransaction()
                try {
                    if (!migrationsCurrent(database)) {
                        ensureRepeatColumns(database)
                        ensureCallLogContactNameColumn(database)
                        ensurePhoneRuleExpiresAtColumn(database)
                        ensureCountryAreaCodesColumn(database)
                        migrateLegacyStatusTraySettings(database)
                        ensureCallbackSettings(database)
                        ensureFixedLineOperators(database)
                        ensureSpainFranceCatalog(database)
                        ensureIndexes(database)
                        database.execSQL(
                            "CREATE TABLE IF NOT EXISTS $MIGRATION_TABLE " +
                                "(id INTEGER PRIMARY KEY, native_version INTEGER NOT NULL, " +
                                "flutter_version INTEGER NOT NULL, schema_version INTEGER NOT NULL)",
                        )
                        database.execSQL(
                            "INSERT OR REPLACE INTO $MIGRATION_TABLE " +
                                "(id, native_version, flutter_version, schema_version) VALUES (1, ?, ?, ?)",
                            arrayOf(NATIVE_MIGRATION_VERSION, pragmaVersion(database, "user_version"),
                                pragmaVersion(database, "schema_version")),
                        )
                    }
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            return database
        } catch (error: Exception) {
            database.close()
            throw error
        }
    }

    private fun pragmaVersion(database: SQLiteDatabase, pragma: String): Int =
        database.rawQuery("PRAGMA $pragma", null).use { cursor ->
            check(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private fun migrationsCurrent(database: SQLiteDatabase): Boolean {
        val schemaVersion = pragmaVersion(database, "schema_version")
        val flutterVersion = pragmaVersion(database, "user_version")
        val hasMarker = database.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(MIGRATION_TABLE),
        ).use { it.moveToFirst() }
        if (!hasMarker) return false
        val current = database.rawQuery(
            "SELECT 1 FROM $MIGRATION_TABLE WHERE id = 1 AND native_version = ? " +
                "AND flutter_version = ? AND schema_version = ?",
            arrayOf(NATIVE_MIGRATION_VERSION.toString(), flutterVersion.toString(), schemaVersion.toString()),
        ).use { it.moveToFirst() }
        return current && schemaVersion == pragmaVersion(database, "schema_version") &&
            flutterVersion == pragmaVersion(database, "user_version")
    }

    private fun ensureIndexes(database: SQLiteDatabase) {
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_phone_rules_list_expires " +
                "ON ${DbContract.PhoneRules.TABLE}(" +
                "${DbContract.PhoneRules.LIST_TYPE}, ${DbContract.PhoneRules.EXPIRES_AT})",
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_phone_rules_list_phone " +
                "ON ${DbContract.PhoneRules.TABLE}(" +
                "${DbContract.PhoneRules.LIST_TYPE}, ${DbContract.PhoneRules.PHONE})",
        )
        if (!operatorIndexIsCompatible(database)) {
            database.execSQL("DROP INDEX IF EXISTS idx_operator_rules_country_id")
        }
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_operator_rules_country_id " +
                "ON ${DbContract.OperatorRules.TABLE}(" +
                "${DbContract.OperatorRules.COUNTRY_ISO}, ${DbContract.OperatorRules.ID})",
        )
        database.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_call_logs_reason_ts " +
                "ON ${DbContract.CallLogs.TABLE}(" +
                "${DbContract.CallLogs.REASON}, ${DbContract.CallLogs.TIMESTAMP})",
        )
    }

    private fun operatorIndexIsCompatible(database: SQLiteDatabase): Boolean {
        val compatibleFlags = database.rawQuery(
            "PRAGMA index_list(${DbContract.OperatorRules.TABLE})",
            null,
        ).use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            val unique = cursor.getColumnIndexOrThrow("unique")
            val partial = cursor.getColumnIndexOrThrow("partial")
            var matches = false
            while (cursor.moveToNext()) {
                if (cursor.getString(name) == "idx_operator_rules_country_id") {
                    matches = cursor.getInt(unique) == 0 && cursor.getInt(partial) == 0
                    break
                }
            }
            matches
        }
        if (!compatibleFlags) return false
        return database.rawQuery("PRAGMA index_xinfo(idx_operator_rules_country_id)", null).use { cursor ->
            val name = cursor.getColumnIndexOrThrow("name")
            val key = cursor.getColumnIndexOrThrow("key")
            val desc = cursor.getColumnIndexOrThrow("desc")
            val collation = cursor.getColumnIndexOrThrow("coll")
            val columns = mutableListOf<String>()
            while (cursor.moveToNext()) {
                if (cursor.getInt(key) == 0) continue
                if (cursor.isNull(name) || cursor.getInt(desc) != 0 ||
                    !cursor.getString(collation).equals("BINARY", ignoreCase = true)
                ) return@use false
                columns.add(cursor.getString(name))
            }
            columns == listOf(DbContract.OperatorRules.COUNTRY_ISO, DbContract.OperatorRules.ID)
        }
    }

    /** Adds columns introduced after the first release. */
    private fun ensureRepeatColumns(database: SQLiteDatabase) {
        val columns = tableColumns(database, DbContract.CallReminders.TABLE)
        if (DbContract.CallReminders.REPEAT_TYPE !in columns) {
            database.execSQL(
                "ALTER TABLE ${DbContract.CallReminders.TABLE} ADD COLUMN " +
                    "${DbContract.CallReminders.REPEAT_TYPE} TEXT NOT NULL DEFAULT 'none'",
            )
        }
        if (DbContract.CallReminders.REPEAT_INTERVAL !in columns) {
            database.execSQL(
                "ALTER TABLE ${DbContract.CallReminders.TABLE} ADD COLUMN " +
                    "${DbContract.CallReminders.REPEAT_INTERVAL} INTEGER NOT NULL DEFAULT 1",
            )
        }
        if (DbContract.CallReminders.LAST_FIRED_AT !in columns) {
            database.execSQL(
                "ALTER TABLE ${DbContract.CallReminders.TABLE} ADD COLUMN " +
                    "${DbContract.CallReminders.LAST_FIRED_AT} INTEGER",
            )
        }
        if (DbContract.CallReminders.CREATED_AT !in columns) {
            database.execSQL(
                "ALTER TABLE ${DbContract.CallReminders.TABLE} ADD COLUMN " +
                    "${DbContract.CallReminders.CREATED_AT} INTEGER NOT NULL DEFAULT 0",
            )
        }
    }

    private fun ensureCallbackSettings(database: SQLiteDatabase) {
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS ${DbContract.AppSettings.TABLE} (" +
                "${DbContract.AppSettings.KEY} TEXT PRIMARY KEY, " +
                "${DbContract.AppSettings.VALUE} TEXT NOT NULL)",
        )
        callbackSettingDefaults.forEach { (key, value) ->
            database.insertWithOnConflict(
                DbContract.AppSettings.TABLE,
                null,
                android.content.ContentValues().apply {
                    put(DbContract.AppSettings.KEY, key)
                    put(DbContract.AppSettings.VALUE, value)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
    }

    private fun ensureCallLogContactNameColumn(database: SQLiteDatabase) {
        val columns = tableColumns(database, DbContract.CallLogs.TABLE)
        if (columns.isNotEmpty() && DbContract.CallLogs.CONTACT_NAME !in columns) {
            database.execSQL(
                "ALTER TABLE ${DbContract.CallLogs.TABLE} ADD COLUMN " +
                    "${DbContract.CallLogs.CONTACT_NAME} TEXT",
            )
        }
    }

    private fun ensurePhoneRuleExpiresAtColumn(database: SQLiteDatabase) {
        val columns = tableColumns(database, DbContract.PhoneRules.TABLE)
        if (columns.isNotEmpty() && DbContract.PhoneRules.EXPIRES_AT !in columns) {
            database.execSQL(
                "ALTER TABLE ${DbContract.PhoneRules.TABLE} ADD COLUMN " +
                    "${DbContract.PhoneRules.EXPIRES_AT} INTEGER",
            )
        }
    }

    private fun ensureCountryAreaCodesColumn(database: SQLiteDatabase) {
        val columns = tableColumns(database, DbContract.CountryRules.TABLE)
        if (columns.isNotEmpty() && DbContract.CountryRules.AREA_CODES !in columns) {
            database.execSQL(
                "ALTER TABLE ${DbContract.CountryRules.TABLE} ADD COLUMN " +
                    "${DbContract.CountryRules.AREA_CODES} TEXT NOT NULL DEFAULT ''",
            )
        }
    }

    private fun tableColumns(database: SQLiteDatabase, table: String): Set<String> {
        val columns = mutableSetOf<String>()
        database.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameColumn = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                columns.add(cursor.getString(nameColumn))
            }
        }
        return columns
    }

    /**
     * Copies the pre-1.9 status indicator preference onto the smart tray keys.
     * An explicitly disabled legacy tray becomes a user override.
     */
    private fun migrateLegacyStatusTraySettings(database: SQLiteDatabase) {
        val hasSettingsTable = database.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(DbContract.AppSettings.TABLE),
        ).use { it.moveToFirst() }
        if (!hasSettingsTable) return
        val legacyEnabled = database.rawQuery(
            "SELECT ${DbContract.AppSettings.VALUE} FROM ${DbContract.AppSettings.TABLE} " +
                "WHERE ${DbContract.AppSettings.KEY} = ? LIMIT 1",
            arrayOf(DbContract.SettingKeys.LEGACY_STATUS_INDICATOR_ENABLED),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) == "true" else null
        } ?: return
        fun insertIfMissing(key: String, value: Boolean) {
            database.insertWithOnConflict(
                DbContract.AppSettings.TABLE,
                null,
                android.content.ContentValues().apply {
                    put(DbContract.AppSettings.KEY, key)
                    put(DbContract.AppSettings.VALUE, value.toString())
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
        insertIfMissing(DbContract.SettingKeys.STATUS_TRAY_ICON_ENABLED, legacyEnabled)
        insertIfMissing(DbContract.SettingKeys.STATUS_TRAY_USER_OVERRIDDEN, !legacyEnabled)
        database.delete(
            DbContract.AppSettings.TABLE,
            "${DbContract.AppSettings.KEY} = ?",
            arrayOf(DbContract.SettingKeys.LEGACY_STATUS_INDICATOR_ENABLED),
        )
    }

    private fun ensureFixedLineOperators(database: SQLiteDatabase) {
        val defaults = listOf(
            FixedLineOperator("UA", "@operatorUkrtelecom", "44"),
            FixedLineOperator("PL", "@operatorWarsawLandline", "22"),
            FixedLineOperator("DE", "@operatorBerlinLandline", "30"),
            FixedLineOperator("GB", "@operatorLondonLandline", "20"),
            FixedLineOperator("US", "@operatorNewYorkLandline", "212"),
        )
        defaults.forEach { operator ->
            val countryExists = database.rawQuery(
                "SELECT 1 FROM ${DbContract.CountryRules.TABLE} " +
                    "WHERE ${DbContract.CountryRules.ISO_CODE} = ? LIMIT 1",
                arrayOf(operator.countryIso),
            ).use { it.moveToFirst() }
            if (!countryExists) return@forEach
            val exists = database.rawQuery(
                "SELECT 1 FROM ${DbContract.OperatorRules.TABLE} " +
                    "WHERE ${DbContract.OperatorRules.OPERATOR_NAME} = ? LIMIT 1",
                arrayOf(operator.name),
            ).use { it.moveToFirst() }
            if (!exists) {
                database.insert(
                    DbContract.OperatorRules.TABLE,
                    null,
                    android.content.ContentValues().apply {
                        put(DbContract.OperatorRules.COUNTRY_ISO, operator.countryIso)
                        put(DbContract.OperatorRules.OPERATOR_NAME, operator.name)
                        put(DbContract.OperatorRules.PREFIXES, operator.prefix)
                        put(DbContract.OperatorRules.ACTION, "neutral")
                    },
                )
            }
        }
    }

    /** Seed the new catalog entries without overwriting a user's saved actions. */
    private fun ensureSpainFranceCatalog(database: SQLiteDatabase) {
        val countries = listOf(
            CountrySeed("ES", "+34", "countrySpain"),
            CountrySeed("FR", "+33", "countryFrance"),
        )
        countries.forEach { country ->
            database.insertWithOnConflict(
                DbContract.CountryRules.TABLE,
                null,
                android.content.ContentValues().apply {
                    put(DbContract.CountryRules.ISO_CODE, country.isoCode)
                    put(DbContract.CountryRules.DIAL_CODE, country.dialCode)
                    put("name_key", country.nameKey)
                    put(DbContract.CountryRules.ACTION, "neutral")
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }

        val operators = listOf(
            CatalogOperator("ES", "@operatorMovistarES", "60,61,62"),
            CatalogOperator("ES", "@operatorVodafoneES", "63,64,65"),
            CatalogOperator("ES", "@operatorOrangeES", "66,67"),
            CatalogOperator("ES", "@operatorYoigo", "68,69,71,72,73,74"),
            CatalogOperator("ES", "@operatorMadridLandline", "91"),
            CatalogOperator("FR", "@operatorOrangeFR", "60,61,62,70,71,72"),
            CatalogOperator("FR", "@operatorSFR", "63,64,65,73,74,75"),
            CatalogOperator("FR", "@operatorBouygues", "66,67,76,77"),
            CatalogOperator(
                "FR",
                "@operatorFreeMobile",
                "68,69,78,79,695,696,757,758,759,780,781,782,783,784,785,786,787,788,789",
            ),
            CatalogOperator("FR", "@operatorParisLandline", "1"),
        )
        operators.forEach { operator ->
            val countryExists = database.rawQuery(
                "SELECT 1 FROM ${DbContract.CountryRules.TABLE} " +
                    "WHERE ${DbContract.CountryRules.ISO_CODE} = ? LIMIT 1",
                arrayOf(operator.countryIso),
            ).use { it.moveToFirst() }
            if (!countryExists) return@forEach
            val operatorExists = database.rawQuery(
                "SELECT 1 FROM ${DbContract.OperatorRules.TABLE} " +
                    "WHERE ${DbContract.OperatorRules.OPERATOR_NAME} = ? LIMIT 1",
                arrayOf(operator.name),
            ).use { it.moveToFirst() }
            if (operatorExists) return@forEach
            database.insertWithOnConflict(
                DbContract.OperatorRules.TABLE,
                null,
                android.content.ContentValues().apply {
                    put(DbContract.OperatorRules.COUNTRY_ISO, operator.countryIso)
                    put(DbContract.OperatorRules.OPERATOR_NAME, operator.name)
                    put(DbContract.OperatorRules.PREFIXES, operator.prefixes)
                    put(DbContract.OperatorRules.ACTION, "neutral")
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
    }

    private data class CountrySeed(
        val isoCode: String,
        val dialCode: String,
        val nameKey: String,
    )

    private data class CatalogOperator(
        val countryIso: String,
        val name: String,
        val prefixes: String,
    )

    private data class FixedLineOperator(
        val countryIso: String,
        val name: String,
        val prefix: String,
    )

    private val callbackSettingDefaults = mapOf(
        DbContract.SettingKeys.ANSWERING_AUTO_REMIND to "false",
        DbContract.SettingKeys.ANSWERING_AUTO_REMIND_MINUTES to "30",
        DbContract.SettingKeys.ANSWERING_EMERGENCY_REPEAT to "false",
        DbContract.SettingKeys.DND_SYNC_ENABLED to "false",
        DbContract.SettingKeys.DND_PREVIOUS_FILTER to "-1",
        DbContract.SettingKeys.DND_PREVIOUS_POLICY_CATEGORIES to "-1",
        DbContract.SettingKeys.DND_PREVIOUS_POLICY_CALL_SENDERS to "-1",
        DbContract.SettingKeys.DND_PREVIOUS_POLICY_MSG_SENDERS to "-1",
        DbContract.SettingKeys.DND_PREVIOUS_POLICY_SUPPRESSED to "-1",
        DbContract.SettingKeys.MANUAL_MESSENGER_MUTE to "false",
        DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "false",
        DbContract.SettingKeys.AUTOMATIC_SILENCE to "false",
        DbContract.SettingKeys.DRIVING_MODE to "false",
        DbContract.SettingKeys.ALLOW_ONLY_WHITELIST to "true",
        DbContract.SettingKeys.STATUS_TRAY_ICON_ENABLED to "true",
        DbContract.SettingKeys.STATUS_TRAY_USER_OVERRIDDEN to "false",
        DbContract.SettingKeys.STATUS_TRAY_ACTIVATED to "false",
        DbContract.SettingKeys.STATUS_TRAY_PERMISSION_PROMPTED to "false",
    )
}
