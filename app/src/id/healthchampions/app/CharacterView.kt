package id.healthchampions.app

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

/**
 * Karakter berbulu yang DIAM secara bawaan (permintaan Mas v1.5: animasi
 * jangan terus bergerak, bikin pusing). Keadaan diam = satu pose utuh yang
 * tenang sesuai keadaan: juara, tertinggal khawatir, seri/netral
 * idle. Tanpa loop napas/goyang/jalan, tanpa gambar ulang berkala (hemat
 * baterai). Langkah sensor yang masuk tidak menggerakkan karakter.
 *
 * Hanya saat diketuk karakter bergerak (v1.7.1, Mas: efek crossfade +
 * partikel bikin pusing): SATU pose utuh yang sama dengan transformasi
 * halus saja — lompatan kecil lembut ~10dp, miring sangat sedikit, skala
 * napas kecil, ~1,05 detik, easing lembut — tanpa crossfade antar pose
 * (tidak ada badan/bayangan ganda), tanpa hati/konfeti/keringat melayang,
 * tanpa squash. Lalu diam lagi. Ketuk saat berjalan diabaikan.
 * Frame dari assets/frames/<karakter>/ di kanvas berpadding konsisten,
 * karakter tidak pernah terpotong tepi. Tanpa interpolasi gerak/morph.
 */
class CharacterView(ctx: Context) : View(ctx) {
    /** Gambar diam cadangan bila frame tidak termuat. */
    var bitmap: Bitmap? = null
        set(v) { field = v; invalidate() }
    var champion = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var worried = false
        set(v) { if (field != v) { field = v; invalidate() } }

    private val framePaths = HashMap<String, List<String>>()
    // cache bitmap terbatas: hanya frame sekitar yang sedang diputar
    private val cache = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>): Boolean {
            if (size > 28) { if (!eldest.value.isRecycled) eldest.value.recycle(); return true }
            return false
        }
    }
    private var characterName = ""
    private var tapStart = 0L

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    /** Daftarkan frame kunci karakter terpilih; bitmap dimuat malas per frame. */
    fun setCharacter(name: String) {
        if (name == characterName && framePaths.isNotEmpty()) return
        characterName = name
        cache.values.forEach { if (!it.isRecycled) it.recycle() }
        cache.clear(); framePaths.clear()
        val all = try { context.assets.list("frames/$name")?.toList() ?: emptyList() }
                  catch (t: Throwable) { CrashLog.note(context, "CharacterView.list", t); emptyList() }
        for (state in listOf("idle", "jalan", "juara", "khawatir")) {
            val list = all.filter { it.startsWith(state + "_") }.sorted()
                .map { "frames/$name/$it" }
            if (list.isNotEmpty()) framePaths[state] = list
        }
        tapStart = 0L
        invalidate()
    }

    private fun decode(path: String): Bitmap? {
        cache[path]?.let { if (!it.isRecycled) return it }
        val bmp = try {
            context.assets.open(path).use { BitmapFactory.decodeStream(it) }
        } catch (t: Throwable) { CrashLog.note(context, "CharacterView.decode", t); null }
        if (bmp != null) cache[path] = bmp
        return bmp
    }

    private fun frame(state: String, index: Int): Bitmap? {
        val list = framePaths[state] ?: framePaths["idle"] ?: return null
        return decode(list[min(index, list.size - 1)])
    }

    /**
     * Pose diam sesuai keadaan: ekspresi baru v1.13 (juara merayakan,
     * tertinggal sedih lucu, idle senyum), tetap satu pose tenang tidak
     * berputar. Bila berkas ekspresi gagal dimuat, jatuh ke frame lama.
     */
    private fun restFrame(): Bitmap? {
        val expr = when {
            champion -> "merayakan"
            worried -> "sedih"
            else -> "senyum"
        }
        return decode("expressions/$characterName/$expr.webp") ?: when {
            champion -> frame("juara", 0)
            worried -> frame("khawatir", 0)
            else -> frame("idle", 0)
        }
    }

    // Ketuk sekali: transformasi pose diam yang sama, tanpa ganti frame.
    private val tapTotalMs = 1050f

    /**
     * Ketuk karakter: putar animasi tenang sekali. Ketuk berulang setelah
     * selesai boleh memutar lagi; ketuk saat masih berjalan diabaikan.
     */
    fun jump() {
        val now = System.currentTimeMillis()
        if (tapStart != 0L && now - tapStart < tapTotalMs) return
        tapStart = now
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = System.currentTimeMillis()
        val elapsed = if (tapStart == 0L) -1f else (now - tapStart).toFloat()
        val playing = elapsed in 0f..tapTotalMs
        if (!playing && tapStart != 0L) tapStart = 0L

        val bmp = restFrame() ?: bitmap ?: return
        val w = width.toFloat(); val h = height.toFloat()
        // muat utuh di area sendiri: kepala & sepatu tidak terpotong,
        // sedikit lebih besar mengisi area (Mas v1.13)
        val scale = min(w * 0.98f / bmp.width, h * 0.99f / bmp.height)
        val cw = bmp.width * scale; val ch = bmp.height * scale

        // transformasi tenang hanya selama ketuk: satu pose utuh yang sama
        var liftTotal = 0f
        var tilt = 0f
        var breath = 1f
        if (playing) {
            val progress = (elapsed / tapTotalMs).coerceIn(0f, 1f)
            // lompatan kecil lembut ~10dp, naik-turun sekali, easing sinus
            liftTotal = 10f * resources.displayMetrics.density *
                sin(progress * PI.toFloat())
            // miring sangat sedikit, bolak-balik halus
            tilt = 1.2f * sin(progress * 2f * PI.toFloat())
            // skala napas kecil merata (tanpa squash)
            breath = 1f + 0.008f * sin(progress * 2f * PI.toFloat())
        }

        val cx = w / 2f
        val groundY = h * 0.99f
        val drawnH = ch * breath
        val drawnW = cw * breath
        val top = groundY - drawnH - liftTotal
        val dst = RectF(cx - drawnW / 2, top, cx + drawnW / 2, top + drawnH)

        // bayangan tanah sangat lembut: lebar menyebar, gradasi multi-tahap
        // tanpa tepi keras, menyusut & memudar saat karakter melayang
        val lift = min(1f, liftTotal / (12f * resources.displayMetrics.density))
        val sw = cw * 0.82f * (1f - 0.12f * lift)
        val a = 1f - 0.25f * lift
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, groundY, sw / 2,
                intArrayOf(
                    Color.argb((54 * a).toInt(), 110, 82, 140),
                    Color.argb((34 * a).toInt(), 110, 82, 140),
                    Color.argb((15 * a).toInt(), 110, 82, 140),
                    Color.argb(0, 110, 82, 140)),
                floatArrayOf(0f, 0.45f, 0.75f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.save()
        canvas.scale(1f, 0.13f, cx, groundY)
        canvas.drawCircle(cx, groundY, sw / 2, shadowPaint)
        canvas.restore()

        // karakter: satu pose utuh, tanpa crossfade/badan ganda, tanpa mahkota (Mas v1.7.2)
        canvas.save()
        if (playing) canvas.rotate(tilt, cx, groundY)
        paint.alpha = 255
        canvas.drawBitmap(bmp, null, dst, paint)
        canvas.restore()

        // hemat baterai: gambar ulang hanya selama animasi ketuk berjalan;
        // saat diam tidak ada postInvalidate sama sekali
        if (playing && isShown) postInvalidateDelayed(16)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) invalidate()
    }

}
