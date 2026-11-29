package ai.fillmate.autofill.a11y

import ai.fillmate.autofill.R
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Bitwarden-style ongoing notification: tap Autofill → accessibility service scans + dumps.
 */
object A11yAutofillNotifier {
    const val CHANNEL_ID = "fillmate_a11y_autofill"
    const val NOTIFICATION_ID = 42001
    const val ACTION_AUTOFILL = "ai.fillmate.autofill.a11y.ACTION_AUTOFILL"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.fillmate_a11y_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.fillmate_a11y_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun build(context: Context): Notification {
        ensureChannel(context)
        val autofillIntent = Intent(ACTION_AUTOFILL).setPackage(context.packageName)
        val autofillPending = PendingIntent.getBroadcast(
            context,
            0,
            autofillIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }

        return builder
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(context.getString(R.string.fillmate_a11y_notification_title))
            .setContentText(context.getString(R.string.fillmate_a11y_notification_text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                android.R.drawable.ic_menu_edit,
                context.getString(R.string.fillmate_a11y_action_autofill),
                autofillPending,
            )
            .setContentIntent(autofillPending)
            .build()
    }

    fun show(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, build(context))
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java)
            ?.cancel(NOTIFICATION_ID)
    }
}
