package id.healthchampions.app

import java.text.NumberFormat
import java.time.LocalDate
import java.util.Locale

data class Player(val id: Long, val name: String, val character: String, val steps: Int, val isMe: Boolean = false)

object Logic {
    /** 6 karakter awal, langsung terbuka. */
    val baseCharacters = listOf("dino", "mimi", "panda", "rubi", "pingu", "koko")
    /** 4 karakter baru v1.7, terkunci di Shop sampai ditukar poin. */
    val shopCharacters = listOf("momo", "kala", "nara", "raka")
    val characters = baseCharacters + shopCharacters
    val characterNames = mapOf(
        "dino" to "Dino", "mimi" to "Mimi", "panda" to "Panda",
        "rubi" to "Rubi", "pingu" to "Pingu", "koko" to "Koko",
        "momo" to "Momo", "kala" to "Kala", "nara" to "Nara", "raka" to "Raka"
    )
    val characterKinds = mapOf(
        "momo" to "Hamster", "kala" to "Koala", "nara" to "Kelinci", "raka" to "Rakun"
    )
    /** Harga tukar poin karakter Shop (ekonomi: teman +50, peringkat maks 100/hari). */
    val characterPrices = mapOf("momo" to 150, "kala" to 300, "nara" to 450, "raka" to 650)

    // ---------- poin (v1.7): dari Tambah Teman & peringkat harian ----------
    const val FRIEND_POINTS = 50
    /** Poin peringkat harian: juara 1 = 100, 2 = 60, 3 = 40, 4 ke bawah = 20. */
    fun rankPoints(rank: Int): Int = when {
        rank <= 0 -> 0
        rank == 1 -> 100
        rank == 2 -> 60
        rank == 3 -> 40
        else -> 20
    }

    /**
     * Teman yang baru memberi poin: ID yang belum pernah tercatat.
     * Set permanen anti-farming; tambah-hapus-tambah teman sama tidak
     * memberi poin lagi.
     */
    fun newPointFriends(friendIds: Collection<Long>, alreadyPaid: Set<Long>): List<Long> =
        friendIds.distinct().filter { it > 0 && it !in alreadyPaid }

    /**
     * Poin peringkat yang harus dibayar sekarang: catatan peringkat tanggal
     * lampau (< hari ini) yang belum dibayar, sekali per tanggal. Hari ini
     * tidak pernah dibayar (peringkat masih bisa berubah), tanggal tanpa
     * catatan tidak mengarang poin.
     */
    fun payableRankPoints(
        rankByDay: Map<String, Int>, paidDays: Set<String>, today: LocalDate
    ): List<Pair<String, Int>> =
        rankByDay.entries
            .filter { (day, rank) ->
                rank > 0 && day !in paidDays &&
                    (try { LocalDate.parse(day).isBefore(today) } catch (_: Exception) { false })
            }
            .sortedBy { it.key }
            .map { it.key to rankPoints(it.value) }

    /** Hasil tukar karakter: (saldoBaru, berhasil). Saldo kurang = tidak berubah. */
    fun exchange(balance: Int, price: Int): Pair<Int, Boolean> =
        if (balance >= price) (balance - price) to true else balance to false

    // ---------- QR teman (v1.7) ----------
    const val QR_PREFIX = "healthchampions:friend:"
    fun friendQrPayload(inviteCode: String): String = QR_PREFIX + inviteCode.trim().uppercase()

    sealed class QrResult {
        data class Valid(val code: String) : QrResult()
        data class Invalid(val reason: String) : QrResult()
    }

    /** Validasi hasil pindai: awalan khusus, kode tidak kosong, bukan QR sendiri. */
    fun parseFriendQr(raw: String?, myCode: String): QrResult {
        val text = raw?.trim().orEmpty()
        if (!text.lowercase().startsWith(QR_PREFIX))
            return QrResult.Invalid("QR ini bukan QR teman Health Champions.")
        val code = text.substring(QR_PREFIX.length).trim().uppercase()
        if (code.isEmpty() || !code.all { it.isLetterOrDigit() } || code.length > 12)
            return QrResult.Invalid("Kode di QR ini tidak valid.")
        if (myCode.isNotEmpty() && code == myCode.trim().uppercase())
            return QrResult.Invalid("Itu QR kamu sendiri. Pindai QR temanmu ya.")
        return QrResult.Valid(code)
    }

    // ---------- notifikasi update (v1.7) ----------
    data class UpdateInfo(val versionCode: Int, val versionName: String,
                          val apkUrl: String, val notes: String)

    /** Baca version.json server; JSON rusak/kurang field = null (diam saja). */
    fun parseVersionJson(json: String?): UpdateInfo? {
        if (json.isNullOrBlank()) return null
        val code = Regex(""""versionCode"\s*:\s*(\d+)""").find(json)
            ?.groupValues?.get(1)?.toIntOrNull() ?: return null
        fun str(key: String): String? =
            Regex(""""$key"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(json)
                ?.groupValues?.get(1)
                ?.replace("\\/", "/")?.replace("\\\"", "\"")?.replace("\\\\", "\\")
        val name = str("versionName")?.takeIf { it.isNotBlank() } ?: return null
        val url = str("apkUrl")?.takeIf { it.startsWith("https://") } ?: return null
        return UpdateInfo(code, name, url, str("notes").orEmpty())
    }

    /** Update hanya bila versionCode server lebih baru dari terpasang. */
    fun updateAvailable(info: UpdateInfo?, installedVersionCode: Int): Boolean =
        info != null && info.versionCode > installedVersionCode

    // ---------- dedupe pengingat teman (v1.7) ----------
    /** ID pengingat yang belum pernah ditampilkan sebagai notifikasi. */
    fun newReminderIds(ids: Collection<Long>, shown: Set<Long>): List<Long> =
        ids.distinct().filter { it > 0 && it !in shown }

    // ---------- chat teman (v1.8) + ekspresi stiker (v1.13) ----------
    /** 12 ekspresi menggemaskan per karakter (Mas: ekspresi lama kurang lucu). */
    val stickerExpressions = listOf(
        "senyum", "tertawa", "cinta", "kaget", "sedih", "marah",
        "ngantuk", "kedip", "jempol", "merayakan", "malu", "lari")
    val stickerExpressionLabels = mapOf(
        "senyum" to "Senyum", "tertawa" to "Tertawa", "cinta" to "Jatuh cinta",
        "kaget" to "Kaget", "sedih" to "Sedih", "marah" to "Marah lucu",
        "ngantuk" to "Ngantuk", "kedip" to "Mengedip", "jempol" to "Jempol",
        "merayakan" to "Merayakan", "malu" to "Malu", "lari" to "Semangat lari")
    /** Stiker lama (v1.8-v1.12) tetap terbaca, dipetakan ke ekspresi baru. */
    val legacyStickerExpressions = mapOf(
        "idle" to "senyum", "jalan" to "lari",
        "juara" to "merayakan", "khawatir" to "sedih")
    val stickerIds: List<String> = characters.flatMap { c -> stickerExpressions.map { e -> "${c}_$e" } }
    fun isValidSticker(id: String): Boolean {
        val p = id.split("_")
        return p.size == 2 && p[0] in characters &&
            (p[1] in stickerExpressions || p[1] in legacyStickerExpressions)
    }
    /** Ekspresi berkas yang dimuat untuk sebuah ID stiker (lama -> baru). */
    fun stickerAssetExpression(expr: String): String =
        legacyStickerExpressions[expr] ?: expr
    /** Cuplikan pesan untuk notifikasi/daftar percakapan. */
    fun chatSnippet(kind: String, body: String): String = when (kind) {
        "photo" -> "Mengirim foto"
        "sticker" -> "Mengirim stiker"
        else -> body.trim().take(80)
    }

    // ---------- data lokal per akun (v1.13) ----------
    /**
     * Ruang nama data lokal: akun online memakai username-nya, Mode Demo
     * ruang sendiri, belum masuk "guest". Langkah/poin/karakter Shop satu
     * akun tidak terbawa ke akun lain di HP yang sama.
     */
    fun accountScope(username: String, demo: Boolean): String = when {
        username.isNotBlank() -> "u_" + username.trim().lowercase().map { c ->
            when {
                c.isLetterOrDigit() || c == '.' || c == '-' -> c.toString()
                c == '_' -> "__"
                else -> "_x" + c.code.toString(16)
            }
        }.joinToString("")
        demo -> "demo"
        else -> "guest"
    }

    /** Kunci SharedPreferences milik satu akun, mis. acct:u_near:stepsToday. */
    fun scopedKey(scope: String, key: String): String = "acct:$scope:$key"

    /** Kunci per akun dari username sesi (dipakai layanan latar/FCM). */
    fun scopedKeyForUsername(username: String, key: String): String =
        scopedKey(accountScope(username, false), key)

    /** Langkah sensor hanya diatribusikan ke akun yang sedang login / demo. */
    fun shouldAttributeSteps(loggedIn: Boolean, demo: Boolean): Boolean = loggedIn || demo

    /**
     * Baseline sesudah ganti akun: belum terpasang, dipasang pada pembacaan
     * counter pertama akun baru (counter - langkah tersimpan akun itu).
     * Selisih counter dari masa akun sebelumnya / saat logout tidak ikut
     * terhitung, langkah tersimpan akun baru tetap utuh.
     */
    fun baselineAfterAccountSwitch(): Long = Long.MIN_VALUE

    // ---------- jarak + kalori perkiraan dari langkah (v1.13) ----------
    /** Panjang langkah rata-rata orang dewasa ~0,75 m. */
    const val STRIDE_METERS = 0.75
    /** Kalori jalan kaki ~0,04 kkal per langkah (berat ~65-70 kg). */
    const val KCAL_PER_STEP = 0.04
    fun distanceKm(steps: Int): Double = steps.coerceAtLeast(0) * STRIDE_METERS / 1000.0
    fun caloriesKcal(steps: Int): Int =
        Math.round(steps.coerceAtLeast(0) * KCAL_PER_STEP).toInt()
    /** "1,15 km" (koma desimal Indonesia); di bawah 100 m tampil meter. */
    fun formatDistance(steps: Int): String {
        val km = distanceKm(steps)
        return if (km < 0.1) "${Math.round(km * 1000)} m"
        else String.format(Locale("in", "ID"), "%.2f km", km)
    }
    fun formatCalories(steps: Int): String = "${formatSteps(caloriesKcal(steps))} kkal"
    /** Label gabungan untuk pil status Beranda, jelas-jelas perkiraan. */
    fun estimateLabel(steps: Int): String =
        "≈ ${formatDistance(steps)}  •  ≈ ${formatCalories(steps)} terbakar (perkiraan)"

    // ---------- air minum, tidur, tantangan mingguan, lencana (v1.13) ----------
    const val WEEKLY_GOAL = 35000
    const val WEEKLY_GOAL2 = 70000
    /** Senin minggu berisi tanggal ini. */
    fun weekStart(day: LocalDate): LocalDate = day.minusDays((day.dayOfWeek.value - 1).toLong())
    /** Hadiah poin tantangan mingguan: 35rb = 100, 70rb = 200. */
    fun weeklyReward(totalSteps: Int): Int = when {
        totalSteps >= WEEKLY_GOAL2 -> 200
        totalSteps >= WEEKLY_GOAL -> 100
        else -> 0
    }
    /** Durasi tidur dari jam tidur ke jam bangun (lewat tengah malam dihitung). */
    fun sleepMinutes(bedHour: Int, bedMin: Int, wakeHour: Int, wakeMin: Int): Int {
        val bed = bedHour * 60 + bedMin; val wake = wakeHour * 60 + wakeMin
        return if (wake > bed) wake - bed else wake + 1440 - bed
    }
    /** "7 j 30 m" / "45 m". */
    fun formatDuration(minutes: Int): String {
        val m = minutes.coerceAtLeast(0)
        return if (m >= 60) "${m / 60} j ${m % 60} m" else "$m m"
    }
    /** Parse "22.30"/"22:30" jadi pasangan jam-menit, null bila tidak valid. */
    fun parseClock(text: String): Pair<Int, Int>? {
        val p = text.trim().replace('.', ':').split(":")
        if (p.size != 2) return null
        val h = p[0].toIntOrNull() ?: return null
        val m = p[1].toIntOrNull() ?: return null
        return if (h in 0..23 && m in 0..59) h to m else null
    }

    data class Badge(val id: String, val label: String, val desc: String, val icon: String)
    val badges = listOf(
        Badge("langkah_1000", "Langkah Pertama", "1.000 langkah dalam sehari", "icon_langkah"),
        Badge("langkah_5000", "Mulai Panas", "5.000 langkah dalam sehari", "icon_api"),
        Badge("langkah_10000", "Penakluk Target", "10.000 langkah dalam sehari", "icon_target"),
        Badge("juara_harian", "Juara Harian", "Peringkat 1 hari ini", "icon_piala"),
        Badge("streak_3", "Konsisten 3 Hari", "Streak target 3 hari", "icon_api"),
        Badge("streak_7", "Seminggu Penuh", "Streak target 7 hari", "icon_lencana"),
        Badge("air_target", "Cukup Minum", "Target air minum tercapai", "icon_air"),
        Badge("air_3hari", "Rajin Minum", "Target air 3 hari", "icon_air"),
        Badge("tidur_cukup", "Tidur Cukup", "Durasi tidur mencapai target", "icon_tidur"),
        Badge("tidur_teratur", "Tidur Teratur", "Target tidur 3 hari", "icon_tidur"),
        Badge("teman_1", "Punya Teman Lomba", "Tambah 1 teman", "icon_teman"),
        Badge("teman_5", "Rame-rame Sehat", "Tambah 5 teman", "icon_teman"),
        Badge("mingguan", "Tantangan Mingguan", "35.000 langkah seminggu", "icon_lencana"),
        Badge("poin_500", "Kolektor Poin", "Saldo poin 500", "icon_lencana")
    )
    data class BadgeStats(
        val maxDailySteps: Int, val todaySteps: Int, val isChampion: Boolean,
        val streak: Int, val waterTargetDays: Int, val waterToday: Int, val waterTarget: Int,
        val sleepTargetDays: Int, val sleepTodayMin: Int, val sleepTargetMin: Int,
        val friendCount: Int, val weeklyTotal: Int, val points: Int)
    /** Lencana yang syaratnya terpenuhi dari statistik saat ini. */
    fun earnedBadges(st: BadgeStats): Set<String> {
        val out = mutableSetOf<String>()
        val best = maxOf(st.maxDailySteps, st.todaySteps)
        if (best >= 1000) out += "langkah_1000"
        if (best >= 5000) out += "langkah_5000"
        if (best >= 10000) out += "langkah_10000"
        if (st.isChampion) out += "juara_harian"
        if (st.streak >= 3) out += "streak_3"
        if (st.streak >= 7) out += "streak_7"
        if (st.waterTarget > 0 && st.waterToday >= st.waterTarget) out += "air_target"
        if (st.waterTargetDays >= 3) out += "air_3hari"
        if (st.sleepTargetMin > 0 && st.sleepTodayMin >= st.sleepTargetMin) out += "tidur_cukup"
        if (st.sleepTargetDays >= 3) out += "tidur_teratur"
        if (st.friendCount >= 1) out += "teman_1"
        if (st.friendCount >= 5) out += "teman_5"
        if (st.weeklyTotal >= WEEKLY_GOAL) out += "mingguan"
        if (st.points >= 500) out += "poin_500"
        return out
    }

    fun formatSteps(n: Int): String =
        NumberFormat.getNumberInstance(Locale("in", "ID")).format(n)

    /** Peringkat: langkah terbanyak di atas; seri diurutkan nama agar stabil. */
    fun ranked(players: List<Player>): List<Player> =
        players.sortedWith(compareByDescending<Player> { it.steps }.thenBy { it.name.lowercase() })

    fun myRank(players: List<Player>): Int =
        ranked(players).indexOfFirst { it.isMe } + 1

    /** Streak: hari berurutan mencapai target, dihitung mundur dari hari ini/kemarin. */
    fun streak(history: Map<String, Int>, today: LocalDate, target: Int): Int {
        var day = today
        // hari ini belum mencapai target tidak memutus streak kemarin
        if ((history[day.toString()] ?: 0) < target) day = day.minusDays(1)
        var count = 0
        while ((history[day.toString()] ?: 0) >= target) {
            count++
            day = day.minusDays(1)
        }
        return count
    }

    /**
     * Langkah hari ini dari sensor step counter.
     * baseline = nilai counter pada awal hari. Jika counter lebih kecil dari
     * baseline (HP baru reboot), baseline digeser agar langkah tersimpan utuh.
     * Mengembalikan pasangan (langkahHariIni, baselineBaru).
     */
    fun stepsFromCounter(counter: Long, baseline: Long, storedToday: Int): Pair<Int, Long> {
        if (baseline == Long.MIN_VALUE) return storedToday to (counter - storedToday)
        if (counter < baseline) return storedToday to (counter - storedToday)
        val derived = (counter - baseline).toInt().coerceAtLeast(0)
        // Detector menaikkan angka per langkah lebih dulu; counter sering
        // melaporkan berkelompok/terlambat. Ambil yang terbesar agar angka
        // tidak pernah turun dan langkah yang sama tidak terhitung dua kali
        // saat counter menyusul.
        return maxOf(storedToday, derived) to baseline
    }

    /** Satu event step detector = satu langkah, naik langsung saat aplikasi terbuka. */
    fun stepsAfterDetector(storedToday: Int): Int = storedToday + 1

    /** Server tidak pernah menurunkan angka lokal hari ini. */
    fun mergeServerSteps(localToday: Int, serverToday: Int): Int =
        maxOf(localToday, serverToday)

    /**
     * Baseline awal hari baru: nilai counter terakhir kemarin, agar langkah
     * saat aplikasi tertutup tetap terhitung dari selisih counter. Bila
     * pembacaan terakhir bukan kemarin (aplikasi lama tidak dibuka / belum
     * pernah), baseline belum terpasang dan dipasang pada pembacaan pertama.
     */
    fun baselineForNewDay(lastCounter: Long, lastCounterDay: LocalDate?, today: LocalDate): Long =
        if (lastCounter >= 0 && lastCounterDay == today.minusDays(1)) lastCounter
        else Long.MIN_VALUE

    /** Teman demo: langkah bergerak wajar mengikuti jam, beda tiap hari/orang. */
    fun demoSteps(seed: Int, dayOfYear: Int, minuteOfDay: Int, dailyGoal: Int): Int {
        val rnd = kotlin.random.Random(seed * 100003L + dayOfYear)
        val pace = 0.55 + rnd.nextDouble() * 0.75           // kecepatan relatif
        val startMin = 300 + rnd.nextInt(180)               // mulai bergerak 05.00-08.00
        val active = (minuteOfDay - startMin).coerceAtLeast(0)
        val steps = (active * 14 * pace).toInt()            // rata-rata ~14 langkah/menit aktif
        return steps.coerceAtMost((dailyGoal * 1.6).toInt())
    }
}
