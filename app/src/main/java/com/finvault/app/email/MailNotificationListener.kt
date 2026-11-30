package com.finvault.app.email

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Email equivalent of the live SMS receiver: when the Gmail app posts a
 * new-mail notification, pull the latest messages right away. Notification
 * content is not read or stored — it is only used as a "new mail" signal.
 */
class MailNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName in MAIL_APPS) GmailSyncWorker.syncRecent(applicationContext)
    }

    companion object {
        private val MAIL_APPS = setOf("com.google.android.gm", "com.google.android.gm.lite")

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
            val me = ComponentName(context, MailNotificationListener::class.java).flattenToString()
            return enabled.split(':').any { it == me }
        }
    }
}
