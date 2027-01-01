package id.healthchampions.app
import java.time.LocalDate
fun check(name: String, cond: Boolean) { println((if (cond) "PASS " else "FAIL ") + name); if (!cond) kotlin.system.exitProcess(1) }
fun main() {
    val players = listOf(Player(1,"Sari","mimi",11250), Player(0,"Rizki","dino",8432,true), Player(2,"Budi","koko",7980))
    check("peringkat saya 2", Logic.myRank(players) == 2)
    check("format langkah", Logic.formatSteps(11250) == "11.250")
    val today = LocalDate.of(2027,1,1)
    val hist = mapOf("2027-01-01" to 5000, "2026-12-31" to 12000, "2026-12-30" to 11000, "2026-12-29" to 3000)
    check("streak tidak putus hari ini", Logic.streak(hist, today, 10000) == 2)
    check("streak target tercapai", Logic.streak(hist + ("2027-01-01" to 10000), today, 10000) == 3)
    val (s1,b1) = Logic.stepsFromCounter(50000, Long.MIN_VALUE, 0); check("baseline awal", s1==0 && b1==50000L)
    val (s2,_) = Logic.stepsFromCounter(58432, 50000, 0); check("langkah dari counter", s2==8432)
    val (s3,b3) = Logic.stepsFromCounter(120, 50000, 8432); check("tahan reboot", s3==8432 && b3==120L-8432)
    val (s4,_) = Logic.stepsFromCounter(900, b3, 8432); check("lanjut setelah reboot", s4==9212)
    // v1.6: detector naik per langkah, counter menyusul tanpa hitung ganda/turun
    var stored = 0
    repeat(5) { stored = Logic.stepsAfterDetector(stored) }
    check("detector 5 langkah", stored == 5)
    val (s5,_) = Logic.stepsFromCounter(50003, 50000, stored)
    check("counter terlambat tidak menurunkan", s5 == 5)
    val (s6,_) = Logic.stepsFromCounter(50005, 50000, stored)
    check("counter menyusul tidak dobel", s6 == 5)
    val (s7,_) = Logic.stepsFromCounter(50009, 50000, stored)
    check("counter di depan menaikkan", s7 == 9)
    check("server 0 tidak menurunkan lokal", Logic.mergeServerSteps(120, 0) == 120)
    check("server lebih tinggi menaikkan lokal", Logic.mergeServerSteps(120, 300) == 300)
    check("baseline dari counter kemarin",
        Logic.baselineForNewDay(58000, today.minusDays(1), today) == 58000L)
    check("baseline basi tidak dipakai",
        Logic.baselineForNewDay(58000, today.minusDays(3), today) == Long.MIN_VALUE)
    check("baseline belum pernah ada",
        Logic.baselineForNewDay(-1, null, today) == Long.MIN_VALUE)
    // langkah saat aplikasi tertutup: baseline kemarin, counter pagi ini lebih besar
    val (s8,_) = Logic.stepsFromCounter(58600, 58000, 0)
    check("langkah aplikasi tertutup terhitung", s8 == 600)
    val d1 = Logic.demoSteps(11, 1, 720, 10000); val d2 = Logic.demoSteps(11, 1, 1080, 10000)
    check("demo bergerak wajar", d2 >= d1 && d1 in 0..16000)
    check("10 karakter, 6 awal + 4 shop", Logic.characters.size == 10 &&
        Logic.baseCharacters.size == 6 && Logic.shopCharacters == listOf("momo","kala","nara","raka"))
    check("harga karakter shop", Logic.characterPrices == mapOf("momo" to 150, "kala" to 300, "nara" to 450, "raka" to 650))
    // v1.7 poin Tambah Teman anti-farming
    check("teman baru memberi poin", Logic.newPointFriends(listOf(2L,3L), setOf(2L)) == listOf(3L))
    check("tambah ulang teman sama tidak dobel", Logic.newPointFriends(listOf(2L,2L), setOf(2L)).isEmpty())
    check("teman undangan bergabung memberi poin", Logic.newPointFriends(listOf(9L), emptySet()) == listOf(9L))
    // v1.7 poin peringkat harian
    check("skala peringkat", Logic.rankPoints(1)==100 && Logic.rankPoints(2)==60 &&
        Logic.rankPoints(3)==40 && Logic.rankPoints(4)==20 && Logic.rankPoints(9)==20)
    val rankMap = mapOf("2026-12-31" to 1, "2027-01-01" to 2)
    check("peringkat kemarin dibayar sekali, hari ini tidak",
        Logic.payableRankPoints(rankMap, emptySet(), today) == listOf("2026-12-31" to 100))
    check("hari sama tidak dobel bayar",
        Logic.payableRankPoints(rankMap, setOf("2026-12-31"), today).isEmpty())
    check("tanpa catatan tidak mengarang",
        Logic.payableRankPoints(emptyMap(), emptySet(), today).isEmpty())
    // tukar karakter
    check("tukar cukup saldo", Logic.exchange(200, 150) == (50 to true))
    check("tukar saldo kurang tidak berubah", Logic.exchange(100, 150) == (100 to false))
    // QR teman
    check("QR valid", (Logic.parseFriendQr("healthchampions:friend:AB3K9P", "XYZ123")
        as? Logic.QrResult.Valid)?.code == "AB3K9P")
    check("QR awalan salah ditolak", Logic.parseFriendQr("https://contoh.com", "XYZ123") is Logic.QrResult.Invalid)
    check("QR kode kosong ditolak", Logic.parseFriendQr("healthchampions:friend:", "XYZ123") is Logic.QrResult.Invalid)
    check("QR sendiri ditolak", Logic.parseFriendQr("healthchampions:friend:XYZ123", "XYZ123") is Logic.QrResult.Invalid)
    // QR encode-decode bolak-balik (ZXing)
    val payload = Logic.friendQrPayload("AB3K9P")
    val matrix = com.google.zxing.qrcode.QRCodeWriter()
        .encode(payload, com.google.zxing.BarcodeFormat.QR_CODE, 320, 320)
    val px = ByteArray(320*320) { i -> if (matrix[i % 320, i / 320]) 0 else -1 }
    val src = com.google.zxing.PlanarYUVLuminanceSource(px, 320, 320, 0, 0, 320, 320, false)
    val decoded = com.google.zxing.MultiFormatReader()
        .decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(src))).text
    check("QR encode-decode bolak-balik", decoded == payload)
    // notifikasi update
    val info = Logic.parseVersionJson(
        "{\"versionCode\":9,\"versionName\":\"1.8\",\"apkUrl\":\"https://rizkiashari.tech/health-champions/HealthChampions-v1.8.apk\",\"notes\":\"Baru\"}")
    check("versi lebih baru terdeteksi", info != null && Logic.updateAvailable(info, 8))
    check("versi sama tidak update", !Logic.updateAvailable(info?.copy(versionCode = 8), 8))
    check("versi lebih lama tidak update", !Logic.updateAvailable(info?.copy(versionCode = 7), 8))
    check("JSON rusak diam", Logic.parseVersionJson("{rusak") == null && Logic.parseVersionJson(null) == null)
    // dedupe pengingat
    check("pengingat baru saja yang tampil",
        Logic.newReminderIds(listOf(1L,2L,2L,3L), setOf(1L)) == listOf(2L,3L))
    check("pengingat lama tidak dobel", Logic.newReminderIds(listOf(1L), setOf(1L)).isEmpty())
    // chat teman v1.8 + ekspresi stiker v1.13 (12 per karakter)
    check("120 stiker ekspresi", Logic.stickerIds.size == 120 &&
        Logic.stickerExpressions.size == 12)
    check("stiker valid", Logic.isValidSticker("momo_merayakan") &&
        Logic.isValidSticker("dino_cinta") && Logic.isValidSticker("raka_lari"))
    check("stiker lama tetap valid", Logic.isValidSticker("momo_juara") &&
        Logic.isValidSticker("dino_idle"))
    check("stiker lama dipetakan ke ekspresi baru",
        Logic.stickerAssetExpression("idle") == "senyum" &&
        Logic.stickerAssetExpression("juara") == "merayakan" &&
        Logic.stickerAssetExpression("khawatir") == "sedih" &&
        Logic.stickerAssetExpression("cinta") == "cinta")
    check("stiker asing ditolak", !Logic.isValidSticker("xxx_merayakan") &&
        !Logic.isValidSticker("dino_xxx") && !Logic.isValidSticker("dino"))
    check("cuplikan foto", Logic.chatSnippet("photo", "") == "Mengirim foto")
    check("cuplikan stiker", Logic.chatSnippet("sticker", "") == "Mengirim stiker")
    check("cuplikan teks dipotong", Logic.chatSnippet("text", "x".repeat(100)).length == 80)
    // v1.13 data lokal per akun: langkah/poin/karakter tidak terbawa ganti akun
    val scopeA = Logic.accountScope("nearusan", false)
    val scopeB = Logic.accountScope("ashari", false)
    check("ruang akun berbeda", scopeA != scopeB &&
        Logic.accountScope("", true) == "demo" &&
        Logic.accountScope("", false) == "guest")
    check("kunci per akun berbeda",
        Logic.scopedKey(scopeA, "stepsToday") != Logic.scopedKey(scopeB, "stepsToday"))
    val store = mutableMapOf<String, Int>()
    fun put(scope: String, key: String, v: Int) { store[Logic.scopedKey(scope, key)] = v }
    fun get(scope: String, key: String) = store[Logic.scopedKey(scope, key)] ?: 0
    put(scopeA, "stepsToday", 1533); put(scopeA, "pointsBalance", 650)
    put(scopeA, "target", 8000)
    check("akun B mulai dari datanya sendiri",
        get(scopeB, "stepsToday") == 0 && get(scopeB, "pointsBalance") == 0)
    put(scopeB, "stepsToday", 200); put(scopeB, "pointsBalance", 50)
    check("kembali ke akun A tetap 1.533",
        get(scopeA, "stepsToday") == 1533 && get(scopeA, "pointsBalance") == 650 &&
        get(scopeA, "target") == 8000 && get(scopeB, "stepsToday") == 200)
    val owned = mutableMapOf<String, String>()
    owned[Logic.scopedKey(scopeA, "ownedCharacters")] = "momo,kala"
    check("karakter Shop per akun",
        (owned[Logic.scopedKey(scopeB, "ownedCharacters")] ?: "").isEmpty() &&
        owned[Logic.scopedKey(scopeA, "ownedCharacters")] == "momo,kala")
    // baseline ditambatkan ulang saat ganti akun: counter perangkat 50.000,
    // akun B tersimpan 0 -> langkah B mulai 0, naik hanya dari delta baru
    val (bSteps0, bBase) = Logic.stepsFromCounter(50000, Logic.baselineAfterAccountSwitch(), 0)
    check("ganti akun langkah tidak terbawa", bSteps0 == 0 && bBase == 50000L)
    val (bSteps1, _) = Logic.stepsFromCounter(50100, bBase, bSteps0)
    check("akun B naik dari delta sendiri", bSteps1 == 100)
    // kembali ke A (tersimpan 1.533) pada counter 50.100: utuh, lalu naik delta
    val (aSteps0, aBase) = Logic.stepsFromCounter(50100, Logic.baselineAfterAccountSwitch(), 1533)
    check("kembali akun A langkah utuh", aSteps0 == 1533 && aBase == 50100L - 1533)
    val (aSteps1, _) = Logic.stepsFromCounter(50150, aBase, aSteps0)
    check("akun A lanjut dari 1.533", aSteps1 == 1583)
    check("belum login langkah tidak diatribusikan",
        !Logic.shouldAttributeSteps(false, false) &&
        Logic.shouldAttributeSteps(true, false) &&
        Logic.shouldAttributeSteps(false, true))
    // v1.13 jarak + kalori perkiraan
    check("jarak 1.533 langkah", Logic.formatDistance(1533) == "1,15 km")
    check("jarak 10.000 langkah", Logic.formatDistance(10000) == "7,50 km")
    check("jarak kecil tampil meter", Logic.formatDistance(80) == "60 m")
    check("kalori 1.533 langkah", Logic.caloriesKcal(1533) == 61 &&
        Logic.formatCalories(1533) == "61 kkal")
    check("kalori 10.000 langkah", Logic.caloriesKcal(10000) == 400)
    check("label perkiraan jelas", Logic.estimateLabel(1533).contains("perkiraan") &&
        Logic.estimateLabel(0).contains("0 m"))
    // v1.13 air/tidur/tantangan/lencana
    check("senin minggu ini", Logic.weekStart(LocalDate.of(2027,1,1)) == LocalDate.of(2026,12,28))
    check("hadiah mingguan", Logic.weeklyReward(34999)==0 &&
        Logic.weeklyReward(35000)==100 && Logic.weeklyReward(70000)==200)
    check("durasi tidur lewat tengah malam", Logic.sleepMinutes(22,30,6,0)==450)
    check("format durasi", Logic.formatDuration(450)=="7 j 30 m" && Logic.formatDuration(45)=="45 m")
    check("parse jam", Logic.parseClock("22.30")==22 to 30 && Logic.parseClock("25:00")==null)
    val bs = Logic.BadgeStats(12000, 1533, true, 7, 3, 8, 8, 3, 480, 480, 5, 36000, 650)
    check("semua lencana terbuka", Logic.earnedBadges(bs).size == Logic.badges.size)
    val bs0 = Logic.BadgeStats(0, 0, false, 0, 0, 0, 8, 0, 0, 480, 0, 0, 0)
    check("belum ada lencana", Logic.earnedBadges(bs0).isEmpty())
    println("ALL_LOGIC_TESTS_PASS")
}
