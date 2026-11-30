package com.ivy.legacy.banknotif

import android.app.Notification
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
    }

    override fun onListenerDisconnected() {
        bankNotifs.refreshAccess()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val notification = sbn.notification ?: return
        if (sbn.isOngoing) return
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = notification.extras ?: return
        val text = (
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            )?.toString()?.trim()
        if (text.isNullOrEmpty()) return
        bankNotifs.onNotification(pkg = sbn.packageName, text = text, time = sbn.postTime)
    }
}
