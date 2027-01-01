package id.healthchampions.app

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * v1.12: penangkap crash global + log non-fatal.
 *
 * v1.8-v1.11 tidak pernah terbukti bisa dibuka di POCO Mas (crash
 * "terus berhenti" setelah instal). Tanpa log, penyebabnya menebak.
 * Handler ini dipasang sedini mungkin (App.attachBaseContext, sebelum
 * ContentProvider dan Activity) dan:
 *  - menulis stack trace ke filesDir/crash-log.txt,
 *  - membuka CrashActivity (proses terpisah :crash, tanpa Firebase/
 *    font/aset) berisi pesan crash + tombol Salin/Bagikan log,
 *  - lalu mematikan proses yang crash.
 * Kegagalan non-fatal (Firebase, foreground service, sensor, aset)
 * dicatat lewat note() ke file yang sama tanpa menjatuhkan aplikasi.
 */
object CrashLog {
    private const val FILE = "crash-log.txt"
    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        // proses layar crash jangan memasang handler lagi (anti loop)
        val proc = currentProcessName()
        if (proc != null && proc.endsWith(":crash")) return
        installed = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try { write(app, "CRASH", thread.name, error) } catch (_: Throwable) {}
            try {
                app.startActivity(
                    Intent(app, CrashActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                )
            } catch (_: Throwable) {}
            try { previous?.uncaughtException(thread, error) } catch (_: Throwable) {}
            Process.killProcess(Process.myPid())
            System.exit(10)
        }
    }

    private fun currentProcessName(): String? = try {
        if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else File("/proc/self/cmdline").readText().trim { it <= ' ' || it == '\u0000' }
    } catch (_: Throwable) { null }

    /** Catat kegagalan yang berhasil ditahan agar aplikasi tetap jalan. */
    fun note(context: Context, where: String, error: Throwable) {
        try { write(context.applicationContext, "DITAHAN", where, error) } catch (_: Throwable) {}
    }

    fun read(context: Context): String = try {
        val f = File(context.filesDir, FILE)
        if (f.exists()) f.readText().takeLast(30000) else ""
    } catch (_: Throwable) { "" }

    private fun write(context: Context, kind: String, where: String, error: Throwable) {
        val sw = StringWriter()
        error.printStackTrace(PrintWriter(sw))
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        } catch (_: Throwable) { "?" }
        val entry = buildString {
            append("=== $kind $stamp | Health Champions v$version | ")
            append("${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | $where ===\n")
            append(sw.toString())
            append("\n")
        }
        val f = File(context.filesDir, FILE)
        val old = if (f.exists()) f.readText() else ""
        // simpan hanya ekor log agar file tidak membengkak
        f.writeText((old + entry).takeLast(60000))
    }
}

/** Application: pasang penangkap crash sebelum provider/activity apa pun. */
class App : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        CrashLog.install(base)
    }
}

/**
 * Layar error sederhana di proses terpisah (:crash). Sengaja tidak
 * memakai font/aset/Firebase/service apa pun agar tetap bisa tampil
 * walau bagian lain aplikasi yang rusak.
 */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val log = CrashLog.read(this).ifBlank { "(log crash kosong)" }
        val dp = resources.displayMetrics.density
        fun pad(v: Int) = (v * dp).toInt()

        val title = TextView(this).apply {
            text = "Health Champions mengalami gangguan"
            textSize = 20f
            setPadding(pad(20), pad(24), pad(20), pad(8))
        }
        val hint = TextView(this).apply {
            text = "Aplikasi tertutup karena error. Tekan \"Bagikan log\" lalu kirim " +
                "ke Hihu supaya penyebabnya bisa diperbaiki. Login dan data Mas aman."
            textSize = 14f
            setPadding(pad(20), 0, pad(20), pad(12))
        }
        val body = TextView(this).apply {
            text = log
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(pad(20), pad(8), pad(20), pad(8))
        }
        val scroll = ScrollView(this).apply {
            addView(body)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(pad(12), pad(8), pad(12), pad(16))
        }
        fun btn(label: String, action: () -> Unit) = Button(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = pad(4); rightMargin = pad(4)
            }
            setOnClickListener { try { action() } catch (_: Throwable) {} }
        }
        row.addView(btn("Salin log") {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Log crash Health Champions", log))
            Toast.makeText(this, "Log tersalin. Tempel di chat Hihu ya.", Toast.LENGTH_LONG).show()
        })
        row.addView(btn("Bagikan log") {
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Log crash Health Champions")
                    putExtra(Intent.EXTRA_TEXT, log)
                }, "Kirim log crash"))
        })
        row.addView(btn("Buka aplikasi") {
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            finish()
        })
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title); addView(hint); addView(scroll); addView(row)
        })
    }
}
