package dev.breaker.dictation.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.breaker.dictation.R
import dev.breaker.dictation.SettingsLauncherActivity
import dev.breaker.dictation.core.model.ReleaseInfo
import dev.breaker.dictation.wiring.UpdaterLastNotifiedStore

/**
 * The notification about an available app update, on a channel of its own.
 *
 * There is one: the update is ready (a tap opens the launcher on [NotificationRoute.ROUTE_ABOUT]).
 * The words are constants in plain words for the user. The notice carries the title
 * "Breaker update ready".
 *
 * The tap is one [PendingIntent.getActivity] made in openLauncher(), immutable, with a request code
 * of its own.
 *
 * When the user has switched notifications off nothing is shown and nothing fails; the call returns.
 *
 * The "already told" state is stored by version string in a file, so the same release does not
 * re-notify after a dismiss or a tap that cancels the install.
 *
 * [cancel] takes the notice down when its update is withdrawn or installed. It leaves the told version as it
 * is, so the same version offered again shows the Install row on About and posts no second notice.
 */
internal class UpdaterNotifications(private val context: Context) {

    /**
     * Posts the update-ready notification if this version has not been notified yet.
     */
    fun post(release: ReleaseInfo) {
        val store = UpdaterLastNotifiedStore(context.getFileStreamPath(UpdaterLastNotifiedStore.FILE_NAME))
        val lastNotified = store.get()
        if (lastNotified != null && lastNotified == release.version) return

        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT))
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_mic)
                .setContentTitle(TITLE)
                .setContentText(textFor(release.version))
                .setContentIntent(openLauncher())
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
            manager.notify(NOTIFICATION_ID, notification.build())
            store.set(release.version)
        } catch (e: RuntimeException) {
            // The platform refused the notification; there is nothing else to show it with.
        }
    }

    /** Takes the update notice down. Harmless when it is not up. */
    fun cancel() {
        try {
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        } catch (_: RuntimeException) {
            // The platform refused the call; the notice stays until the user dismisses it.
        }
    }

    private fun textFor(version: String): String = "Version $version is available. Tap to install."

    /**
     * Creates the pending intent that opens the launcher on the About screen.
     */
    private fun openLauncher(): PendingIntent {
        val intent = Intent(context, SettingsLauncherActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(NotificationRoute.EXTRA_ROUTE, NotificationRoute.ROUTE_ABOUT)
        return PendingIntent.getActivity(context, NOTIFICATION_REQUEST, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        const val CHANNEL_ID: String = "updater"
        const val CHANNEL_NAME: String = "Updater"
        const val TITLE: String = "Breaker update ready"

        const val NOTIFICATION_ID: Int = 5
        const val NOTIFICATION_REQUEST: Int = 5
    }
}
