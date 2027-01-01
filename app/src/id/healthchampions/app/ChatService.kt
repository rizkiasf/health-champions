package id.healthchampions.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Layanan latar belakang selalu aktif (pilihan Mas v1.8, bukan Firebase).
 * Selama login, service ini hidup dengan notifikasi menetap kecil dan
 * polling pesan chat baru + pengingat teman tiap ~25 detik, sehingga
 * notifikasi chat/Ingatkan muncul hampir langsung walau aplikasi tertutup.
 * Berhenti saat logout, mulai lagi setelah reboot bila masih login
 * (ReminderPoll menerima BOOT_COMPLETED). Polling alarm 15 menit lama
 * tetap jadi cadangan bila service dibunuh sistem.
 *
 * Jujur: notifikasi menetap selalu tampil, baterai sedikit lebih boros,
 * dan MIUI tetap bisa membunuh service bila autostart/penghemat baterai
 * tidak diatur untuk aplikasi ini.
 */
class ChatService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try { startForegroundWithNotification() } catch (t: Throwable) {
            // gagal foreground tidak boleh membuat aplikasi crash berulang;
            // polling alarm 15 menit tetap jadi cadangan. Throwable (bukan
            // hanya Exception) agar Error pun tertahan dan tercatat.
            CrashLog.note(this, "ChatService.startForeground", t)
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
            stopSelf(); return
        }
        getSharedPreferences("health_champions", MODE_PRIVATE)
            .edit().putBoolean("chatServiceRunning", true).apply()
        running = true
        worker = Thread {
            while (running) {
                try {
                    val prefs = getSharedPreferences("health_champions", MODE_PRIVATE)
                    if (prefs.getString("token", "").isNullOrEmpty()) {
                        stopSelf()
                        break
                    }
                    // pengingat + pesan chat baru; chat yang sedang terbuka
                    // di aplikasi tidak perlu notifikasi
                    ReminderPoll.checkNow(this)
                } catch (t: Throwable) {
                    CrashLog.note(this, "ChatService.polling", t)
                }
                try { Thread.sleep(25_000) } catch (_: InterruptedException) { break }
            }
        }.apply { isDaemon = true; start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("health_champions", MODE_PRIVATE)
        if (prefs.getString("token", "").isNullOrEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        getSharedPreferences("health_champions", MODE_PRIVATE)
            .edit().putBoolean("chatServiceRunning", false).apply()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(
                CHANNEL_ID, "Layanan latar belakang", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Menjaga chat dan pengingat teman tetap masuk" })
        }
        val openIntent = PendingIntent.getActivity(
            this, 90,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        val notif = builder
            .setSmallIcon(resources.getIdentifier("ic_launcher", "mipmap", packageName).takeIf { it != 0 } ?: android.R.drawable.sym_def_app_icon)
            .setContentTitle("Health Champions aktif")
            .setContentText("Siap menerima chat & pengingat")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    companion object {
        private const val CHANNEL_ID = "layanan_latar"
        private const val NOTIF_ID = 9001

        fun start(context: Context) {
            val prefs = context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
            if (prefs.getString("token", "").isNullOrEmpty()) return
            try {
                val intent = Intent(context, ChatService::class.java)
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (t: Throwable) {
                // sistem menolak start dari latar belakang; alarm 15 menit
                // tetap jadi cadangan, service dicoba lagi saat aplikasi dibuka
                CrashLog.note(context, "ChatService.start", t)
            }
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, ChatService::class.java)) }
            catch (_: Throwable) {}
            context.getSharedPreferences("health_champions", Context.MODE_PRIVATE)
                .edit().putBoolean("chatServiceRunning", false).apply()
        }
    }
}
