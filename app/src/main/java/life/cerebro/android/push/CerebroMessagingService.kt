package life.cerebro.android.push

import android.app.PendingIntent
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import life.cerebro.android.CerebroApplication
import life.cerebro.android.MainActivity
import life.cerebro.android.R

/**
 * FCM entry point. Token rotations go straight to the desktop; data messages (`title`, `body`, `url`) are shown as
 * notifications whose tap opens `url` in the web view (same-origin only). Messages with a `notification` block are
 * drawn by the system while the app is in the background; their `url` data arrives as an extra on the launch intent.
 */
class CerebroMessagingService : FirebaseMessagingService() {
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onNewToken(token: String) {
        (application as CerebroApplication).push.onNewToken(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val title = message.notification?.title ?: message.data["title"] ?: getString(R.string.app_name)
        val body = message.notification?.body ?: message.data["body"] ?: return
        val url = message.data["url"]

        val tap = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .apply { if (url != null) putExtra(MainActivity.EXTRA_URL, url) }
        val pending = PendingIntent.getActivity(this, message.messageId.hashCode(), tap,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val n = NotificationCompat.Builder(this, PushRegistrar.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(ContextCompat.getColor(this, R.color.accent))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            NotificationManagerCompat.from(this).notify(message.messageId.hashCode(), n)
        } catch (_: SecurityException) {
            // POST_NOTIFICATIONS was refused: nothing to show.
        }
    }
}
