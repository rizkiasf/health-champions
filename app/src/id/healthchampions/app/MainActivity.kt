package id.healthchampions.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.text.InputType
import android.view.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter

class MainActivity : Activity(), SensorEventListener {
    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var content: FrameLayout
    private lateinit var navBar: LinearLayout
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())

    private var screen = "beranda"
    private var registerMode = false
    private var pickCharacter = "dino"
    private var players: List<Player> = emptyList()
    private var inviteCode: String
        get() = prefStr(akey("inviteCode"))
        set(v) { prefs.edit().putString(akey("inviteCode"), v).apply() }
    private var statusMsg = ""
    private var sensorAvailable = false
    private var counterAvailable = false
    private var detectorAvailable = false
    private var detectorSessionEvents = 0
    private var diagViews: List<TextView> = emptyList()
    private var permissionPrompted = false
    private var lastPermissionGranted: Boolean? = null
    private var characterView: CharacterView? = null
    private var pillSteps: TextView? = null
    private var pillRank: TextView? = null
    private var estimateView: TextView? = null
    private var progressView: ProgressView? = null
    private var bigRemaining: TextView? = null
    private var rankingBox: LinearLayout? = null
    private var lastSyncAt = 0L
    private var syncStatusView: TextView? = null
    private val stepSyncRunnable = Runnable { if (loggedIn) syncOnline() }
    private var shownSteps = -1
    private var updateDismissed = false
    private var scannerCamera: android.hardware.Camera? = null
    private var scannerBusy = false
    private var scannerDone = false
    private var countAnimator: android.animation.ValueAnimator? = null
    // chat teman v1.8
    private var chatFriend: Player? = null
    private var chatBox: LinearLayout? = null
    private var chatScroll: ScrollView? = null
    private var chatInput: EditText? = null
    private var chatLastId = 0L
    private val chatShownIds = mutableSetOf<Long>()
    private val chatTickViews = mutableMapOf<Long, TextView>()
    private var unreadByFriend: Map<Long, Int> = emptyMap()
    private val stickerCache = mutableMapOf<String, Bitmap>()
    private val photoCache = mutableMapOf<String, Bitmap>()

    // ---------- state tersimpan ----------
    private fun prefStr(k: String, d: String = "") = prefs.getString(k, d) ?: d
    private val token get() = prefStr("token")
    private val demo get() = prefs.getBoolean("demo", false)
    private val loggedIn get() = token.isNotEmpty()
    private val myName get() = prefStr(akey("name"), "Rizki")
    private val myUsername get() = prefStr("username")
    private val myCharacter get() = prefStr(akey("character"), "dino")
    private val target get() = prefs.getInt(akey("target"), 10000)
    private val serverUrl get() = prefStr("server", "https://rizkiashari.tech/health-champions")

    // ---------- data lokal per akun (v1.13) ----------
    // Langkah/riwayat/target/poin/karakter Shop disimpan dengan kunci
    // per akun (acct:<scope>:<kunci>), bukan global perangkat, jadi ganti
    // akun tidak membawa langkah akun sebelumnya. Sensor tetap milik
    // perangkat (lastCounter global); delta-nya hanya diatribusikan ke
    // akun yang sedang login, baseline ditambatkan ulang tiap ganti akun.
    private fun accountScope(): String =
        Logic.accountScope(if (loggedIn) myUsername else "", demo)
    private fun akey(k: String): String = Logic.scopedKey(accountScope(), k)

    /**
     * Migrasi sekali data lama tanpa pemilik (v1.12 ke bawah) ke akun yang
     * sedang login saat v1.13 pertama dibuka (atau Mode Demo bila itu yang
     * aktif). Bila belum ada yang login/demo, ditunda sampai login pertama.
     * Data tidak hilang; kunci lama dihapus sesudah disalin.
     */
    private fun migrateLegacyAccountData() {
        if (prefs.getBoolean("acctMigratedV13", false)) return
        if (!loggedIn && !demo) return
        val scope = accountScope()
        val e = prefs.edit()
        fun copyStr(k: String) {
            if (prefs.contains(k) && !prefs.contains(Logic.scopedKey(scope, k)))
                e.putString(Logic.scopedKey(scope, k), prefs.getString(k, ""))
            e.remove(k)
        }
        fun copyInt(k: String) {
            if (prefs.contains(k) && !prefs.contains(Logic.scopedKey(scope, k)))
                e.putInt(Logic.scopedKey(scope, k), prefs.getInt(k, 0))
            e.remove(k)
        }
        fun copyLong(k: String) {
            if (prefs.contains(k) && !prefs.contains(Logic.scopedKey(scope, k)))
                e.putLong(Logic.scopedKey(scope, k), prefs.getLong(k, 0L))
            e.remove(k)
        }
        listOf("stepsDay", "history", "ownedCharacters", "pointsHistory",
            "pointsPaidFriends", "pointsRankByDay", "pointsRankPaidDays",
            "character", "inviteCode", "playersCache", "championsCache",
            "name", "shownReminderIds").forEach { copyStr(it) }
        listOf("stepsToday", "demoOffset", "target", "pointsBalance")
            .forEach { copyInt(it) }
        listOf("baseline", "lastSyncOkAt", "lastNotifiedMsgId",
            "currentChatFriendId").forEach { copyLong(it) }
        e.putBoolean("acctMigratedV13", true)
            .putString("acctMigratedTo", scope)
            .putString("activeScope", scope)
        e.commit()
    }

    /**
     * Akun yang aktif berganti (login / masuk demo): hari akun ini
     * disiapkan dari datanya sendiri dan baseline sensor ditambatkan
     * ulang, jadi langkah masa akun sebelumnya / saat logout tidak
     * terbawa dan tidak tersinkron ke akun ini.
     */
    private fun onAccountActivated() {
        migrateLegacyAccountData()
        val t = today().toString()
        if (prefStr(akey("stepsDay")) != t) {
            val prevDay = prefStr(akey("stepsDay"))
            val prevSteps = prefs.getInt(akey("stepsToday"), 0)
            if (prevDay.isNotEmpty() && prevSteps > 0) {
                val map = historyMap(); map[prevDay] = prevSteps
                prefs.edit().putString(akey("history"),
                    map.entries.sortedByDescending { it.key }.take(60)
                        .joinToString(";") { "${it.key}=${it.value}" }).apply()
            }
            prefs.edit().putString(akey("stepsDay"), t)
                .putInt(akey("stepsToday"), 0).putInt(akey("demoOffset"), 0)
                .putLong(akey("baseline"), Logic.baselineAfterAccountSwitch())
                .apply()
        } else {
            prefs.edit()
                .putLong(akey("baseline"), Logic.baselineAfterAccountSwitch())
                .apply()
        }
        prefs.edit().putString("activeScope", accountScope()).apply()
        shownSteps = -1
    }
    private fun today(): LocalDate = LocalDate.now()
    private fun todaySteps(): Int {
        if (prefStr(akey("stepsDay")) != today().toString()) return 0
        return prefs.getInt(akey("stepsToday"), 0) + if (demo) prefs.getInt(akey("demoOffset"), 0) else 0
    }
    private fun historyMap(): MutableMap<String, Int> {
        val map = mutableMapOf<String, Int>()
        prefStr(akey("history")).split(";").forEach {
            val p = it.split("="); if (p.size == 2) p[1].toIntOrNull()?.let { v -> map[p[0]] = v }
        }
        map[today().toString()] = todaySteps()
        return map
    }
    private fun saveHistoryToday() {
        val map = historyMap()
        val keep = map.entries.sortedByDescending { it.key }.take(60)
        prefs.edit().putString(akey("history"), keep.joinToString(";") { "${it.key}=${it.value}" }).apply()
    }
    private fun streak(): Int = Logic.streak(historyMap(), today(), target)

    // ---------- poin v1.7: Tambah Teman & peringkat harian (lokal di HP) ----------
    private val pointsBalance get() = prefs.getInt(akey("pointsBalance"), 0)
    private fun ownedCharacters(): Set<String> =
        prefStr(akey("ownedCharacters")).split(",").filter { it.isNotBlank() }.toSet()
    private fun isOwned(name: String): Boolean =
        name in Logic.baseCharacters || name in ownedCharacters()
    private fun pointsHistory(): List<String> =
        prefStr(akey("pointsHistory")).split(";").filter { it.isNotBlank() }
    private fun addPoints(amount: Int, label: String) {
        if (amount == 0) return
        val entry = "${today()}|$amount|$label"
        val hist = (listOf(entry) + pointsHistory()).take(30)
        prefs.edit().putInt(akey("pointsBalance"), pointsBalance + amount)
            .putString(akey("pointsHistory"), hist.joinToString(";")).apply()
    }
    /** +50 sekali per teman unik, permanen anti-farming (tambah-hapus-tambah tidak dobel). */
    private fun awardFriendPoints(friendIds: Collection<Long>) {
        if (!loggedIn) return
        val paid = prefStr(akey("pointsPaidFriends")).split(",")
            .mapNotNull { it.toLongOrNull() }.toSet()
        val fresh = Logic.newPointFriends(friendIds, paid)
        if (fresh.isEmpty()) return
        prefs.edit().putString(akey("pointsPaidFriends"),
            (paid + fresh).joinToString(",")).apply()
        fresh.forEach { addPoints(Logic.FRIEND_POINTS, "Tambah Teman") }
        toast("+${Logic.FRIEND_POINTS * fresh.size} poin dari Tambah Teman. Saldo ${Logic.formatSteps(pointsBalance)} poin.")
    }
    /** Catat peringkat terakhir yang diketahui hari ini saat sinkron. */
    private fun recordRankToday(rank: Int, playersCount: Int) {
        if (!loggedIn || playersCount <= 1 || todaySteps() <= 0 || rank <= 0) return
        val map = prefStr(akey("pointsRankByDay")).split(";").mapNotNull {
            val p = it.split("="); if (p.size == 2) p[0] to (p[1].toIntOrNull() ?: 0) else null
        }.toMap().toMutableMap()
        map[today().toString()] = rank
        val keep = map.entries.sortedByDescending { it.key }.take(60)
        prefs.edit().putString(akey("pointsRankByDay"),
            keep.joinToString(";") { "${it.key}=${it.value}" }).apply()
    }
    /** Bayar poin peringkat tanggal lampau sekali per tanggal; hari ini tidak dibayar. */
    private fun payRankPoints() {
        if (!loggedIn) return
        val rankByDay = prefStr(akey("pointsRankByDay")).split(";").mapNotNull {
            val p = it.split("="); if (p.size == 2) p[0] to (p[1].toIntOrNull() ?: 0) else null
        }.toMap()
        val paidDays = prefStr(akey("pointsRankPaidDays")).split(",")
            .filter { it.isNotBlank() }.toSet()
        val payable = Logic.payableRankPoints(rankByDay, paidDays, today())
        if (payable.isEmpty()) return
        prefs.edit().putString(akey("pointsRankPaidDays"),
            (paidDays + payable.map { it.first }).joinToString(",")).apply()
        var total = 0
        payable.forEach { (day, pts) ->
            total += pts
            addPoints(pts, "Peringkat harian ${rankByDay[day]} ($day)")
        }
        toast("+$total poin peringkat harian masuk. Saldo ${Logic.formatSteps(pointsBalance)} poin.")
    }
    private fun selectCharacter(name: String, after: () -> Unit = {}) {
        if (!isOwned(name)) {
            toast("${Logic.characterNames[name]} masih terkunci. Tukar ${Logic.characterPrices[name]} poin di Shop.")
            show("shop"); return
        }
        prefs.edit().putString(akey("character"), name).apply()
        if (loggedIn) api("profile", JSONObject().put("character", name).put("name", myName)) { _, _ -> }
        refreshPlayers()
        toast("Karaktermu sekarang ${Logic.characterNames[name]}.")
        after()
    }

    /** Ikon gambar raster 3D dari drawable (bukan vektor, bukan emoji). */
    private fun iconImage(name: String, sizeDp: Float, dim: Boolean = false): ImageView =
        ImageView(this).apply {
            val id = try { resources.getIdentifier(name, "drawable", packageName) }
                     catch (_: Throwable) { 0 }
            if (id != 0) try { setImageResource(id) } catch (t: Throwable) {
                CrashLog.note(this@MainActivity, "iconImage:$name", t)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (dim) {
                val m = ColorMatrix().apply { setSaturation(0.22f) }
                colorFilter = ColorMatrixColorFilter(m); alpha = 0.55f
            }
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, sizeDp), Ui.dp(this@MainActivity, sizeDp))
        }
    private fun charBitmap(name: String): Bitmap? = try {
        val id = resources.getIdentifier(name, "drawable", packageName)
        if (id == 0) null else BitmapFactory.decodeResource(resources, id)
    } catch (t: Throwable) {
        CrashLog.note(this, "charBitmap:$name", t); null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("health_champions", MODE_PRIVATE)
        Ui.initFonts(this)
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR

        root = FrameLayout(this)
        content = FrameLayout(this)
        root.addView(content, FrameLayout.LayoutParams(-1, -1))
        navBar = buildNavBar()
        root.addView(navBar, FrameLayout.LayoutParams(-1, Ui.dp(this, 78f), Gravity.BOTTOM).apply {
            leftMargin = Ui.dp(this@MainActivity, 14f); rightMargin = Ui.dp(this@MainActivity, 14f)
            bottomMargin = Ui.dp(this@MainActivity, 12f)
        })
        setContentView(root)

        // v1.12 defensif: layar tampil DULU. Sensor, layanan latar,
        // Firebase, sinkron, dan cek update ditunda sampai Beranda/
        // login sudah tampil dan masing-masing ditahan try/catch
        // Throwable, jadi kegagalan fitur baru v1.8/v1.9 tidak bisa
        // lagi membuat aplikasi gagal dibuka.
        safeStep("migrateLegacyAccountData") { migrateLegacyAccountData() }
        safeStep("activeScope") {
            val active = prefStr("activeScope")
            if ((loggedIn || demo) && active.isNotEmpty() && active != accountScope())
                onAccountActivated()
            else if (loggedIn || demo)
                prefs.edit().putString("activeScope", accountScope()).apply()
        }
        safeStep("ensureDay") { ensureDay() }
        safeStep("payRankPoints") { payRankPoints() }
        safeStep("refreshPlayers") { refreshPlayers() }
        // login 1x: token tersimpan -> langsung Beranda akun itu
        safeStep("layarAwal") {
            when {
                loggedIn || demo -> show("beranda")
                else -> showLogin()
            }
        }
        safeStep("handleChatIntent") { handleChatIntent(intent) }
        handler.postDelayed({
            safeStep("setupSensor") { setupSensor() }
            if (loggedIn) {
                safeStep("ReminderPoll.schedule") { ReminderPoll.schedule(this) }
                safeStep("ChatService.start") { ChatService.start(this) }
                safeStep("Fcm.register") { Fcm.register(this) }
                safeStep("syncOnline") { syncOnline() }
                safeStep("fetchHealth") { fetchHealth() }
                io.execute {
                    try { ReminderPoll.checkNewMessages(this) } catch (t: Throwable) {
                        CrashLog.note(this, "checkNewMessagesAwal", t)
                    }
                }
            }
            safeStep("checkUpdate") { checkUpdate() }
        }, 1500)
        handler.postDelayed(object : Runnable {
            override fun run() {
                ensureDay(); refreshPlayers()
                // sinkron otomatis berkala saat Beranda/Peringkat/Teman tampil
                if (loggedIn && screen in listOf("beranda", "peringkat", "teman")) syncOnline()
                if (loggedIn && screen == "teman") fetchConversations()
                if (loggedIn && screen != "chat") io.execute {
                    try { ReminderPoll.checkNewMessages(this@MainActivity) } catch (_: Exception) {}
                }
                if (screen == "beranda" && navBar.visibility == View.VISIBLE) updateBerandaNumbers()
                handler.postDelayed(this, 45_000)
            }
        }, 45_000)
    }

    /** Jalankan satu tahap startup; kegagalan dicatat, aplikasi tetap jalan. */
    private fun safeStep(where: String, block: () -> Unit) {
        try { block() } catch (t: Throwable) { CrashLog.note(this, where, t) }
    }

    override fun onResume() {
        super.onResume()
        safeStep("onResume.ensureDay") { ensureDay() }
        safeStep("onResume.setupSensor") { setupSensor() }
        safeStep("onResume.refreshPlayers") { refreshPlayers() }
        safeStep("onResume.updateBerandaNumbers") { updateBerandaNumbers() }
        // kembali dari Pengaturan aplikasi: segarkan pita izin bila status berubah
        val granted = activityPermissionGranted()
        if (lastPermissionGranted != null && lastPermissionGranted != granted &&
            screen in listOf("beranda", "profil", "pengaturan")) show(screen)
        lastPermissionGranted = granted
        if (loggedIn && System.currentTimeMillis() - lastSyncAt > 30_000) syncOnline()
    }
    override fun onPause() {
        super.onPause()
        safeStep("onPause.sensor") {
            (getSystemService(SENSOR_SERVICE) as SensorManager).unregisterListener(this)
        }
        safeStep("onPause.scanner") { stopScanner() }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleChatIntent(intent)
    }

    /** Ketuk notifikasi chat membuka percakapan teman pengirim. */
    private fun handleChatIntent(intent: Intent?) {
        val friendId = intent?.getLongExtra("open_chat_friend_id", 0L) ?: 0L
        if (friendId <= 0 || !loggedIn) return
        val name = intent?.getStringExtra("open_chat_friend_name") ?: "Teman"
        val character = intent?.getStringExtra("open_chat_friend_character") ?: "dino"
        val known = players.firstOrNull { it.id == friendId }
        openChat(known ?: Player(friendId, name, character, 0))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 21 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        io.execute {
            val bmp = decodePickedPhoto(uri)
            handler.post {
                if (bmp == null) toast("Foto tidak bisa dibaca.")
                else if (screen == "chat") confirmSendPhoto(bmp)
            }
        }
    }

    private fun ensureDay() {
        val t = today().toString()
        if (prefStr(akey("stepsDay")) != t) {
            // simpan hari kemarin ke riwayat sebelum reset tengah malam
            val prevDay = prefStr(akey("stepsDay")); val prevSteps = prefs.getInt(akey("stepsToday"), 0)
            if (prevDay.isNotEmpty() && prevSteps > 0) {
                val map = historyMap(); map[prevDay] = prevSteps
                prefs.edit().putString(akey("history"),
                    map.entries.sortedByDescending { it.key }.take(60).joinToString(";") { "${it.key}=${it.value}" }).apply()
            }
            // baseline hari baru dari counter terakhir kemarin, agar langkah
            // saat aplikasi tertutup ikut terhitung (bukan ditelan pembacaan pertama)
            val lastDay = try { LocalDate.parse(prefStr("lastCounterDay")) } catch (_: Exception) { null }
            val newBaseline = Logic.baselineForNewDay(
                prefs.getLong("lastCounter", -1L), lastDay, today())
            prefs.edit().putString(akey("stepsDay"), t).putInt(akey("stepsToday"), 0)
                .putInt(akey("demoOffset"), 0).putLong(akey("baseline"), newBaseline).apply()
        }
    }

    // ---------- sensor langkah + izin Aktivitas Fisik ----------
    private fun activityPermissionGranted(): Boolean =
        Build.VERSION.SDK_INT < 29 ||
            checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    /** Ditolak permanen: pernah diminta, belum aktif, dan sistem tidak mau menampilkan dialog lagi. */
    private fun permissionPermanentlyDenied(): Boolean =
        Build.VERSION.SDK_INT >= 29 && !activityPermissionGranted() &&
            prefs.getBoolean("activityPermAsked", false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACTIVITY_RECOGNITION)

    private fun requestActivityPermission(fromButton: Boolean = false) {
        if (!sensorAvailable || activityPermissionGranted()) { setupSensor(); return }
        if (fromButton && permissionPermanentlyDenied()) {
            // dialog sistem tidak akan muncul lagi: buka Pengaturan aplikasi
            try {
                startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")))
            } catch (_: Exception) { toast("Buka Pengaturan HP, Aplikasi, Health Champions, Izin, lalu aktifkan Aktivitas Fisik.") }
            return
        }
        prefs.edit().putBoolean("activityPermAsked", true).apply()
        requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), 7)
    }

    private fun setupSensor() {
      try {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        val counter = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        val detector = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
        counterAvailable = counter != null
        detectorAvailable = detector != null
        sensorAvailable = counterAvailable || detectorAvailable
        if (!activityPermissionGranted()) return // pita izin di Beranda yang menjelaskan
        // Listener hanya selama aplikasi di depan (dilepas di onPause), jadi
        // FASTEST aman: detector menaikkan angka per langkah, counter untuk
        // menyusul langkah saat aplikasi tertutup.
        counter?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
        detector?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST) }
      } catch (t: Throwable) { CrashLog.note(this, "setupSensor", t) }
    }
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 8) { // kamera pemindai QR
            if (res.firstOrNull() == PackageManager.PERMISSION_GRANTED && screen == "scan") {
                pendingScanSurface?.let { startScanner(it) }
            } else if (screen == "scan") scannerFailed()
            return
        }
        if (code == 9) { // notifikasi pengingat
            if (res.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                ReminderPoll.schedule(this)
                toast("Notifikasi pengingat teman aktif.")
            }
            if (screen == "pengaturan") show("pengaturan")
            return
        }
        setupSensor()
        lastPermissionGranted = activityPermissionGranted()
        if (activityPermissionGranted()) toast("Izin Aktivitas Fisik aktif. Langkah mulai terhitung saat kamu berjalan.")
        if (screen in listOf("beranda", "profil", "pengaturan")) show(screen)
    }
    override fun onSensorChanged(e: SensorEvent) {
        if (!Logic.shouldAttributeSteps(loggedIn, demo)) {
            // Belum login: catat nilai mentah perangkat saja, langkahnya
            // tidak diatribusikan ke akun mana pun.
            if (e.sensor.type == Sensor.TYPE_STEP_COUNTER) {
                prefs.edit().putLong("lastCounter", e.values[0].toLong())
                    .putString("lastCounterDay", today().toString()).apply()
            }
            return
        }
        ensureDay()
        when (e.sensor.type) {
            Sensor.TYPE_STEP_DETECTOR -> {
                // Satu event = satu langkah: naik langsung per langkah.
                // (Dulu event ini dibuang bila step counter ada, padahal
                // counter sering melaporkan berkelompok/terlambat, jadi
                // jalan beberapa langkah angkanya tidak nambah.)
                // Karakter tetap diam (v1.5: ketuk baru bergerak).
                detectorSessionEvents++
                val n = Logic.stepsAfterDetector(prefs.getInt(akey("stepsToday"), 0))
                prefs.edit().putInt(akey("stepsToday"), n).apply()
                saveHistoryToday(); onStepsChanged(); refreshDiagnosis()
            }
            Sensor.TYPE_STEP_COUNTER -> {
                val counter = e.values[0].toLong()
                val (steps, baseline) = Logic.stepsFromCounter(
                    counter, prefs.getLong(akey("baseline"), Long.MIN_VALUE), prefs.getInt(akey("stepsToday"), 0))
                val changed = steps != prefs.getInt(akey("stepsToday"), 0) ||
                    baseline != prefs.getLong(akey("baseline"), Long.MIN_VALUE)
                prefs.edit().putInt(akey("stepsToday"), steps).putLong(akey("baseline"), baseline)
                    .putLong("lastCounter", counter)
                    .putString("lastCounterDay", today().toString()).apply()
                if (changed) { saveHistoryToday(); onStepsChanged() }
                refreshDiagnosis()
            }
        }
    }

    /** Baris diagnosis sensor untuk kartu Profil (diperbarui langsung). */
    private fun diagnosisLines(): List<String> {
        val raw = prefs.getLong("lastCounter", -1L)
        val base = prefs.getLong(akey("baseline"), Long.MIN_VALUE)
        return listOf(
            "Sensor step counter: " + if (counterAvailable) "tersedia" else "tidak ditemukan",
            "Sensor step detector: " + if (detectorAvailable) "tersedia" else "tidak ditemukan",
            "Izin Aktivitas Fisik: " + if (activityPermissionGranted()) "aktif"
                else "belum aktif, langkah tidak terhitung",
            "Nilai mentah step counter terakhir: " +
                if (raw >= 0) Logic.formatSteps(raw.toInt()) else "belum ada pembacaan",
            "Event detector sesi ini: $detectorSessionEvents",
            "Baseline hari ini: " +
                if (base != Long.MIN_VALUE) Logic.formatSteps(base.toInt()) else "belum terpasang",
            "Langkah hari ini (lokal): ${Logic.formatSteps(todaySteps())}"
        )
    }
    private fun refreshDiagnosis() {
        if (screen != "pengaturan" || diagViews.isEmpty()) return
        val lines = diagnosisLines()
        diagViews.forEachIndexed { i, v -> if (i < lines.size) v.text = lines[i] }
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    private fun onStepsChanged() {
        refreshPlayers(); updateBerandaNumbers()
        // sinkron otomatis setelah langkah berhenti bertambah 8 detik (debounce)
        if (loggedIn) {
            handler.removeCallbacks(stepSyncRunnable)
            handler.postDelayed(stepSyncRunnable, 8_000)
        }
    }

    // ---------- data pemain ----------
    private fun refreshPlayers() {
        if (loggedIn) {
            // pemain online terakhir dari server; langkah saya selalu segar dari sensor
            val cached = prefStr(akey("playersCache"))
            val list = mutableListOf<Player>()
            if (cached.isNotEmpty()) try {
                val arr = JSONArray(cached)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val isMe = o.getBoolean("is_me")
                    list.add(Player(o.getLong("id"), o.getString("name"),
                        if (isMe) myCharacter else o.getString("character"),
                        if (isMe) todaySteps() else o.getInt("steps"), isMe))
                }
            } catch (_: Exception) {}
            if (list.none { it.isMe }) list.add(Player(0, myName, myCharacter, todaySteps(), true))
            players = list
        } else {
            val now = LocalTime.now(); val minute = now.hour * 60 + now.minute
            val doy = today().dayOfYear
            players = listOf(
                Player(1, "Sari", "mimi", Logic.demoSteps(11, doy, minute, target)),
                Player(2, "Budi", "koko", Logic.demoSteps(23, doy, minute, target)),
                Player(3, "Dewi", "rubi", Logic.demoSteps(37, doy, minute, target)),
                Player(0, myName, myCharacter, todaySteps(), true)
            )
        }
    }
    private fun ranked() = Logic.ranked(players)
    private fun myRank() = Logic.myRank(players).coerceAtLeast(1)
    private fun isChampion() = myRank() == 1 && todaySteps() > 0
    private fun targetReached() = todaySteps() >= target

    // ---------- navigasi ----------
    private fun buildNavBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // cukup opak agar baris peringkat di belakangnya tidak bertabrakan dengan ikon menu
            background = Ui.glass(26f, this@MainActivity, 252, 248)
            elevation = Ui.dp(this@MainActivity, 14f).toFloat()
            setPadding(Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 7f),
                Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 7f))
        }
        val items = listOf("beranda" to "Beranda", "peringkat" to "Peringkat", "teman" to "Teman",
            "riwayat" to "Riwayat", "profil" to "Profil")
        val icons = mapOf("beranda" to "icon_beranda", "peringkat" to "icon_piala", "teman" to "icon_teman",
            "riwayat" to "icon_riwayat", "profil" to "icon_profil")
        for ((key, label) in items) {
            val active = screen == key ||
                (key == "profil" && screen in listOf("shop", "pilih", "pengaturan", "aktivitas")) ||
                (key == "teman" && screen in listOf("scan", "chat"))
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = if (active) Ui.gradient(Ui.purple, Ui.purpleDark, 19f, this@MainActivity) else null
                setPadding(0, Ui.dp(this@MainActivity, 5f), 0, Ui.dp(this@MainActivity, 5f))
                isClickable = true; foreground = Ui.ripple()
                pressFeedback(0.92f)
                setOnClickListener { if (screen != key) show(key) }
            }
            val navIcon = iconImage(icons[key]!!, if (active) 34f else 32f, dim = !active)
            cell.addView(navIcon)
            cell.addView(TextView(this).apply {
                text = label; textSize = 12f; gravity = Gravity.CENTER; setSingleLine(true)
                setTextColor(if (active) Color.WHITE else Ui.muted)
                typeface = if (active) Ui.fontBold else Ui.fontSemi
                includeFontPadding = false
            })
            bar.addView(cell, LinearLayout.LayoutParams(0, -1, 1f).apply {
                topMargin = Ui.dp(this@MainActivity, 1f); bottomMargin = Ui.dp(this@MainActivity, 1f)
                leftMargin = Ui.dp(this@MainActivity, 2f); rightMargin = Ui.dp(this@MainActivity, 2f)
            })
        }
        return bar
    }
    private fun refreshNav() {
        val parent = navBar.parent as FrameLayout
        val idx = parent.indexOfChild(navBar)
        parent.removeView(navBar); navBar = buildNavBar()
        parent.addView(navBar, idx, FrameLayout.LayoutParams(-1, Ui.dp(this, 78f), Gravity.BOTTOM).apply {
            leftMargin = Ui.dp(this@MainActivity, 14f); rightMargin = Ui.dp(this@MainActivity, 14f)
            bottomMargin = Ui.dp(this@MainActivity, 12f)
        })
    }
    private fun setContent(view: View, showNav: Boolean) {
        content.removeAllViews()
        view.alpha = 0f; view.translationY = Ui.dp(this, 14f).toFloat()
        content.addView(view, FrameLayout.LayoutParams(-1, -1))
        view.animate().alpha(1f).translationY(0f).setDuration(260).start()
        navBar.visibility = if (showNav) View.VISIBLE else View.GONE
        if (showNav) refreshNav()
    }
    private fun show(key: String) {
        if (key != "scan") stopScanner()
        if (key != "chat") {
            handler.removeCallbacks(chatPollRunnable)
            prefs.edit().putLong(akey("currentChatFriendId"), 0L).apply()
        }
        screen = key; refreshPlayers()
        when (key) {
            "beranda" -> setContent(buildBeranda(), true)
            "peringkat" -> setContent(buildPeringkat(), true)
            "teman" -> setContent(buildTeman(), true)
            "riwayat" -> setContent(buildRiwayat(), true)
            "profil" -> setContent(buildProfil(), true)
            "pengaturan" -> setContent(buildPengaturan(), true)
            "aktivitas" -> setContent(buildAktivitas(), true)
            "shop" -> setContent(buildShop(), true)
            "pilih" -> setContent(buildPilihKarakter(), true)
            "scan" -> setContent(buildScan(), true)
            "chat" -> setContent(buildChat(), false)
        }
        if (loggedIn && key == "teman") fetchConversations()
        if (loggedIn && key in listOf("beranda", "peringkat") &&
            System.currentTimeMillis() - lastSyncAt > 20_000) syncOnline()
        if (key == "beranda" && loggedIn && Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("notifPermAsked", false)) {
            prefs.edit().putBoolean("notifPermAsked", true).apply()
            handler.postDelayed({ if (screen == "beranda") requestNotificationPermission() }, 1600)
        }
        // pertama masuk Beranda (termasuk habis login): minta izin bila belum aktif
        if (key == "beranda" && sensorAvailable && !activityPermissionGranted() && !permissionPrompted) {
            permissionPrompted = true
            handler.postDelayed({ if (screen == "beranda") requestActivityPermission() }, 700)
        }
    }
    private fun showLogin() { screen = "login"; setContent(buildLogin(), false) }
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    // ---------- potongan UI ----------
    private fun text(s: String, size: Float, color: Int = Ui.ink, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            typeface = when {
                bold && size >= 24f -> Ui.fontBlack
                bold -> Ui.fontBold
                size >= 15f -> Ui.fontSemi
                else -> Ui.fontRegular
            }
        }
    private fun primaryButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 16f; setTextColor(Color.WHITE); typeface = Ui.fontBold
        background = Ui.gradient(Ui.purple, Ui.purpleDark, 20f, this@MainActivity)
        elevation = Ui.dp(this@MainActivity, 6f).toFloat()
        setPadding(Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 15f),
            Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 15f))
        minHeight = Ui.dp(this@MainActivity, 56f)
        foreground = Ui.ripple(Color.argb(70, 255, 255, 255))
        pressFeedback()
        setOnClickListener { onClick() }
    }
    private fun ghostButton(label: String, color: Int = Ui.purple, onClick: () -> Unit): Button = Button(this).apply {
        text = label; textSize = 15f; setTextColor(color); typeface = Ui.fontBold
        background = Ui.glass(20f, this@MainActivity, 228, 212)
        setPadding(Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 14f),
            Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 14f))
        minHeight = Ui.dp(this@MainActivity, 54f)
        foreground = Ui.ripple(); pressFeedback()
        setOnClickListener { onClick() }
    }
    private fun field(hint: String, value: String = "", password: Boolean = false, numeric: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint; setText(value); textSize = 16f; setTextColor(Ui.ink); typeface = Ui.fontSemi
            setHintTextColor(Ui.muted)
            background = Ui.glass(16f, this@MainActivity, 222, 205)
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 14f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 14f))
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                numeric -> InputType.TYPE_CLASS_NUMBER
                else -> InputType.TYPE_CLASS_TEXT
            }
            setSingleLine(true)
            minHeight = Ui.dp(this@MainActivity, 56f)
            setOnFocusChangeListener { _, has ->
                background = if (has) Ui.glassTint(Color.argb(215, 255, 255, 255),
                        Color.argb(195, 255, 255, 255), 16f, this@MainActivity)
                    else Ui.glass(16f, this@MainActivity, 222, 205)
            }
        }
    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.glass(30f, this@MainActivity, 182, 152)
        elevation = Ui.dp(this@MainActivity, 10f).toFloat()
        setPadding(Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 20f),
            Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 20f))
    }
    private fun lp(w: Int = -1, h: Int = -2, top: Float = 0f, bottom: Float = 0f): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h).apply {
            topMargin = Ui.dp(this@MainActivity, top); bottomMargin = Ui.dp(this@MainActivity, bottom)
        }
    private fun avatar(player: Player, sizeDp: Float): FrameLayout {
        val f = FrameLayout(this).apply {
            elevation = Ui.dp(this@MainActivity, 3f).toFloat()
            background = Ui.circle(when (player.character) {
                "dino" -> Color.argb(205, 237, 231, 255); "mimi" -> Color.argb(205, 255, 228, 236)
                "panda" -> Color.argb(205, 224, 242, 254); "rubi" -> Color.argb(205, 220, 252, 231)
                "pingu" -> Color.argb(205, 254, 249, 195); else -> Color.argb(205, 255, 237, 213)
            })
        }
        val iv = ImageView(this).apply {
            setImageBitmap(charBitmap(player.character)); scaleType = ImageView.ScaleType.CENTER_CROP
        }
        f.addView(iv, FrameLayout.LayoutParams(-1, -1).apply {
            val m = Ui.dp(this@MainActivity, sizeDp * 0.08f)
            leftMargin = m; rightMargin = m; topMargin = m
        })
        f.layoutParams = LinearLayout.LayoutParams(Ui.dp(this, sizeDp), Ui.dp(this, sizeDp))
        return f
    }
    private fun rankRow(p: Player, rank: Int, showRemind: Boolean): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = when {
                p.isMe -> Ui.glassTint(Color.argb(185, 237, 231, 255), Color.argb(205, 221, 214, 254), 20f, this@MainActivity)
                rank == 1 -> Ui.glassTint(Color.argb(195, 254, 243, 199), Color.argb(215, 253, 230, 138), 20f, this@MainActivity)
                else -> Ui.glass(20f, this@MainActivity, 224, 208)
            }
            setPadding(Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 10f))
            minimumHeight = Ui.dp(this@MainActivity, 72f)
            elevation = Ui.dp(this@MainActivity, 2f).toFloat()
        }
        val medal = TextView(this).apply {
            text = rank.toString(); textSize = 15f; typeface = Ui.fontBold
            setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = Ui.circle(when (rank) {
                1 -> Color.rgb(245, 176, 65); 2 -> Color.rgb(168, 162, 190)
                3 -> Color.rgb(205, 140, 90); else -> Color.rgb(196, 181, 253)
            })
        }
        row.addView(medal, LinearLayout.LayoutParams(Ui.dp(this, 30f), Ui.dp(this, 30f)))
        row.addView(avatar(p, 46f), LinearLayout.LayoutParams(Ui.dp(this, 46f), Ui.dp(this, 46f)).apply {
            leftMargin = Ui.dp(this@MainActivity, 10f)
        })
        val nameBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nameBox.addView(text(if (p.isMe) "${p.name} (Kamu)" else p.name, 16f, Ui.ink, true).apply {
            setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END
        })
        nameBox.addView(text(Logic.characterNames[p.character] ?: p.character, 12f, Ui.muted))
        row.addView(nameBox, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
        val stepsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        stepsBox.addView(text(Logic.formatSteps(p.steps), 17f, Ui.ink, true).apply { gravity = Gravity.END })
        stepsBox.addView(text("langkah", 11f, Ui.muted).apply { gravity = Gravity.END })
        row.addView(stepsBox)
        if (showRemind && !p.isMe) {
            val btn = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                background = Ui.glass(16f, this@MainActivity, 205, 180)
                setPadding(Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 8f),
                    Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 8f))
                minimumWidth = Ui.dp(this@MainActivity, 98f)
                minimumHeight = Ui.dp(this@MainActivity, 48f)
                isClickable = true; foreground = Ui.ripple(); pressFeedback(0.94f)
                setOnClickListener { remindFriend(p) }
            }
            btn.addView(iconImage("icon_lonceng", 23f))
            btn.addView(text("Ingatkan", 13.5f, Ui.purple, true).apply {
                setPadding(Ui.dp(this@MainActivity, 5f), 0, 0, 0); setSingleLine(true)
            })
            row.addView(btn, LinearLayout.LayoutParams(-2, Ui.dp(this, 48f)).apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
        }
        return row
    }

    /** Pita diagnosis langkah: izin belum aktif atau sensor tidak ada. Null bila semua beres. */
    private fun stepDiagnosisBanner(): View? {
        if (sensorAvailable && activityPermissionGranted()) return null
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.glassTint(Color.argb(225, 254, 243, 199), Color.argb(235, 253, 230, 170),
                20f, this@MainActivity, Color.argb(220, 245, 176, 65), 1.4f)
            elevation = Ui.dp(this@MainActivity, 4f).toFloat()
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 14f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 14f))
        }
        if (!sensorAvailable) {
            box.addView(text("Sensor langkah tidak ditemukan di HP ini", 15f, Ui.ink, true))
            box.addView(text("HP ini tidak punya pendeteksi langkah bawaan, jadi langkah asli tidak bisa " +
                "terhitung. Mode Demo tetap bisa dipakai untuk mencoba lombanya.", 13f, Ui.muted), lp(top = 4f))
        } else {
            box.addView(text("Izin Aktivitas Fisik belum aktif, langkah tidak terhitung", 15f, Ui.ink, true))
            box.addView(text("Aktifkan izinnya, lalu bawa HP sambil berjalan. Sensor langkah di dalam HP " +
                "yang menghitung, tidak perlu menekan tombol apa pun.", 13f, Ui.muted), lp(top = 4f, bottom = 10f))
            box.addView(primaryButton(
                if (permissionPermanentlyDenied()) "Buka Pengaturan" else "Aktifkan izin"
            ) { requestActivityPermission(fromButton = true) })
        }
        return box
    }

    // ---------- Beranda ----------
    private fun buildBeranda(): View {
        val champ = isChampion() || targetReached()
        val behind = !champ && myRank() > 1
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val bgWrap = FrameLayout(this)
        bgWrap.addView(BlobBackgroundView(this, champ), FrameLayout.LayoutParams(-1, -1))
        bgWrap.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(page)

        // area atas seperti v1.6 (Mas v1.7.1: "Bagusan tadi, cuma pil nya
        // kurang naik keatas dikit"): karakter besar mengisi bagian atas,
        // pil status kaca menimpa bagian bawah karakter, dinaikkan sedikit
        // dari posisi v1.6; tanpa mahkota (Mas v1.7.2), gelembung terbaca
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 44f),
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 16f))
        }
        page.addView(hero, LinearLayout.LayoutParams(-1, -2))

        // baris atas: avatar + nama + keterangan, roda gigi
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
        }
        topRow.addView(avatar(Player(0, myName, myCharacter, todaySteps(), true), 52f))
        val nameBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        nameBox.addView(text("$myName  ›", 19f, Ui.ink, true))
        nameBox.addView(text(when {
            champ -> "Juara hari ini"
            else -> "Peringkat ${myRank()} hari ini"
        } + if (demo && !loggedIn) "  •  Mode Demo" else "", 13f, Ui.muted))
        topRow.addView(nameBox, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        val gearBox = FrameLayout(this).apply {
            background = Ui.glass(24f, this@MainActivity)
            elevation = Ui.dp(this@MainActivity, 4f).toFloat()
            isClickable = true; foreground = Ui.ripple(); pressFeedback(0.92f)
            contentDescription = "Pengaturan dan profil"
            setOnClickListener { show("profil") }
        }
        gearBox.addView(iconImage("icon_profil", 38f),
            FrameLayout.LayoutParams(Ui.dp(this, 38f), Ui.dp(this, 38f), Gravity.CENTER))
        topRow.addView(gearBox, LinearLayout.LayoutParams(Ui.dp(this, 48f), Ui.dp(this, 48f)))
        hero.addView(topRow, LinearLayout.LayoutParams(-1, -2))

        // gelembung kata
        val above = ranked().getOrNull(myRank() - 2)
        val bubbleText = when {
            isChampion() -> "Hebat! Kamu peringkat 1 hari ini"
            targetReached() -> "Target tercapai! Terus bergerak ya"
            above != null && above.steps > todaySteps() ->
                "${above.name} sudah ${Logic.formatSteps(above.steps)} langkah, ayo kejar!"
            above != null && todaySteps() == 0 -> "Sama-sama belum jalan, ayo mulai duluan!"
            above != null -> "Seri dengan ${above.name}! Ayo jalan duluan!"
            todaySteps() == 0 -> "Ayo mulai melangkah hari ini!"
            else -> "Sedikit lagi menuju targetmu!"
        }
        val bubble = TextView(this).apply {
            text = bubbleText; textSize = 14.5f; setTextColor(Ui.ink)
            typeface = Ui.fontSemi // Nunito terbaca, bukan font tulisan tangan tema HP
            background = Ui.glass(18f, this@MainActivity, 196, 172)
            elevation = Ui.dp(this@MainActivity, 6f).toFloat()
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 12f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 12f))
            maxWidth = Ui.dp(this@MainActivity, 238f)
        }
        val bubbleWrap = FrameLayout(this)
        bubbleWrap.addView(bubble, FrameLayout.LayoutParams(-2, -2))
        val tail = object : View(this) {
            private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(185, 255, 255, 255) }
            override fun onDraw(c: Canvas) {
                val path = Path().apply {
                    // ekor menunjuk turun ke arah karakter di tengah bawah gelembung
                    moveTo(0f, 0f); lineTo(width.toFloat(), 0f); lineTo(width * 0.82f, height.toFloat()); close()
                }; c.drawPath(path, tp)
            }
        }
        bubbleWrap.addView(tail, FrameLayout.LayoutParams(Ui.dp(this, 22f), Ui.dp(this, 15f),
            Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = Ui.dp(this@MainActivity, 30f); bottomMargin = -Ui.dp(this@MainActivity, 2f)
        })
        bubbleWrap.alpha = 0f; bubbleWrap.scaleX = 0.85f; bubbleWrap.scaleY = 0.85f
        bubbleWrap.pivotX = Ui.dp(this, 40f).toFloat(); bubbleWrap.pivotY = Ui.dp(this, 60f).toFloat()
        hero.addView(bubbleWrap, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.START
            leftMargin = Ui.dp(this@MainActivity, 4f); topMargin = Ui.dp(this@MainActivity, 12f)
        })
        bubbleWrap.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(220).setDuration(380)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.8f)).start()

        // karakter besar diam; bergerak sekali hanya bila diketuk (v1.5)
        val tapHint = if (prefs.getBoolean("tapHintDone", false)) null else
            text("Ketuk karakter", 12f, Ui.muted, true).apply {
                gravity = Gravity.CENTER
                background = Ui.glass(16f, this@MainActivity)
                setPadding(Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 6f),
                    Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 6f))
                isClickable = false
            }
        val cv = CharacterView(this).apply {
            setCharacter(myCharacter); bitmap = charBitmap(myCharacter); champion = champ; worried = behind
            isClickable = true
            setOnClickListener {
                jump()
                if (tapHint != null) {
                    prefs.edit().putBoolean("tapHintDone", true).apply()
                    tapHint.animate().alpha(0f).setDuration(350)
                        .withEndAction { tapHint.visibility = View.GONE }.start()
                }
            }
        }
        characterView = cv
        // karakter besar mengisi bagian atas seperti v1.6/referensi,
        // diperbesar sedikit lagi (Mas v1.13: "kurang besar sedikit lagi")
        val charH = (resources.displayMetrics.heightPixels * 0.46f).toInt()
        hero.addView(cv, LinearLayout.LayoutParams(-1, charH).apply {
            topMargin = Ui.dp(this@MainActivity, 2f)
        })

        // pil status 4 kolom kaca menimpa bagian bawah karakter seperti
        // v1.6, dinaikkan sedikit (margin atas negatif lebih besar)
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Ui.glass(28f, this@MainActivity)
            elevation = Ui.dp(this@MainActivity, 14f).toFloat()
            setPadding(Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 12f),
                Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 12f))
        }
        fun pillCell(icon: String, color: Int, label: String, value: String): Pair<LinearLayout, TextView> {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            val chip = FrameLayout(this).apply {
                background = Ui.circle(Color.argb(36, Color.red(color), Color.green(color), Color.blue(color)))
            }
            chip.addView(iconImage(icon, 38f),
                FrameLayout.LayoutParams(Ui.dp(this, 38f), Ui.dp(this, 38f), Gravity.CENTER))
            cell.addView(chip, LinearLayout.LayoutParams(Ui.dp(this, 44f), Ui.dp(this, 44f)))
            cell.addView(text(label, 12f, Ui.muted).apply { gravity = Gravity.CENTER }, lp(top = 5f))
            val v = text(value, 16f, Ui.ink, true).apply {
                gravity = Gravity.CENTER; setSingleLine(true)
            }
            cell.addView(v)
            return cell to v
        }
        val c1 = pillCell("icon_langkah", Ui.purple, "Langkah", Logic.formatSteps(todaySteps()))
        val c2 = pillCell("icon_piala", Ui.orange, "Peringkat", "#${myRank()}")
        val c3 = pillCell("icon_target", Color.rgb(20, 184, 166), "Target",
            if (targetReached()) "tercapai" else Logic.formatSteps(target))
        val c4 = pillCell("icon_api", Color.rgb(244, 63, 94), "Streak", "${streak()} hari")
        pillSteps = c1.second; pillRank = c2.second
        listOf(c1, c2, c3, c4).forEachIndexed { i, cell ->
            if (i > 0) pill.addView(View(this).apply {
                setBackgroundColor(Color.argb(70, 190, 182, 220))
            }, LinearLayout.LayoutParams(Ui.dp(this, 1f), -1).apply {
                topMargin = Ui.dp(this@MainActivity, 8f); bottomMargin = Ui.dp(this@MainActivity, 8f)
            })
            pill.addView(cell.first, LinearLayout.LayoutParams(0, -2, 1f))
        }
        hero.addView(pill, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = -Ui.dp(this@MainActivity, 92f)
        })
        // jarak + kalori perkiraan dari langkah hari ini (otomatis, v1.13)
        estimateView = text(Logic.estimateLabel(todaySteps()), 13f, Ui.muted, true).apply {
            gravity = Gravity.CENTER
            background = Ui.glass(18f, this@MainActivity, 210, 196)
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 8f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 8f))
        }
        hero.addView(estimateView, LinearLayout.LayoutParams(-2, -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = Ui.dp(this@MainActivity, 10f)
        })
        tapHint?.let {
            hero.addView(it, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = Ui.dp(this@MainActivity, 8f)
            })
        }

        // lembar putih: target + progres + peringkat
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.sheetGlass(34f, this@MainActivity)
            setPadding(Ui.dp(this@MainActivity, 22f), Ui.dp(this@MainActivity, 22f),
                Ui.dp(this@MainActivity, 22f), Ui.dp(this@MainActivity, 184f))
        }
        page.addView(sheet, LinearLayout.LayoutParams(-1, -2))
        sheet.addView(View(this).apply {
            background = Ui.rounded(Color.rgb(226, 222, 240), 3f, this@MainActivity)
        }, LinearLayout.LayoutParams(Ui.dp(this, 44f), Ui.dp(this, 5f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = Ui.dp(this@MainActivity, 16f)
        })
        stepDiagnosisBanner()?.let { sheet.addView(it, lp(bottom = 16f)) }
        val dateLabel = today().format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale("in", "ID")))
        sheet.addView(text("Target langkah hari ini  •  $dateLabel", 13.5f, Ui.muted))
        val remaining = (target - todaySteps()).coerceAtLeast(0)
        bigRemaining = text(if (targetReached()) "Target tercapai!" else "${Logic.formatSteps(remaining)} langkah lagi",
            30f, Ui.ink, true)
        sheet.addView(bigRemaining, lp(top = 4f, bottom = 12f))
        progressView = ProgressView(this).apply {
            label = Logic.formatSteps(todaySteps()); rightLabel = "dari ${Logic.formatSteps(target)}"
            post { animateTo(if (target > 0) todaySteps().toFloat() / target else 0f) }
        }
        animateStepCount()
        sheet.addView(progressView, LinearLayout.LayoutParams(-1, Ui.dp(this, 34f)))
        if (statusMsg.isNotEmpty()) sheet.addView(text(statusMsg, 13f, Ui.muted), lp(top = 10f))

        val rankHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        rankHead.addView(iconImage("icon_piala", 32f))
        rankHead.addView(text("Peringkat kita dan teman", 17f, Ui.ink, true).apply {
            setPadding(Ui.dp(this@MainActivity, 8f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val seeAll = text("Lihat semua", 13.5f, Ui.purple, true).apply {
            isClickable = true; foreground = Ui.ripple(); pressFeedback(0.95f)
            setPadding(Ui.dp(this@MainActivity, 10f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 4f), Ui.dp(this@MainActivity, 10f))
            setOnClickListener { show("peringkat") }
        }
        rankHead.addView(seeAll)
        sheet.addView(rankHead, lp(top = 22f, bottom = 10f))
        rankingBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheet.addView(rankingBox)
        rebuildRanking()

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val shareBtn = primaryButton("Bagikan") { shareCard() }
        btnRow.addView(shareBtn, LinearLayout.LayoutParams(0, -2, 1f))
        if (demo && !loggedIn) {
            val simBtn = ghostButton("+500 langkah demo") {
                prefs.edit().putInt(akey("demoOffset"), prefs.getInt(akey("demoOffset"), 0) + 500).apply()
                saveHistoryToday() // karakter tetap diam; bergerak hanya bila diketuk
                refreshPlayers(); updateBerandaNumbers()
                if (isChampion() || targetReached()) show("beranda")
            }
            btnRow.addView(simBtn, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        }
        val pointsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = Ui.glassTint(Color.argb(200, 254, 243, 199), Color.argb(215, 253, 230, 170),
                18f, this@MainActivity)
            setPadding(Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 10f))
            isClickable = true; foreground = Ui.ripple(); pressFeedback(0.97f)
            setOnClickListener { show("shop") }
        }
        pointsRow.addView(iconImage("icon_target", 28f))
        pointsRow.addView(text("Poin saya: ${Logic.formatSteps(pointsBalance)}", 14.5f, Ui.ink, true)
            .apply { setPadding(Ui.dp(this@MainActivity, 8f), 0, 0, 0) },
            LinearLayout.LayoutParams(0, -2, 1f))
        pointsRow.addView(text("Shop ›", 13.5f, Ui.purple, true))
        sheet.addView(pointsRow, lp(top = 16f))
        // ringkasan Aktivitas: air, tidur, tantangan mingguan (v1.13)
        val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun actCell(icon: String, label: String, value: String): LinearLayout {
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                background = Ui.glass(20f, this@MainActivity, 224, 208)
                setPadding(Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 12f),
                    Ui.dp(this@MainActivity, 8f), Ui.dp(this@MainActivity, 12f))
                isClickable = true; foreground = Ui.ripple(); pressFeedback(0.95f)
                contentDescription = "Buka Aktivitas $label"
                setOnClickListener { show("aktivitas") }
            }
            cell.addView(iconImage(icon, 46f))
            cell.addView(text(label, 12.5f, Ui.muted, true).apply { gravity = Gravity.CENTER },
                lp(top = 4f))
            cell.addView(text(value, 14.5f, Ui.ink, true).apply {
                gravity = Gravity.CENTER; setSingleLine(true) })
            return cell
        }
        actRow.addView(actCell("icon_air", "Air minum", "$waterGlasses/$waterTarget gelas"),
            LinearLayout.LayoutParams(0, -2, 1f))
        actRow.addView(actCell("icon_tidur", "Tidur",
            if (sleepMinutesToday > 0) Logic.formatDuration(sleepMinutesToday) else "catat yuk"),
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
        actRow.addView(actCell("icon_piala", "Mingguan",
            "${Logic.formatSteps(badgeStats().weeklyTotal)} langkah"),
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
        sheet.addView(actRow, lp(top = 14f))
        sheet.addView(btnRow, lp(top = 14f))
        if (loggedIn) {
            val st = text(syncStatusText(), 12.5f, Ui.muted).apply { gravity = Gravity.CENTER }
            syncStatusView = st
            sheet.addView(st, lp(top = 10f))
        }
        return bgWrap
    }
    private fun rebuildRanking() {
        val box = rankingBox ?: return
        box.removeAllViews()
        ranked().take(5).forEachIndexed { i, p ->
            box.addView(rankRow(p, i + 1, showRemind = true), lp(bottom = 8f))
        }
    }
    private fun animateStepCount() {
        val goal = todaySteps()
        val from = if (shownSteps < 0) 0 else shownSteps
        countAnimator?.cancel()
        if (from == goal) { pillSteps?.text = Logic.formatSteps(goal); shownSteps = goal; return }
        countAnimator = android.animation.ValueAnimator.ofInt(from, goal).apply {
            duration = 700; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                shownSteps = it.animatedValue as Int
                pillSteps?.text = Logic.formatSteps(shownSteps)
            }
            start()
        }
    }
    private fun updateBerandaNumbers() {
        if (screen != "beranda") return
        animateStepCount()
        pillRank?.text = "#${myRank()}"
        estimateView?.text = Logic.estimateLabel(todaySteps())
        progressView?.apply {
            label = Logic.formatSteps(todaySteps())
            animateTo(if (target > 0) todaySteps().toFloat() / target else 0f)
        }
        val remaining = (target - todaySteps()).coerceAtLeast(0)
        bigRemaining?.text = if (targetReached()) "Target tercapai!" else "${Logic.formatSteps(remaining)} langkah lagi"
        rebuildRanking()
    }

    private fun emptyState(icon: String, title: String, body: String): LinearLayout {
        val box = card()
        box.gravity = Gravity.CENTER
        box.addView(iconImage(icon, 76f).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(this@MainActivity, 76f), Ui.dp(this@MainActivity, 76f))
                .apply { gravity = Gravity.CENTER_HORIZONTAL }
        })
        box.addView(text(title, 17f, Ui.ink, true).apply { gravity = Gravity.CENTER }, lp(top = 12f))
        box.addView(text(body, 13.5f, Ui.muted).apply { gravity = Gravity.CENTER }, lp(top = 5f))
        return box
    }

    // ---------- Peringkat ----------
    private fun pageScroll(title: String, subtitle: String): Pair<FrameLayout, LinearLayout> {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val bgWrap = FrameLayout(this)
        bgWrap.addView(BlobBackgroundView(this, champ = false, warm = true), FrameLayout.LayoutParams(-1, -1))
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 52f),
                Ui.dp(this@MainActivity, 20f), Ui.dp(this@MainActivity, 168f))
        }
        scroll.addView(page)
        bgWrap.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        page.addView(text(title, 29f, Ui.ink, true))
        page.addView(text(subtitle, 14f, Ui.muted), lp(top = 4f, bottom = 18f))
        return bgWrap to page
    }
    private fun buildPeringkat(): View {
        val (scroll, page) = pageScroll("Peringkat Hari Ini",
            today().format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale("in", "ID"))) +
                if (demo && !loggedIn) "  •  Mode Demo" else "")
        val list = ranked()
        // podium 3 besar
        if (list.size >= 2) {
            val podium = card()
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
            val order = listOf(1, 0, 2).filter { it < list.size }
            for (idx in order) {
                val p = list[idx]
                val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
                if (idx == 0) cell.addView(iconImage("icon_piala", 42f))
                cell.addView(avatar(p, if (idx == 0) 84f else 64f))
                cell.addView(text(p.name, 15f, Ui.ink, true).apply { gravity = Gravity.CENTER }, lp(top = 6f))
                cell.addView(text("${Logic.formatSteps(p.steps)} langkah", 12.5f, Ui.muted).apply { gravity = Gravity.CENTER })
                val block = TextView(this).apply {
                    text = (idx + 1).toString(); gravity = Gravity.CENTER
                    textSize = 18f; typeface = Ui.fontBold; setTextColor(Color.WHITE)
                    background = Ui.rounded(when (idx) {
                        0 -> Color.rgb(245, 176, 65); 1 -> Color.rgb(168, 162, 190); else -> Color.rgb(205, 140, 90)
                    }, 12f, this@MainActivity)
                }
                cell.addView(block, LinearLayout.LayoutParams(-1, Ui.dp(this, if (idx == 0) 64f else if (idx == 1) 46f else 34f))
                    .apply { topMargin = Ui.dp(this@MainActivity, 10f); leftMargin = Ui.dp(this@MainActivity, 6f); rightMargin = Ui.dp(this@MainActivity, 6f) })
                row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
            }
            podium.addView(row)
            page.addView(podium, lp(bottom = 16f))
        }
        list.forEachIndexed { i, p -> page.addView(rankRow(p, i + 1, showRemind = true), lp(bottom = 8f)) }
        if (list.size <= 1) page.addView(emptyState("icon_teman", "Belum ada teman berlomba",
            "Undang teman lewat kode undangan di menu Teman, peringkat harian akan langsung ramai."), lp(top = 6f))
        page.addView(primaryButton("Bagikan peringkatku") { shareCard() }, lp(top = 14f))
        return scroll
    }

    // ---------- Teman ----------
    private fun buildTeman(): View {
        val (scroll, page) = pageScroll("Teman", if (demo && !loggedIn)
            "Mode Demo: teman contoh, belum terhubung server." else "Undang teman, chat live, dan saling mengingatkan.")
        val inviteCard = card()
        inviteCard.addView(text("Kode undanganku", 14f, Ui.muted))
        inviteCard.addView(text(if (loggedIn) inviteCode.ifEmpty { "—" } else "DEMO24", 34f, Ui.purple, true), lp(top = 2f))
        inviteCard.addView(text("Bagikan kode ini ke teman, atau masukkan kode temanmu di bawah.", 13.5f, Ui.muted), lp(top = 4f))
        inviteCard.addView(ghostButton("Bagikan kode undanganku") {
            val code = if (loggedIn) inviteCode.ifEmpty { "—" } else "DEMO24"
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT,
                    "Ayo lomba langkah harian di Health Champions! Pakai kode undanganku: $code")
            }
            startActivity(Intent.createChooser(intent, "Bagikan kode undangan"))
        }, lp(top = 12f))
        val codeField = field("Kode undangan teman, mis. AB3K9P")
        inviteCard.addView(codeField, lp(top = 14f))
        inviteCard.addView(primaryButton("Tambah teman") {
            val code = codeField.text.toString().trim().uppercase()
            if (code.isEmpty()) { toast("Isi kode undangan dulu."); return@primaryButton }
            addFriendByCode(code)
        }, lp(top = 12f))
        inviteCard.addView(ghostButton("Scan QR Teman") { show("scan") }, lp(top = 10f))
        page.addView(inviteCard, lp(bottom = 16f))

        // QR saya untuk dipindai teman
        val qrCard = card()
        qrCard.gravity = Gravity.CENTER
        qrCard.addView(text("QR saya", 16f, Ui.ink, true).apply { gravity = Gravity.CENTER })
        qrCard.addView(text("Tunjukkan ke teman, dia pindai pakai tombol Scan QR Teman di aplikasinya.",
            13f, Ui.muted).apply { gravity = Gravity.CENTER }, lp(top = 4f, bottom = 12f))
        val myCode = if (loggedIn) inviteCode else "DEMO24"
        if (myCode.isNotEmpty()) {
            val qrBmp = qrBitmap(Logic.friendQrPayload(myCode), 640)
            if (qrBmp != null) {
                val qrBox = FrameLayout(this).apply {
                    background = Ui.rounded(Color.WHITE, 20f, this@MainActivity, Ui.line, 1.4f)
                    elevation = Ui.dp(this@MainActivity, 4f).toFloat()
                    setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 16f),
                        Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 16f))
                }
                qrBox.addView(ImageView(this).apply {
                    setImageBitmap(qrBmp); scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "QR kode teman $myCode"
                }, FrameLayout.LayoutParams(Ui.dp(this, 220f), Ui.dp(this, 220f)))
                qrCard.addView(qrBox, LinearLayout.LayoutParams(-2, -2)
                    .apply { gravity = Gravity.CENTER_HORIZONTAL })
            }
            qrCard.addView(text("$myName  •  kode $myCode", 14.5f, Ui.ink, true)
                .apply { gravity = Gravity.CENTER }, lp(top = 12f))
            qrCard.addView(ghostButton("Bagikan gambar QR") { shareQrImage(myCode) }, lp(top = 10f))
        } else {
            qrCard.addView(text("Kode undangan sedang diambil dari server…", 13.5f, Ui.muted)
                .apply { gravity = Gravity.CENTER })
        }
        page.addView(qrCard, lp(bottom = 16f))
        page.addView(text("Teman-temanku", 17f, Ui.ink, true), lp(bottom = 10f))
        val friends = ranked().filter { !it.isMe }
        if (friends.isEmpty()) page.addView(emptyState("icon_teman", "Belum ada teman",
            "Bagikan kode undanganmu di atas, atau masukkan kode teman untuk mulai berlomba."))
        friends.forEach { p ->
            page.addView(rankRow(p, ranked().indexOf(p) + 1, showRemind = true), lp(bottom = 8f))
            val unread = unreadByFriend[p.id] ?: 0
            page.addView(primaryButton(
                if (unread > 0) "Chat dengan ${p.name}  •  $unread belum dibaca"
                else "Chat dengan ${p.name}") { openChat(p) }, lp(bottom = 14f))
        }
        return scroll
    }
    private fun remindFriend(p: Player) {
        if (!loggedIn) {
            toast("Pengingat terkirim ke ${p.name} (Mode Demo).")
            return
        }
        api("remind", JSONObject().put("to_id", p.id)) { ok, res ->
            toast(if (ok) "Pengingat terkirim ke ${p.name}." else res.optString("error", "Gagal mengingatkan."))
        }
    }

    // ---------- Chat teman (v1.8): teks, foto, stiker, polling 3 detik ----------
    private fun openChat(p: Player) {
        if (!loggedIn) {
            toast("Chat aktif setelah masuk akun online. Mode Demo belum bisa chat.")
            return
        }
        chatFriend = p
        prefs.edit().putLong(akey("currentChatFriendId"), p.id).apply()
        chatLastId = 0L
        chatShownIds.clear()
        chatTickViews.clear()
        show("chat")
    }

    private fun buildChat(): View {
        val friend = chatFriend ?: run { show("teman"); return buildTeman() }
        val bgWrap = FrameLayout(this)
        bgWrap.addView(BlobBackgroundView(this, champ = false, warm = true),
            FrameLayout.LayoutParams(-1, -1))
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 44f),
                Ui.dp(this@MainActivity, 16f), Ui.dp(this@MainActivity, 14f))
        }
        bgWrap.addView(page, FrameLayout.LayoutParams(-1, -1))

        // kepala chat: kembali, karakter + nama teman
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(ghostButton("‹") { show("teman") },
            LinearLayout.LayoutParams(Ui.dp(this, 52f), Ui.dp(this, 52f)))
        head.addView(avatar(friend, 50f), LinearLayout.LayoutParams(Ui.dp(this, 50f), Ui.dp(this, 50f))
            .apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
        val headInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        headInfo.addView(text(friend.name, 19f, Ui.ink, true).apply {
            setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END
        })
        headInfo.addView(text(
            "${Logic.characterNames[friend.character] ?: friend.character}  •  chat live, pesan baru muncul otomatis",
            12f, Ui.muted))
        head.addView(headInfo, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
        page.addView(head, lp(bottom = 12f))

        val scroll = ScrollView(this).apply { isFillViewport = true }
        chatScroll = scroll
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        chatBox = box
        box.addView(text("Memuat percakapan…", 13.5f, Ui.muted).apply { gravity = Gravity.CENTER },
            lp(top = 18f, bottom = 18f))
        scroll.addView(box)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // panel stiker v1.13: 12 ekspresi menggemaskan per karakter,
        // dikelompokkan per karakter (geser baris karakter di atas),
        // raster plush 3D tanpa emoji/vektor
        val stickerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.glass(22f, this@MainActivity, 235, 220)
            elevation = Ui.dp(this@MainActivity, 8f).toFloat()
            setPadding(Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 12f))
            visibility = View.GONE
        }
        stickerPanel.addView(text("Stiker ekspresi karakter", 13f, Ui.muted, true), lp(bottom = 8f))
        var stickerCharacter = if (myCharacter in Logic.characters) myCharacter else "dino"
        val stickerGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val chipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun renderStickerGrid() {
            stickerGrid.removeAllViews()
            Logic.stickerExpressions.chunked(4).forEach { exprs ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                exprs.forEach { expr ->
                    val id = "${stickerCharacter}_$expr"
                    val cell = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                        isClickable = true; foreground = Ui.ripple(); pressFeedback(0.92f)
                        contentDescription =
                            "Stiker ${Logic.characterNames[stickerCharacter]} ${Logic.stickerExpressionLabels[expr]}"
                        setOnClickListener {
                            stickerPanel.visibility = View.GONE
                            sendChatMessage("sticker", "", id)
                        }
                    }
                    cell.addView(ImageView(this).apply {
                        setImageBitmap(stickerBitmap(id))
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }, LinearLayout.LayoutParams(-1, Ui.dp(this, 68f)))
                    cell.addView(text(Logic.stickerExpressionLabels[expr] ?: expr, 10.5f, Ui.muted)
                        .apply { gravity = Gravity.CENTER; setSingleLine(true) })
                    row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
                }
                stickerGrid.addView(row)
            }
            // tandai chip karakter terpilih
            for (i in 0 until chipRow.childCount) {
                val chip = chipRow.getChildAt(i) as LinearLayout
                chip.background = if (Logic.characters[i] == stickerCharacter)
                    Ui.glassTint(Color.argb(215, 237, 231, 255), Color.argb(228, 221, 214, 254),
                        16f, this@MainActivity, Ui.purple, 2f)
                else Ui.glass(16f, this@MainActivity, 200, 190)
            }
        }
        Logic.characters.forEach { ch ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(Ui.dp(this@MainActivity, 6f), Ui.dp(this@MainActivity, 4f),
                    Ui.dp(this@MainActivity, 6f), Ui.dp(this@MainActivity, 4f))
                isClickable = true; foreground = Ui.ripple(); pressFeedback(0.94f)
                contentDescription = "Stiker ${Logic.characterNames[ch]}"
                setOnClickListener { stickerCharacter = ch; renderStickerGrid() }
            }
            chip.addView(ImageView(this).apply {
                setImageBitmap(stickerBitmap("${ch}_senyum"))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(Ui.dp(this, 44f), Ui.dp(this, 44f)))
            chip.addView(text(Logic.characterNames[ch] ?: ch, 10.5f, Ui.muted, true)
                .apply { gravity = Gravity.CENTER; setSingleLine(true) })
            chipRow.addView(chip, LinearLayout.LayoutParams(Ui.dp(this, 62f), -2).apply {
                if (ch != Logic.characters.first()) leftMargin = Ui.dp(this@MainActivity, 6f)
            })
        }
        stickerPanel.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipRow)
        }, lp(bottom = 8f))
        renderStickerGrid()
        stickerPanel.addView(ScrollView(this).apply { addView(stickerGrid) },
            LinearLayout.LayoutParams(-1, Ui.dp(this, 262f)))
        page.addView(stickerPanel, lp(top = 10f))

        // kotak tulis + foto + stiker + kirim
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        fun smallBtn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label; textSize = 13.5f; setTextColor(Ui.purple); typeface = Ui.fontBold
            background = Ui.glass(18f, this@MainActivity, 228, 212)
            setPadding(Ui.dp(this@MainActivity, 6f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 6f), Ui.dp(this@MainActivity, 10f))
            minHeight = Ui.dp(this@MainActivity, 52f); minWidth = 0
            foreground = Ui.ripple(); pressFeedback()
            setOnClickListener { onClick() }
        }
        inputRow.addView(smallBtn("Foto") { pickChatPhoto() },
            LinearLayout.LayoutParams(Ui.dp(this, 58f), -2))
        inputRow.addView(smallBtn("Stiker") {
            stickerPanel.visibility =
                if (stickerPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }, LinearLayout.LayoutParams(Ui.dp(this, 66f), -2)
            .apply { leftMargin = Ui.dp(this@MainActivity, 8f) })
        val input = EditText(this).apply {
            hint = "Tulis pesan…"; textSize = 16f; setTextColor(Ui.ink)
            typeface = Ui.fontSemi; setHintTextColor(Ui.muted)
            background = Ui.glass(18f, this@MainActivity, 235, 222)
            setPadding(Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 12f),
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 12f))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 4; minHeight = Ui.dp(this@MainActivity, 52f)
        }
        chatInput = input
        inputRow.addView(input, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 8f) })
        val sendBtn = Button(this).apply {
            text = "Kirim"; textSize = 15f; setTextColor(Color.WHITE); typeface = Ui.fontBold
            background = Ui.gradient(Ui.purple, Ui.purpleDark, 18f, this@MainActivity)
            elevation = Ui.dp(this@MainActivity, 5f).toFloat()
            setPadding(Ui.dp(this@MainActivity, 6f), Ui.dp(this@MainActivity, 12f),
                Ui.dp(this@MainActivity, 6f), Ui.dp(this@MainActivity, 12f))
            minHeight = Ui.dp(this@MainActivity, 52f); minWidth = 0
            foreground = Ui.ripple(Color.argb(70, 255, 255, 255)); pressFeedback()
            setOnClickListener {
                val body = input.text.toString().trim()
                if (body.isEmpty()) return@setOnClickListener
                input.setText("")
                sendChatMessage("text", body, "")
            }
        }
        inputRow.addView(sendBtn, LinearLayout.LayoutParams(Ui.dp(this, 72f), -2)
            .apply { leftMargin = Ui.dp(this@MainActivity, 8f) })
        page.addView(inputRow, lp(top = 10f))

        loadConversation(initial = true)
        startChatPolling()
        return bgWrap
    }

    private val chatPollRunnable = object : Runnable {
        override fun run() {
            if (screen != "chat" || chatFriend == null) return
            loadConversation(initial = false)
            handler.postDelayed(this, 3_000)
        }
    }
    private fun startChatPolling() {
        handler.removeCallbacks(chatPollRunnable)
        handler.postDelayed(chatPollRunnable, 3_000)
    }

    private fun loadConversation(initial: Boolean) {
        val friend = chatFriend ?: return
        if (!loggedIn) return
        apiGet("conversation", "friend_id=${friend.id}&after_id=$chatLastId") { ok, res ->
            if (screen != "chat" || chatFriend?.id != friend.id) return@apiGet
            if (!ok) {
                if (initial) {
                    chatBox?.removeAllViews()
                    val err = res.optString("error", "")
                    chatBox?.addView(text(
                        if (err.contains("tidak dikenal", true))
                            "Chat belum aktif di server. Backend v1.9 perlu diupload dulu ke hosting, " +
                                "setelah itu chat langsung bisa dipakai."
                        else "Percakapan gagal dimuat: $err",
                        14f, Ui.muted).apply { gravity = Gravity.CENTER }, lp(top = 18f))
                }
                return@apiGet
            }
            val arr = res.optJSONArray("messages") ?: JSONArray()
            if (initial) chatBox?.removeAllViews()
            var added = 0; var incoming = false
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                if (appendChatMessage(m)) {
                    added++
                    if (m.optLong("sender_id") == friend.id) incoming = true
                }
            }
            val readUpTo = res.optLong("friend_read_up_to", 0L)
            if (readUpTo > 0) chatTickViews.forEach { (id, tv) ->
                if (id <= readUpTo) tv.text = tv.text.toString().replace("✓ terkirim", "✓✓ dibaca")
            }
            if (initial && arr.length() == 0) {
                chatBox?.addView(text(
                    "Belum ada pesan. Sapa ${friend.name} duluan, kirim foto, atau stiker karakter.",
                    14f, Ui.muted).apply { gravity = Gravity.CENTER }, lp(top = 18f, bottom = 18f))
            }
            if (added > 0 || initial) scrollChatToBottom()
            if (incoming || initial) markChatRead(friend.id)
            if (incoming) unreadByFriend = unreadByFriend + (friend.id to 0)
        }
    }

    private fun markChatRead(friendId: Long) {
        api("mark_read", JSONObject().put("friend_id", friendId)) { _, _ -> }
    }

    private fun scrollChatToBottom() {
        chatScroll?.post { chatScroll?.fullScroll(View.FOCUS_DOWN) }
    }

    /** Tambahkan satu gelembung; false bila pesan sudah tampil (dedupe ID). */
    private fun appendChatMessage(m: JSONObject): Boolean {
        val box = chatBox ?: return false
        val id = m.optLong("id")
        if (id <= 0 || id in chatShownIds) return false
        chatShownIds.add(id)
        if (id > chatLastId) chatLastId = id
        val mine = m.optLong("sender_id") != (chatFriend?.id ?: -1L)
        val kind = m.optString("kind", "text")
        val time = java.text.SimpleDateFormat("HH.mm", Locale("in", "ID"))
            .format(java.util.Date(m.optLong("created_at") * 1000))
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = if (mine) Ui.gradient(Ui.purple, Ui.purpleDark, 20f, this@MainActivity)
                else Ui.glass(20f, this@MainActivity, 238, 226)
            elevation = Ui.dp(this@MainActivity, 3f).toFloat()
            setPadding(Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 10f),
                Ui.dp(this@MainActivity, 14f), Ui.dp(this@MainActivity, 8f))
        }
        when (kind) {
            "photo" -> {
                val iv = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = Ui.rounded(Color.argb(60, 124, 92, 246), 14f, this@MainActivity)
                    contentDescription = "Foto chat, ketuk untuk memperbesar"
                    isClickable = true
                }
                bubble.addView(iv, LinearLayout.LayoutParams(Ui.dp(this, 220f), Ui.dp(this, 220f)))
                loadChatPhoto(m.optString("photo_path")) { bmp ->
                    if (bmp != null) {
                        iv.setImageBitmap(bmp)
                        iv.setOnClickListener { showPhotoBig(bmp) }
                    }
                }
            }
            "sticker" -> {
                val iv = ImageView(this).apply {
                    setImageBitmap(stickerBitmap(m.optString("sticker_id")))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "Stiker ${m.optString("sticker_id")}"
                }
                bubble.addView(iv, LinearLayout.LayoutParams(Ui.dp(this, 140f), Ui.dp(this, 140f)))
            }
            else -> bubble.addView(text(m.optString("body"), 16f,
                if (mine) Color.WHITE else Ui.ink))
        }
        val meta = text(
            time + if (mine) if (!m.isNull("read_at")) "  •  ✓✓ dibaca" else "  •  ✓ terkirim" else "",
            11f, if (mine) Color.argb(220, 255, 255, 255) else Ui.muted)
        meta.gravity = Gravity.END
        bubble.addView(meta, lp(top = 4f))
        if (mine) chatTickViews[id] = meta
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (mine) Gravity.END else Gravity.START
        }
        wrap.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
            val side = Ui.dp(this@MainActivity, 56f)
            if (mine) leftMargin = side else rightMargin = side
        })
        box.addView(wrap, lp(bottom = 8f))
        return true
    }

    private fun sendChatMessage(kind: String, body: String, stickerId: String) {
        val friend = chatFriend ?: return
        val payload = JSONObject().put("to_id", friend.id).put("kind", kind)
        if (kind == "text") payload.put("body", body)
        if (kind == "sticker") payload.put("sticker_id", stickerId)
        api("send_message", payload) { ok, res ->
            if (!ok) {
                toast(res.optString("error", "Pesan gagal terkirim."))
                if (kind == "text") chatInput?.setText(body)
                return@api
            }
            res.optJSONObject("message")?.let {
                if (appendChatMessage(it)) scrollChatToBottom()
            }
        }
    }

    private fun stickerBitmap(stickerId: String): Bitmap? {
        stickerCache[stickerId]?.let { return it }
        val parts = stickerId.split("_")
        if (parts.size != 2) return null
        return try {
            // ekspresi baru v1.13; stiker lama dipetakan ke ekspresi baru,
            // frame lama hanya cadangan bila berkas ekspresi gagal dimuat
            val expr = Logic.stickerAssetExpression(parts[1])
            val bmp = try {
                assets.open("expressions/${parts[0]}/$expr.webp").use {
                    BitmapFactory.decodeStream(it)
                }
            } catch (_: Exception) {
                assets.open("frames/${parts[0]}/${parts[1]}_0.webp").use {
                    BitmapFactory.decodeStream(it)
                }
            }
            if (bmp != null) stickerCache[stickerId] = bmp
            bmp
        } catch (_: Exception) { null }
    }

    private fun loadChatPhoto(photoPath: String, cb: (Bitmap?) -> Unit) {
        if (photoPath.isBlank()) { cb(null); return }
        photoCache[photoPath]?.let { cb(it); return }
        io.execute {
            var bmp: Bitmap? = null
            try {
                val conn = URL("$serverUrl/$photoPath").openConnection() as HttpURLConnection
                conn.connectTimeout = 15000; conn.readTimeout = 15000
                if (conn.responseCode in 200..299)
                    bmp = BitmapFactory.decodeStream(conn.inputStream)
            } catch (_: Exception) {}
            if (bmp != null) photoCache[photoPath] = bmp
            handler.post { cb(bmp) }
        }
    }

    private fun showPhotoBig(bmp: Bitmap) {
        val iv = ImageView(this).apply {
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
        }
        AlertDialog.Builder(this).setView(iv)
            .setPositiveButton("Tutup", null).show()
    }

    private fun pickChatPhoto() {
        try {
            startActivityForResult(
                Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
                    .setType("image/*"), 21)
        } catch (_: Exception) { toast("Galeri tidak bisa dibuka.") }
    }

    /** Baca foto galeri, putar sesuai EXIF, kompres maks sisi 1280 JPEG. */
    private fun decodePickedPhoto(uri: Uri): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 1280 || bounds.outHeight / (sample * 2) >= 1280)
            sample *= 2
        var bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null,
                BitmapFactory.Options().apply { inSampleSize = sample })
        }
        if (bmp != null) {
            val rotation = try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    when (android.media.ExifInterface(stream)
                        .getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,
                            android.media.ExifInterface.ORIENTATION_NORMAL)) {
                        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                        else -> 0f
                    }
                } ?: 0f
            } catch (_: Exception) { 0f }
            if (rotation != 0f) {
                val matrix = Matrix().apply { postRotate(rotation) }
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
            }
            val longest = maxOf(bmp.width, bmp.height)
            if (longest > 1280) {
                val scale = 1280f / longest
                bmp = Bitmap.createScaledBitmap(bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1), true)
            }
        }
        bmp
    } catch (_: Exception) { null }

    private fun confirmSendPhoto(bmp: Bitmap) {
        val iv = ImageView(this).apply {
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
        }
        AlertDialog.Builder(this)
            .setTitle("Kirim foto ini?")
            .setView(iv)
            .setPositiveButton("Kirim") { _, _ -> uploadChatPhoto(bmp) }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun uploadChatPhoto(bmp: Bitmap) {
        val friend = chatFriend ?: return
        toast("Mengirim foto…")
        val authToken = token; val baseUrl = serverUrl
        io.execute {
            var ok = false; var error = "Foto gagal terkirim."
            var message: JSONObject? = null
            try {
                val jpeg = java.io.ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, jpeg)
                val bytes = jpeg.toByteArray()
                if (bytes.size > 2 * 1024 * 1024) {
                    error = "Foto masih terlalu besar setelah kompres."
                } else {
                    val boundary = "----HealthChampions" + System.currentTimeMillis()
                    val conn = URL("$baseUrl/index.php?action=send_photo")
                        .openConnection() as HttpURLConnection
                    conn.requestMethod = "POST"
                    conn.connectTimeout = 20000; conn.readTimeout = 30000
                    conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                    if (authToken.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $authToken")
                    conn.doOutput = true
                    conn.outputStream.use { out ->
                        fun write(s: String) = out.write(s.toByteArray(Charsets.UTF_8))
                        write("--$boundary\r\nContent-Disposition: form-data; name=\"to_id\"\r\n\r\n${friend.id}\r\n")
                        write("--$boundary\r\nContent-Disposition: form-data; name=\"photo\"; " +
                            "filename=\"foto.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n")
                        out.write(bytes)
                        write("\r\n--$boundary--\r\n")
                    }
                    val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                    val res = JSONObject(stream?.bufferedReader()?.readText() ?: "{}")
                    ok = res.optBoolean("ok", false)
                    error = res.optString("error", error)
                    message = res.optJSONObject("message")
                }
            } catch (e: Exception) { error = "Foto gagal terkirim (${e.message})." }
            handler.post {
                if (ok) {
                    message?.let { if (appendChatMessage(it)) scrollChatToBottom() }
                } else toast(error)
            }
        }
    }

    /** Lencana belum dibaca per teman untuk menu Teman. */
    private fun fetchConversations() {
        if (!loggedIn) return
        apiGet("conversations", "") { ok, res ->
            if (!ok) return@apiGet
            val arr = res.optJSONArray("conversations") ?: return@apiGet
            val fresh = mutableMapOf<Long, Int>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                fresh[o.optLong("friend_id")] = o.optInt("unread", 0)
            }
            val changed = fresh != unreadByFriend
            unreadByFriend = fresh
            if (changed && screen == "teman") show("teman")
        }
    }

    // ---------- Riwayat ----------
    private fun buildRiwayat(): View {
        val (scroll, page) = pageScroll("Riwayat", "Langkah 7 hari terakhir dan para juara harian.")
        val hist = historyMap()
        val days = (6 downTo 0).map { today().minusDays(it.toLong()) }
        val maxSteps = maxOf(target, days.maxOf { hist[it.toString()] ?: 0 }, 1)
        val chartCard = card()
        chartCard.addView(text("Langkahku", 16f, Ui.ink, true), lp(bottom = 12f))
        val chart = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        val dayFmt = DateTimeFormatter.ofPattern("EEE", Locale("in", "ID"))
        for (d in days) {
            val steps = hist[d.toString()] ?: 0
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            cell.addView(text(if (steps > 0) Logic.formatSteps(steps) else "0", 10.5f, Ui.muted).apply { gravity = Gravity.CENTER })
            val barH = 24f + 110f * steps / maxSteps
            val bar = View(this).apply {
                background = Ui.rounded(if (steps >= target) Ui.orange else Color.rgb(196, 181, 253), 10f, this@MainActivity)
            }
            cell.addView(bar, LinearLayout.LayoutParams(Ui.dp(this, 30f), Ui.dp(this, barH)).apply {
                topMargin = Ui.dp(this@MainActivity, 6f)
            })
            cell.addView(text(d.format(dayFmt), 12f, if (d == today()) Ui.purple else Ui.muted, d == today())
                .apply { gravity = Gravity.CENTER }, lp(top = 6f))
            chart.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        chartCard.addView(chart)
        chartCard.addView(text("Streak target: ${streak()} hari  •  Target harian ${Logic.formatSteps(target)} langkah",
            13.5f, Ui.muted), lp(top = 14f))
        page.addView(chartCard, lp(bottom = 16f))

        page.addView(text("Juara harian", 17f, Ui.ink, true), lp(bottom = 10f))
        val champs = prefStr(akey("championsCache"))
        if (loggedIn && champs.isNotEmpty()) {
            try {
                val arr = JSONArray(champs)
                if (arr.length() == 0) page.addView(text("Belum ada juara kemarin. Lomba baru mulai!", 14f, Ui.muted))
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val p = Player(0, o.getString("name"), o.getString("character"), o.getInt("steps"), o.getBoolean("is_me"))
                    val label = text(o.getString("day"), 12.5f, Ui.muted)
                    page.addView(label, lp(bottom = 4f))
                    page.addView(rankRow(p, 1, showRemind = false), lp(bottom = 10f))
                }
            } catch (_: Exception) { page.addView(text("Riwayat juara belum tersedia.", 14f, Ui.muted)) }
        } else {
            // demo: juara kemarin dari pola demo yang sama
            val yesterday = today().minusDays(1)
            val demoPlayers = listOf(
                Player(1, "Sari", "mimi", Logic.demoSteps(11, yesterday.dayOfYear, 1439, target)),
                Player(2, "Budi", "koko", Logic.demoSteps(23, yesterday.dayOfYear, 1439, target)),
                Player(3, "Dewi", "rubi", Logic.demoSteps(37, yesterday.dayOfYear, 1439, target)),
                Player(0, myName, myCharacter, hist[yesterday.toString()] ?: 0, true)
            )
            val winner = Logic.ranked(demoPlayers).first()
            page.addView(text("Kemarin (${yesterday})" + if (demo && !loggedIn) "  •  Mode Demo" else "", 12.5f, Ui.muted), lp(bottom = 4f))
            page.addView(rankRow(winner, 1, showRemind = false), lp(bottom = 10f))
        }
        return scroll
    }

    // ---------- Profil (rapi: akun, poin, Shop, pilih karakter halaman sendiri) ----------
    // ---------- Aktivitas: air, tidur, tantangan, lencana (v1.13) ----------
    // Semua data per akun (kunci akey), sinkron server bila login;
    // Mode Demo lokal saja dengan teman contoh.
    private val waterGlasses get() =
        if (prefStr(akey("waterDay")) == today().toString()) prefs.getInt(akey("waterGlasses"), 0) else 0
    private val waterTarget get() = prefs.getInt(akey("waterTarget"), 8).coerceIn(1, 20)
    private val sleepMinutesToday get() =
        if (prefStr(akey("sleepDay")) == today().toString()) prefs.getInt(akey("sleepMinutes"), 0) else 0
    private val sleepTargetMin get() = prefs.getInt(akey("sleepTargetMin"), 480).coerceIn(240, 720)
    private fun weeklyTotalLocal(): Int {
        val start = Logic.weekStart(today())
        val hist = historyMap()
        return (0..6).sumOf { hist[start.plusDays(it.toLong()).toString()] ?: 0 }
    }
    private fun healthCache(): JSONObject? = try {
        val raw = prefStr(akey("healthCache"))
        if (raw.isEmpty()) null else JSONObject(raw)
    } catch (_: Exception) { null }

    private fun saveWater(glasses: Int, target: Int) {
        prefs.edit().putString(akey("waterDay"), today().toString())
            .putInt(akey("waterGlasses"), glasses.coerceIn(0, 30))
            .putInt(akey("waterTarget"), target.coerceIn(1, 20)).apply()
        if (loggedIn) api("water", JSONObject().put("day", today().toString())
            .put("glasses", glasses).put("target", target)) { _, _ -> }
        refreshBadges()
    }
    private fun saveSleep(minutes: Int, bed: String, wake: String,
                          targetMin: Int, reminder: String) {
        prefs.edit().putString(akey("sleepDay"), today().toString())
            .putInt(akey("sleepMinutes"), minutes.coerceIn(0, 1440))
            .putString(akey("sleepBed"), bed).putString(akey("sleepWake"), wake)
            .putInt(akey("sleepTargetMin"), targetMin.coerceIn(240, 720))
            .putString(akey("sleepReminder"), reminder).apply()
        Logic.parseClock(reminder)?.let { ReminderPoll.scheduleSleep(this, it.first, it.second) }
        if (loggedIn) api("sleep", JSONObject().put("day", today().toString())
            .put("minutes", minutes).put("bed_time", bed).put("wake_time", wake)
            .put("target_minutes", targetMin).put("reminder_time", reminder)) { _, _ -> }
        refreshBadges()
    }
    /** Ambil ringkasan health server, simpan cache per akun, gambar ulang bila perlu. */
    private fun fetchHealth(redraw: Boolean = false) {
        if (!loggedIn) return
        val scope = accountScope()
        apiGet("health", "day=${today()}") { ok, res ->
            if (!ok || accountScope() != scope) return@apiGet
            prefs.edit().putString(akey("healthCache"), res.toString()).apply()
            // server jadi acuan target; gelas/durasi lokal tidak diturunkan
            val w = res.optJSONObject("water"); val sl = res.optJSONObject("sleep")
            val e = prefs.edit()
            if (w != null) {
                e.putInt(akey("waterTarget"), w.optInt("target", waterTarget))
                if (w.optInt("glasses", 0) > waterGlasses) {
                    e.putString(akey("waterDay"), today().toString())
                        .putInt(akey("waterGlasses"), w.optInt("glasses", 0))
                }
            }
            if (sl != null) {
                e.putInt(akey("sleepTargetMin"), sl.optInt("target_minutes", sleepTargetMin))
                    .putString(akey("sleepReminder"), sl.optString("reminder_time", "22:00"))
                if (sl.optInt("minutes", 0) > sleepMinutesToday) {
                    e.putString(akey("sleepDay"), today().toString())
                        .putInt(akey("sleepMinutes"), sl.optInt("minutes", 0))
                        .putString(akey("sleepBed"), sl.optString("bed_time", ""))
                        .putString(akey("sleepWake"), sl.optString("wake_time", ""))
                }
            }
            e.apply()
            refreshBadges()
            if (redraw && screen == "aktivitas") show("aktivitas")
            if (screen == "beranda") show("beranda")
        }
    }
    private fun badgeStats(): Logic.BadgeStats {
        val cache = healthCache()
        val stats = cache?.optJSONObject("stats")
        val weekly = cache?.optJSONObject("weekly")?.optJSONArray("leaderboard")
        var weeklyTotal = weeklyTotalLocal()
        if (weekly != null) for (i in 0 until weekly.length()) {
            val o = weekly.getJSONObject(i)
            if (o.optBoolean("is_me")) weeklyTotal = maxOf(weeklyTotal, o.optInt("total", 0))
        }
        return Logic.BadgeStats(
            maxDailySteps = stats?.optInt("max_daily_steps", 0) ?: 0,
            todaySteps = todaySteps(), isChampion = isChampion(), streak = streak(),
            waterTargetDays = stats?.optInt("water_target_days", 0) ?: 0,
            waterToday = waterGlasses, waterTarget = waterTarget,
            sleepTargetDays = stats?.optInt("sleep_target_days", 0) ?: 0,
            sleepTodayMin = sleepMinutesToday, sleepTargetMin = sleepTargetMin,
            friendCount = stats?.optInt("friend_count", 0)
                ?: players.count { !it.isMe },
            weeklyTotal = weeklyTotal, points = pointsBalance)
    }
    private fun earnedBadgeIds(): Set<String> {
        val stored = prefStr(akey("badgesEarned")).split(",").filter { it.isNotBlank() }.toSet()
        val fromServer = healthCache()?.optJSONArray("badges")?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }.toSet()
        } ?: emptySet()
        return stored + fromServer + Logic.earnedBadges(badgeStats())
    }
    /** Hitung lencana baru, simpan per akun, sinkron server, beri tahu sekali. */
    private fun refreshBadges() {
        if (!loggedIn && !demo) return
        val before = prefStr(akey("badgesEarned")).split(",").filter { it.isNotBlank() }.toSet()
        val now = earnedBadgeIds()
        val fresh = now - before
        if (fresh.isEmpty()) return
        prefs.edit().putString(akey("badgesEarned"), now.joinToString(",")).apply()
        if (loggedIn) api("badges", JSONObject()
            .put("badge_ids", JSONArray(now.toList()))) { _, _ -> }
        val labels = Logic.badges.filter { it.id in fresh }.joinToString(", ") { it.label }
        toast("Lencana baru terbuka: $labels")
    }

    private fun healthRankRows(arr: JSONArray?, valueLabel: (JSONObject) -> String,
                               remindMsg: ((JSONObject) -> String)?): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (arr == null || arr.length() == 0) {
            box.addView(text(if (loggedIn) "Belum ada data teman. Sinkron otomatis berjalan."
                else "Mode Demo: peringkat teman contoh di bawah.",
                13f, Ui.muted), lp(top = 6f))
            if (!loggedIn) {
                val demoRows = listOf(
                    Triple("Sari", "mimi", "6 gelas"), Triple("Budi", "koko", "4 gelas"),
                    Triple("Dewi", "rubi", "7 gelas"))
                demoRows.forEachIndexed { i, (name, ch, v) ->
                    box.addView(healthRankRow(i + 1, name, ch, v, false, null), lp(top = 8f))
                }
            }
            return box
        }
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val isMe = o.optBoolean("is_me")
            box.addView(healthRankRow(i + 1,
                o.optString("name") + if (isMe) " (Kamu)" else "",
                o.optString("character", "dino"), valueLabel(o), isMe,
                if (!isMe && remindMsg != null) ({ remindHealth(o, remindMsg(o)) }) else null),
                lp(top = 8f))
        }
        return box
    }
    private fun healthRankRow(rank: Int, name: String, character: String, value: String,
                              isMe: Boolean, onRemind: (() -> Unit)?): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = if (isMe) Ui.glassTint(Color.argb(185, 237, 231, 255),
                    Color.argb(205, 221, 214, 254), 20f, this@MainActivity)
                else Ui.glass(20f, this@MainActivity, 224, 208)
            setPadding(Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 8f),
                Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 8f))
            minimumHeight = Ui.dp(this@MainActivity, 60f)
        }
        val medal = TextView(this).apply {
            text = rank.toString(); textSize = 14f; typeface = Ui.fontBold
            setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = Ui.circle(when (rank) {
                1 -> Color.rgb(245, 176, 65); 2 -> Color.rgb(168, 162, 190)
                3 -> Color.rgb(205, 140, 90); else -> Color.rgb(196, 181, 253) })
        }
        row.addView(medal, LinearLayout.LayoutParams(Ui.dp(this, 28f), Ui.dp(this, 28f)))
        row.addView(avatar(Player(0, name, character, 0), 42f),
            LinearLayout.LayoutParams(Ui.dp(this, 42f), Ui.dp(this, 42f)).apply {
                leftMargin = Ui.dp(this@MainActivity, 10f) })
        row.addView(text(name, 15.5f, Ui.ink, true).apply {
            setSingleLine(true); ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
        row.addView(text(value, 15f, Ui.ink, true))
        if (onRemind != null) {
            val btn = ghostButton("Ingatkan") { onRemind() }
            btn.minHeight = Ui.dp(this, 44f)
            btn.setPadding(Ui.dp(this, 12f), Ui.dp(this, 6f), Ui.dp(this, 12f), Ui.dp(this, 6f))
            row.addView(btn, LinearLayout.LayoutParams(-2, Ui.dp(this, 44f)).apply {
                leftMargin = Ui.dp(this@MainActivity, 10f) })
        }
        return row
    }
    private fun remindHealth(friend: JSONObject, message: String) {
        if (!loggedIn) { toast("Pengingat terkirim (Mode Demo)."); return }
        api("remind", JSONObject().put("to_id", friend.optLong("id"))
            .put("message", message)) { ok, res ->
            toast(if (ok) "Pengingat terkirim ke ${friend.optString("name")}."
                else res.optString("error", "Gagal mengingatkan."))
        }
    }
    private fun progressBar(fraction: Float, label: String): ProgressView =
        ProgressView(this).apply {
            this.label = label; rightLabel = ""
            post { animateTo(fraction.coerceIn(0f, 1f)) }
        }
    private fun stepperRow(label: String, value: String,
                           onMinus: () -> Unit, onPlus: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(text(label, 14f, Ui.muted, true),
            LinearLayout.LayoutParams(0, -2, 1f))
        val minus = ghostButton("−") { onMinus() }
        minus.minHeight = Ui.dp(this, 44f); minus.minWidth = Ui.dp(this, 52f)
        row.addView(minus, LinearLayout.LayoutParams(Ui.dp(this, 52f), Ui.dp(this, 44f)))
        row.addView(text(value, 16f, Ui.ink, true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.dp(this, 92f), -2))
        val plus = ghostButton("+") { onPlus() }
        plus.minHeight = Ui.dp(this, 44f); plus.minWidth = Ui.dp(this, 52f)
        row.addView(plus, LinearLayout.LayoutParams(Ui.dp(this, 52f), Ui.dp(this, 44f)))
        return row
    }

    private fun buildAktivitas(): View {
        val (scroll, page) = pageScroll("Aktivitas",
            "Air minum, tidur, tantangan mingguan, dan lencana" +
                if (demo && !loggedIn) "  •  Mode Demo" else "")
        page.addView(backButton("beranda"), 0)
        val cache = healthCache()

        // ----- Air minum -----
        val waterCard = card()
        val wHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        wHead.addView(iconImage("icon_air", 52f))
        val wInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wInfo.addView(text("Air minum hari ini", 18f, Ui.ink, true))
        wInfo.addView(text("$waterGlasses dari $waterTarget gelas" +
            if (waterGlasses >= waterTarget) "  •  target tercapai" else "",
            14f, Ui.muted), lp(top = 2f))
        wHead.addView(wInfo, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        waterCard.addView(wHead)
        waterCard.addView(progressBar(
            if (waterTarget > 0) waterGlasses.toFloat() / waterTarget else 0f,
            "$waterGlasses/$waterTarget gelas"),
            LinearLayout.LayoutParams(-1, Ui.dp(this, 34f)).apply { topMargin = Ui.dp(this@MainActivity, 12f) })
        // ketuk gelas: baris ikon gelas terisi/kosong
        val glassRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (i in 1..waterTarget) {
            val iv = ImageView(this).apply {
                setImageBitmap(iconBitmap("icon_air"))
                scaleType = ImageView.ScaleType.FIT_CENTER
                alpha = if (i <= waterGlasses) 1f else 0.28f
                contentDescription = "Gelas ke-$i"
                isClickable = true; foreground = Ui.ripple(); pressFeedback(0.9f)
                setOnClickListener {
                    saveWater(if (i == waterGlasses) i - 1 else i, waterTarget)
                    show("aktivitas")
                }
            }
            glassRow.addView(iv, LinearLayout.LayoutParams(0, Ui.dp(this, 52f), 1f))
        }
        waterCard.addView(glassRow, lp(top = 10f))
        val wBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wBtns.addView(primaryButton("+1 gelas") {
            saveWater(waterGlasses + 1, waterTarget); show("aktivitas")
        }, LinearLayout.LayoutParams(0, -2, 1f))
        wBtns.addView(ghostButton("Kurangi") {
            saveWater(waterGlasses - 1, waterTarget); show("aktivitas")
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        waterCard.addView(wBtns, lp(top = 12f))
        waterCard.addView(stepperRow("Target harian", "$waterTarget gelas",
            { saveWater(waterGlasses, waterTarget - 1); show("aktivitas") },
            { saveWater(waterGlasses, waterTarget + 1); show("aktivitas") }), lp(top = 12f))
        waterCard.addView(text("Peringkat air minum teman", 15f, Ui.ink, true), lp(top = 16f))
        waterCard.addView(healthRankRows(
            cache?.optJSONObject("water")?.optJSONArray("leaderboard"),
            { "${it.optInt("glasses")}/${it.optInt("target", 8)} gelas" },
            { "$myName mengingatkanmu minum air hari ini. Baru ${it.optInt("glasses")} gelas, ayo tambah!" }))
        page.addView(waterCard, lp(bottom = 14f))

        // ----- Tidur -----
        val sleepCard = card()
        val sHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        sHead.addView(iconImage("icon_tidur", 52f))
        val sInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sInfo.addView(text("Tidur semalam", 18f, Ui.ink, true))
        sInfo.addView(text(
            if (sleepMinutesToday > 0)
                "${Logic.formatDuration(sleepMinutesToday)} dari target ${Logic.formatDuration(sleepTargetMin)}" +
                    if (sleepMinutesToday >= sleepTargetMin) "  •  cukup" else ""
            else "Belum dicatat. Isi jam tidur dan bangun di bawah.",
            14f, Ui.muted), lp(top = 2f))
        sHead.addView(sInfo, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        sleepCard.addView(sHead)
        sleepCard.addView(progressBar(
            if (sleepTargetMin > 0) sleepMinutesToday.toFloat() / sleepTargetMin else 0f,
            Logic.formatDuration(sleepMinutesToday)),
            LinearLayout.LayoutParams(-1, Ui.dp(this, 34f)).apply { topMargin = Ui.dp(this@MainActivity, 12f) })
        val bedField = field("22.30", prefStr(akey("sleepBed"), "22:30").replace(':', '.'))
        val wakeField = field("06.00", prefStr(akey("sleepWake"), "06:00").replace(':', '.'))
        val timeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val bedBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bedBox.addView(text("Jam tidur", 13f, Ui.muted), lp(bottom = 6f))
        bedBox.addView(bedField)
        val wakeBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wakeBox.addView(text("Jam bangun", 13f, Ui.muted), lp(bottom = 6f))
        wakeBox.addView(wakeField)
        timeRow.addView(bedBox, LinearLayout.LayoutParams(0, -2, 1f))
        timeRow.addView(wakeBox, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        sleepCard.addView(timeRow, lp(top = 14f))
        val reminderField = field("22.00",
            prefStr(akey("sleepReminder"), "22:00").replace(':', '.'))
        sleepCard.addView(text("Pengingat malam (jam)", 13f, Ui.muted), lp(top = 12f, bottom = 6f))
        sleepCard.addView(reminderField)
        sleepCard.addView(stepperRow("Target tidur", Logic.formatDuration(sleepTargetMin),
            { saveSleep(sleepMinutesToday, prefStr(akey("sleepBed")), prefStr(akey("sleepWake")),
                sleepTargetMin - 30, prefStr(akey("sleepReminder"), "22:00")); show("aktivitas") },
            { saveSleep(sleepMinutesToday, prefStr(akey("sleepBed")), prefStr(akey("sleepWake")),
                sleepTargetMin + 30, prefStr(akey("sleepReminder"), "22:00")); show("aktivitas") }),
            lp(top = 12f))
        sleepCard.addView(primaryButton("Simpan catatan tidur") {
            val bed = Logic.parseClock(bedField.text.toString())
            val wake = Logic.parseClock(wakeField.text.toString())
            val reminder = Logic.parseClock(reminderField.text.toString())
            if (bed == null || wake == null || reminder == null) {
                toast("Format jam contoh 22.30 dan 06.00 ya.")
            } else {
                val mins = Logic.sleepMinutes(bed.first, bed.second, wake.first, wake.second)
                saveSleep(mins,
                    String.format("%02d:%02d", bed.first, bed.second),
                    String.format("%02d:%02d", wake.first, wake.second),
                    sleepTargetMin,
                    String.format("%02d:%02d", reminder.first, reminder.second))
                toast("Tidur ${Logic.formatDuration(mins)} tercatat. Pengingat malam jam " +
                    reminderField.text.toString().trim() + " aktif.")
                show("aktivitas")
            }
        }, lp(top = 14f))
        sleepCard.addView(text("Peringkat durasi tidur teman", 15f, Ui.ink, true), lp(top = 16f))
        sleepCard.addView(healthRankRows(
            cache?.optJSONObject("sleep")?.optJSONArray("leaderboard"),
            { Logic.formatDuration(it.optInt("minutes")) }, null))
        page.addView(sleepCard, lp(bottom = 14f))

        // ----- Tantangan mingguan -----
        val weeklyCard = card()
        val wkHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        wkHead.addView(iconImage("icon_piala", 52f))
        val wkInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val weekStart = Logic.weekStart(today())
        val weeklyTotal = badgeStats().weeklyTotal
        wkInfo.addView(text("Tantangan mingguan", 18f, Ui.ink, true))
        wkInfo.addView(text("${Logic.formatSteps(weeklyTotal)} langkah minggu ini " +
            "(${weekStart} s.d. ${weekStart.plusDays(6)})  •  streak ${streak()} hari",
            14f, Ui.muted), lp(top = 2f))
        wkHead.addView(wkInfo, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        weeklyCard.addView(wkHead)
        weeklyCard.addView(progressBar(weeklyTotal.toFloat() / Logic.WEEKLY_GOAL2,
            "${Logic.formatSteps(weeklyTotal)} langkah"),
            LinearLayout.LayoutParams(-1, Ui.dp(this, 34f)).apply { topMargin = Ui.dp(this@MainActivity, 12f) })
        val claimedWeeks = prefStr(akey("weeklyClaimedWeeks")).split(",").toSet()
        val serverClaimed = cache?.optJSONObject("weekly")?.optInt("claimed_points", 0) ?: 0
        val reward = Logic.weeklyReward(weeklyTotal)
        weeklyCard.addView(text(when {
            weekStart.toString() in claimedWeeks || serverClaimed > 0 ->
                "Hadiah minggu ini sudah diklaim. Minggu depan tantangan baru lagi."
            reward > 0 -> "Tantangan tercapai! Klaim hadiah $reward poin untuk Shop."
            else -> "Capai ${Logic.formatSteps(Logic.WEEKLY_GOAL)} langkah dapat 100 poin, " +
                "${Logic.formatSteps(Logic.WEEKLY_GOAL2)} dapat 200 poin. Kurang " +
                "${Logic.formatSteps((Logic.WEEKLY_GOAL - weeklyTotal).coerceAtLeast(0))} langkah lagi."
        }, 14f, Ui.muted), lp(top = 12f))
        if (reward > 0 && weekStart.toString() !in claimedWeeks && serverClaimed == 0) {
            weeklyCard.addView(primaryButton("Klaim $reward poin") { claimWeekly(weekStart) },
                lp(top = 12f))
        }
        weeklyCard.addView(text("Peringkat langkah mingguan teman", 15f, Ui.ink, true), lp(top = 16f))
        weeklyCard.addView(healthRankRows(
            cache?.optJSONObject("weekly")?.optJSONArray("leaderboard"),
            { "${Logic.formatSteps(it.optInt("total"))} langkah" }, null))
        page.addView(weeklyCard, lp(bottom = 14f))

        // ----- Lencana pencapaian -----
        page.addView(buildBadgeCard(), lp(bottom = 14f))
        return scroll
    }

    private fun claimWeekly(weekStart: LocalDate) {
        val claimed = prefStr(akey("weeklyClaimedWeeks")).split(",")
            .filter { it.isNotBlank() }.toMutableSet()
        if (weekStart.toString() in claimed) { toast("Hadiah minggu ini sudah diklaim."); return }
        if (!loggedIn) {
            val reward = Logic.weeklyReward(weeklyTotalLocal())
            if (reward <= 0) { toast("Tantangan belum tercapai."); return }
            claimed += weekStart.toString()
            prefs.edit().putString(akey("weeklyClaimedWeeks"), claimed.joinToString(",")).apply()
            addPoints(reward, "Tantangan mingguan")
            toast("+$reward poin tantangan mingguan masuk.")
            show("aktivitas"); return
        }
        api("weekly_claim", JSONObject().put("week_start", weekStart.toString())) { ok, res ->
            if (!ok) { toast(res.optString("error", "Klaim gagal.")); return@api }
            claimed += weekStart.toString()
            prefs.edit().putString(akey("weeklyClaimedWeeks"), claimed.joinToString(",")).apply()
            if (!res.optBoolean("already")) {
                addPoints(res.optInt("points", 0), "Tantangan mingguan")
                toast("+${res.optInt("points", 0)} poin tantangan mingguan masuk.")
            } else toast("Hadiah minggu ini sudah pernah diklaim.")
            fetchHealth(redraw = true)
        }
    }

    private fun buildBadgeCard(): LinearLayout {
        val earned = earnedBadgeIds()
        val cardBox = card()
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(iconImage("icon_lencana", 52f))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(text("Lencana pencapaian", 18f, Ui.ink, true))
        info.addView(text("${earned.size} dari ${Logic.badges.size} lencana terbuka",
            14f, Ui.muted), lp(top = 2f))
        head.addView(info, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        cardBox.addView(head)
        Logic.badges.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { badge ->
                val open = badge.id in earned
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = if (open) Ui.glassTint(Color.argb(215, 254, 243, 199),
                            Color.argb(228, 253, 230, 170), 20f, this@MainActivity)
                        else Ui.glass(20f, this@MainActivity, 205, 195)
                    setPadding(Ui.dp(this@MainActivity, 10f), Ui.dp(this@MainActivity, 12f),
                        Ui.dp(this@MainActivity, 10f), Ui.dp(this@MainActivity, 12f))
                }
                cell.addView(iconImage(badge.icon, 54f, dim = !open))
                cell.addView(text(badge.label, 14f, if (open) Ui.ink else Ui.muted, true)
                    .apply { gravity = Gravity.CENTER }, lp(top = 6f))
                cell.addView(text(badge.desc, 11.5f, Ui.muted)
                    .apply { gravity = Gravity.CENTER }, lp(top = 2f))
                cell.addView(text(if (open) "Terbuka" else "Terkunci", 11.5f,
                    if (open) Color.rgb(217, 119, 6) else Ui.muted, true)
                    .apply { gravity = Gravity.CENTER }, lp(top = 4f))
                row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    topMargin = Ui.dp(this@MainActivity, 10f)
                    if (badge != pair.first()) leftMargin = Ui.dp(this@MainActivity, 10f)
                })
            }
            if (pair.size == 1) row.addView(View(this), LinearLayout.LayoutParams(0, -2, 1f)
                .apply { leftMargin = Ui.dp(this@MainActivity, 10f) })
            cardBox.addView(row)
        }
        return cardBox
    }
    private fun iconBitmap(name: String): Bitmap? = try {
        val id = resources.getIdentifier(name, "drawable", packageName)
        if (id == 0) null else BitmapFactory.decodeResource(resources, id)
    } catch (t: Throwable) { CrashLog.note(this, "iconBitmap:$name", t); null }

    // ---------- Profil ringkas (v1.13) ----------
    // Profil hanya ringkasan akun; semua pengaturan pindah ke halaman
    // Pengaturan tersendiri lewat tombol Pengaturan.
    private fun buildProfil(): View {
        val (scroll, page) = pageScroll("Profil", when {
            loggedIn -> "Masuk sebagai $myName (@$myUsername). Sesi tersimpan, tidak perlu masuk lagi."
            else -> "Mode Demo. Masuk akun untuk lomba asli antar teman."
        })
        // kartu akun: karakter + nama/username + streak/peringkat
        val head = card()
        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val cv = CharacterView(this).apply {
            setCharacter(myCharacter); bitmap = charBitmap(myCharacter)
            champion = isChampion(); worried = !isChampion() && myRank() > 1
            isClickable = true; setOnClickListener { jump() }
        }
        characterView = cv
        headRow.addView(cv, LinearLayout.LayoutParams(Ui.dp(this, 96f), Ui.dp(this, 118f)))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        info.addView(text(myName, 21f, Ui.ink, true))
        info.addView(text(
            (if (loggedIn) "@$myUsername  •  " else "Mode Demo  •  ") +
                "Karakter: ${Logic.characterNames[myCharacter]}", 13.5f, Ui.muted), lp(top = 3f))
        info.addView(text("Streak ${streak()} hari  •  Peringkat #${myRank()} hari ini",
            13.5f, Ui.muted), lp(top = 2f))
        info.addView(text("Ketuk karakter untuk bergerak sekali", 12f, Ui.muted), lp(top = 6f))
        headRow.addView(info, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 14f) })
        head.addView(headRow)
        page.addView(head, lp(bottom = 14f))

        // kartu poin ringkas + Shop + Pilih Karakter
        val pointCard = card()
        val pointRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        pointRow.addView(iconImage("icon_target", 44f))
        val pointInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pointInfo.addView(text("Saldo poin", 13f, Ui.muted))
        pointInfo.addView(text("${Logic.formatSteps(pointsBalance)} poin", 24f, Ui.ink, true))
        pointRow.addView(pointInfo, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        pointCard.addView(pointRow)
        pointCard.addView(text(
            "Poin dari Tambah Teman (+${Logic.FRIEND_POINTS}) dan peringkat harian. " +
                "Tukar dengan karakter baru di Shop.", 13f, Ui.muted),
            lp(top = 10f, bottom = 12f))
        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRow.addView(primaryButton("Shop") { show("shop") },
            LinearLayout.LayoutParams(0, -2, 1f))
        btnRow.addView(ghostButton("Pilih Karakter") { show("pilih") },
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        pointCard.addView(btnRow)
        page.addView(pointCard, lp(bottom = 14f))

        // menu ringkas: kode/QR teman + Pengaturan
        val menuCard = card()
        if (loggedIn) {
            menuCard.addView(ghostButton("Bagikan kode / QR teman") { show("teman") },
                lp(bottom = 10f))
        }
        menuCard.addView(ghostButton("Aktivitas: air, tidur, tantangan") { show("aktivitas") },
            lp(bottom = 10f))
        menuCard.addView(primaryButton("Pengaturan") { show("pengaturan") })
        menuCard.addView(text(
            "Target langkah, sensor, notifikasi, latar belakang, URL server, dan cek update ada di Pengaturan.",
            12.5f, Ui.muted), lp(top = 10f))
        page.addView(menuCard, lp(bottom = 14f))

        // lencana ringkas di Profil; daftar lengkap di Aktivitas
        val badgeCard = card()
        val earned = earnedBadgeIds()
        val bHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; foreground = Ui.ripple(); pressFeedback(0.97f)
            setOnClickListener { show("aktivitas") }
        }
        bHead.addView(iconImage("icon_lencana", 52f))
        val bInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        bInfo.addView(text("Lencana pencapaian", 16f, Ui.ink, true))
        bInfo.addView(text("${earned.size} dari ${Logic.badges.size} terbuka  •  ketuk untuk lihat semua",
            13f, Ui.muted), lp(top = 2f))
        bHead.addView(bInfo, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        badgeCard.addView(bHead)
        val badgeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Logic.badges.take(7).forEach { badge ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
            cell.addView(iconImage(badge.icon, 40f, dim = badge.id !in earned))
            cell.addView(text(if (badge.id in earned) "Terbuka" else "Terkunci", 9.5f,
                Ui.muted, true).apply { gravity = Gravity.CENTER; setSingleLine(true) })
            badgeRow.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        badgeCard.addView(badgeRow, lp(top = 10f))
        page.addView(badgeCard, lp(bottom = 14f))

        if (loggedIn) {
            val logoutBtn = Button(this).apply {
                text = "Logout dari akun $myUsername"; textSize = 16f
                setTextColor(Color.WHITE); typeface = Ui.fontBold
                background = Ui.gradient(Color.rgb(244, 63, 94), Color.rgb(190, 24, 60), 20f, this@MainActivity)
                setPadding(Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 15f),
                    Ui.dp(this@MainActivity, 18f), Ui.dp(this@MainActivity, 15f))
                minHeight = Ui.dp(this@MainActivity, 56f)
                foreground = Ui.ripple(Color.argb(70, 255, 255, 255)); pressFeedback()
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Logout?")
                        .setMessage("Kamu akan keluar dari akun $myUsername. Langkah, poin, dan karakter akun ini tetap tersimpan terpisah di HP, tidak terbawa ke akun lain.")
                        .setPositiveButton("Logout") { _, _ -> doLogout() }
                        .setNegativeButton("Batal", null).show()
                }
            }
            page.addView(logoutBtn, lp(bottom = 14f))
        } else {
            page.addView(primaryButton("Masuk / Daftar akun online") { showLogin() }, lp(bottom = 12f))
            page.addView(ghostButton("Keluar dari Mode Demo") {
                prefs.edit().putBoolean("demo", false)
                    .putString("activeScope", "guest").apply()
                shownSteps = -1; showLogin()
            }, lp(bottom = 14f))
        }
        page.addView(text("Health Champions Versi ${installedVersionName()}",
            13f, Ui.muted, true).apply { gravity = Gravity.CENTER }, lp(top = 4f))
        return scroll
    }

    // ---------- Pengaturan (halaman tersendiri, v1.13) ----------
    // Semua yang dulu menumpuk di Profil: nama/target, URL server (juga
    // dipindah dari menu login), sensor/diagnosis, notifikasi/latar
    // belakang, versi + cek update.
    private fun buildPengaturan(fromLogin: Boolean = false): View {
        val (scroll, page) = pageScroll("Pengaturan",
            if (fromLogin) "Pengaturan aplikasi sebelum masuk."
            else "Target, sensor, notifikasi, dan server untuk akun ini.")
        page.addView(if (fromLogin) ghostButton("‹ Kembali ke Masuk") { showLogin() }
            else backButton("profil"), 0)

        // akun & target + URL server
        val setCard = card()
        setCard.addView(text(if (fromLogin) "Server" else "Akun & target", 16f, Ui.ink, true),
            lp(bottom = 12f))
        var nameField: EditText? = null
        var targetField: EditText? = null
        if (!fromLogin) {
            setCard.addView(text("Nama tampilan", 13f, Ui.muted), lp(bottom = 6f))
            nameField = field("Nama tampilan", myName)
            setCard.addView(nameField, lp(bottom = 12f))
            setCard.addView(text("Target langkah harian", 13f, Ui.muted), lp(bottom = 6f))
            targetField = field("10000", target.toString(), numeric = true)
            setCard.addView(targetField, lp(bottom = 12f))
        }
        setCard.addView(text("URL server (backend di hosting)", 13f, Ui.muted), lp(bottom = 6f))
        val serverField = field("https://rizkiashari.tech/health-champions", serverUrl)
        setCard.addView(serverField, lp(bottom = 14f))
        setCard.addView(primaryButton("Simpan pengaturan") {
            val e = prefs.edit()
                .putString("server", serverField.text.toString().trim().trimEnd('/'))
            if (!fromLogin) {
                e.putString(akey("name"),
                        nameField!!.text.toString().trim().ifEmpty { myName })
                    .putInt(akey("target"),
                        targetField!!.text.toString().toIntOrNull()?.coerceIn(1000, 50000) ?: target)
            }
            e.apply()
            if (loggedIn) api("profile", JSONObject()
                .put("name", myName).put("character", myCharacter)) { _, _ -> }
            refreshPlayers(); toast("Pengaturan tersimpan.")
            if (fromLogin) showLogin() else show("pengaturan")
        })
        page.addView(setCard, lp(bottom = 14f))

        if (!fromLogin) {
            // diagnosis sensor lengkap, agar langkah 0 gampang dilacak dari screenshot
            val diagCard = card()
            diagCard.addView(text("Sensor & izin langkah", 16f, Ui.ink, true), lp(bottom = 8f))
            val views = diagnosisLines().mapIndexed { i, line ->
                text(line, 13.5f,
                    if (i == 2 && !activityPermissionGranted()) Color.rgb(190, 60, 60) else Ui.muted)
                    .also { diagCard.addView(it, lp(top = if (i == 0) 0f else 4f)) }
            }
            diagViews = views
            if (sensorAvailable && !activityPermissionGranted()) {
                diagCard.addView(primaryButton(
                    if (permissionPermanentlyDenied()) "Buka Pengaturan HP" else "Aktifkan izin"
                ) { requestActivityPermission(fromButton = true) }, lp(top = 12f))
            }
            page.addView(diagCard, lp(bottom = 14f))

            // notifikasi + layanan latar belakang selalu aktif (pilihan Mas)
            val svcCard = card()
            svcCard.addView(text("Notifikasi & latar belakang", 16f, Ui.ink, true), lp(bottom = 8f))
            val svcRunning = prefs.getBoolean("chatServiceRunning", false)
            val batteryFree = try {
                (getSystemService(POWER_SERVICE) as android.os.PowerManager)
                    .isIgnoringBatteryOptimizations(packageName)
            } catch (_: Exception) { false }
            svcCard.addView(text(
                when {
                    !loggedIn -> "Aktif setelah masuk akun online. Layanan ini menjaga chat dan " +
                        "pengingat teman masuk hampir langsung walau aplikasi tertutup."
                    svcRunning -> "Aktif. Notifikasi menetap kecil tampil selama login, chat dan " +
                        "pengingat dicek tiap sekitar 25 detik di latar belakang."
                    else -> "Belum berjalan. Ketuk tombol di bawah untuk mengaktifkannya, " +
                        "chat dan pengingat akan dicek tiap sekitar 25 detik."
                } + if (loggedIn && !batteryFree)
                    " Penghemat baterai HP masih membatasi aplikasi ini, jadi layanan bisa " +
                        "dimatikan sistem; izinkan bebas penghemat baterai agar tetap aktif."
                    else "",
                13.5f, Ui.muted), lp(bottom = 12f))
            if (loggedIn && Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                svcCard.addView(ghostButton("Aktifkan notifikasi pengingat teman") {
                    requestNotificationPermission()
                }, lp(bottom = 10f))
            }
            if (loggedIn) {
                svcCard.addView(primaryButton("Aktifkan latar belakang") {
                    ChatService.start(this)
                    if (!batteryFree) {
                        try {
                            startActivity(Intent(
                                android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:$packageName")))
                        } catch (_: Exception) {
                            try {
                                startActivity(Intent(
                                    android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            } catch (_: Exception) {
                                toast("Buka Pengaturan HP, Aplikasi, Health Champions, Penghemat baterai, pilih Tidak ada batasan.")
                            }
                        }
                    } else {
                        toast("Layanan latar belakang aktif.")
                        show("pengaturan")
                    }
                })
                svcCard.addView(text(
                    "Di HP Xiaomi/MIUI juga aktifkan Mulai otomatis (Autostart) untuk " +
                        "Health Champions di Pengaturan aplikasi, agar layanan tidak dibunuh.",
                    12.5f, Ui.muted), lp(top = 10f))
            }
            page.addView(svcCard, lp(bottom = 14f))
        }

        // tentang + cek update
        val aboutCard = card()
        aboutCard.addView(text("Tentang", 16f, Ui.ink, true), lp(bottom = 8f))
        aboutCard.addView(text("Health Champions Versi ${installedVersionName()}",
            14f, Ui.muted), lp(bottom = 12f))
        aboutCard.addView(ghostButton("Cek update") { checkUpdate(force = true) })
        page.addView(aboutCard, lp(bottom = 14f))
        return scroll
    }

    private fun installedVersionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "1.13"
    } catch (_: Throwable) { "1.13" }
    private fun installedVersionCode(): Int = try {
        val info = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
        else @Suppress("DEPRECATION") info.versionCode
    } catch (_: Exception) { 11 }

    /** Cek version.json server; diam bila sama/lebih lama/gagal. */
    private fun checkUpdate(force: Boolean = false) {
        if (!force && updateDismissed) return
        io.execute {
            var info: Logic.UpdateInfo? = null
            try {
                val conn = URL("$serverUrl/version.json").openConnection() as HttpURLConnection
                conn.connectTimeout = 10000; conn.readTimeout = 10000
                if (conn.responseCode in 200..299)
                    info = Logic.parseVersionJson(conn.inputStream.bufferedReader().readText())
            } catch (_: Exception) { /* diam: tidak ada pemberitahuan palsu */ }
            handler.post {
                if (Logic.updateAvailable(info, installedVersionCode())) {
                    val u = info!!
                    AlertDialog.Builder(this)
                        .setTitle("Update tersedia v${u.versionName}")
                        .setMessage((if (u.notes.isNotBlank()) u.notes + "\n\n" else "") +
                            "Versi terpasang ${installedVersionName()}. Unduh lalu pasang menimpa, " +
                            "login dan data tetap aman.")
                        .setPositiveButton("Unduh update") { _, _ ->
                            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u.apkUrl))) }
                            catch (_: Exception) { toast("Tidak bisa membuka unduhan: ${u.apkUrl}") }
                        }
                        .setNegativeButton("Nanti") { _, _ -> updateDismissed = true }
                        .setOnCancelListener { updateDismissed = true }
                        .show()
                } else if (force) {
                    toast("Sudah versi terbaru (Versi ${installedVersionName()}).")
                }
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) return
        AlertDialog.Builder(this)
            .setTitle("Notifikasi pengingat teman")
            .setMessage("Biar kamu tahu saat teman menekan Ingatkan, izinkan notifikasi ya. " +
                "Tanpa izin ini pengingat hanya muncul saat aplikasi dibuka.")
            .setPositiveButton("Izinkan") { _, _ ->
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 9)
            }
            .setNegativeButton("Nanti", null).show()
    }

    // ---------- Shop ----------
    private fun backButton(to: String, label: String = "‹ Kembali"): Button =
        ghostButton(label) { show(to) }
    private fun buildShop(): View {
        val (scroll, page) = pageScroll("Shop",
            "Tukar poin dengan karakter baru. Poin dari Tambah Teman dan peringkat harian.")
        page.addView(backButton("profil"), 0)
        val balCard = card()
        val balRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        balRow.addView(iconImage("icon_target", 48f))
        val balInfo = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        balInfo.addView(text("Saldo poin saya", 13f, Ui.muted))
        balInfo.addView(text("${Logic.formatSteps(pointsBalance)} poin", 27f, Ui.ink, true))
        balRow.addView(balInfo, LinearLayout.LayoutParams(0, -2, 1f)
            .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
        balCard.addView(balRow)
        balCard.addView(text(
            "Cara dapat poin:\n" +
            "• Tambah Teman: +${Logic.FRIEND_POINTS} poin tiap teman baru (sekali per teman, " +
            "termasuk teman undanganmu yang bergabung).\n" +
            "• Peringkat harian di antara teman: juara 1 = 100, peringkat 2 = 60, " +
            "peringkat 3 = 40, peringkat 4 ke bawah = 20. Dibayar sekali keesokan harinya " +
            "berdasarkan peringkat terakhir yang tercatat saat sinkron." +
            if (!loggedIn) "\nMode Demo: poin masuk setelah masuk akun online dan punya teman asli." else "",
            13.5f, Ui.muted), lp(top = 12f))
        val hist = pointsHistory().take(5)
        if (hist.isNotEmpty()) {
            balCard.addView(text("Riwayat poin terakhir", 13.5f, Ui.ink, true), lp(top = 14f, bottom = 4f))
            hist.forEach { entry ->
                val p = entry.split("|")
                if (p.size >= 3) balCard.addView(
                    text("${p[0]}  •  ${p[2]}  •  +${p[1]} poin", 13f, Ui.muted), lp(top = 2f))
            }
        }
        page.addView(balCard, lp(bottom = 16f))

        // kartu 4 karakter baru, 2 kolom
        for (rowIdx in 0 until 2) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 2) {
                val name = Logic.shopCharacters[rowIdx * 2 + col]
                row.addView(shopCard(name), LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (col > 0) leftMargin = Ui.dp(this@MainActivity, 12f)
                })
            }
            page.addView(row, lp(bottom = 12f))
        }
        page.addView(ghostButton("Pilih Karakter") { show("pilih") }, lp(top = 4f))
        return scroll
    }
    private fun shopCard(name: String): LinearLayout {
        val price = Logic.characterPrices[name]!!
        val owned = isOwned(name)
        val used = name == myCharacter
        val cell = card()
        cell.gravity = Gravity.CENTER
        cell.setPadding(Ui.dp(this, 14f), Ui.dp(this, 16f), Ui.dp(this, 14f), Ui.dp(this, 16f))
        val imgWrap = FrameLayout(this)
        imgWrap.addView(ImageView(this).apply {
            setImageBitmap(charBitmap(name)); scaleType = ImageView.ScaleType.FIT_CENTER
            if (!owned) alpha = 0.92f
        }, FrameLayout.LayoutParams(-1, -1))
        if (!owned) {
            val badge = FrameLayout(this).apply {
                background = Ui.circle(Color.argb(235, 38, 32, 64))
                elevation = Ui.dp(this@MainActivity, 4f).toFloat()
            }
            badge.addView(text("Terkunci", 10.5f, Color.WHITE, true).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            imgWrap.addView(badge, FrameLayout.LayoutParams(Ui.dp(this, 62f), Ui.dp(this, 28f),
                Gravity.TOP or Gravity.END))
        }
        cell.addView(imgWrap, LinearLayout.LayoutParams(-1, Ui.dp(this, 138f)))
        cell.addView(text("${Logic.characterNames[name]} si ${Logic.characterKinds[name]}",
            16f, Ui.ink, true).apply { gravity = Gravity.CENTER }, lp(top = 8f))
        cell.addView(text(when {
            used -> "Sedang dipakai"
            owned -> "Sudah dimiliki"
            else -> "$price poin"
        }, 13.5f, if (owned) Ui.purple else Ui.muted, true)
            .apply { gravity = Gravity.CENTER }, lp(top = 2f, bottom = 10f))
        cell.addView(when {
            used -> ghostButton("Dipakai") { }
            owned -> primaryButton("Pakai") { selectCharacter(name) { show("shop") } }
            else -> primaryButton("Tukar $price poin") { exchangeCharacter(name) }
        })
        return cell
    }
    private fun exchangeCharacter(name: String) {
        val price = Logic.characterPrices[name]!!
        if (pointsBalance < price) {
            toast("Poin kurang ${price - pointsBalance}. Saldo ${Logic.formatSteps(pointsBalance)} poin, " +
                "${Logic.characterNames[name]} harganya $price poin. Tambah teman atau naikkan peringkat harian ya.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Tukar ${Logic.characterNames[name]}?")
            .setMessage("Saldo ${Logic.formatSteps(pointsBalance)} poin, harga $price poin, " +
                "sisa ${Logic.formatSteps(pointsBalance - price)} poin. Karakter terbuka permanen di HP ini.")
            .setPositiveButton("Tukar") { _, _ ->
                val (newBalance, ok) = Logic.exchange(pointsBalance, price)
                if (!ok) { toast("Poin tidak cukup."); return@setPositiveButton }
                prefs.edit().putInt(akey("pointsBalance"), newBalance)
                    .putString(akey("ownedCharacters"),
                        (ownedCharacters() + name).joinToString(",")).apply()
                AlertDialog.Builder(this)
                    .setTitle("${Logic.characterNames[name]} terbuka!")
                    .setMessage("Saldo sekarang ${Logic.formatSteps(newBalance)} poin. Langsung dipakai?")
                    .setPositiveButton("Pakai sekarang") { _, _ ->
                        selectCharacter(name) { show("shop") }
                    }
                    .setNegativeButton("Nanti") { _, _ -> show("shop") }
                    .show()
            }
            .setNegativeButton("Batal", null).show()
    }

    // ---------- Pilih Karakter (halaman tersendiri) ----------
    private fun buildPilihKarakter(): View {
        val (scroll, page) = pageScroll("Pilih Karakter",
            "6 karakter awal terbuka. Karakter Shop terbuka setelah ditukar poin.")
        page.addView(backButton("profil"), 0)
        page.addView(text("Saldo poin: ${Logic.formatSteps(pointsBalance)}", 14.5f, Ui.purple, true),
            lp(bottom = 12f))
        val all = Logic.characters
        for (rowIdx in 0 until (all.size + 1) / 2) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (col in 0 until 2) {
                val idx = rowIdx * 2 + col
                if (idx >= all.size) {
                    row.addView(View(this), LinearLayout.LayoutParams(0, -2, 1f)
                        .apply { leftMargin = Ui.dp(this@MainActivity, 12f) })
                    continue
                }
                val name = all[idx]
                val selected = name == myCharacter
                val owned = isOwned(name)
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    background = if (selected) Ui.glassTint(Color.argb(210, 237, 231, 255),
                            Color.argb(228, 221, 214, 254), 22f, this@MainActivity, Ui.purple, 2.4f)
                        else Ui.glassTint(Color.argb(242, 255, 255, 255),
                            Color.argb(232, 250, 248, 255), 22f, this@MainActivity, Ui.line, 1.4f)
                    elevation = Ui.dp(this@MainActivity, 3f).toFloat()
                    setPadding(Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 14f),
                        Ui.dp(this@MainActivity, 12f), Ui.dp(this@MainActivity, 14f))
                    isClickable = true; foreground = Ui.ripple(); pressFeedback(0.96f)
                    setOnClickListener {
                        if (owned) selectCharacter(name) { show("pilih") }
                        else {
                            toast("${Logic.characterNames[name]} terkunci, tukar " +
                                "${Logic.characterPrices[name]} poin di Shop.")
                            show("shop")
                        }
                    }
                }
                val imgWrap = FrameLayout(this)
                imgWrap.addView(ImageView(this).apply {
                    setImageBitmap(charBitmap(name)); scaleType = ImageView.ScaleType.FIT_CENTER
                    if (!owned) alpha = 0.92f
                }, FrameLayout.LayoutParams(-1, -1))
                if (selected) {
                    val badge = FrameLayout(this).apply {
                        background = Ui.circle(Color.argb(230, 255, 255, 255))
                        elevation = Ui.dp(this@MainActivity, 4f).toFloat()
                    }
                    badge.addView(iconImage("icon_target", 24f),
                        FrameLayout.LayoutParams(Ui.dp(this, 24f), Ui.dp(this, 24f), Gravity.CENTER))
                    imgWrap.addView(badge, FrameLayout.LayoutParams(Ui.dp(this, 30f), Ui.dp(this, 30f),
                        Gravity.TOP or Gravity.END))
                } else if (!owned) {
                    val badge = FrameLayout(this).apply {
                        background = Ui.circle(Color.argb(235, 38, 32, 64))
                    }
                    badge.addView(text("Terkunci", 10f, Color.WHITE, true).apply { gravity = Gravity.CENTER },
                        FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                    imgWrap.addView(badge, FrameLayout.LayoutParams(Ui.dp(this, 60f), Ui.dp(this, 27f),
                        Gravity.TOP or Gravity.END))
                }
                cell.addView(imgWrap, LinearLayout.LayoutParams(-1, Ui.dp(this, 124f)))
                cell.addView(text(Logic.characterNames[name]!!, 15f,
                    if (selected) Ui.purple else Ui.ink, true)
                    .apply { gravity = Gravity.CENTER }, lp(top = 7f))
                cell.addView(text(when {
                    selected -> "Dipakai"
                    owned -> "Dimiliki"
                    else -> "${Logic.characterPrices[name]} poin • ke Shop"
                }, 12.5f, Ui.muted).apply { gravity = Gravity.CENTER }, lp(top = 2f))
                row.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (col > 0) leftMargin = Ui.dp(this@MainActivity, 12f)
                })
            }
            page.addView(row, lp(bottom = 12f))
        }
        page.addView(primaryButton("Buka Shop") { show("shop") }, lp(top = 4f))
        return scroll
    }

    // ---------- QR teman ----------
    private fun qrBitmap(payload: String, size: Int): Bitmap? = try {
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        for (x in 0 until size) for (y in 0 until size)
            bmp.setPixel(x, y, if (matrix[x, y]) Color.rgb(38, 32, 64) else Color.WHITE)
        bmp
    } catch (_: Exception) { null }
    private fun shareQrImage(code: String) {
        val qr = qrBitmap(Logic.friendQrPayload(code), 760) ?: run {
            toast("Gagal membuat QR."); return
        }
        val bmp = Bitmap.createBitmap(900, 1120, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Ui.ink; typeface = Ui.fontBold; textAlign = Paint.Align.CENTER
        }
        val muted = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Ui.muted; typeface = Ui.fontSemi; textAlign = Paint.Align.CENTER
        }
        ink.textSize = 52f; c.drawText("Health Champions", 450f, 92f, ink)
        muted.textSize = 34f; c.drawText("Pindai untuk jadi teman lomba langkah", 450f, 146f, muted)
        c.drawBitmap(qr, 70f, 190f, Paint(Paint.FILTER_BITMAP_FLAG))
        ink.textSize = 46f; c.drawText(myName, 450f, 1032f, ink)
        muted.textSize = 36f; c.drawText("Kode teman: $code", 450f, 1086f, muted)
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "health-champions-qr-$code.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29)
                    put(MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/HealthChampions")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("penyimpanan gagal")
            contentResolver.openOutputStream(uri)?.use {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT,
                    "Pindai QR ini di Health Champions untuk jadi temanku, atau pakai kode $code.")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Bagikan QR teman"))
        } catch (e: Exception) { toast("Gagal membagikan QR: ${e.message}") }
    }
    private fun addFriendByCode(code: String) {
        if (!loggedIn) {
            toast("Mode Demo: tambah teman asli aktif setelah masuk akun online.")
            return
        }
        api("add_friend", JSONObject().put("invite_code", code)) { ok, res ->
            if (ok) {
                val friend = res.optJSONObject("friend")
                toast("${friend?.optString("name")} jadi temanmu.")
                awardFriendPoints(listOf(friend?.optLong("id") ?: 0L))
                syncOnline()
                if (screen == "scan") show("teman")
            } else toast(res.optString("error", "Gagal menambah teman."))
        }
    }

    // ---------- pemindai QR (kamera hanya saat dibuka) ----------
    private fun buildScan(): View {
        val (scroll, page) = pageScroll("Scan QR Teman",
            "Arahkan kamera ke QR temanmu. Kode manual tetap bisa dipakai di menu Teman.")
        page.addView(backButton("teman"), 0)
        val frame = FrameLayout(this).apply {
            background = Ui.rounded(Color.rgb(38, 32, 64), 26f, this@MainActivity)
            elevation = Ui.dp(this@MainActivity, 8f).toFloat()
        }
        val surface = android.view.SurfaceView(this)
        frame.addView(surface, FrameLayout.LayoutParams(-1, -1))
        // bingkai pemindai di tengah
        val bracket = object : View(this) {
            private val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE; style = Paint.Style.STROKE
                strokeWidth = Ui.dp(this@MainActivity, 4f).toFloat()
            }
            override fun onDraw(c: Canvas) {
                val m = width * 0.16f; val top = height * 0.18f
                val right = width - m; val bottom = height - top; val len = width * 0.14f
                c.drawLine(m, top + len, m, top, bp); c.drawLine(m, top, m + len, top, bp)
                c.drawLine(right - len, top, right, top, bp); c.drawLine(right, top, right, top + len, bp)
                c.drawLine(m, bottom - len, m, bottom, bp); c.drawLine(m, bottom, m + len, bottom, bp)
                c.drawLine(right - len, bottom, right, bottom, bp)
                c.drawLine(right, bottom - len, right, bottom, bp)
            }
        }
        frame.addView(bracket, FrameLayout.LayoutParams(-1, -1))
        page.addView(frame, LinearLayout.LayoutParams(-1, Ui.dp(this, 420f)))
        page.addView(text("QR teman berisi kode Health Champions. QR sembarang akan ditolak.",
            13f, Ui.muted).apply { gravity = Gravity.CENTER }, lp(top = 12f, bottom = 12f))
        page.addView(ghostButton("Pakai kode manual saja") { show("teman") })
        scannerDone = false
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startScanner(surface)
        } else {
            // izin kamera diminta hanya saat pemindai dibuka
            handler.postDelayed({
                if (screen == "scan")
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), 8)
            }, 350)
            // simpan surface untuk dimulai setelah izin diberikan
            pendingScanSurface = surface
        }
        return scroll
    }
    private var pendingScanSurface: android.view.SurfaceView? = null
    private fun startScanner(surface: android.view.SurfaceView) {
        stopScanner()
        try {
            @Suppress("DEPRECATION")
            val cam = android.hardware.Camera.open()
            scannerCamera = cam
            val params = cam.parameters
            val sizes = params.supportedPreviewSizes
            val best = sizes?.minByOrNull { kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720) }
            if (best != null) params.setPreviewSize(best.width, best.height)
            params.focusMode = if (params.supportedFocusModes?.contains(
                    android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) == true)
                android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                else params.focusMode
            cam.parameters = params
            cam.setDisplayOrientation(90)
            val holder = surface.holder
            val startPreview = {
                try {
                    cam.setPreviewDisplay(holder)
                    cam.setPreviewCallback { data, camera ->
                        if (data != null) decodeScanFrame(data, camera)
                    }
                    cam.startPreview()
                } catch (_: Exception) { scannerFailed() }
            }
            if (holder.surface?.isValid == true) startPreview()
            else holder.addCallback(object : android.view.SurfaceHolder.Callback {
                override fun surfaceCreated(h: android.view.SurfaceHolder) = startPreview()
                override fun surfaceChanged(h: android.view.SurfaceHolder, f: Int, w: Int, ht: Int) {}
                override fun surfaceDestroyed(h: android.view.SurfaceHolder) = stopScanner()
            })
        } catch (_: Exception) { scannerFailed() }
    }
    private fun scannerFailed() {
        stopScanner()
        if (screen != "scan") return
        AlertDialog.Builder(this)
            .setTitle("Kamera tidak bisa dibuka")
            .setMessage("Kamera ditolak atau tidak tersedia. Kamu tetap bisa menambah teman " +
                "pakai kode manual di menu Teman.")
            .setPositiveButton("Pakai kode manual") { _, _ -> show("teman") }
            .setNegativeButton("Tutup", null).show()
    }
    private fun stopScanner() {
        try {
            scannerCamera?.setPreviewCallback(null)
            scannerCamera?.stopPreview()
            scannerCamera?.release()
        } catch (_: Exception) {}
        scannerCamera = null; scannerBusy = false
    }
    private fun decodeScanFrame(data: ByteArray, camera: android.hardware.Camera) {
        if (scannerBusy || scannerDone || screen != "scan") return
        scannerBusy = true
        io.execute {
            var text: String? = null
            try {
                val size = camera.parameters.previewSize
                val reader = MultiFormatReader().apply {
                    setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                        DecodeHintType.TRY_HARDER to true))
                }
                // frame mentah lanskap; coba apa adanya lalu diputar 90 derajat (potret)
                text = tryDecode(reader, data, size.width, size.height)
                if (text == null) {
                    val rotated = ByteArray(size.width * size.height)
                    for (y in 0 until size.height) for (x in 0 until size.width)
                        rotated[x * size.height + (size.height - 1 - y)] = data[y * size.width + x]
                    text = tryDecode(reader, rotated, size.height, size.width)
                }
            } catch (_: Exception) {}
            handler.post {
                scannerBusy = false
                if (text != null && screen == "scan" && !scannerDone) onQrScanned(text)
            }
        }
    }
    private fun tryDecode(reader: MultiFormatReader, data: ByteArray, w: Int, h: Int): String? = try {
        val source = PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)
        reader.decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (_: Exception) { null }
    private fun onQrScanned(raw: String) {
        when (val result = Logic.parseFriendQr(raw, if (loggedIn) inviteCode else "DEMO24")) {
            is Logic.QrResult.Valid -> {
                scannerDone = true; stopScanner()
                toast("QR terbaca, menambahkan teman…")
                addFriendByCode(result.code)
                if (!loggedIn) show("teman")
            }
            is Logic.QrResult.Invalid -> {
                scannerDone = true; stopScanner()
                AlertDialog.Builder(this)
                    .setTitle("QR ditolak")
                    .setMessage(result.reason)
                    .setPositiveButton("Scan lagi") { _, _ -> show("scan") }
                    .setNegativeButton("Pakai kode manual") { _, _ -> show("teman") }
                    .show()
            }
        }
    }

    private fun doLogout() {
        // cabut token FCM + token sesi di server, lalu hapus sesi lokal.
        // Data per akun (langkah/poin/karakter/cache) TIDAK dihapus dan
        // tidak terbawa: akun berikutnya membaca ruangnya sendiri.
        saveHistoryToday()
        Fcm.unregister(this)
        api("logout", JSONObject()) { _, _ -> }
        ReminderPoll.cancel(this); ReminderPoll.cancelSleep(this)
        ChatService.stop(this)
        prefs.edit().remove("token")
            .putString("lastUsername", myUsername).remove("username")
            .putBoolean("demo", false).putString("activeScope", "guest").apply()
        statusMsg = ""; players = emptyList(); unreadByFriend = emptyMap()
        shownSteps = -1
        toast("Sudah logout. Sampai jumpa!")
        showLogin()
    }

    // ---------- Login / Daftar ----------
    private fun buildLogin(): View {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val bgWrap = FrameLayout(this)
        bgWrap.addView(BlobBackgroundView(this, champ = true), FrameLayout.LayoutParams(-1, -1))
        bgWrap.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(this@MainActivity, 22f), Ui.dp(this@MainActivity, 48f),
                Ui.dp(this@MainActivity, 22f), Ui.dp(this@MainActivity, 36f))
        }
        scroll.addView(page)
        page.addView(text("Health Champions", 32f, Ui.ink, true).apply {
            gravity = Gravity.CENTER
            // jalur tersembunyi wajar: tekan lama judul membuka Pengaturan
            // (URL server ada di sana, menu login bersih tanpa URL)
            setOnLongClickListener {
                screen = "pengaturan"; setContent(buildPengaturan(fromLogin = true), false); true
            }
        })
        page.addView(text("Lomba langkah harian bareng teman-temanmu", 14.5f, Ui.muted)
            .apply { gravity = Gravity.CENTER }, lp(top = 4f, bottom = 6f))
        val cv = CharacterView(this).apply {
            setCharacter(pickCharacter); bitmap = charBitmap(pickCharacter); champion = true
            isClickable = true; setOnClickListener { jump() }
        }
        characterView = cv
        page.addView(cv, LinearLayout.LayoutParams(-1,
            (resources.displayMetrics.heightPixels * 0.33f).toInt()))

        val cardBox = card()
        cardBox.addView(text(if (registerMode) "Buat akun baru" else "Selamat datang kembali",
            20f, Ui.ink, true), lp(bottom = 4f))
        cardBox.addView(text(if (registerMode)
            "Sekali daftar, sesi tersimpan di HP ini sampai kamu logout."
            else "Masuk sekali saja, sesudah itu aplikasi langsung membuka akunmu.",
            13.5f, Ui.muted), lp(bottom = 16f))
        val nameField = field("Nama tampilan, mis. Rizki")
        if (registerMode) cardBox.addView(nameField, lp(bottom = 12f))
        val userField = field("Nama pengguna",
            if (myUsername.isNotEmpty()) myUsername else prefStr("lastUsername"))
        cardBox.addView(userField, lp(bottom = 12f))
        val passField = field("Kata sandi (min. 6 karakter)", password = true)
        cardBox.addView(passField, lp(bottom = 12f))
        if (registerMode) {
            cardBox.addView(text("Pilih karaktermu", 13f, Ui.muted), lp(bottom = 8f))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (name in Logic.baseCharacters) {
                val cell = FrameLayout(this).apply {
                    background = if (name == pickCharacter)
                        Ui.glassTint(Color.argb(210, 237, 231, 255), Color.argb(225, 221, 214, 254), 16f, this@MainActivity, Ui.purple, 2.5f)
                        else Ui.glassTint(Color.argb(238,255,255,255), Color.argb(226,250,248,255), 16f, this@MainActivity, Ui.line, 1.4f)
                    isClickable = true; foreground = Ui.ripple(); pressFeedback(0.94f)
                    setOnClickListener { pickCharacter = name; showLogin() }
                }
                val iv = ImageView(this).apply {
                    setImageBitmap(charBitmap(name)); scaleType = ImageView.ScaleType.FIT_CENTER
                }
                cell.addView(iv, FrameLayout.LayoutParams(-1, -1).apply {
                    val m = Ui.dp(this@MainActivity, 5f); leftMargin = m; rightMargin = m; topMargin = m; bottomMargin = m
                })
                row.addView(cell, LinearLayout.LayoutParams(0, Ui.dp(this, 62f), 1f).apply {
                    if (name != Logic.baseCharacters.first()) leftMargin = Ui.dp(this@MainActivity, 8f)
                })
            }
            cardBox.addView(row, lp(bottom = 6f))
            cardBox.addView(text(Logic.characterNames[pickCharacter]!!, 14f, Ui.purple, true)
                .apply { gravity = Gravity.CENTER }, lp(bottom = 12f))
        }
        lateinit var submitBtn: Button
        submitBtn = primaryButton(if (registerMode) "Daftar dan masuk" else "Masuk") {
            val username = userField.text.toString().trim().lowercase()
            val pass = passField.text.toString()
            if (username.isEmpty() || pass.isEmpty()) { toast("Isi nama pengguna dan kata sandi dulu."); return@primaryButton }
            val payload = JSONObject().put("username", username).put("password", pass)
            if (registerMode) {
                payload.put("name", nameField.text.toString().trim().ifEmpty { username })
                payload.put("character", pickCharacter)
            }
            submitBtn.isEnabled = false
            submitBtn.text = if (registerMode) "Mendaftarkan…" else "Memproses masuk…"
            api(if (registerMode) "register" else "login", payload, needAuth = false) { ok, res ->
                submitBtn.isEnabled = true
                submitBtn.text = if (registerMode) "Daftar dan masuk" else "Masuk"
                if (!ok) { toast(res.optString("error", "Gagal masuk. Periksa URL server dan koneksi.")); return@api }
                val u = res.getJSONObject("user")
                // sesi dulu, baru kunci per akun menunjuk akun ini
                prefs.edit()
                    .putString("token", res.getString("token"))
                    .putString("username", u.getString("username"))
                    .putString("lastUsername", u.getString("username"))
                    .putBoolean("demo", false)
                    .apply()
                // migrasi data lama bila ini login pertama v1.13, siapkan
                // hari akun ini dari datanya sendiri, tambatkan ulang
                // baseline sensor agar langkah akun sebelumnya tidak ikut
                onAccountActivated()
                prefs.edit()
                    .putString(akey("name"), u.getString("name"))
                    .putString(akey("character"), u.getString("character"))
                    .apply()
                inviteCode = u.optString("invite_code")
                ReminderPoll.schedule(this); ChatService.start(this); Fcm.register(this)
                toast("Halo, ${u.getString("name")}! Sesi tersimpan di HP ini.")
                refreshPlayers(); show("beranda"); syncOnline(); fetchHealth()
            }
        }
        cardBox.addView(submitBtn, lp(bottom = 10f))
        cardBox.addView(ghostButton(if (registerMode) "Sudah punya akun? Masuk" else "Belum punya akun? Daftar") {
            registerMode = !registerMode; showLogin()
        }, lp(bottom = 14f))
        page.addView(cardBox, lp(bottom = 16f))
        page.addView(ghostButton("Coba Mode Demo tanpa akun") {
            prefs.edit().putBoolean("demo", true).apply()
            onAccountActivated() // demo ruang sendiri, baseline ditambatkan ulang
            refreshPlayers(); show("beranda")
            toast("Mode Demo: teman contoh, data bukan data asli.")
        })
        return bgWrap
    }

    // ---------- API ----------
    private fun api(action: String, payload: JSONObject, needAuth: Boolean = true,
                    cb: (Boolean, JSONObject) -> Unit) {
        // token/server ditangkap saat panggilan dibuat: ganti akun di
        // tengah antrean tidak mengirim data akun lama atas nama akun baru
        val authToken = token; val baseUrl = serverUrl
        io.execute {
            var result = JSONObject().put("error", "Tidak bisa menghubungi server.")
            var ok = false
            try {
                val url = URL("$baseUrl/index.php?action=$action")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.connectTimeout = 12000; conn.readTimeout = 12000
                conn.setRequestProperty("Content-Type", "application/json")
                if (needAuth && authToken.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $authToken")
                conn.doOutput = true
                OutputStreamWriter(conn.outputStream).use { it.write(payload.toString()) }
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                val bodyText = stream?.bufferedReader()?.readText() ?: ""
                result = JSONObject(bodyText)
                ok = result.optBoolean("ok", false)
            } catch (e: Exception) {
                result = JSONObject().put("error", "Tidak bisa menghubungi server (${e.message}).")
            }
            handler.post { cb(ok, result) }
        }
    }
    private fun apiGet(action: String, query: String, cb: (Boolean, JSONObject) -> Unit) {
        val authToken = token; val baseUrl = serverUrl
        io.execute {
            var result = JSONObject().put("error", "Tidak bisa menghubungi server.")
            var ok = false
            try {
                val conn = URL("$baseUrl/index.php?action=$action&$query").openConnection() as HttpURLConnection
                conn.connectTimeout = 12000; conn.readTimeout = 12000
                if (authToken.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $authToken")
                val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
                result = JSONObject(stream?.bufferedReader()?.readText() ?: "")
                ok = result.optBoolean("ok", false)
            } catch (e: Exception) {
                result = JSONObject().put("error", "Tidak bisa menghubungi server (${e.message}).")
            }
            handler.post { cb(ok, result) }
        }
    }
    private fun syncTimeLabel(): String {
        val at = prefs.getLong(akey("lastSyncOkAt"), 0L)
        if (at == 0L) return ""
        return java.text.SimpleDateFormat("HH.mm", Locale("in", "ID")).format(java.util.Date(at))
    }
    private fun syncStatusText(): String =
        if (prefs.getLong(akey("lastSyncOkAt"), 0L) > 0) "Tersinkron ${syncTimeLabel()} • otomatis"
        else "Sinkronisasi otomatis aktif"
    private fun syncOnline(manual: Boolean = false) {
        if (!loggedIn) return
        lastSyncAt = System.currentTimeMillis()
        if (manual) syncStatusView?.text = "Menyinkronkan…"
        val payload = JSONObject().put("day", today().toString()).put("steps", todaySteps())
        val syncScope = accountScope()
        api("submit_steps", payload) { okSteps, resSteps ->
            if (accountScope() != syncScope) return@api // sudah ganti akun
            // kegagalan jaringan diam-diam dicoba lagi pada sinkron berikutnya
            apiGet("leaderboard", "day=${today()}") { ok, res ->
                if (accountScope() != syncScope) return@apiGet
                if (!ok) {
                    statusMsg = "Belum tersambung ke server. Data terakhir ditampilkan."
                    syncStatusView?.text = "Belum tersambung, dicoba lagi otomatis"
                    if (screen == "beranda") show("beranda")
                    return@apiGet
                }
                statusMsg = ""
                val arr = res.getJSONArray("leaderboard")
                // server tidak pernah menurunkan angka lokal hari ini;
                // bila server lebih tinggi (mis. pasang ulang), lokal menyusul naik
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    if (o.optBoolean("is_me")) {
                        val merged = Logic.mergeServerSteps(
                            prefs.getInt(akey("stepsToday"), 0), o.optInt("steps", 0))
                        if (merged != prefs.getInt(akey("stepsToday"), 0)) {
                            prefs.edit().putInt(akey("stepsToday"), merged).apply()
                            saveHistoryToday()
                        }
                    }
                }
                prefs.edit().putString(akey("playersCache"), arr.toString()).apply()
                refreshPlayers()
                recordRankToday(myRank(), players.size)
                payRankPoints()
                awardFriendPoints(players.filter { !it.isMe }.map { it.id })
                val reminders = res.optJSONArray("reminders")
                if (reminders != null && reminders.length() > 0) {
                    ReminderPoll.showNewReminders(this, reminders)
                    val msgs = (0 until reminders.length()).joinToString("\n") {
                        reminders.getJSONObject(it).optString("message")
                    }
                    AlertDialog.Builder(this).setTitle("Pengingat dari teman")
                        .setMessage(msgs).setPositiveButton("Siap, bergerak!", null).show()
                }
                io.execute {
                    try {
                        ReminderPoll.checkNewMessages(this@MainActivity,
                            if (screen == "chat") chatFriend?.id ?: 0L else 0L)
                    } catch (_: Exception) {}
                }
                fetchConversations()
                prefs.edit().putLong(akey("lastSyncOkAt"), System.currentTimeMillis()).apply()
                syncStatusView?.text = syncStatusText()
                if (screen == "beranda" || screen == "peringkat" || screen == "teman") show(screen)
            }
            apiGet("history", "") { ok, res ->
                if (ok && accountScope() == syncScope) prefs.edit().putString(akey("championsCache"),
                    res.optJSONArray("champions")?.toString() ?: "[]").apply()
            }
            apiGet("friends", "") { ok, res ->
                if (ok && accountScope() == syncScope) {
                    inviteCode = res.optString("invite_code", inviteCode)
                    val fl = res.optJSONArray("friends")
                    if (fl != null) awardFriendPoints(
                        (0 until fl.length()).map { fl.getJSONObject(it).optLong("id") })
                    if (screen == "teman") show("teman")
                }
            }
        }
    }

    // ---------- kartu bagikan (gambar diam) ----------
    private fun shareCard() {
        val bmp = drawShareCard()
        try {
            val name = "health-champions-${today()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/HealthChampions")
            }
            val uri: Uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("penyimpanan gagal")
            contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_TEXT,
                    "Peringkat #${myRank()} hari ini dengan ${Logic.formatSteps(todaySteps())} langkah di Health Champions!")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Bagikan peringkatku"))
        } catch (e: Exception) {
            toast("Gagal membuat kartu bagikan: ${e.message}")
        }
    }
    private fun expressionBitmap(character: String, expr: String): Bitmap? = try {
        assets.open("expressions/$character/$expr.webp").use {
            BitmapFactory.decodeStream(it)
        }
    } catch (_: Exception) { charBitmap(character) }

    /**
     * Kartu bagikan peringkat v1.13: rapi, lucu, detail lengkap.
     * Karakter bergaya pose ekspresi baru sesuai peringkat (juara
     * merayakan, tertinggal semangat lari), tanpa mahkota, gambar
     * statis PNG. Semua teks di dalam jarak aman, tidak terpotong.
     */
    private fun drawShareCard(): Bitmap {
        val w = 1080; val h = 1784
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val champ = isChampion() || targetReached()
        val bg = Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
                if (champ) Ui.blueBg1 else Ui.pinkBg1, Color.WHITE, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bg)
        // dekorasi pastel halus: lingkaran lembut, tanpa vektor/emoji
        val blobP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(75, 255, 255, 255) }
        c.drawCircle(w * 0.96f, h * 0.07f, 300f, blobP)
        c.drawCircle(w * 0.02f, h * 0.34f, 230f, blobP)
        c.drawCircle(w * 0.90f, h * 0.62f, 260f, blobP)
        c.drawCircle(w * 0.06f, h * 0.88f, 240f, blobP)
        val dotColors = listOf(Color.argb(120, 249, 115, 22), Color.argb(120, 124, 58, 237),
            Color.argb(120, 20, 184, 166), Color.argb(120, 244, 114, 182))
        val rnd = kotlin.random.Random(13)
        repeat(46) { i ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColors[i % dotColors.size] }
            c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.52f,
                5f + rnd.nextFloat() * 8f, p)
        }
        fun paint(color: Int, size: Float, bold: Boolean = true,
                  align: Paint.Align = Paint.Align.CENTER) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; textSize = size; textAlign = align
            typeface = if (bold) Ui.fontBold else Ui.fontSemi
        }
        val center = Paint.Align.CENTER
        c.drawText("Health Champions", w / 2f, 92f, paint(Ui.ink, 56f))
        c.drawText(today().format(DateTimeFormatter.ofPattern(
            "EEEE, d MMMM yyyy", Locale("in", "ID"))), w / 2f, 142f,
            paint(Ui.muted, 34f, bold = false))

        // karakter bergaya: pose ekspresi baru, besar jadi fokus
        val expr = when {
            champ -> "merayakan"
            myRank() > 1 -> "lari"
            else -> "senyum"
        }
        expressionBitmap(myCharacter, expr)?.let { ch ->
            val size = 500f
            val scale = min(size / ch.width, size / ch.height)
            val cw = ch.width * scale; val chh = ch.height * scale
            val top = 168f
            val shP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(w / 2f, top + chh, cw * 0.36f,
                    Color.argb(85, 70, 45, 110), Color.argb(0, 70, 45, 110),
                    Shader.TileMode.CLAMP)
            }
            c.save(); c.scale(1f, 0.16f, w / 2f, top + chh)
            c.drawCircle(w / 2f, top + chh, cw * 0.36f, shP); c.restore()
            c.drawBitmap(ch, null,
                RectF(w / 2f - cw / 2, top, w / 2f + cw / 2, top + chh),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        // nama + pil peringkat
        c.drawText(myName, w / 2f, 742f, paint(Ui.ink, 52f))
        val rankLabel = "Peringkat #${myRank()} Hari Ini"
        val rankPaint = paint(Color.WHITE, 40f)
        val rankW = rankPaint.measureText(rankLabel) + 72f
        val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(w / 2f - rankW / 2, 0f, w / 2f + rankW / 2, 0f,
                Ui.purple, Ui.purpleDark, Shader.TileMode.CLAMP)
            setShadowLayer(18f, 0f, 6f, Color.argb(70, 124, 58, 237))
        }
        c.drawRoundRect(RectF(w / 2f - rankW / 2, 766f, w / 2f + rankW / 2, 842f),
            38f, 38f, pillPaint)
        c.drawText(rankLabel, w / 2f, 818f, rankPaint)

        c.drawText("${Logic.formatSteps(todaySteps())} langkah", w / 2f, 922f,
            paint(Ui.orange, 64f))
        c.drawText(Logic.estimateLabel(todaySteps()), w / 2f, 968f,
            paint(Ui.muted, 32f, bold = false))
        // progres target
        val barL = 110f; val barR = w - 110f; val barT = 992f; val barB = 1036f
        val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 196, 181, 253) }
        c.drawRoundRect(RectF(barL, barT, barR, barB), 22f, 22f, track)
        val frac = if (target > 0) (todaySteps().toFloat() / target).coerceIn(0f, 1f) else 0f
        if (frac > 0f) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(barL, 0f, barR, 0f,
                    Color.rgb(251, 146, 60), Ui.orange, Shader.TileMode.CLAMP)
            }
            c.drawRoundRect(RectF(barL, barT, barL + (barR - barL) * frac, barB),
                22f, 22f, fill)
        }
        c.drawText("Target ${Logic.formatSteps(target)} langkah" +
            if (targetReached()) "  •  tercapai" else
                "  •  kurang ${Logic.formatSteps((target - todaySteps()).coerceAtLeast(0))}",
            w / 2f, 1078f, paint(Ui.muted, 30f, bold = false))

        // detail 2x2: streak, air, tidur, lencana terbaru
        val latestBadge = Logic.badges.lastOrNull { it.id in earnedBadgeIds() }
        val details = listOf(
            Triple("icon_api", "Streak", "${streak()} hari"),
            Triple("icon_air", "Air minum", "$waterGlasses/$waterTarget gelas"),
            Triple("icon_tidur", "Tidur",
                if (sleepMinutesToday > 0) Logic.formatDuration(sleepMinutesToday) else "belum dicatat"),
            Triple("icon_lencana", "Lencana terbaru", latestBadge?.label ?: "belum ada"))
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(235, 255, 255, 255)
            setShadowLayer(20f, 0f, 6f, Color.argb(45, 70, 45, 110))
        }
        details.forEachIndexed { i, (icon, label, value) ->
            val col = i % 2; val row = i / 2
            val l = 80f + col * 480f; val t = 1112f + row * 118f
            c.drawRoundRect(RectF(l, t, l + 440f, t + 102f), 30f, 30f, cardPaint)
            iconBitmap(icon)?.let { ic ->
                c.drawBitmap(ic, null, RectF(l + 22f, t + 16f, l + 92f, t + 86f),
                    Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }
            c.drawText(label, l + 112f, t + 44f,
                paint(Ui.muted, 28f, bold = false, align = Paint.Align.LEFT))
            val vp = paint(Ui.ink, 34f, align = Paint.Align.LEFT)
            var v = value
            while (v.length > 3 && vp.measureText(v) > 310f) v = v.dropLast(2)
            if (v != value) v = v.trimEnd() + "…"
            c.drawText(v, l + 112f, t + 86f, vp)
        }

        // peringkat teman lengkap dengan karakter tiap orang
        val rows = ranked().take(5)
        val rankTop = 1356f
        c.drawRoundRect(RectF(80f, rankTop, w - 80f, rankTop + 44f + rows.size * 62f),
            34f, 34f, cardPaint)
        c.drawText("Peringkat kita dan teman", w / 2f, rankTop + 42f, paint(Ui.ink, 34f))
        rows.forEachIndexed { i, p ->
            val y = rankTop + 96f + i * 62f
            val medalP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = when (i) { 0 -> Color.rgb(245, 176, 65); 1 -> Color.rgb(168, 162, 190)
                    2 -> Color.rgb(205, 140, 90); else -> Color.rgb(196, 181, 253) }
            }
            c.drawCircle(142f, y - 12f, 24f, medalP)
            c.drawText((i + 1).toString(), 142f, y, paint(Color.WHITE, 30f))
            expressionBitmap(p.character, "senyum")?.let { av ->
                c.drawBitmap(av, null, RectF(182f, y - 42f, 238f, y + 14f),
                    Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            }
            val namePaint = paint(if (p.isMe) Ui.purpleDark else Ui.ink, 36f,
                align = Paint.Align.LEFT)
            var name = p.name + if (p.isMe) " (Kamu)" else ""
            while (name.length > 3 && namePaint.measureText(name) > 430f) name = name.dropLast(2)
            c.drawText(name, 254f, y, namePaint)
            c.drawText("${Logic.formatSteps(p.steps)} langkah", w - 128f, y,
                paint(Ui.ink, 36f, align = Paint.Align.RIGHT))
        }
        c.drawText("Ayo berlomba langkah setiap hari!", w / 2f, h - 44f,
            paint(Ui.muted, 32f, bold = false))
        return bmp
    }

}
