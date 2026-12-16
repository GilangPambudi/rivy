package com.ivy.legacy.banknotif

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dagger.hilt.android.AndroidEntryPoint
import org.json.JSONArray
import javax.inject.Inject

@AndroidEntryPoint
class BankNotifListener : NotificationListenerService() {

    @Inject
    lateinit var bankNotifs: BankNotifs

    @Inject
    lateinit var log: BankNotifLog

    override fun onListenerConnected() {
        bankNotifs.refreshAccess()
        runCatching { bankNotifs.logListener("listener_connected") }
        // Pick up bank notifications that arrived while the listener was stopped
        // and are still in the shade. Duplicates are ignored by BankNotifs.
        runCatching { activeNotifications }.getOrNull()
            ?.sortedBy { it.postTime }
            ?.forEach { handle(it, from = "shade") }
    }

    override fun onListenerDisconnected() {
        bankNotifs.refreshAccess()
        runCatching { bankNotifs.logListener("listener_disconnected") }
        runCatching { requestRebind(ComponentName(this, BankNotifListener::class.java)) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handle(sbn, from = "posted")
    }

    private fun handle(sbn: StatusBarNotification, from: String) {
        val notification = sbn.notification ?: return
        val watched = runCatching { bankNotifs.watches(sbn.packageName) }.getOrDefault(false)
        val extras = notification.extras
        val text = extras?.let {
            (
                it.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: it.getCharSequence(Notification.EXTRA_TEXT)
                )?.toString()?.trim()
        }
        val skip = when {
            sbn.isOngoing -> "ongoing"
            notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 -> "group_summary"
            extras == null -> "no_extras"
            text.isNullOrEmpty() -> "no_text"
            else -> null
        }
        // Gmail is logged only for emails with an amount: the rest is noise and sign-in codes.
        val worthLogging = watched &&
            (sbn.packageName != GMAIL_PKG || (text != null && BankNotifParser.parse(text) != null))
        if (worthLogging) logRaw(sbn, from, skip)
        if (skip != null || text == null) return
        runCatching { bankNotifs.onNotification(pkg = sbn.packageName, text = text, time = sbn.postTime) }
    }

    private companion object {
        const val GMAIL_PKG = "com.google.android.gm"
    }

    /** Everything the notification carries, so the log shows what parsing never saw. */
    private fun logRaw(sbn: StatusBarNotification, from: String, skip: String?) = runCatching {
        val n = sbn.notification
        val e = n.extras
        fun cs(key: String) = e?.getCharSequence(key)?.toString().orEmpty()
        log.log("notification") {
            put("from", from)
            put("pkg", sbn.packageName)
            put("key", sbn.key.orEmpty())
            put("post_time", sbn.postTime)
            put("skipped", skip.orEmpty())
            put("title", cs(Notification.EXTRA_TITLE))
            put("title_big", cs(Notification.EXTRA_TITLE_BIG))
            put("text", cs(Notification.EXTRA_TEXT))
            put("big_text", cs(Notification.EXTRA_BIG_TEXT))
            put("sub_text", cs(Notification.EXTRA_SUB_TEXT))
            put("summary_text", cs(Notification.EXTRA_SUMMARY_TEXT))
            put("info_text", cs(Notification.EXTRA_INFO_TEXT))
            put("ticker", n.tickerText?.toString().orEmpty())
            put(
                "lines",
                JSONArray(e?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it.toString() }.orEmpty())
            )
            put("category", n.category.orEmpty())
            put("group", n.group.orEmpty())
        }
    }
}
