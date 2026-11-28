package com.wepr.callguard

import android.telecom.Call
import android.telecom.CallScreeningService
import android.util.Log
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.PowerManager
import java.util.concurrent.Executors

/**
 * Evaluates incoming calls without starting Flutter.
 *
 * The telecom response is delivered before optional notifications and SQLite
 * logging so the platform's screening deadline is never coupled to side
 * effects. A short WakeLock covers only that post-response persistence work.
 */
class CallGuardScreeningService : CallScreeningService() {
    override fun onScreenCall(callDetails: Call.Details) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            callDetails.callDirection != Call.Details.DIRECTION_INCOMING
        ) {
            return
        }
        val phoneNumber = callDetails.handle?.schemeSpecificPart.orEmpty()
        val wakeLock = acquireWakeLock()
        runCatching { screeningExecutor.execute {
            var pending: CallRuleEngine.PendingRejection? = null
            try {
                val appContext = applicationContext
                // One settings snapshot covers both the rule engine and the answering module.
                val settings = runCatching {
                    CallGuardDatabase.readSettings(appContext)
                }.getOrNull()
                val ruleEngine = CallRuleEngine(appContext)
                var verdict = ruleEngine.evaluate(phoneNumber, settings)
                val shouldRejectForAnswering = runCatching {
                    OptionalAnsweringModule.shouldRejectUnknownCall(
                        appContext,
                        phoneNumber,
                        verdict,
                        settings,
                    )
                }.onFailure {
                    Log.e(TAG, "Could not evaluate callback-assistant rule", it)
                }.getOrDefault(false)
                if (shouldRejectForAnswering) {
                    verdict = verdict.copy(
                        allowed = false,
                        reason = "not_in_contacts",
                        phoneNumber = if (
                            PhoneNumbers.isHidden(phoneNumber) ||
                            phoneNumber.equals(PhoneNumbers.HIDDEN_NUMBER, ignoreCase = true)
                        ) {
                            PhoneNumbers.HIDDEN_NUMBER
                        } else {
                            verdict.phoneNumber
                        },
                    )
                }
                val response = CallResponse.Builder().apply {
                    if (!verdict.allowed) {
                        setDisallowCall(true)
                        setRejectCall(true)
                        setSkipCallLog(false)
                        setSkipNotification(true)
                    }
                }.build()

                // Reserve silent rejections before another screening pass can run.
                // The post-response worker replaces this reservation with the durable log.
                pending = ruleEngine.registerPendingRejection(verdict)
                val reservation = pending
                check(mainHandler.post {
                    try {
                        respondToCall(callDetails, response)
                    } catch (error: Exception) {
                        Log.e(TAG, "Could not return the call-screening response", error)
                    }
                    // Reply before optional notification and persistence.
                    try {
                        postResponseExecutor.execute {
                            try {
                                completePostResponseWork(
                                    appContext = appContext,
                                    originalPhoneNumber = phoneNumber,
                                    verdict = verdict,
                                    settings = settings,
                                    ruleEngine = ruleEngine,
                                    pending = reservation,
                                    wakeLock = wakeLock,
                                )
                            } finally {
                                ruleEngine.discardPendingRejection(reservation)
                            }
                        }
                    } catch (error: Exception) {
                        ruleEngine.discardPendingRejection(reservation)
                        releaseWakeLock(wakeLock)
                        Log.e(TAG, "Could not schedule call-screening side effects", error)
                    }
                }) { "Could not schedule the call-screening response" }
            } catch (error: Exception) {
                CallRuleEngine(applicationContext).discardPendingRejection(pending)
                releaseWakeLock(wakeLock)
                Log.e(TAG, "Could not screen the call", error)
            }
        } }.onFailure {
            releaseWakeLock(wakeLock)
            Log.e(TAG, "Could not schedule call screening", it)
        }
    }

    private fun completePostResponseWork(
        appContext: Context,
        originalPhoneNumber: String,
        verdict: CallRuleVerdict,
        settings: Map<String, String>?,
        ruleEngine: CallRuleEngine,
        pending: CallRuleEngine.PendingRejection?,
        wakeLock: PowerManager.WakeLock?,
    ) {
        CallScreeningPostResponseWork.complete(
            verdict = verdict,
            onRejectedCall = {
                runCatching {
                    OptionalAnsweringModule.handleRejectedCall(
                        appContext,
                        verdict.phoneNumber,
                        verdict.reason,
                        settings,
                    )
                }.onFailure {
                    Log.e(TAG, "Could not process callback-assistant notification", it)
                }
            },
            recordCallLog = {
                // Contact lookup is best-effort and must not prevent logging the rejection.
                val contactName = runCatching {
                    ContactLookup.lookupName(appContext, originalPhoneNumber)
                }.onFailure {
                    Log.w(TAG, "Could not look up blocked-call contact name", it)
                }.getOrNull()
                ruleEngine.recordPendingRejection(pending, verdict, contactName)
            },
            notifyCallHandled = { onDelivered ->
                CallScreeningEvents.notifyCallHandled(onDelivered)
            },
            onComplete = { releaseWakeLock(wakeLock) },
        )
    }

    private fun acquireWakeLock(): PowerManager.WakeLock? {
        val wakeLock = runCatching {
            (getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:Screening")
        }.onFailure {
            Log.w(TAG, "Could not create call-screening wake lock", it)
        }.getOrNull() ?: return null
        runCatching { wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) }
            .onFailure { Log.w(TAG, "Could not acquire call-screening wake lock", it) }
        return wakeLock
    }

    private fun releaseWakeLock(wakeLock: PowerManager.WakeLock?) {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock.release()
        }.onFailure { Log.w(TAG, "Could not release call-screening wake lock", it) }
    }

    private companion object {
        const val TAG = "CallGuardScreening"
        const val WAKE_LOCK_TIMEOUT_MS = 10_000L
        val mainHandler = Handler(Looper.getMainLooper())
        val screeningExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "CallGuardScreeningWorker").apply { isDaemon = true }
        }
        val postResponseExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "CallGuardPostResponseWorker").apply { isDaemon = true }
        }
    }
}
