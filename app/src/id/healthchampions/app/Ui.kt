package id.healthchampions.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.min
import kotlin.math.sin

object Ui {
    val ink = Color.rgb(38, 32, 64)
    val muted = Color.rgb(118, 112, 140)
    val purple = Color.rgb(124, 92, 246)
    val purpleDark = Color.rgb(94, 64, 214)
    val purpleSoft = Color.rgb(237, 231, 255)
    val orange = Color.rgb(249, 140, 32)
    val orangeLight = Color.rgb(251, 176, 80)
    val pinkBg1 = Color.rgb(255, 214, 228)
    val pinkBg2 = Color.rgb(255, 240, 243)
    val blueBg1 = Color.rgb(196, 226, 255)
    val blueBg2 = Color.rgb(237, 246, 255)
    val creamBg1 = Color.rgb(255, 240, 219)
    val creamBg2 = Color.rgb(255, 250, 240)
    val line = Color.rgb(232, 228, 244)

    fun dp(ctx: Context, v: Float): Int = (v * ctx.resources.displayMetrics.density).toInt()

    fun rounded(color: Int, radiusDp: Float, ctx: Context, stroke: Int = 0, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(color)
            if (stroke != 0) setStroke(dp(ctx, strokeDp), stroke)
        }

    fun gradient(c1: Int, c2: Int, radiusDp: Float, ctx: Context): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(c1, c2)).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
        }

    fun gradientH(c1: Int, c2: Int, radiusDp: Float, ctx: Context): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(c1, c2)).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
        }

    /**
     * Panel kaca seperti contoh referensi: putih agak transparan (sekitar 55-70% opak)
     * sehingga karakter dan latar pastel di belakangnya tembus terlihat, garis tepi
     * putih terang tipis, kilau lembut di tepi atas. Tanpa blur latar sungguhan:
     * framework polos tidak punya backdrop-blur yang stabil di semua versi Android,
     * jadi efek kaca dibangun dari transparansi + gradasi + garis tepi terang.
     */
    fun glass(radiusDp: Float, ctx: Context, topAlpha: Int = 172, bottomAlpha: Int = 138): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(topAlpha, 255, 255, 255),
                Color.argb((topAlpha + bottomAlpha) / 2 - 14, 255, 255, 255),
                Color.argb(bottomAlpha, 255, 255, 255))).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setStroke(dp(ctx, 1.2f), Color.argb(225, 255, 255, 255))
        }

    /** Kaca berwarna lembut (sorotan juara / baris sendiri), tetap tembus cahaya. */
    fun glassTint(c1: Int, c2: Int, radiusDp: Float, ctx: Context, stroke: Int = Color.argb(210, 255, 255, 255), strokeDp: Float = 1.2f): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(c1, c2)).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setStroke(dp(ctx, strokeDp), stroke)
        }

    /**
     * Lembar bawah: sudut atas membulat besar, putih agak transparan di atas
     * menyatu lembut dengan latar, makin solid ke bawah agar teks tetap terbaca.
     */
    fun sheetGlass(radiusDp: Float, ctx: Context): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(178, 255, 255, 255), Color.argb(232, 255, 255, 255),
                Color.argb(250, 255, 255, 255))).apply {
            shape = GradientDrawable.RECTANGLE
            val r = dp(ctx, radiusDp).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setStroke(dp(ctx, 1.2f), Color.argb(200, 255, 255, 255))
        }

    fun circle(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL; setColor(color)
    }

    fun ripple(color: Int = Color.argb(56, 124, 92, 246)): RippleDrawable =
        RippleDrawable(ColorStateList.valueOf(color), null, null)

    // Font Nunito (SIL OFL 1.1, lisensi di assets/fonts/Nunito-OFL.txt)
    lateinit var fontRegular: Typeface
    lateinit var fontSemi: Typeface
    lateinit var fontBold: Typeface
    lateinit var fontBlack: Typeface
    fun initFonts(ctx: Context) {
        if (::fontRegular.isInitialized) return
        // v1.12: font sistem dulu sebagai cadangan; aset font yang gagal
        // dimuat tidak boleh menjatuhkan aplikasi / meninggalkan lateinit kosong
        fontRegular = Typeface.DEFAULT
        fontSemi = Typeface.DEFAULT
        fontBold = Typeface.DEFAULT_BOLD
        fontBlack = Typeface.DEFAULT_BOLD
        try {
            fontRegular = Typeface.createFromAsset(ctx.assets, "fonts/nunito_400.ttf")
            fontSemi = Typeface.createFromAsset(ctx.assets, "fonts/nunito_600.ttf")
            fontBold = Typeface.createFromAsset(ctx.assets, "fonts/nunito_800.ttf")
            fontBlack = Typeface.createFromAsset(ctx.assets, "fonts/nunito_900.ttf")
        } catch (t: Throwable) {
            CrashLog.note(ctx, "Ui.initFonts", t)
        }
    }
}

/** Umpan balik sentuh: menyusut lembut saat ditekan, kembali memantul. */
fun View.pressFeedback(scaleTo: Float = 0.965f) {
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> v.animate().scaleX(scaleTo).scaleY(scaleTo).setDuration(90).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                v.animate().scaleX(1f).scaleY(1f).setDuration(180)
                    .setInterpolator(android.view.animation.OvershootInterpolator(2.2f)).start()
        }
        false
    }
}

/** Latar pastel bergradasi dengan blob organik dan kilau lembut, seperti referensi. */
class BlobBackgroundView(ctx: Context, private val champ: Boolean, private val warm: Boolean = false) : View(ctx) {
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val c1 = when { champ -> Ui.blueBg1; warm -> Ui.creamBg1; else -> Ui.pinkBg1 }
        val c2 = when { champ -> Ui.blueBg2; warm -> Ui.creamBg2; else -> Ui.pinkBg2 }
        val bg = Paint().apply {
            shader = LinearGradient(0f, 0f, w * 0.35f, h, c1, c2, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w, h, bg)
        // blob organik besar, sangat lembut
        fun blob(cx: Float, cy: Float, r: Float, color: Int, wobble: Float) {
            blobPaint.color = color
            val p = Path()
            val steps = 9
            for (i in 0..steps) {
                val a = (i.toFloat() / steps) * Math.PI * 2
                val rr = r * (1f + wobble * sin(a * 3 + cx).toFloat())
                val x = cx + (rr * kotlin.math.cos(a)).toFloat()
                val y = cy + (rr * 0.82f * sin(a)).toFloat()
                if (i == 0) p.moveTo(x, y) else {
                    val pa = ((i - 0.5f) / steps) * Math.PI * 2
                    val pr = r * (1f + wobble * sin(pa * 3 + cx).toFloat())
                    p.quadTo(cx + (pr * kotlin.math.cos(pa)).toFloat(),
                        cy + (pr * 0.82f * sin(pa)).toFloat(), x, y)
                }
            }
            p.close(); c.drawPath(p, blobPaint)
        }
        blob(w * 0.92f, h * 0.16f, w * 0.42f, Color.argb(70, 255, 255, 255), 0.10f)
        blob(w * 0.02f, h * 0.62f, w * 0.36f, Color.argb(52, 255, 255, 255), 0.13f)
        blob(w * 0.72f, h * 0.94f, w * 0.48f, Color.argb(38, 255, 255, 255), 0.09f)
        // kilau bintang kecil
        val sparks = listOf(0.14f to 0.30f, 0.86f to 0.42f, 0.70f to 0.12f, 0.08f to 0.78f, 0.94f to 0.74f)
        for ((fx, fy) in sparks) {
            val x = w * fx; val y = h * fy; val s = w * 0.016f
            val p = Path().apply {
                moveTo(x, y - s); quadTo(x, y, x + s, y); quadTo(x, y, x, y + s)
                quadTo(x, y, x - s, y); quadTo(x, y, x, y - s)
            }
            c.drawPath(p, sparkPaint)
        }
    }
}

/** Bilah progres oranye membulat, beranimasi, label selalu terbaca. */
class ProgressView(ctx: Context) : View(ctx) {
    var fraction = 0f
        set(v) { field = v; invalidate() }
    var label = ""
    var rightLabel = ""
    private var shownFraction = 0f
    private var animator: ValueAnimator? = null
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 226, 222, 242) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 255, 255) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.LEFT
        setShadowLayer(4f, 0f, 1f, Color.argb(90, 120, 60, 0))
    }
    private val rightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
    }

    fun animateTo(target: Float) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(shownFraction, target.coerceIn(0f, 1f)).apply {
            duration = 750; interpolator = DecelerateInterpolator()
            addUpdateListener { shownFraction = it.animatedValue as Float; invalidate() }
            start()
        }
        fraction = target
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val r = h / 2
        runCatching { textPaint.typeface = Ui.fontBold; rightPaint.typeface = Ui.fontBold }
        if (animator?.isRunning != true) shownFraction = fraction.coerceIn(0f, 1f)
        c.drawRoundRect(RectF(0f, 0f, w, h), r, r, track)
        val fw = w * shownFraction
        if (fw > 0f) {
            fill.shader = LinearGradient(0f, 0f, maxOf(fw, 1f), 0f,
                Ui.orangeLight, Ui.orange, Shader.TileMode.CLAMP)
            c.save()
            c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW) })
            c.drawRoundRect(RectF(0f, 0f, maxOf(fw, h), h), r, r, fill)
            // kilau atas
            c.drawRoundRect(RectF(0f, h * 0.10f, maxOf(fw, h), h * 0.46f), r, r, shine)
            c.restore()
        }
        textPaint.textSize = h * 0.44f
        val labelW = textPaint.measureText(label)
        c.drawText(label, h * 0.55f, h * 0.66f, textPaint)
        // label kanan: putih bila tertutup isian, abu bila di jalur kosong — selalu kontras
        rightPaint.textSize = h * 0.40f
        val rightW = rightPaint.measureText(rightLabel)
        val rightX = w - h * 0.5f
        val covered = fw > rightX - rightW - h * 0.2f
        rightPaint.color = if (covered) Color.WHITE else Ui.muted
        rightPaint.setShadowLayer(if (covered) 4f else 0f, 0f, 1f, Color.argb(90, 120, 60, 0))
        if (rightX - rightW > h * 0.55f + labelW + h * 0.3f)
            c.drawText(rightLabel, rightX, h * 0.65f, rightPaint)
    }
}
