package com.ivy.legacy.banknotif

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class BankNotifListener : NotificationListenerService() {

    @Inject
    lateinit var bankNotifs: BankNotifs

    override fun onListenerConnected() {
        bankNotifs.refreshAccess()
        // Pick up bank notifications that arrived while the listener was stopped
        // and are still in the shade. Duplicates are ignored by BankNotifs.
        runCatching { activeNotifications }.getOrNull()
            ?.sortedBy { it.postTime }
            ?.forEach(::handle)
    }

    override fun onListenerDisconnected() {
        bankNotifs.refreshAccess()
        runCatching { requestRebind(ComponentName(this, BankNotifListener::class.java)) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        handle(sbn)
    }

    private fun handle(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        if (sbn.isOngoing) return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = notification.extras ?: return
        val text = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim()
        if (text.isNullOrEmpty()) return
        runCatching { bankNotifs.onNotification(pkg = sbn.packageName, text = text, time = sbn.postTime) }
    }
}
