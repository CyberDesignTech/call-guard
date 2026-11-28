package com.wepr.callguard

import android.Manifest
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CallRuleEngineTest {
    @Test
    fun manualSilenceRejectionIsLoggedAndNotifiesCallHandled() {
        val context = RuntimeEnvironment.getApplication()
        val databaseFile = context.getDatabasePath(DbContract.DATABASE_NAME)
        databaseFile.parentFile?.mkdirs()
        databaseFile.delete()

        val fixture = SQLiteDatabase.openOrCreateDatabase(databaseFile, null)
        try {
            createSchema(fixture)
        } finally {
            fixture.close()
        }

        val settings = mapOf(
            DbContract.SettingKeys.PROTECTION_ENABLED to "true",
            DbContract.SettingKeys.DRIVING_MODE to "false",
            DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true",
            DbContract.SettingKeys.AUTOMATIC_SILENCE to "false",
            DbContract.SettingKeys.BLOCK_HIDDEN to "false",
            DbContract.SettingKeys.BLOCK_NON_CONTACTS to "false",
            DbContract.SettingKeys.BLOCK_INTERNATIONAL to "false",
        )
        try {
            val engine = CallRuleEngine(context)
            val verdict = engine.evaluate("+1 202 555 0123", settings)
            assertFalse(verdict.allowed)
            assertEquals("silent_schedule", verdict.reason)

            var callHandledNotified = false
            var completionDelivered = false
            CallScreeningPostResponseWork.complete(
                verdict = verdict,
                onRejectedCall = { throw IllegalStateException("Optional work failed") },
                recordCallLog = {
                    engine.recordCallLog(verdict.phoneNumber, verdict.reason, "Test caller")
                },
                notifyCallHandled = { onDelivered ->
                    callHandledNotified = true
                    onDelivered()
                },
                onComplete = { completionDelivered = true },
            )

            assertTrue(callHandledNotified)
            assertTrue(completionDelivered)
            CallGuardDatabase.withDatabase(context) { database ->
                database.rawQuery(
                    "SELECT phone, reason FROM ${DbContract.CallLogs.TABLE} " +
                        "ORDER BY ${DbContract.CallLogs.TIMESTAMP} DESC LIMIT 1",
                    null,
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(verdict.phoneNumber, cursor.getString(0))
                    assertEquals("silent_schedule", cursor.getString(1))
                }
            }
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun everyBlockedIncomingCallIsPersistedAndAllowedCallsAreNot() {
        val context = RuntimeEnvironment.getApplication()
        val databaseFile = context.getDatabasePath(DbContract.DATABASE_NAME)
        databaseFile.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        databaseFile.delete()

        val fixture = SQLiteDatabase.openOrCreateDatabase(databaseFile, null)
        try {
            createSchema(fixture)
            listOf(
                Triple("UA", "+380", "neutral"),
                Triple("PL", "+48", "block"),
            ).forEach { (iso, dialCode, action) ->
                fixture.insertOrThrow(
                    DbContract.CountryRules.TABLE,
                    null,
                    ContentValues().apply {
                        put(DbContract.CountryRules.ISO_CODE, iso)
                        put(DbContract.CountryRules.DIAL_CODE, dialCode)
                        put("name_key", "country$iso")
                        putNull("custom_name")
                        put(DbContract.CountryRules.ACTION, action)
                        put(DbContract.CountryRules.AREA_CODES, "")
                    },
                )
            }
            fixture.insertOrThrow(
                DbContract.OperatorRules.TABLE,
                null,
                ContentValues().apply {
                    put(DbContract.OperatorRules.COUNTRY_ISO, "UA")
                    put(DbContract.OperatorRules.OPERATOR_NAME, "Test operator")
                    put(DbContract.OperatorRules.PREFIXES, "63")
                    put(DbContract.OperatorRules.ACTION, "block")
                },
            )
            fun addPhoneRule(phone: String, listType: String, expiresAt: Long? = null) {
                fixture.insertOrThrow(
                    DbContract.PhoneRules.TABLE,
                    null,
                    ContentValues().apply {
                        put(DbContract.PhoneRules.PHONE, phone)
                        put(DbContract.PhoneRules.LABEL, "Test rule")
                        put(DbContract.PhoneRules.LIST_TYPE, listType)
                        put(DbContract.PhoneRules.CREATED_AT, System.currentTimeMillis())
                        if (expiresAt == null) putNull(DbContract.PhoneRules.EXPIRES_AT)
                        else put(DbContract.PhoneRules.EXPIRES_AT, expiresAt)
                    },
                )
            }
            addPhoneRule("+380 50 111 22 33", DbContract.PhoneRules.BLACK)
            addPhoneRule(
                "+380 50 222 33 44",
                DbContract.PhoneRules.BLACK,
                System.currentTimeMillis() + 60 * 60 * 1000L,
            )
            addPhoneRule("+380 67 123 45 67", DbContract.PhoneRules.WHITE)
        } finally {
            fixture.close()
        }

        shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS)

        val baseSettings = mapOf(
            DbContract.SettingKeys.PROTECTION_ENABLED to "true",
            DbContract.SettingKeys.DRIVING_MODE to "false",
            DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "false",
            DbContract.SettingKeys.AUTOMATIC_SILENCE to "false",
            DbContract.SettingKeys.BLOCK_HIDDEN to "true",
            DbContract.SettingKeys.BLOCK_NON_CONTACTS to "false",
            DbContract.SettingKeys.BLOCK_INTERNATIONAL to "false",
            DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "false",
            DbContract.SettingKeys.ANSWERING_ENABLED to "false",
            DbContract.SettingKeys.ANSWERING_EMERGENCY_REPEAT to "false",
        )
        val engine = CallRuleEngine(context) { _, _ -> false }
        var expectedLogCount = 0

        fun currentLogs(): List<Pair<String, String>> =
            CallGuardDatabase.withDatabase(context) { database ->
                val logs = mutableListOf<Pair<String, String>>()
                database.rawQuery(
                    "SELECT ${DbContract.CallLogs.PHONE}, ${DbContract.CallLogs.REASON} " +
                        "FROM ${DbContract.CallLogs.TABLE} " +
                        "ORDER BY ${DbContract.CallLogs.TIMESTAMP} DESC, " +
                        "${DbContract.CallLogs.ID} DESC",
                    null,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        logs.add(cursor.getString(0) to cursor.getString(1))
                    }
                }
                logs
            }

        fun screen(phone: String?, settings: Map<String, String> = baseSettings): CallRuleVerdict {
            val verdict = engine.evaluate(phone, settings)
            CallScreeningPostResponseWork.complete(
                verdict = verdict,
                onRejectedCall = {},
                recordCallLog = {
                    engine.recordCallLog(verdict.phoneNumber, verdict.reason)
                },
                notifyCallHandled = { onDelivered -> onDelivered() },
                onComplete = {},
            )
            return verdict
        }

        fun assertRejectedAndLogged(
            phone: String?,
            reason: String,
            settings: Map<String, String> = baseSettings,
        ): CallRuleVerdict {
            val verdict = screen(phone, settings)
            assertFalse("$phone should be rejected", verdict.allowed)
            assertEquals(reason, verdict.reason)
            expectedLogCount++
            val logs = currentLogs()
            assertEquals(expectedLogCount, logs.size)
            assertEquals(verdict.phoneNumber to reason, logs.first())
            return verdict
        }

        try {
            assertRejectedAndLogged("+380 50 111 22 33", "blacklist")
            assertRejectedAndLogged("+380 50 222 33 44", "blacklist")

            repeat(3) { index ->
                val hidden = assertRejectedAndLogged(
                    listOf(null, "", "PRESENTATION_RESTRICTED")[index],
                    "hidden_number",
                )
                assertEquals(PhoneNumbers.HIDDEN_NUMBER, hidden.phoneNumber)
            }

            assertRejectedAndLogged(
                "+380 50 333 44 55",
                "not_in_contacts",
                baseSettings + (DbContract.SettingKeys.BLOCK_NON_CONTACTS to "true"),
            )

            val shortSettings = baseSettings +
                (DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "true")
            assertRejectedAndLogged("466", "short_number_block", shortSettings)
            assertRejectedAndLogged("3700", "short_number_block", shortSettings)

            assertRejectedAndLogged(
                "+44 20 7123 4567",
                "international_block",
                baseSettings + (DbContract.SettingKeys.BLOCK_INTERNATIONAL to "true"),
            )
            assertRejectedAndLogged("+48 501 234 567", "country_block")
            assertRejectedAndLogged("+380 63 555 01 02", "operator_block")

            val silentSettings = baseSettings + mapOf(
                DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true",
                DbContract.SettingKeys.ANSWERING_ENABLED to "true",
                DbContract.SettingKeys.ANSWERING_EMERGENCY_REPEAT to "true",
            )
            val urgentNumber = "+380 50 444 55 66"
            assertRejectedAndLogged(urgentNumber, "silent_schedule", silentSettings)
            assertRejectedAndLogged(urgentNumber, "silent_schedule", silentSettings)
            val thirdUrgentCall = screen(urgentNumber, silentSettings)
            assertTrue(thirdUrgentCall.allowed)
            assertEquals("emergency_repeat", thirdUrgentCall.reason)
            assertEquals(expectedLogCount, currentLogs().size)

            assertRejectedAndLogged(
                "+380 67 123 45 67",
                "driving_mode",
                baseSettings + (DbContract.SettingKeys.DRIVING_MODE to "true"),
            )

            for (emergency in listOf("103", "112")) {
                val verdict = screen(
                    emergency,
                    baseSettings + mapOf(
                        DbContract.SettingKeys.DRIVING_MODE to "true",
                        DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true",
                        DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "true",
                    ),
                )
                assertTrue("$emergency must pass", verdict.allowed)
                assertEquals("emergency_service", verdict.reason)
                assertEquals(expectedLogCount, currentLogs().size)
            }
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun blacklistRejectsNumberEvenWhenCountryIsAllowed() {
        val context = RuntimeEnvironment.getApplication()
        val databaseFile = context.getDatabasePath(DbContract.DATABASE_NAME)
        databaseFile.parentFile?.mkdirs()
        databaseFile.delete()

        val fixture = SQLiteDatabase.openOrCreateDatabase(databaseFile, null)
        try {
            createSchema(fixture)
            fixture.insertOrThrow(
                DbContract.CountryRules.TABLE,
                null,
                ContentValues().apply {
                    put(DbContract.CountryRules.ISO_CODE, "UA")
                    put(DbContract.CountryRules.DIAL_CODE, "+380")
                    put("name_key", "countryUkraine")
                    put("custom_name", null as String?)
                    put(DbContract.CountryRules.ACTION, "allow")
                    put(DbContract.CountryRules.AREA_CODES, "")
                },
            )
            fixture.insertOrThrow(
                DbContract.CountryRules.TABLE,
                null,
                ContentValues().apply {
                    put(DbContract.CountryRules.ISO_CODE, "LT")
                    put(DbContract.CountryRules.DIAL_CODE, "+37")
                    put("name_key", "countryLithuania")
                    put("custom_name", null as String?)
                    put(DbContract.CountryRules.ACTION, "block")
                    put(DbContract.CountryRules.AREA_CODES, "")
                },
            )
            fixture.insertOrThrow(
                DbContract.PhoneRules.TABLE,
                null,
                ContentValues().apply {
                    put(DbContract.PhoneRules.PHONE, "+380 67 123 45 67")
                    put(DbContract.PhoneRules.LABEL, "Explicit block")
                    put(DbContract.PhoneRules.LIST_TYPE, DbContract.PhoneRules.BLACK)
                    put(DbContract.PhoneRules.CREATED_AT, 1L)
                    putNull(DbContract.PhoneRules.EXPIRES_AT)
                },
            )
            fixture.insertOrThrow(
                DbContract.PhoneRules.TABLE,
                null,
                ContentValues().apply {
                    put(DbContract.PhoneRules.PHONE, "112")
                    put(DbContract.PhoneRules.LABEL, "Explicit emergency block")
                    put(DbContract.PhoneRules.LIST_TYPE, DbContract.PhoneRules.BLACK)
                    put(DbContract.PhoneRules.CREATED_AT, 1L)
                    putNull(DbContract.PhoneRules.EXPIRES_AT)
                },
            )
        } finally {
            fixture.close()
        }

        val settings = mapOf(
            DbContract.SettingKeys.PROTECTION_ENABLED to "true",
            DbContract.SettingKeys.DRIVING_MODE to "false",
            DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "false",
            DbContract.SettingKeys.AUTOMATIC_SILENCE to "false",
            DbContract.SettingKeys.BLOCK_HIDDEN to "false",
            DbContract.SettingKeys.BLOCK_NON_CONTACTS to "false",
            DbContract.SettingKeys.BLOCK_INTERNATIONAL to "false",
        )
        val verdict = CallRuleEngine(context).evaluate("+380 67 123 45 67", settings)

        assertFalse(verdict.allowed)
        assertEquals("blacklist", verdict.reason)
        assertEquals(
            BridgeContract.Verdicts.REJECT,
            verdict.toMap()[BridgeContract.ResultKeys.VERDICT],
        )
        val emergencyOverridesRules = CallRuleEngine(context).evaluate(
            "112",
            settings + mapOf(
                DbContract.SettingKeys.DRIVING_MODE to "true",
                DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "true",
            ),
        )
        assertEquals(true, emergencyOverridesRules.allowed)
        assertEquals("emergency_service", emergencyOverridesRules.reason)

        val shortSettings = settings + mapOf(
            DbContract.SettingKeys.BLOCK_INTERNATIONAL to "true",
            DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "false",
        )
        val shortAllowlistOff = CallRuleEngine(context) { _, _ -> false }
        listOf("11", "3700", "080050", "+3700").forEach { number ->
            val shortAllowed = shortAllowlistOff.evaluate(number, shortSettings)
            assertTrue("$number should be allowed", shortAllowed.allowed)
            assertEquals(
                "$number should skip country and international rules",
                "default_allow",
                shortAllowed.reason,
            )
        }
        listOf("7", "1234567", "1234567890").forEach { number ->
            val normalAllowed = shortAllowlistOff.evaluate(number, shortSettings)
            assertFalse(
                "$number must not be classified as a short code",
                normalAllowed.reason == "short_number_block",
            )
        }

        val shortBlockingSettings = shortSettings +
            (DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "true")
        listOf("11", "3700", "080050", "+3700").forEach { number ->
            val blockedShort = shortAllowlistOff.evaluate(number, shortBlockingSettings)
            assertFalse("$number should be rejected", blockedShort.allowed)
            assertEquals("short_number_block", blockedShort.reason)
        }
        listOf("7", "1234567", "1234567890").forEach { number ->
            val normalAllowed = shortAllowlistOff.evaluate(number, shortBlockingSettings)
            assertFalse(
                "$number must use normal-number rules",
                normalAllowed.reason == "short_number_block",
            )
        }

        val contactShort = CallRuleEngine(context) { _, _ -> true }
            .evaluate("080050", shortBlockingSettings)
        assertEquals("default_allow", contactShort.reason)

        CallGuardDatabase.withDatabase(context) { database ->
            database.insertOrThrow(
                DbContract.PhoneRules.TABLE,
                null,
                ContentValues().apply {
                    put(DbContract.PhoneRules.PHONE, "080050")
                    put(DbContract.PhoneRules.LABEL, "Short code contact allow")
                    put(DbContract.PhoneRules.LIST_TYPE, DbContract.PhoneRules.WHITE)
                    put(DbContract.PhoneRules.CREATED_AT, 1L)
                    putNull(DbContract.PhoneRules.EXPIRES_AT)
                },
            )
        }
        val allowlistedShort = shortAllowlistOff.evaluate("080050", shortBlockingSettings)
        assertEquals("allowlist", allowlistedShort.reason)
    }

    @Test
    fun emergencyServiceNumbersAlwaysPassBeforeCallRules() {
        val settings = mapOf(
            DbContract.SettingKeys.PROTECTION_ENABLED to "true",
            DbContract.SettingKeys.DRIVING_MODE to "true",
            DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true",
            DbContract.SettingKeys.BLOCK_SHORT_NUMBERS to "true",
            DbContract.SettingKeys.BLOCK_INTERNATIONAL to "true",
        )
        val engine = CallRuleEngine(RuntimeEnvironment.getApplication())

        listOf("101", "102", "103", "104", "112", "911", "999", "+1 12", "00-911")
            .forEach { phone ->
                val verdict = engine.evaluate(phone, settings)
                assertEquals("$phone must be allowed", true, verdict.allowed)
                assertEquals("$phone", "emergency_service", verdict.reason)
            }
    }

    @Test
    fun emergencyRepeatRequiresTheScenariosMasterSwitch() {
        val context = RuntimeEnvironment.getApplication()
        val databaseFile = context.getDatabasePath(DbContract.DATABASE_NAME)
        databaseFile.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        databaseFile.delete()

        val fixture = SQLiteDatabase.openOrCreateDatabase(databaseFile, null)
        try {
            createSchema(fixture)
            repeat(2) { offset ->
                fixture.insertOrThrow(
                    DbContract.CallLogs.TABLE,
                    null,
                    ContentValues().apply {
                        put(DbContract.CallLogs.PHONE, "+380 63 555 01 02")
                        put(DbContract.CallLogs.REASON, "silent_schedule")
                        put(DbContract.CallLogs.TIMESTAMP, System.currentTimeMillis() - offset * 1000L)
                    },
                )
            }
        } finally {
            fixture.close()
        }

        val settings = mapOf(
            DbContract.SettingKeys.PROTECTION_ENABLED to "true",
            DbContract.SettingKeys.DRIVING_MODE to "false",
            DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true",
            DbContract.SettingKeys.AUTOMATIC_SILENCE to "false",
            DbContract.SettingKeys.BLOCK_HIDDEN to "false",
            DbContract.SettingKeys.BLOCK_NON_CONTACTS to "false",
            DbContract.SettingKeys.BLOCK_INTERNATIONAL to "false",
            DbContract.SettingKeys.ANSWERING_EMERGENCY_REPEAT to "true",
            DbContract.SettingKeys.ANSWERING_ENABLED to "false",
        )
        try {
            val engine = CallRuleEngine(context)
            val withoutMaster = engine.evaluate("+380 63 555 01 02", settings)
            assertFalse(withoutMaster.allowed)
            assertEquals("silent_schedule", withoutMaster.reason)

            val withMaster = engine.evaluate(
                "+380 63 555 01 02",
                settings + (DbContract.SettingKeys.ANSWERING_ENABLED to "true"),
            )
            assertTrue(withMaster.allowed)
            assertEquals("emergency_repeat", withMaster.reason)
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun coldOpenSkipsCompletedMigrationsAndRechecksVersionAndSchemaChanges() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath(DbContract.DATABASE_NAME)
        file.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { createSchema(it) }
        try {
            CallGuardDatabase.open(context)
            CallGuardDatabase.closeForTesting()
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.delete("app_settings", "key = ?", arrayOf("driving_mode"))
            }
            val unchanged = CallGuardDatabase.open(context)
            unchanged.rawQuery("SELECT 1 FROM app_settings WHERE key = 'driving_mode'", null).use {
                assertFalse("A current marker must avoid rerunning data migrations", it.moveToFirst())
            }
            CallGuardDatabase.closeForTesting()
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("PRAGMA user_version = 9")
                database.execSQL("DROP INDEX idx_operator_rules_country_id")
                database.execSQL("CREATE INDEX idx_operator_rules_country_id ON operator_rules(operator_name)")
            }
            val migrated = CallGuardDatabase.open(context)
            migrated.rawQuery("SELECT 1 FROM app_settings WHERE key = 'driving_mode'", null).use {
                assertTrue(it.moveToFirst())
            }
            migrated.rawQuery("PRAGMA index_info(idx_operator_rules_country_id)", null).use {
                val columns = mutableListOf<String>()
                while (it.moveToNext()) columns.add(it.getString(it.getColumnIndexOrThrow("name")))
                assertEquals(listOf("country_iso", "id"), columns)
            }
            migrated.rawQuery("PRAGMA user_version", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(9, it.getInt(0))
            }
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun failedMigrationRollsBackAndCanRetry() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath(DbContract.DATABASE_NAME)
        file.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
            createSchema(database)
            database.execSQL("DROP TABLE operator_rules")
        }
        try {
            assertTrue(runCatching { CallGuardDatabase.open(context) }.isFailure)
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.rawQuery(
                    "SELECT 1 FROM sqlite_master WHERE name = 'call_guard_native_migrations'",
                    null,
                ).use { assertFalse(it.moveToFirst()) }
                database.execSQL(
                    "CREATE TABLE operator_rules (id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                        "country_iso TEXT NOT NULL, operator_name TEXT NOT NULL, " +
                        "prefixes TEXT NOT NULL, action TEXT NOT NULL)",
                )
            }
            val database = CallGuardDatabase.open(context)
            database.rawQuery("SELECT 1 FROM call_guard_native_migrations", null).use {
                assertTrue(it.moveToFirst())
            }
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun phoneRuleFastPathAndFallbackRespectExpiryAndExternalUpdates() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath(DbContract.DATABASE_NAME)
        file.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { createSchema(it) }
        try {
            val database = CallGuardDatabase.open(context)
            val now = System.currentTimeMillis()
            fun insert(phone: String, expires: Long?) {
                database.insertOrThrow("phone_rules", null, ContentValues().apply {
                    put("phone", phone)
                    put("list_type", "black")
                    put("created_at", now)
                    if (expires == null) putNull("expires_at") else put("expires_at", expires)
                })
            }
            insert("+380631234567", null)
            insert("+380 63 555 01 02", null)
            insert("+380631111111", now - 1)
            val engine = CallRuleEngine(context)
            assertEquals("blacklist", engine.evaluate("+380631234567", emptyMap()).reason)
            assertEquals("blacklist", engine.evaluate("+380635550102", emptyMap()).reason)
            assertEquals("default_allow", engine.evaluate("+380631111111", emptyMap()).reason)
            database.rawQuery("SELECT COUNT(*) FROM phone_rules WHERE expires_at IS NOT NULL", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { external ->
                external.delete("phone_rules", "phone = ?", arrayOf("+380631234567"))
                external.insertOrThrow("phone_rules", null, ContentValues().apply {
                    put("phone", "+380631234568")
                    put("list_type", "black")
                    put("created_at", now)
                })
            }
            assertEquals("default_allow", engine.evaluate("+380631234567", emptyMap()).reason)
            assertEquals("blacklist", engine.evaluate("+380631234568", emptyMap()).reason)
            database.rawQuery(
                "EXPLAIN QUERY PLAN SELECT phone FROM phone_rules WHERE list_type = ? AND phone IN (?, ?)",
                arrayOf("black", "a", "b"),
            ).use {
                assertTrue(it.moveToFirst())
                assertTrue(it.getString(3).contains("idx_phone_rules_list_phone"))
            }
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun expiredRulesPurgedDuringScreeningDoNotReactivateAfterClockRollback() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath(DbContract.DATABASE_NAME)
        file.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { createSchema(it) }
        try {
            val database = CallGuardDatabase.open(context)
            fun insert(phone: String, listType: String, expiresAt: Long) {
                database.insertOrThrow("phone_rules", null, ContentValues().apply {
                    put("phone", phone)
                    put("list_type", listType)
                    put("created_at", 1L)
                    put("expires_at", expiresAt)
                })
            }
            insert("+380635550101", "white", 900_000L)
            insert("+380635550102", "black", 900_000L)
            insert("+380635550103", "black", 2_000_000L)
            var now = 1_000_000L
            val engine = CallRuleEngine(context, nowMillis = { now })
            assertEquals(
                "protection_disabled",
                engine.evaluate("+380635550102", mapOf(DbContract.SettingKeys.PROTECTION_ENABLED to "false")).reason,
            )
            CallGuardDatabase.closeForTesting()
            now = 500_000L
            assertEquals("default_allow", engine.evaluate("+380635550102", emptyMap()).reason)
            assertEquals(
                "silent_schedule",
                engine.evaluate(
                    "+380635550101",
                    mapOf(DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true"),
                ).reason,
            )
            assertEquals("blacklist", engine.evaluate("+380635550103", emptyMap()).reason)
            CallGuardDatabase.withDatabase(context) { reopened ->
                reopened.rawQuery("SELECT COUNT(*) FROM phone_rules", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(1, it.getInt(0))
                }
            }
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun pendingSilentRejectionsCountOnceBeforeAndAfterPersistence() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath(DbContract.DATABASE_NAME)
        file.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { createSchema(it) }
        val settings = mapOf(
            DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true",
            DbContract.SettingKeys.ANSWERING_ENABLED to "true",
            DbContract.SettingKeys.ANSWERING_EMERGENCY_REPEAT to "true",
        )
        val engine = CallRuleEngine(context)
        val pending = mutableListOf<CallRuleEngine.PendingRejection>()
        try {
            val first = engine.evaluate("+380635550102", settings)
            pending.add(engine.registerPendingRejection(first)!!)
            assertEquals("silent_schedule", engine.evaluate("+380635550102", settings).reason)
            engine.recordPendingRejection(pending.removeAt(0), first, null)
            assertEquals("silent_schedule", engine.evaluate("+380635550102", settings).reason)
            val second = engine.evaluate("+380635550102", settings)
            pending.add(engine.registerPendingRejection(second)!!)
            assertEquals("emergency_repeat", engine.evaluate("+380635550102", settings).reason)
            assertEquals("silent_schedule", engine.evaluate("+380635550103", settings).reason)
            CallGuardDatabase.withDatabase(context) { database ->
                database.insertOrThrow("phone_rules", null, ContentValues().apply {
                    put("phone", "+380635550102")
                    put("list_type", "black")
                    put("created_at", System.currentTimeMillis())
                })
            }
            assertEquals("silent_schedule", engine.evaluate("+380635550102", settings).reason)
            engine.recordPendingRejection(pending.removeAt(0), second, null)
            assertEquals("silent_schedule", engine.evaluate("+380635550102", settings).reason)
            CallGuardDatabase.withDatabase(context) { database ->
                database.delete("phone_rules", null, null)
                database.delete("call_logs", null, null)
                database.execSQL(
                    "CREATE TRIGGER reject_log BEFORE INSERT ON call_logs " +
                        "BEGIN SELECT RAISE(ABORT, 'log failed'); END",
                )
            }
            val failed = engine.evaluate("+380635550102", settings)
            pending.add(engine.registerPendingRejection(failed)!!)
            pending.add(engine.registerPendingRejection(failed)!!)
            assertEquals("emergency_repeat", engine.evaluate("+380635550102", settings).reason)
            engine.recordPendingRejection(pending.removeAt(0), failed, null)
            assertEquals("silent_schedule", engine.evaluate("+380635550102", settings).reason)
        } finally {
            pending.forEach(engine::discardPendingRejection)
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun concurrentPendingPersistenceAndScreeningFinishWithoutDeadlock() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath(DbContract.DATABASE_NAME)
        file.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { createSchema(it) }
        val settings = mapOf(
            DbContract.SettingKeys.MANUAL_SILENCE_ENABLED to "true",
            DbContract.SettingKeys.ANSWERING_ENABLED to "true",
            DbContract.SettingKeys.ANSWERING_EMERGENCY_REPEAT to "true",
        )
        val engine = CallRuleEngine(context)
        val workers = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        var reservation: CallRuleEngine.PendingRejection? = null
        try {
            val first = engine.evaluate("+380635550102", settings)
            reservation = engine.registerPendingRejection(first)!!
            val pending = reservation
            val writer = workers.submit {
                start.await()
                engine.recordPendingRejection(pending, first, null)
            }
            val reader = workers.submit<String> {
                start.await()
                engine.evaluate("+380635550102", settings).reason
            }
            start.countDown()
            writer.get(10, TimeUnit.SECONDS)
            assertEquals("silent_schedule", reader.get(10, TimeUnit.SECONDS))
            assertEquals("silent_schedule", engine.evaluate("+380635550102", settings).reason)
        } finally {
            start.countDown()
            workers.shutdownNow()
            workers.awaitTermination(10, TimeUnit.SECONDS)
            engine.discardPendingRejection(reservation)
            CallGuardDatabase.closeForTesting()
        }
    }

    @Test
    fun reminderWhitelistIgnoresExpiredMatchingRulesWithoutPurgingThem() {
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath(DbContract.DATABASE_NAME)
        file.parentFile?.mkdirs()
        CallGuardDatabase.closeForTesting()
        file.delete()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { createSchema(it) }
        try {
            val database = CallGuardDatabase.open(context)
            database.insertOrThrow("phone_rules", null, ContentValues().apply {
                put("phone", "+380 63 555 01 02")
                put("list_type", "white")
                put("created_at", System.currentTimeMillis() - 10_000)
                put("expires_at", System.currentTimeMillis() - 1_000)
            })
            assertTrue(CallReminderStore.addToWhitelistIfAbsent(context, "+380635550102"))
            assertFalse(CallReminderStore.addToWhitelistIfAbsent(context, "+380635550102"))
            database.rawQuery(
                "SELECT expires_at FROM phone_rules WHERE list_type = 'white' ORDER BY id",
                null,
            ).use {
                assertTrue(it.moveToNext())
                assertFalse(it.isNull(0))
                assertTrue(it.moveToNext())
                assertTrue(it.isNull(0))
                assertFalse(it.moveToNext())
            }
            assertEquals("allowlist", CallRuleEngine(context).evaluate("+380635550102", emptyMap()).reason)
        } finally {
            CallGuardDatabase.closeForTesting()
        }
    }

    private fun createSchema(database: SQLiteDatabase) {
        database.execSQL(
            "CREATE TABLE ${DbContract.PhoneRules.TABLE} (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "${DbContract.PhoneRules.PHONE} TEXT NOT NULL, " +
                "${DbContract.PhoneRules.LABEL} TEXT, " +
                "${DbContract.PhoneRules.LIST_TYPE} TEXT NOT NULL, " +
                "${DbContract.PhoneRules.CREATED_AT} INTEGER NOT NULL, " +
                "${DbContract.PhoneRules.EXPIRES_AT} INTEGER)",
        )
        database.execSQL(
            "CREATE TABLE ${DbContract.CountryRules.TABLE} (" +
                "${DbContract.CountryRules.ISO_CODE} TEXT PRIMARY KEY, " +
                "${DbContract.CountryRules.DIAL_CODE} TEXT NOT NULL, " +
                "name_key TEXT NOT NULL, custom_name TEXT, " +
                "${DbContract.CountryRules.ACTION} TEXT NOT NULL, " +
                "${DbContract.CountryRules.AREA_CODES} TEXT NOT NULL DEFAULT '')",
        )
        database.execSQL(
            "CREATE TABLE ${DbContract.OperatorRules.TABLE} (" +
                "${DbContract.OperatorRules.ID} INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "${DbContract.OperatorRules.COUNTRY_ISO} TEXT NOT NULL, " +
                "${DbContract.OperatorRules.OPERATOR_NAME} TEXT NOT NULL, " +
                "${DbContract.OperatorRules.PREFIXES} TEXT NOT NULL, " +
                "${DbContract.OperatorRules.ACTION} TEXT NOT NULL)",
        )
        database.execSQL(
            "CREATE TABLE ${DbContract.CallReminders.TABLE} (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, phone TEXT NOT NULL, " +
                "contact_name TEXT, remind_at INTEGER NOT NULL, note TEXT, " +
                "is_done INTEGER NOT NULL DEFAULT 0, repeat_type TEXT NOT NULL DEFAULT 'none', " +
                "repeat_interval INTEGER NOT NULL DEFAULT 1, last_fired_at INTEGER, " +
                "created_at INTEGER NOT NULL DEFAULT 0)",
        )
        database.execSQL(
            "CREATE TABLE ${DbContract.CallLogs.TABLE} (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, phone TEXT NOT NULL, " +
                "contact_name TEXT, reason TEXT NOT NULL, timestamp INTEGER NOT NULL)",
        )
        database.execSQL(
            "CREATE TABLE ${DbContract.AppSettings.TABLE} (" +
                "${DbContract.AppSettings.KEY} TEXT PRIMARY KEY, " +
                "${DbContract.AppSettings.VALUE} TEXT NOT NULL)",
        )
    }
}
