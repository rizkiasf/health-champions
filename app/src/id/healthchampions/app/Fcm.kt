package id.healthchampions.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Firebase Cloud Messaging (v1.9): push instan chat + Ingatkan.
 * Layanan latar belakang v1.8 tetap jalan sebagai cadangan; dedupe
 * memakai penanda yang sama dengan polling (lastNotifiedMsgId untuk
 * chat, shownReminderIds untuk pengingat) sehingga ID yang sama tidak
 * pernah dinotifikasi dua kali, dari jalur mana pun datangnya.
 * Push instan baru bekerja setelah backend v1.9 terupload DAN file
 * kunci service account ditaruh di hosting; sebelum itu polling yang
 * mengantar notifikasi.
 */
object Fcm {
    /**
     * Inisialisasi Firebase MANUAL dan defensif (v1.12).
     * FirebaseInitProvider auto-init dibuang dari manifest: provider itu
     * jalan sebelum kode aplikasi apa pun sehingga crash di dalamnya
     * tidak bisa ditangkap. Sekarang Firebase baru disentuh setelah
     * Beranda tampil, dan kegagalan apa pun (termasuk Error seperti
     * NoClassDefFoundError, bukan hanya Exception) dicatat ke log
     * crash tanpa menjatuhkan aplikasi. Push tetap bekerja setelah
     * init berhasil; sebelum itu polling latar belakang yang mengantar.
     */
    @Volatile private var initTried = false
    @Volatile private var initOk = false
    fun ensureInit(context: Context): Boolean {
        if (initOk) return true
        if (initTried) return false
        initTried = true
        return try {
            if (FirebaseApp.getApps(context).isEmpty()) {
                FirebaseApp.initializeApp(context)
            }
            initOk = FirebaseApp.getApps(context).isNotEmpty()
            initOk
        } catch (t: Throwable) {
            CrashLog.note(context, "FirebaseApp.initializeApp", t)
            false
        }
    }

    /** Ambil token FCM perangkat lalu daftarkan ke backend (bila login). */
    fun register(context: Context) {
        if (!ensureInit(context)) return
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                try {
                    if (task.isSuccessful) task.result?.let { sendToken(context, it) }
                } catch (t: Throwable) { CrashLog.note(context, "Fcm.token", t) }
            }
        } catch (t: Throwable) {
            CrashLog.note(context, "Fcm.register", t)
        }
    }

    fun sendToken(context: Context, fcmToken: String) {
        val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
        prefs.edit().putString("fcmToken", fcmToken).apply()
        post(context, "register_fcm_token", fcmToken)
    }

    /** Cabut token di backend + hapus token FCM perangkat (saat logout). */
    fun unregister(context: Context) {
        val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
        val fcmToken = prefs.getString("fcmToken", "") ?: ""
        if (fcmToken.isNotEmpty()) post(context, "unregister_fcm_token", fcmToken)
        prefs.edit().remove("fcmToken").apply()
        if (ensureInit(context)) {
            try { FirebaseMessaging.getInstance().deleteToken() } catch (t: Throwable) {
                CrashLog.note(context, "Fcm.deleteToken", t)
            }
        }
    }

    private fun post(context: Context, action: String, fcmToken: String) {
        val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
        val token = prefs.getString("token", "") ?: ""
        if (token.isEmpty()) return
        val server = prefs.getString("server", "https://rizkiashari.tech/health-champions")
            ?: "https://rizkiashari.tech/health-champions"
        Thread {
            try {
                val conn = URL("$server/index.php?action=$action")
                    .openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 12000; conn.readTimeout = 12000
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use {
                    it.write(JSONObject().put("fcm_token", fcmToken).toString().toByteArray())
                }
                conn.responseCode // jalankan permintaan; gagal diam saja, dicoba lagi saat aplikasi dibuka
            } catch (_: Exception) {
            }
        }.start()
    }

    /** Tampilkan notifikasi push chat; dedupe ID pesan vs polling. */
    fun showChatPush(context: Context, data: Map<String, String>) {
        val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
        if (prefs.getString("token", "").isNullOrEmpty()) return
        val messageId = data["message_id"]?.toLongOrNull() ?: 0L
        val senderId = data["sender_id"]?.toLongOrNull() ?: 0L
        if (messageId <= prefs.getLong(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "lastNotifiedMsgId"), 0L)) return // sudah lewat polling/push lain
        prefs.edit().putLong(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "lastNotifiedMsgId"), messageId).apply()
        if (senderId == prefs.getLong(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "currentChatFriendId"), 0L)) return // chat sedang terbuka
        val from = data["sender_name"] ?: "Temanmu"
        val snippet = data["snippet"] ?: Logic.chatSnippet(data["kind"] ?: "text", "")
        notify(context, "chat_teman", "Chat teman", "Pesan chat baru dari teman",
            5000 + (messageId % 100000).toInt(), from, snippet,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("open_chat_friend_id", senderId)
                .putExtra("open_chat_friend_name", from)
                .putExtra("open_chat_friend_character", data["sender_character"] ?: "dino"),
            200 + (senderId % 10000).toInt())
    }

    /** Tampilkan notifikasi push Ingatkan; dedupe ID pengingat vs polling. */
    fun showReminderPush(context: Context, data: Map<String, String>) {
        val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
        if (prefs.getString("token", "").isNullOrEmpty()) return
        val reminderId = data["reminder_id"]?.toLongOrNull() ?: 0L
        if (reminderId <= 0) return
        val shown = prefs.getString(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "shownReminderIds"), "")
            ?.split(",")?.mapNotNull { it.toLongOrNull() }?.toSet() ?: emptySet()
        if (reminderId in shown) return
        prefs.edit().putString(Logic.scopedKeyForUsername(prefs.getString("username", "") ?: "", "shownReminderIds"),
            (shown + reminderId).toList().takeLast(200).joinToString(",")).apply()
        val from = data["from_name"] ?: "Temanmu"
        val message = data["message"] ?: "$from mengingatkanmu untuk bergerak hari ini."
        notify(context, "pengingat_teman", "Pengingat teman",
            "Saat teman menekan Ingatkan untukmu",
            (reminderId % 100000).toInt() + 1000, "$from mengingatkanmu", message,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            72)
    }

    private fun notify(context: Context, channelId: String, channelName: String,
                       channelDesc: String, notifId: Int, title: String, text: String,
                       open: Intent, requestCode: Int) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(
                channelId, channelName, NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = channelDesc })
        }
        val openIntent = PendingIntent.getActivity(
            context, requestCode, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = if (Build.VERSION.SDK_INT >= 26)
            android.app.Notification.Builder(context, channelId)
        else @Suppress("DEPRECATION") android.app.Notification.Builder(context)
        nm.notify(notifId, builder
            .setSmallIcon(context.resources.getIdentifier(
                "ic_launcher", "mipmap", context.packageName).takeIf { it != 0 }
                ?: android.R.drawable.sym_def_app_icon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build())
    }
}

class PushService : FirebaseMessagingService() {
    override fun onCreate() {
        super.onCreate()
        // proses bisa dimulai sistem hanya untuk push: init manual dulu
        Fcm.ensureInit(this)
    }

    override fun onNewToken(token: String) {
        try { Fcm.sendToken(this, token) } catch (t: Throwable) {
            CrashLog.note(this, "PushService.onNewToken", t)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        try { when (message.data["type"]) {
            "chat" -> Fcm.showChatPush(this, message.data)
            "reminder" -> Fcm.showReminderPush(this, message.data)
        } } catch (t: Throwable) { CrashLog.note(this, "PushService.onMessageReceived", t) }
    }
}
