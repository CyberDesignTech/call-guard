package com.wepr.callguard

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.util.Calendar
import java.util.Locale

/** Immutable result shared by native screening, simulation, and call logging. */
data class CallRuleVerdict(
    val allowed: Boolean,
    val reason: String,
    val phoneNumber: String,
) {
    fun toMap(): Map<String, Any> = mapOf(
        BridgeContract.ResultKeys.VERDICT to
            if (allowed) BridgeContract.Verdicts.ALLOW else BridgeContract.Verdicts.REJECT,
        BridgeContract.ResultKeys.REASON to reason,
        BridgeContract.ResultKeys.PHONE_NUMBER to phoneNumber,
    )
}

/**
 * Reads the same SQLite file and setting keys used by Flutter's sqflite layer.
 *
 * Rule order is intentional: emergency services always pass, driving mode
 * overrides allow rules, explicit lists precede country/operator rules, and
 * the third rejected silent-mode call may break through only when enabled.
 */
class CallRuleEngine(
    context: Context,
    private val contactLookup: (Context, String) -> Boolean? = { lookupContext, number ->
        if (!ContactLookup.hasPermission(lookupContext)) {
            null
        } else {
            ContactLookup.isContact(lookupContext, number)
        }
    },
) {
    private val appContext = context.applicationContext
    private var nowMillis: () -> Long = System::currentTimeMillis

    internal constructor(context: Context, nowMillis: () -> Long) : this(context) {
        this.nowMillis = nowMillis
    }

    /** Evaluates one number, allowing the call if the local database is unavailable. */
    fun evaluate(phoneNumber: String?): CallRuleVerdict =
        evaluate(phoneNumber, settings = null)

    /**
     * @param settings optional snapshot from [CallGuardDatabase.readSettings] so a single
     * call-screening pass can share one read of app_settings.
     */
    fun evaluate(
        phoneNumber: String?,
        settings: Map<String, String>?,
    ): CallRuleVerdict {
        val rawPhone = phoneNumber.orEmpty().trim()
        if (PhoneNumbers.isEmergencyServiceNumber(rawPhone)) {
            return verdict(true, "emergency_service", rawPhone)
        }
        return try {
            val snapshot = settings ?: CallGuardDatabase.readSettings(appContext)
            CallGuardDatabase.withDatabase(appContext) { database ->
                evaluate(database, rawPhone, snapshot)
            }
        } catch (error: Exception) {
            Log.e(TAG, "Could not evaluate call rules; allowing the call", error)
            verdict(allowed = true, reason = "database_unavailable", rawPhone)
        }
    }

    /** Persists a rejected-call event for the journal and emergency-repeat rule. */
    fun recordCallLog(phoneNumber: String, reason: String, contactName: String? = null) {
        recordCallLogAt(phoneNumber, reason, contactName, System.currentTimeMillis())
    }

    private fun recordCallLogAt(phoneNumber: String, reason: String, contactName: String?, timestamp: Long) {
        try {
            CallGuardDatabase.withDatabase(appContext) { database ->
                database.beginTransaction()
                try {
                    val values = ContentValues().apply {
                        put(
                            DbContract.CallLogs.PHONE,
                            phoneNumber.ifBlank { PhoneNumbers.HIDDEN_NUMBER },
                        )
                        put(DbContract.CallLogs.CONTACT_NAME, contactName)
                        put(DbContract.CallLogs.REASON, reason)
                        put(DbContract.CallLogs.TIMESTAMP, timestamp)
                    }
                    database.insertOrThrow(DbContract.CallLogs.TABLE, null, values)
                    database.execSQL(
                        "DELETE FROM ${DbContract.CallLogs.TABLE} WHERE ${DbContract.CallLogs.ID} " +
                            "NOT IN (SELECT ${DbContract.CallLogs.ID} FROM ${DbContract.CallLogs.TABLE} " +
                            "ORDER BY ${DbContract.CallLogs.TIMESTAMP} DESC, " +
                            "${DbContract.CallLogs.ID} DESC LIMIT ${DbContract.CallLogs.MAX_ENTRIES})",
                    )
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "Could not persist blocked-call log", error)
        }
    }

    internal fun registerPendingRejection(verdict: CallRuleVerdict): PendingRejection? {
        if (verdict.allowed || verdict.reason != "silent_schedule" ||
            verdict.phoneNumber.isBlank() ||
            verdict.phoneNumber.equals(PhoneNumbers.HIDDEN_NUMBER, ignoreCase = true)
        ) return null
        val pending = PendingRejection(verdict.phoneNumber, System.currentTimeMillis())
        synchronized(pendingLock) {
            pendingRejections.removeAll { it.timestamp < pending.timestamp - EMERGENCY_REPEAT_WINDOW_MS }
            pendingRejections.add(pending)
        }
        return pending
    }

    internal fun recordPendingRejection(
        pending: PendingRejection?,
        verdict: CallRuleVerdict,
        contactName: String?,
    ) {
        if (pending == null) {
            recordCallLog(verdict.phoneNumber, verdict.reason, contactName)
            return
        }
        // Both readers and persistence acquire pendingLock before touching the
        // call-log database, so a reservation is never counted with its log.
        synchronized(pendingLock) {
            try {
                recordCallLogAt(verdict.phoneNumber, verdict.reason, contactName, pending.timestamp)
            } finally {
                pendingRejections.remove(pending)
            }
        }
    }

    internal fun discardPendingRejection(pending: PendingRejection?) {
        if (pending != null) synchronized(pendingLock) { pendingRejections.remove(pending) }
    }

    internal class PendingRejection(val phone: String, val timestamp: Long)

    private fun evaluate(
        database: SQLiteDatabase,
        rawPhone: String,
        settings: Map<String, String>,
    ): CallRuleVerdict {
        purgeExpiredPhoneRules(database)
        if (!settings.bool(DbContract.SettingKeys.PROTECTION_ENABLED, true)) {
            return verdict(true, "protection_disabled", rawPhone)
        }

        val hidden = PhoneNumbers.isHidden(rawPhone)
        val shortNumber = !hidden && PhoneNumbers.isShortNumber(rawPhone)
        val canonicalPhone = when {
            hidden -> ""
            shortNumber -> PhoneNumbers.digits(rawPhone)
            else -> PhoneNumbers.canonicalize(appContext, rawPhone)
        }

        // Driving mode is intentionally the highest-priority call rule. In
        // particular, an allowlist entry or temporary allow must not bypass it.
        if (settings.bool(DbContract.SettingKeys.DRIVING_MODE, false)) {
            return verdict(
                false,
                "driving_mode",
                PhoneNumbers.logValue(rawPhone, canonicalPhone),
            )
        }

        if (!hidden && matchesPhoneRule(database, "white", rawPhone, canonicalPhone)) {
            return verdict(true, "allowlist", canonicalPhone)
        }

        val calendar = Calendar.getInstance()
        val scheduleActive =
            settings.bool(DbContract.SettingKeys.AUTOMATIC_SILENCE, false) &&
                QuietSchedulePolicy.isWithin(settings, calendar)
        val manualSilenceActive = settings.bool(DbContract.SettingKeys.MANUAL_SILENCE_ENABLED, false) ||
            settings.bool(DbContract.SettingKeys.MANUAL_SILENCE, false) ||
            settings.bool(DbContract.SettingKeys.SILENCE_MANUAL, false) ||
            CallGateWidgetState.quickSilenceActive(settings, System.currentTimeMillis())
        val scheduleWhitelistOnly = scheduleActive &&
            settings.bool(DbContract.SettingKeys.ALLOW_ONLY_WHITELIST, true)
        val silenceActive = manualSilenceActive || scheduleWhitelistOnly
        if (silenceActive) {
            val emergencyRepeatEnabled = settings.bool(
                DbContract.SettingKeys.ANSWERING_EMERGENCY_REPEAT,
                false,
            ) && OptionalAnsweringModule.isEnabled(settings)
            if (emergencyRepeatEnabled && !hidden && canonicalPhone.isNotBlank() &&
                !isExplicitlyBlocked(database, rawPhone, canonicalPhone, settings) &&
                hasRecentRejectedSilenceCalls(database, canonicalPhone)
            ) {
                return verdict(true, "emergency_repeat", canonicalPhone)
            }
            return verdict(false, "silent_schedule", PhoneNumbers.logValue(rawPhone, canonicalPhone))
        }

        if (!hidden && matchesPhoneRule(database, "black", rawPhone, canonicalPhone)) {
            return verdict(false, "blacklist", canonicalPhone)
        }

        if (hidden && settings.bool(DbContract.SettingKeys.BLOCK_HIDDEN, true)) {
            return verdict(false, "hidden_number", PhoneNumbers.HIDDEN_NUMBER)
        }

        if (shortNumber) {
            val shouldBlockShortNumber = settings.bool(
                DbContract.SettingKeys.BLOCK_SHORT_NUMBERS,
                false,
            )
            if (!shouldBlockShortNumber || contactLookup(appContext, canonicalPhone) != false) {
                return verdict(true, "default_allow", canonicalPhone)
            }
            return verdict(false, "short_number_block", canonicalPhone)
        }

        if (settings.bool(DbContract.SettingKeys.BLOCK_NON_CONTACTS, false) &&
            ContactLookup.hasPermission(appContext) &&
            !ContactLookup.isInContacts(appContext, canonicalPhone.ifBlank { rawPhone })
        ) {
            return verdict(false, "not_in_contacts", PhoneNumbers.logValue(rawPhone, canonicalPhone))
        }

        val countries = readCountries(database)
        val phoneDigits = PhoneNumbers.digits(canonicalPhone)
        val matchedCountry = matchCountry(countries, phoneDigits)

        if (matchedCountry != null) {
            val nationalDigits = phoneDigits.drop(matchedCountry.dialDigits.length)
            val operatorAction = findOperatorAction(
                database,
                matchedCountry.isoCode,
                nationalDigits,
            )
            if (operatorAction == ACTION_BLOCK) {
                return verdict(false, "operator_block", canonicalPhone)
            }
            if (operatorAction == ACTION_ALLOW) {
                return verdict(true, "operator_allow", canonicalPhone)
            }

            when (matchedCountry.action) {
                ACTION_BLOCK -> return verdict(false, "country_block", canonicalPhone)
                ACTION_ALLOW -> return verdict(true, "country_allow", canonicalPhone)
            }
        }

        if (settings.bool(DbContract.SettingKeys.BLOCK_INTERNATIONAL, false) &&
            isInternational(rawPhone, canonicalPhone, matchedCountry, countries)
        ) {
            return verdict(
                false,
                "international_block",
                PhoneNumbers.logValue(rawPhone, canonicalPhone),
            )
        }

        return verdict(true, "default_allow", canonicalPhone.ifBlank { rawPhone })
    }

    private fun readCountries(database: SQLiteDatabase): List<CountryRule> {
        val countries = ArrayList<CountryRule>()
        database.rawQuery(
            "SELECT ${DbContract.CountryRules.ISO_CODE}, ${DbContract.CountryRules.DIAL_CODE}, " +
                "${DbContract.CountryRules.AREA_CODES}, ${DbContract.CountryRules.ACTION} " +
                "FROM ${DbContract.CountryRules.TABLE}",
            null,
        ).use { cursor ->
            val isoColumn = cursor.getColumnIndexOrThrow(DbContract.CountryRules.ISO_CODE)
            val dialColumn = cursor.getColumnIndexOrThrow(DbContract.CountryRules.DIAL_CODE)
            val areaColumn = cursor.getColumnIndexOrThrow(DbContract.CountryRules.AREA_CODES)
            val actionColumn = cursor.getColumnIndexOrThrow(DbContract.CountryRules.ACTION)
            while (cursor.moveToNext()) {
                countries.add(
                    CountryRule(
                        isoCode = cursor.getString(isoColumn),
                        dialDigits = PhoneNumbers.digits(cursor.getString(dialColumn)),
                        areaCodes = cursor.getString(areaColumn)
                            .orEmpty()
                            .split(',')
                            .map(PhoneNumbers::digits)
                            .filter(String::isNotEmpty),
                        action = cursor.getString(actionColumn).lowercase(Locale.ROOT),
                    ),
                )
            }
        }
        return countries
    }

    /**
     * Longest calling code wins. Shared codes (+1, +7, +39) are separated by
     * their NANP/area-code lists; without an area match the country that has no
     * area codes is primary (Russia for +7, Italy for +39), and +1 defaults to
     * the United States.
     */
    private fun matchCountry(
        countries: List<CountryRule>,
        phoneDigits: String,
    ): CountryRule? {
        var best: CountryRule? = null
        for (country in countries) {
            if (country.dialDigits.isEmpty() ||
                !phoneDigits.startsWith(country.dialDigits)
            ) {
                continue
            }
            val current = best
            if (current == null || country.dialDigits.length > current.dialDigits.length) {
                best = country
                continue
            }
            if (country.dialDigits.length != current.dialDigits.length) continue
            val countryArea = areaCodeMatches(country, phoneDigits)
            val bestArea = areaCodeMatches(current, phoneDigits)
            when {
                countryArea && !bestArea -> best = country
                !countryArea && bestArea -> Unit
                else -> {
                    val countryHasAreas = country.areaCodes.isNotEmpty()
                    val bestHasAreas = current.areaCodes.isNotEmpty()
                    if (bestHasAreas && !countryHasAreas) {
                        best = country
                    } else if (countryHasAreas == bestHasAreas &&
                        country.isoCode == "US" &&
                        current.isoCode != "US"
                    ) {
                        best = country
                    }
                }
            }
        }
        return best
    }

    private fun areaCodeMatches(country: CountryRule, phoneDigits: String): Boolean {
        if (phoneDigits.length <= country.dialDigits.length) return false
        val nationalDigits = phoneDigits.drop(country.dialDigits.length)
        return country.areaCodes.any(nationalDigits::startsWith)
    }

    private fun findOperatorAction(
        database: SQLiteDatabase,
        countryIso: String,
        nationalDigits: String,
    ): String? {
        if (nationalDigits.isEmpty()) return null
        val matching = ArrayList<Pair<String, String>>()
        database.rawQuery(
            "SELECT ${DbContract.OperatorRules.PREFIXES}, ${DbContract.OperatorRules.ACTION} " +
                "FROM ${DbContract.OperatorRules.TABLE} " +
                "WHERE ${DbContract.OperatorRules.COUNTRY_ISO} = ? " +
                "ORDER BY ${DbContract.OperatorRules.ID}",
            arrayOf(countryIso),
        ).use { cursor ->
            val prefixesColumn = cursor.getColumnIndexOrThrow(DbContract.OperatorRules.PREFIXES)
            val actionColumn = cursor.getColumnIndexOrThrow(DbContract.OperatorRules.ACTION)
            while (cursor.moveToNext()) {
                val action = cursor.getString(actionColumn).lowercase(Locale.ROOT)
                cursor.getString(prefixesColumn)
                    .split(',')
                    .map(PhoneNumbers::digits)
                    .filter { it.isNotEmpty() && nationalDigits.startsWith(it) }
                    .forEach { matching.add(it to action) }
            }
        }
        return matching.maxByOrNull { it.first.length }?.second
    }

    private fun matchesPhoneRule(
        database: SQLiteDatabase,
        listType: String,
        rawPhone: String,
        canonicalPhone: String,
    ): Boolean {
        val now = nowMillis()
        val baseQuery = "SELECT ${DbContract.PhoneRules.PHONE} FROM ${DbContract.PhoneRules.TABLE} " +
            "WHERE ${DbContract.PhoneRules.LIST_TYPE} = ? AND " +
            "(${DbContract.PhoneRules.EXPIRES_AT} IS NULL OR ${DbContract.PhoneRules.EXPIRES_AT} > ?)"
        fun queryMatches(sql: String, args: Array<String>): Boolean {
            database.rawQuery(sql, args).use { cursor ->
                val phoneColumn = cursor.getColumnIndexOrThrow(DbContract.PhoneRules.PHONE)
                while (cursor.moveToNext()) {
                    val storedPhone = cursor.getString(phoneColumn).orEmpty()
                    if (samePhone(rawPhone, canonicalPhone, storedPhone)) return true
                }
            }
            return false
        }
        // The shared database has no normalized key maintained by every writer.
        // Exact candidates are only a fast path; Android's phone comparison still
        // requires a full fallback for formatted and region-dependent matches.
        return queryMatches(
            "$baseQuery AND ${DbContract.PhoneRules.PHONE} IN (?, ?)",
            arrayOf(listType, now.toString(), rawPhone, canonicalPhone),
        ) || queryMatches(baseQuery, arrayOf(listType, now.toString()))
    }

    private fun purgeExpiredPhoneRules(database: SQLiteDatabase) {
        database.delete(
            DbContract.PhoneRules.TABLE,
            "${DbContract.PhoneRules.EXPIRES_AT} IS NOT NULL AND " +
                "${DbContract.PhoneRules.EXPIRES_AT} <= ?",
            arrayOf(nowMillis().toString()),
        )
    }

    /**
     * True once the same canonical number already has at least
     * [EMERGENCY_REPEAT_MIN_REJECTED_CALLS] rejected calls inside the emergency window.
     * With a threshold of two, the third and every following call within
     * [EMERGENCY_REPEAT_WINDOW_MS] breaks through, while spammers' double auto-dials do not.
     */
    private fun hasRecentRejectedSilenceCalls(
        database: SQLiteDatabase,
        canonicalPhone: String,
    ): Boolean = synchronized(pendingLock) {
        val cutoff = System.currentTimeMillis() - EMERGENCY_REPEAT_WINDOW_MS
        val targetDigits = PhoneNumbers.digits(canonicalPhone)
        if (targetDigits.isEmpty()) return@synchronized false

        var rejectedMatches = pendingRejections.count {
            it.timestamp >= cutoff &&
                PhoneNumbers.digits(PhoneNumbers.canonicalize(appContext, it.phone)) == targetDigits
        }
        if (rejectedMatches >= EMERGENCY_REPEAT_MIN_REJECTED_CALLS) return@synchronized true
        database.rawQuery(
            "SELECT ${DbContract.CallLogs.PHONE} FROM ${DbContract.CallLogs.TABLE} " +
                "WHERE ${DbContract.CallLogs.TIMESTAMP} >= ? AND " +
                "${DbContract.CallLogs.REASON} = ?",
            arrayOf(cutoff.toString(), "silent_schedule"),
        ).use { cursor ->
            val phoneColumn = cursor.getColumnIndexOrThrow(DbContract.CallLogs.PHONE)
            while (cursor.moveToNext()) {
                val recentPhone = cursor.getString(phoneColumn).orEmpty()
                if (PhoneNumbers.isHidden(recentPhone)) continue
                val recentCanonical = PhoneNumbers.canonicalize(appContext, recentPhone)
                if (PhoneNumbers.digits(recentCanonical) == targetDigits) {
                    rejectedMatches++
                    if (rejectedMatches >= EMERGENCY_REPEAT_MIN_REJECTED_CALLS) return@synchronized true
                }
            }
        }
        false
    }

    /**
     * True when the number is blocked by a conscious rule (blacklist, country, operator or
     * international block). The emergency repeat must never bypass those decisions.
     */
    private fun isExplicitlyBlocked(
        database: SQLiteDatabase,
        rawPhone: String,
        canonicalPhone: String,
        settings: Map<String, String>,
    ): Boolean {
        if (matchesPhoneRule(database, DbContract.PhoneRules.BLACK, rawPhone, canonicalPhone)) {
            return true
        }
        if (PhoneNumbers.isShortNumber(rawPhone)) return false

        val countries = readCountries(database)
        val phoneDigits = PhoneNumbers.digits(canonicalPhone)
        val matchedCountry = matchCountry(countries, phoneDigits)

        if (matchedCountry != null) {
            val nationalDigits = phoneDigits.drop(matchedCountry.dialDigits.length)
            if (findOperatorAction(database, matchedCountry.isoCode, nationalDigits) == ACTION_BLOCK) {
                return true
            }
            if (matchedCountry.action == ACTION_BLOCK) return true
        }

        return settings.bool(DbContract.SettingKeys.BLOCK_INTERNATIONAL, false) &&
            isInternational(rawPhone, canonicalPhone, matchedCountry, countries)
    }

    private fun samePhone(rawPhone: String, canonicalPhone: String, storedPhone: String): Boolean {
        val storedCanonical = PhoneNumbers.canonicalize(appContext, storedPhone)
        val incomingDigits = PhoneNumbers.digits(canonicalPhone)
        val storedDigits = PhoneNumbers.digits(storedCanonical)
        if (incomingDigits.isNotEmpty() && incomingDigits == storedDigits) return true
        return PhoneNumbers.compare(
            appContext,
            canonicalPhone.ifBlank { rawPhone },
            storedPhone,
        )
    }

    private fun isInternational(
        rawPhone: String,
        canonicalPhone: String,
        matchedCountry: CountryRule?,
        countries: List<CountryRule>,
    ): Boolean {
        val rawDigits = PhoneNumbers.digits(rawPhone)
        val explicitInternational = rawPhone.trim().startsWith("+") || rawDigits.startsWith("00")
        val homeDialCode = homeDialCode(countries)
        if (matchedCountry != null && homeDialCode != null) {
            return matchedCountry.dialDigits != homeDialCode
        }
        if (matchedCountry != null && !explicitInternational) return false
        return explicitInternational || canonicalPhone.startsWith("+") && matchedCountry == null
    }

    private fun homeDialCode(countries: List<CountryRule>): String? {
        val homeIso = PhoneNumbers.homeCountryIso(appContext) ?: return null
        return countries.firstOrNull { country ->
            country.isoCode.equals(homeIso, ignoreCase = true)
        }?.dialDigits
    }

    private fun Map<String, String>.bool(key: String, default: Boolean): Boolean =
        this[key]?.toBooleanStrictOrNull() ?: default

    private fun verdict(allowed: Boolean, reason: String, phone: String) =
        CallRuleVerdict(allowed = allowed, reason = reason, phoneNumber = phone)

    private data class CountryRule(
        val isoCode: String,
        val dialDigits: String,
        val areaCodes: List<String>,
        val action: String,
    )

    private companion object {
        val pendingLock = Any()
        val pendingRejections = mutableListOf<PendingRejection>()
        const val TAG = "CallGuardRuleEngine"
        const val ACTION_ALLOW = "allow"
        const val ACTION_BLOCK = "block"
        const val EMERGENCY_REPEAT_WINDOW_MS = 5 * 60 * 1000L
        const val EMERGENCY_REPEAT_MIN_REJECTED_CALLS = 2
    }
}
