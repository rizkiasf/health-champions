package id.healthchampions.app

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

/**
 * Notifikasi pengingat teman tanpa FCM (butuh proyek Firebase Mas).
 * AlarmManager berkala ~15 menit mengambil pengingat masuk dari API yang
 * sudah ada (leaderboard, yang sekaligus menandai pengingat terlihat di
 * server), lalu menampilkan notifikasi Android untuk pengingat baru saja
 * (dedupe ID tersimpan). Juga dijadwalkan ulang setelah reboot dan login;
 * berhenti setelah logout (token kosong = tidak menampilkan apa pun).
 *
 * Jujur: tanpa FCM notifikasi tidak instan, bisa terlambat sampai sekitar
 * 15 menit, MIUI bisa menunda lebih lama bila penghemat baterai membatasi.
 * Saat aplikasi terbuka, pengingat langsung muncul saat sinkron.
 */
class ReminderPoll : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
            if (prefs.getString("token", "").isNullOrEmpty() &&
                !(intent?.action == ACTION_SLEEP && prefs.getBoolean("demo", false)))
                return // logout: diam
            if (intent?.action == ACTION_SLEEP) {
                showSleepReminder(context)
                val t = prefs.getString("sleepReminderTime", "22:00") ?: "22:00"
                val parts = t.split(":")
                scheduleSleep(context, parts.getOrNull(0)?.toIntOrNull() ?: 22,
                    parts.getOrNull(1)?.toIntOrNull() ?: 0)
                return
            }
            if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
                // v1.12: foreground service TIDAK auto-start dari boot
                // (jalur yang bisa crash/ditolak sistem). Alarm 15 menit +
                // push FCM mengantar notifikasi; service mulai lagi
                // setelah Beranda tampil saat aplikasi dibuka.
                schedule(context)
            }
        } catch (t: Throwable) {
            CrashLog.note(context, "ReminderPoll.onReceive", t)
            return
        }
        val pending = goAsync()
        Thread {
            try { checkNow(context) } catch (t: Throwable) {
                CrashLog.note(context, "ReminderPoll.checkNow", t)
            } finally { pending.finish() }
        }.start()
    }

    companion object {
        private const val CHANNEL_ID = "pengingat_teman"
        private const val REQUEST = 71
        const val ACTION_SLEEP = "id.healthchampions.app.SLEEP_REMINDER"
        private const val REQUEST_SLEEP = 73

        /** Pengingat malam harian untuk tidur (v1.13), alarm tidak eksak. */
        fun scheduleSleep(context: Context, hour: Int, minute: Int) {
          try {
            val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
            prefs.edit().putString("sleepReminderTime",
                String.format("%02d:%02d", hour, minute)).apply()
            val cal = java.util.Calendar.getInstance().apply {
                set(java.util.Calendar.HOUR_OF_DAY, hour)
                set(java.util.Calendar.MINUTE, minute)
                set(java.util.Calendar.SECOND, 0)
                if (timeInMillis <= System.currentTimeMillis())
                    add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, cal.timeInMillis,
                AlarmManager.INTERVAL_DAY, sleepPendingIntent(context))
          } catch (t: Throwable) { CrashLog.note(context, "ReminderPoll.scheduleSleep", t) }
        }
        fun cancelSleep(context: Context) {
            try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                am.cancel(sleepPendingIntent(context))
            } catch (_: Throwable) {}
        }
        private fun sleepPendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(context, REQUEST_SLEEP,
                Intent(context, ReminderPoll::class.java).setAction(ACTION_SLEEP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun showSleepReminder(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(
                    CHANNEL_ID, "Pengingat teman", NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = "Saat teman menekan Ingatkan untukmu" })
            }
            val openIntent = PendingIntent.getActivity(context, 74,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val builder = if (Build.VERSION.SDK_INT >= 26)
                android.app.Notification.Builder(context, CHANNEL_ID)
            else @Suppress("DEPRECATION") android.app.Notification.Builder(context)
            nm.notify(7300, builder
                .setSmallIcon(context.resources.getIdentifier("ic_launcher", "mipmap", context.packageName).takeIf { it != 0 } ?: android.R.drawable.sym_def_app_icon)
                .setContentTitle("Waktunya bersiap tidur")
                .setContentText("Catat jam tidurmu di Health Champions agar tidurmu teratur.")
                .setContentIntent(openIntent).setAutoCancel(true).build())
        }

        fun schedule(context: Context) {
          try {
            val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
            if (prefs.getString("token", "").isNullOrEmpty()) return
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 15 * 60 * 1000L,
                15 * 60 * 1000L,
                pendingIntent(context)
            )
          } catch (t: Throwable) { CrashLog.note(context, "ReminderPoll.schedule", t) }
        }

        fun cancel(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pendingIntent(context))
        }

        private fun pendingIntent(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context, REQUEST,
                Intent(context, ReminderPoll::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

        /** Ambil pengingat masuk dari API; tampilkan yang baru saja. */
        fun checkNow(context: Context) {
            val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
            val token = prefs.getString("token", "") ?: ""
            if (token.isEmpty()) return
            val server = prefs.getString("server", "https://rizkiashari.tech/health-champions")
                ?: "https://rizkiashari.tech/health-champions"
            val conn = URL("$server/index.php?action=leaderboard&day=${LocalDate.now()}")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 12000; conn.readTimeout = 12000
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (conn.responseCode !in 200..299) return
            val body = conn.inputStream.bufferedReader().readText()
            val reminders = org.json.JSONObject(body).optJSONArray("reminders")
            if (reminders != null) showNewReminders(context, reminders)
            checkNewMessages(context, prefs.getLong(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "currentChatFriendId"), 0L))
        }

        /**
         * Pesan chat baru untuk notifikasi (v1.8). Dedupe lewat ID pesan
         * terakhir yang sudah dinotifikasi; ketuk notifikasi membuka chat
         * teman pengirim. [suppressFriendId] = teman yang chat-nya sedang
         * terbuka di aplikasi, pesannya tidak perlu notifikasi.
         */
        fun checkNewMessages(context: Context, suppressFriendId: Long = 0L) {
            val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
            val token = prefs.getString("token", "") ?: ""
            if (token.isEmpty()) return
            val server = prefs.getString("server", "https://rizkiashari.tech/health-champions")
                ?: "https://rizkiashari.tech/health-champions"
            val afterId = prefs.getLong(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "lastNotifiedMsgId"), 0L)
            val conn = URL("$server/index.php?action=new_messages&after_id=$afterId")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 12000; conn.readTimeout = 12000
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (conn.responseCode !in 200..299) return
            val messages = org.json.JSONObject(conn.inputStream.bufferedReader().readText())
                .optJSONArray("messages") ?: return
            if (messages.length() == 0) return
            var maxId = afterId
            val fresh = mutableListOf<org.json.JSONObject>()
            for (i in 0 until messages.length()) {
                val m = messages.getJSONObject(i)
                maxId = maxOf(maxId, m.optLong("id"))
                if (m.optLong("sender_id") != suppressFriendId) fresh.add(m)
            }
            // catat dulu agar tidak dobel walau notifikasi gagal tampil
            prefs.edit().putLong(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "lastNotifiedMsgId"), maxId).apply()
            if (fresh.isEmpty()) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(
                    "chat_teman", "Chat teman", NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = "Pesan chat baru dari teman" })
            }
            fresh.takeLast(3).forEach { m ->
                val senderId = m.optLong("sender_id")
                val from = m.optString("sender_name", "Temanmu")
                val snippet = Logic.chatSnippet(m.optString("kind"), m.optString("body"))
                val openIntent = PendingIntent.getActivity(
                    context, 200 + (senderId % 10000).toInt(),
                    Intent(context, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra("open_chat_friend_id", senderId)
                        .putExtra("open_chat_friend_name", from)
                        .putExtra("open_chat_friend_character", m.optString("sender_character", "dino")),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val builder = if (Build.VERSION.SDK_INT >= 26)
                    android.app.Notification.Builder(context, "chat_teman")
                else @Suppress("DEPRECATION") android.app.Notification.Builder(context)
                val notif = builder
                    .setSmallIcon(context.resources.getIdentifier("ic_launcher", "mipmap", context.packageName).takeIf { it != 0 } ?: android.R.drawable.sym_def_app_icon)
                    .setContentTitle(from)
                    .setContentText(snippet)
                    .setStyle(android.app.Notification.BigTextStyle().bigText(snippet))
                    .setContentIntent(openIntent)
                    .setAutoCancel(true)
                    .build()
                nm.notify(5000 + (m.optLong("id") % 100000).toInt(), notif)
            }
        }

        /** Tampilkan notifikasi untuk pengingat yang belum pernah ditampilkan. */
        fun showNewReminders(context: Context, reminders: JSONArray) {
            if (reminders.length() == 0) return
            val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
            if (prefs.getString("token", "").isNullOrEmpty()) return
            val shown = prefs.getString(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "shownReminderIds"), "")
                ?.split(",")?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
            val byId = (0 until reminders.length()).map { reminders.getJSONObject(it) }
                .associateBy { it.optLong("id") }
            val fresh = Logic.newReminderIds(byId.keys, shown)
            if (fresh.isEmpty()) return
            // catat dulu agar tidak dobel walau notifikasi gagal tampil
            prefs.edit().putString(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "shownReminderIds"),
                (shown + fresh).toList().takeLast(200).joinToString(",")).apply()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(
                    CHANNEL_ID, "Pengingat teman", NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = "Saat teman menekan Ingatkan untukmu" })
            }
            val openIntent = PendingIntent.getActivity(
                context, 72,
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            fresh.take(3).forEach { id ->
                val r = byId[id] ?: return@forEach
                val from = r.optString("from_name", "Temanmu")
                val message = r.optString("message",
                    "$from mengingatkanmu untuk bergerak hari ini.")
                val builder = if (Build.VERSION.SDK_INT >= 26)
                    android.app.Notification.Builder(context, CHANNEL_ID)
                else @Suppress("DEPRECATION") android.app.Notification.Builder(context)
                val notif = builder
                    .setSmallIcon(context.resources.getIdentifier("ic_launcher", "mipmap", context.packageName).takeIf { it != 0 } ?: android.R.drawable.sym_def_app_icon)
                    .setContentTitle("$from mengingatkanmu")
                    .setContentText(message)
                    .setStyle(android.app.Notification.BigTextStyle().bigText(message))
                    .setContentIntent(openIntent)
                    .setAutoCancel(true)
                    .build()
                nm.notify((id % 100000).toInt() + 1000, notif)
            }
        }
    }
}
