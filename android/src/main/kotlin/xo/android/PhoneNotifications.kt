package xo.android

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import xo.core.messages.NotificationService
import java.util.concurrent.ConcurrentHashMap

/**
 * This phone's notifications, as a source for [NotificationService]. Android only lets an app
 * read them after the user turns on notification access for it in system settings; until then
 * nothing is read and nothing is forwarded. Even then, forwarding goes only to devices the user
 * allowed (the "notifications" permission), and only while they are connected.
 *
 * Not forwarded: X Omnicron's own notifications, ongoing ones (music, navigation, downloads),
 * group summaries, and ones an app marks secret (hidden even on the lock screen).
 */
// Holds only the application context, and the listener service only while Android has it bound.
@android.annotation.SuppressLint("StaticFieldLeak")
object PhoneNotifications : NotificationService.NotificationSource {
    private lateinit var context: Context
    @Volatile private var listener: XoNotificationListener? = null
    /** What was last forwarded per key, so an unchanged repost isn't sent again. */
    private val lastSent = ConcurrentHashMap<String, Int>()

    fun init(c: Context) { context = c.applicationContext }

    /** The user turned on notification access for X Omnicron in Android's settings. */
    fun accessGranted(c: Context = context) = c.packageName in NotificationManagerCompat.getEnabledListenerPackages(c)

    /** Opens Android's notification-access settings (on this app's page where the OS supports it). */
    fun openAccessSettings(c: Context) {
        val detail = if (Build.VERSION.SDK_INT >= 30) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(c, XoNotificationListener::class.java).flattenToString())
        } else null
        val fallback = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        for (i in listOfNotNull(detail, fallback)) {
            if (runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
    }

    override val available: Boolean get() = listener != null

    override fun current(): List<NotificationService.Posted> =
        runCatching { listener?.activeNotifications.orEmpty().mapNotNull(::toPosted) }.getOrDefault(emptyList())

    override fun dismiss(key: String) {
        runCatching { listener?.cancelNotification(key) }
    }

    internal fun connected(l: XoNotificationListener) {
        listener = l
        lastSent.clear()
        app()?.notifications?.sourceChanged()
    }

    internal fun disconnected(l: XoNotificationListener) {
        if (listener === l) listener = null
        app()?.notifications?.sourceChanged()
    }

    internal fun posted(sbn: StatusBarNotification) {
        val p = toPosted(sbn) ?: return
        val hash = (p.app + p.title + p.text).hashCode()
        if (lastSent.put(p.key, hash) == hash) return
        app()?.notifications?.posted(p)
    }

    internal fun removed(sbn: StatusBarNotification) {
        lastSent.remove(sbn.key)
        app()?.notifications?.removed(sbn.key)
    }

    private fun app() = if (::context.isInitialized) context as? XoApp else null

    private fun toPosted(sbn: StatusBarNotification): NotificationService.Posted? {
        if (sbn.packageName == context.packageName || sbn.isOngoing) return null
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
        if (n.visibility == Notification.VISIBILITY_SECRET) return null
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().trim()
        if (title.isEmpty() && text.isEmpty()) return null
        return NotificationService.Posted(sbn.key, appName(sbn, extras), title, text, sbn.postTime, sbn.isClearable)
    }

    /** The posting app's name. The notification carries its app info, so no package query is needed. */
    private fun appName(sbn: StatusBarNotification, extras: android.os.Bundle): String {
        val info = runCatching {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 33) extras.getParcelable("android.appInfo", ApplicationInfo::class.java) else extras.getParcelable("android.appInfo")
        }.getOrNull()
        return info?.let { runCatching { context.packageManager.getApplicationLabel(it).toString() }.getOrNull() } ?: sbn.packageName
    }
}

/** Android binds this once the user turns on notification access for X Omnicron. */
class XoNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() = PhoneNotifications.connected(this)
    override fun onListenerDisconnected() = PhoneNotifications.disconnected(this)
    override fun onNotificationPosted(sbn: StatusBarNotification) = PhoneNotifications.posted(sbn)
    override fun onNotificationRemoved(sbn: StatusBarNotification) = PhoneNotifications.removed(sbn)
}
