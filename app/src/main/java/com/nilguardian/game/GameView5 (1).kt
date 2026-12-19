package com.nilguardian.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable {

    // kind: 0 جعران, 1 مومياء, 2 جندي أنوبيس, 3 زعيم, 4 كوبرا (رامي)
    private class Enemy(
        var x: Float, var y: Float, var hp: Float, val maxHp: Float,
        val speed: Float, val r: Float, val dmg: Float, val kind: Int
    ) {
        var flash = 0f
        var isFinal = false
        var cd = 1f + Random.nextFloat() * 1.5f
        val phase = Random.nextFloat() * 6.28f
    }

    private class Bullet(
        var x: Float, var y: Float, val vx: Float, val vy: Float,
        var life: Float, val dmg: Float, val pierce: Int
    ) {
        var hits = 0
        val hitSet = HashSet<Enemy>()
    }

    private class EBullet(var x: Float, var y: Float, val vx: Float, val vy: Float, var life: Float)

    // value 0 = قلب علاج
    private class Gem(var x: Float, var y: Float, val value: Int)

    private class Particle(
        var x: Float, var y: Float, var vx: Float, var vy: Float,
        var life: Float, val maxLife: Float, val color: Int, val size: Float
    )

    private class FloatText(var x: Float, var y: Float, val text: String, var life: Float, val color: Int)

    private class Bolt(val x: Float, val y: Float, var life: Float)

    // ================= الأصوات (مولّدة بالكود، بدون ملفات) =================
    private class Sfx {
        private val rate = 22050
        private val tracks = HashMap<String, AudioTrack>()
        private val last = HashMap<String, Long>()
        private val ex = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r).also { it.isDaemon = true }
        }

        init {
            add("shoot", 900f, 450f, 70, 0.12f, false)
            add("hit", 220f, 120f, 45, 0.10f, true)
            add("kill", 500f, 160f, 110, 0.18f, false)
            add("gem", 900f, 1500f, 70, 0.12f, false)
            add("level", 400f, 1300f, 350, 0.22f, false)
            add("hurt", 180f, 70f, 220, 0.30f, false)
            add("boss", 90f, 50f, 700, 0.30f, false)
            add("die", 300f, 40f, 800, 0.30f, false)
            add("zap", 1200f, 200f, 160, 0.18f, true)
        }

        private fun add(name: String, f0: Float, f1: Float, ms: Int, vol: Float, noise: Boolean) {
            try {
                val n = rate * ms / 1000
                val buf = ShortArray(n)
                var phase = 0.0
                for (i in 0 until n) {
                    val t = i.toFloat() / n
                    val f = f0 + (f1 - f0) * t
                    phase += 2.0 * PI * f / rate
                    val s = if (noise) (Random.nextFloat() * 2f - 1f) else sin(phase).toFloat()
                    val env = (1f - t) * min(1f, i / 200f)
                    buf[i] = (s * env * vol * 32767f).toInt().toShort()
                }
                val tr = AudioTrack(
                    AudioManager.STREAM_MUSIC, rate,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    n * 2, AudioTrack.MODE_STATIC
                )
                tr.write(buf, 0, n)
                tracks[name] = tr
            } catch (e: Exception) {
            }
        }

        fun play(name: String, minGapMs: Long) {
            val tr = tracks[name] ?: return
            val now = System.currentTimeMillis()
            val l = last[name] ?: 0L
            if (now - l < minGapMs) return
            last[name] = now
            ex.execute {
                try {
                    tr.stop()
                    tr.reloadStaticData()
                    tr.play()
                } catch (e: Exception) {
                }
            }
        }
    }

    private val d = resources.displayMetrics.density
    private val prefs = context.getSharedPreferences("nile_guardian", Context.MODE_PRIVATE)
    private val sfx = Sfx()

    // ---- الصور ----
    private val bmpOpts = BitmapFactory.Options().apply { inScaled = false }
    private val atlas: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.atlas2, bmpOpts)
    private val groundBmp: Bitmap = BitmapFactory.decodeResource(resources, R.drawable.ground, bmpOpts)
    private val groundShaders: Array<BitmapShader> = Array(3) { i ->
        BitmapShader(
            Bitmap.createBitmap(groundBmp, i * 256, 0, 256, 256),
            Shader.TileMode.REPEAT, Shader.TileMode.REPEAT
        )
    }
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = PorterDuffColorFilter(0xB3FFFFFF.toInt(), PorterDuff.Mode.SRC_ATOP)
    }
    private val groundPaint = Paint()
    private val gMatrix = Matrix()
    private val srcR = Rect()
    private val dstR = RectF()

    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var w = 1080f
    @Volatile private var h = 1920f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val vigPaint = Paint()
    private val skyPaint = Paint()
    private var vigW = 0f
    private var vigH = 0f
    private val rect = RectF()
    private val path = Path()

    // ---- اللمس ----
    @Volatile private var tapPending = false
    @Volatile private var tapX = 0f
    @Volatile private var tapY = 0f
    @Volatile private var joyActive = false
    @Volatile private var joyBaseX = 0f
    @Volatile private var joyBaseY = 0f
    @Volatile private var joyX = 0f
    @Volatile private var joyY = 0f

    // ---- بيانات محفوظة ----
    private var best = prefs.getInt("best", 0)
    private var coins = prefs.getInt("coins", 0)
    private var unlockedMask = prefs.getInt("unlocked", 1) or 1
    private var hero = prefs.getInt("hero", 0)

    // ---- حالة اللعبة ----
    // 0 قائمة، 1 لعب، 2 اختيار قوة، 3 نهاية، 4 إيقاف مؤقت
    private var state = 0
    private var clock = 0f
    private var time = 0f
    private var kills = 0
    private var deadTimer = 0f
    private var score = 0
    private var coinsEarned = 0
    private var curStage = 0
    private var stageBanner = 0f
    private var menuMsg = ""
    private var menuMsgT = 0f

    private var px = 0f
    private var py = 0f
    private var hp = 100f
    private var maxHp = 100f
    private var hurtCd = 0f
    private var level = 1
    private var xp = 0
    private var xpNeed = 5
    private var moving = false
    private var faceX = 1f

    private var dmgMul = 1f
    private var fireRate = 1.2f
    private var speedMul = 1f
    private var projCount = 1
    private var pierce = 0
    private var magnet = 70f
    private var orbCount = 0
    private var orbAngle = 0f
    private var lightLevel = 0
    private var lightTimer = 0f
    private var shieldLevel = 0
    private var shield = 0
    private var shieldTimer = 0f

    private var fireTimer = 0f
    private var spawnTimer = 0f
    private var nextBoss = 80f
    private var bossCount = 0
    private var finalSpawned = false
    private var finalDefeated = false
    private var victory = false
    private var regen = 0f

    private var shake = 0f
    private var flashScreen = 0f
    private var bossWarn = 0f

    private val enemies = ArrayList<Enemy>()
    private val bullets = ArrayList<Bullet>()
    private val ebullets = ArrayList<EBullet>()
    private val gems = ArrayList<Gem>()
    private val particles = ArrayList<Particle>()
    private val texts = ArrayList<FloatText>()
    private val bolts = ArrayList<Bolt>()
    private val choices = IntArray(3)

    private val upNames = arrayOf(
        "قوة رع", "سرعة حورس", "خطوات أنوبيس", "سهم إضافي",
        "بركة النيل", "مغناطيس العنخ", "سهم نافذ", "جعران حامي",
        "صاعقة رع", "درع حورس"
    )
    private val upDescs = arrayOf(
        "ضرر الطلقات +25%",
        "سرعة الإطلاق +20%",
        "سرعة الحركة +12%",
        "طلقة إضافية في كل هجمة",
        "صحة قصوى +25 وعلاج 50%",
        "نطاق جذب الجواهر +40%",
        "الطلقة تخترق عدوًا إضافيًا",
        "جعران يدور حولك ويصيب الأعداء",
        "صواعق تضرب الأعداء القريبين",
        "درع يمتص ضربة ويتجدد كل 12 ثانية"
    )
    private val upColors = intArrayOf(
        0xFFE53935.toInt(), 0xFFFFB300.toInt(), 0xFF8E24AA.toInt(),
        0xFF43A047.toInt(), 0xFF29B6F6.toInt(), 0xFF26C6DA.toInt(),
        0xFFFF7043.toInt(), 0xFF1ABC9C.toInt(), 0xFFFFF176.toInt(),
        0xFF4FC3F7.toInt()
    )

    // ---- الأبطال والمراحل ----
    private val heroNames = arrayOf("حارس النيل", "حورس", "إيزيس", "تحوت", "سخمت")
    private val heroDescs = arrayOf("متوازن", "إطلاق سريع", "صحة وحماية", "صواعق وسحر", "ضرر هائل")
    private val heroCost = intArrayOf(0, 120, 250, 400, 600)
    private val shopLv = IntArray(5) { prefs.getInt("shop$it", 0) }
    private val shopNames = arrayOf("قلب قوي", "سيف الفرعون", "قدم رشيقة", "جامع الكنوز", "بركة إيزيس")
    private val shopDescs = arrayOf("+10% صحة قصوى", "+8% ضرر", "+5% سرعة حركة", "+10% عملات", "علاج تلقائي بطيء")
    private val heroNemes = intArrayOf(0xFF2E86DE.toInt(), 0xFFC62828.toInt(), 0xFF7B1FA2.toInt())
    private val heroCape = intArrayOf(0xFF1F3C88.toInt(), 0xFF7F1D1D.toInt(), 0xFF4A148C.toInt())
    private val stageNames = arrayOf("الصحراء الغربية", "ضفاف النيل", "العالم السفلي")
    private val stageBase = intArrayOf(0xFFDCB878.toInt(), 0xFF86B36B.toInt(), 0xFF3A2A4A.toInt())
    private val stageAlt = intArrayOf(0xFFD2AC66.toInt(), 0xFF7AA862.toInt(), 0xFF32243F.toInt())

    init {
        if ((unlockedMask and (1 shl hero)) == 0) hero = 0
        holder.addCallback(this)
    }

    // ================= دورة حياة السطح =================
    override fun surfaceCreated(holder: SurfaceHolder) {
        running = true
        thread = Thread(this).also { it.start() }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        w = width.toFloat()
        h = height.toFloat()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        running = false
        try {
            thread?.join()
        } catch (e: Exception) {
        }
        thread = null
    }

    override fun run() {
        var last = System.nanoTime()
        while (running) {
            val now = System.nanoTime()
            var dt = (now - last) / 1_000_000_000f
            last = now
            if (dt > 0.05f) dt = 0.05f
            val c: Canvas? = lockCanvasSafe()
            if (c != null) {
                try {
                    update(dt)
                    drawGame(c)
                } finally {
                    try {
                        holder.unlockCanvasAndPost(c)
                    } catch (e: Exception) {
                    }
                }
            } else {
                Thread.sleep(10)
            }
            val spent = (System.nanoTime() - now) / 1_000_000
            if (spent < 16) Thread.sleep(16 - spent)
        }
    }

    private fun lockCanvasSafe(): Canvas? {
        try {
            return if (Build.VERSION.SDK_INT >= 26) holder.lockHardwareCanvas() else holder.lockCanvas()
        } catch (e: Exception) {
        }
        return try {
            holder.lockCanvas()
        } catch (e: Exception) {
            null
        }
    }

    // ================= اللمس =================
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapX = e.x
                tapY = e.y
                tapPending = true
                joyBaseX = e.x
                joyBaseY = e.y
                joyX = e.x
                joyY = e.y
                joyActive = true
            }
            MotionEvent.ACTION_MOVE -> {
                joyX = e.x
                joyY = e.y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                joyActive = false
            }
        }
        return true
    }

    // ================= أدوات مساعدة =================
    private fun hash(a: Int, b: Int): Int {
        var x = a * 374761393 + b * 668265263
        x = (x xor (x ushr 13)) * 1274126177
        return (x xor (x ushr 16)) and 0x7fffffff
    }

    private fun withAlpha(color: Int, a: Float): Int {
        val al = (a.coerceIn(0f, 1f) * 255f).toInt()
        return (al shl 24) or (color and 0x00FFFFFF)
    }

    private fun circle(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        c.drawCircle(x, y, r, paint)
    }

    private fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, wd: Float, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = wd
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = color
        c.drawLine(x1, y1, x2, y2, paint)
        paint.style = Paint.Style.FILL
    }

    private fun txt(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int) {
        textPaint.textSize = size * d
        textPaint.color = 0x99000000.toInt()
        c.drawText(s, x + 1.5f * d, y + 1.5f * d, textPaint)
        textPaint.color = color
        c.drawText(s, x, y, textPaint)
    }

    private fun burst(x: Float, y: Float, color: Int, n: Int, spd: Float) {
        if (particles.size > 140) return
        repeat(n) {
            val a = Random.nextFloat() * 6.2832f
            val s = spd * d * (0.3f + Random.nextFloat())
            particles.add(
                Particle(
                    x, y, cos(a) * s, sin(a) * s, 0.5f, 0.5f, color,
                    (2f + Random.nextFloat() * 3f) * d
                )
            )
        }
    }

    private fun addText(x: Float, y: Float, s: String, color: Int) {
        if (texts.size < 20) texts.add(FloatText(x, y, s, 0.7f, color))
    }

    private fun enemyColor(kind: Int): Int = when (kind) {
        0 -> 0xFF1ABC9C.toInt()
        1 -> 0xFFEADFC8.toInt()
        2 -> 0xFF8E44AD.toInt()
        4 -> 0xFF66BB6A.toInt()
        else -> 0xFFE53935.toInt()
    }

    private fun ensureShaders() {
        if (vigW != w || vigH != h) {
            vigW = w
            vigH = h
            vigPaint.shader = RadialGradient(
                w / 2f, h / 2f, max(w, h) * 0.75f,
                intArrayOf(0x00000000, 0x77000000),
                floatArrayOf(0.55f, 1f), Shader.TileMode.CLAMP
            )
            skyPaint.shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0xFF1B2A49.toInt(), 0xFFE8884A.toInt(), 0xFFF6C26B.toInt()),
                floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP
            )
        }
    }

    // ================= المنطق =================
    private fun resetGame() {
        px = 0f; py = 0f
        hp = 100f; maxHp = 100f; hurtCd = 0f
        level = 1; xp = 0; xpNeed = 5
        dmgMul = 1f; fireRate = 1.2f; speedMul = 1f
        projCount = 1; pierce = 0; magnet = 70f
        orbCount = 0; orbAngle = 0f
        lightLevel = 0; lightTimer = 0f
        shieldLevel = 0; shield = 0; shieldTimer = 0f
        when (hero) {
            1 -> {
                fireRate = 1.6f; maxHp = 80f; hp = 80f; speedMul = 1.1f
            }
            2 -> {
                maxHp = 130f; hp = 130f; orbCount = 1; magnet = 100f
            }
            3 -> {
                maxHp = 100f; hp = 100f; lightLevel = 1; lightTimer = 0.5f; magnet = 90f; fireRate = 1.3f
            }
            4 -> {
                maxHp = 90f; hp = 90f; dmgMul = 1.6f; speedMul = 0.95f
            }
        }
        maxHp *= 1f + 0.1f * shopLv[0]
        hp = maxHp
        dmgMul *= 1f + 0.08f * shopLv[1]
        speedMul *= 1f + 0.05f * shopLv[2]
        regen = 0.4f * shopLv[4]
        finalSpawned = false; finalDefeated = false; victory = false
        fireTimer = 0f; spawnTimer = 0.5f
        nextBoss = 80f; bossCount = 0
        time = 0f; kills = 0
        curStage = 0; stageBanner = 3f
        shake = 0f; flashScreen = 0f; bossWarn = 0f
        moving = false; faceX = 1f
        enemies.clear(); bullets.clear(); ebullets.clear(); gems.clear()
        particles.clear(); texts.clear(); bolts.clear()
    }

    private fun menuCard(i: Int) {
        val cw = w * 0.178f
        val gap = w * 0.01f
        val left = w * 0.5f - (cw * 5f + gap * 4f) / 2f + i * (cw + gap)
        val top = h * 0.64f
        rect.set(left, top, left + cw, top + h * 0.16f)
    }

    private fun startBtn() {
        rect.set(w * 0.38f, h * 0.86f, w * 0.92f, h * 0.86f + 56f * d)
    }

    private fun shopBtn() {
        rect.set(w * 0.08f, h * 0.86f, w * 0.34f, h * 0.86f + 56f * d)
    }

    private fun shopRect(i: Int) {
        val top = h * 0.2f + i * (h * 0.115f + h * 0.012f)
        rect.set(w * 0.06f, top, w * 0.94f, top + h * 0.115f)
    }

    private fun backBtn() {
        rect.set(w * 0.2f, h * 0.9f, w * 0.8f, h * 0.9f + 50f * d)
    }

    private fun shopPrice(i: Int): Int = 60 * (shopLv[i] + 1)

    private fun heroIdx(hh: Int, f: Int): Int = when (hh) {
        0, 1, 2 -> hh * 2 + f
        3 -> 6 + f
        else -> 38 + f
    }

    private fun update(dt: Float) {
        clock += dt
        shake = max(0f, shake - dt * 2f)
        flashScreen = max(0f, flashScreen - dt * 2f)
        bossWarn = max(0f, bossWarn - dt)
        stageBanner = max(0f, stageBanner - dt)
        menuMsgT = max(0f, menuMsgT - dt)
        val hasTap = tapPending
        tapPending = false
        val tx = tapX
        val ty = tapY
        when (state) {
            0 -> if (hasTap) {
                var handled = false
                for (i in 0..4) {
                    menuCard(i)
                    if (rect.contains(tx, ty)) {
                        handled = true
                        val unlocked = (unlockedMask and (1 shl i)) != 0
                        if (unlocked) {
                            hero = i
                            prefs.edit().putInt("hero", i).apply()
                        } else if (coins >= heroCost[i]) {
                            coins -= heroCost[i]
                            unlockedMask = unlockedMask or (1 shl i)
                            hero = i
                            prefs.edit().putInt("coins", coins).putInt("unlocked", unlockedMask)
                                .putInt("hero", i).apply()
                            sfx.play("level", 0L)
                        } else {
                            menuMsg = "تحتاج " + (heroCost[i] - coins) + " عملة إضافية"
                            menuMsgT = 2.5f
                        }
                    }
                }
                if (!handled) {
                    startBtn()
                    if (rect.contains(tx, ty)) {
                        resetGame(); state = 1
                    } else {
                        shopBtn()
                        if (rect.contains(tx, ty)) state = 5
                    }
                }
            }
            5 -> if (hasTap) {
                var handled = false
                for (i in 0..4) {
                    shopRect(i)
                    if (rect.contains(tx, ty)) {
                        handled = true
                        if (shopLv[i] >= 5) {
                            menuMsg = "وصلت للحد الأقصى"
                            menuMsgT = 2f
                        } else {
                            val p = shopPrice(i)
                            if (coins >= p) {
                                coins -= p
                                shopLv[i]++
                                prefs.edit().putInt("coins", coins).putInt("shop" + i, shopLv[i]).apply()
                                sfx.play("level", 0L)
                            } else {
                                menuMsg = "تحتاج " + (p - coins) + " عملة إضافية"
                                menuMsgT = 2.5f
                            }
                        }
                    }
                }
                if (!handled) {
                    backBtn()
                    if (rect.contains(tx, ty)) state = 0
                }
            }
            3 -> {
                deadTimer += dt
                if (hasTap && deadTimer > 0.8f) {
                    if (ty > h * 0.76f) {
                        state = 0
                    } else {
                        resetGame(); state = 1
                    }
                }
            }
            4 -> if (hasTap) {
                rect.set(w * 0.2f, h * 0.42f, w * 0.8f, h * 0.42f + 56f * d)
                if (rect.contains(tx, ty)) {
                    state = 1
                } else {
                    rect.set(w * 0.2f, h * 0.52f, w * 0.8f, h * 0.52f + 56f * d)
                    if (rect.contains(tx, ty)) state = 0
                }
            }
            2 -> if (hasTap) {
                for (i in 0..2) {
                    cardRect(i)
                    if (rect.contains(tx, ty)) {
                        applyUpgrade(choices[i])
                        hurtCd = max(hurtCd, 0.6f)
                        state = 1
                        break
                    }
                }
            }
            1 -> {
                if (hasTap && hypot(tx - (w - 28f * d), ty - (92f * d)) < 22f * d) {
                    state = 4
                } else {
                    play(dt)
                }
            }
        }
    }

    private fun cardRect(i: Int) {
        val cw = w * 0.84f
        val ch = h * 0.15f
        val left = w * 0.08f
        val top = h * 0.30f + i * (ch + h * 0.025f)
        rect.set(left, top, left + cw, top + ch)
    }

    private fun startLevelUp() {
        val all = (0..9).toMutableList()
        all.shuffle()
        for (i in 0..2) choices[i] = all[i]
        state = 2
    }

    private fun applyUpgrade(id: Int) {
        when (id) {
            0 -> dmgMul *= 1.25f
            1 -> fireRate *= 1.2f
            2 -> speedMul *= 1.12f
            3 -> projCount = min(6, projCount + 1)
            4 -> {
                maxHp += 25f
                hp = min(maxHp, hp + maxHp * 0.5f)
            }
            5 -> magnet *= 1.4f
            6 -> pierce += 1
            7 -> orbCount = min(6, orbCount + 1)
            8 -> {
                lightLevel = min(5, lightLevel + 1)
                lightTimer = 0.5f
            }
            9 -> {
                shieldLevel = min(3, shieldLevel + 1)
                shield = min(shieldLevel, shield + 1)
                shieldTimer = 12f
            }
        }
    }

    private fun hurtPlayer(dmg: Float): Boolean {
        if (hurtCd > 0f) return false
        hurtCd = 0.6f
        if (shield > 0) {
            shield--
            shieldTimer = 12f
            burst(px, py, 0xFF4FC3F7.toInt(), 12, 170f)
            sfx.play("zap", 100L)
            return true
        }
        hp -= dmg
        shake = max(shake, 0.5f)
        burst(px, py, 0xFFE53935.toInt(), 8, 150f)
        sfx.play("hurt", 150L)
        return true
    }

    private fun spawnEnemy() {
        val ang = Random.nextFloat() * 6.2832f
        val dist = max(w, h) * 0.65f
        val ex = px + cos(ang) * dist
        val ey = py + sin(ang) * dist
        val scale = 1f + time / 40f
        val spd = 1f + min(time, 300f) / 500f
        val roll = Random.nextFloat()
        when {
            roll < 0.33f -> enemies.add(Enemy(ex, ey, 6f * scale, 6f * scale, 95f * d * spd, 9f * d, 6f, 0))
            roll < 0.78f -> enemies.add(Enemy(ex, ey, 14f * scale, 14f * scale, 60f * d * spd, 14f * d, 10f, 1))
            roll < 0.90f -> enemies.add(Enemy(ex, ey, 30f * scale, 30f * scale, 45f * d * spd, 18f * d, 15f, 2))
            time > 50f -> enemies.add(Enemy(ex, ey, 12f * scale, 12f * scale, 55f * d, 12f * d, 10f, 4))
            else -> enemies.add(Enemy(ex, ey, 14f * scale, 14f * scale, 60f * d * spd, 14f * d, 10f, 1))
        }
    }

    private fun spawnFinalBoss() {
        val ang = Random.nextFloat() * 6.2832f
        val dist = max(w, h) * 0.65f
        val e = Enemy(
            px + cos(ang) * dist, py + sin(ang) * dist,
            3500f, 3500f, 36f * d, 56f * d, 30f, 3
        )
        e.isFinal = true
        enemies.add(e)
        bossWarn = 4f
        shake = max(shake, 0.8f)
        sfx.play("boss", 0L)
    }

    private fun spawnBoss() {
        val ang = Random.nextFloat() * 6.2832f
        val dist = max(w, h) * 0.65f
        val hpv = 400f * (1f + bossCount * 0.8f)
        enemies.add(
            Enemy(
                px + cos(ang) * dist, py + sin(ang) * dist,
                hpv, hpv, 42f * d, 40f * d, 25f, 3
            )
        )
        bossCount++
        bossWarn = 3f
        shake = max(shake, 0.6f)
        sfx.play("boss", 0L)
    }

    private fun dropGems(e: Enemy) {
        if (gems.size > 250) gems.removeAt(0)
        if (e.kind == 3) {
            repeat(8) {
                gems.add(
                    Gem(
                        e.x + (Random.nextFloat() - 0.5f) * 60f * d,
                        e.y + (Random.nextFloat() - 0.5f) * 60f * d, 5
                    )
                )
            }
            gems.add(Gem(e.x, e.y, 0))
        } else {
            val v = when (e.kind) {
                0 -> 1
                1 -> 2
                else -> 3
            }
            gems.add(Gem(e.x, e.y, v))
            if (Random.nextFloat() < 0.025f) gems.add(Gem(e.x + 10f * d, e.y, 0))
        }
    }

    private fun play(dt: Float) {
        if (xp >= xpNeed) {
            xp -= xpNeed
            level++
            xpNeed = 4 + level * 3
            flashScreen = 1f
            sfx.play("level", 0L)
            burst(px, py, 0xFF29D3E8.toInt(), 30, 260f)
            startLevelUp()
            return
        }
        time += dt
        hurtCd = max(0f, hurtCd - dt)
        if (regen > 0f && hp > 0f) hp = min(maxHp, hp + regen * dt)

        // المراحل
        val st = min(2, (time / 150f).toInt())
        if (st != curStage) {
            curStage = st
            stageBanner = 3.5f
            flashScreen = 1f
            shake = max(shake, 0.6f)
            sfx.play("level", 0L)
        }

        // الدرع
        if (shieldLevel > 0 && shield < shieldLevel) {
            shieldTimer -= dt
            if (shieldTimer <= 0f) {
                shield++
                shieldTimer = 12f
            }
        }

        // حركة اللاعب
        moving = false
        if (joyActive) {
            val dx = joyX - joyBaseX
            val dy = joyY - joyBaseY
            val len = hypot(dx, dy)
            val maxL = 60f * d
            if (len > 8f * d) {
                val m = min(len / maxL, 1f)
                val sp = 150f * d * speedMul * dt
                px += dx / len * m * sp
                py += dy / len * m * sp
                moving = true
                if (abs(dx) > 4f * d) faceX = dx / len
            }
        }

        // ظهور الأعداء
        spawnTimer -= dt
        if (spawnTimer <= 0f) {
            spawnTimer = max(0.25f, 1.1f - time * 0.006f)
            val n = 1 + (time / 80f).toInt()
            if (enemies.size < 130) repeat(n) { spawnEnemy() }
        }
        if (time >= nextBoss) {
            nextBoss += 80f
            spawnBoss()
        }
        if (time >= 600f && !finalSpawned) {
            finalSpawned = true
            spawnFinalBoss()
        }

        // الهجوم التلقائي
        fireTimer -= dt
        if (fireTimer <= 0f) {
            var target: Enemy? = null
            var bestD = 320f * d
            for (e in enemies) {
                val dist = hypot(e.x - px, e.y - py)
                if (dist < bestD) {
                    bestD = dist
                    target = e
                }
            }
            if (target != null) {
                fireTimer = 1f / fireRate
                val base = atan2(target.y - py, target.x - px)
                faceX = cos(base)
                for (i in 0 until projCount) {
                    val a = base + (i - (projCount - 1) / 2f) * 0.18f
                    bullets.add(
                        Bullet(
                            px, py, cos(a) * 420f * d, sin(a) * 420f * d,
                            1.2f, 8f * dmgMul, pierce
                        )
                    )
                }
                sfx.play("shoot", 120L)
            } else {
                fireTimer = 0.1f
            }
        }

        // الطلقات
        for (b in bullets) {
            b.x += b.vx * dt
            b.y += b.vy * dt
            b.life -= dt
            for (e in enemies) {
                val ddx = e.x - b.x
                val ddy = e.y - b.y
                val rr = e.r + 5f * d
                if (ddx * ddx + ddy * ddy < rr * rr && !b.hitSet.contains(e)) {
                    e.hp -= b.dmg
                    e.flash = 0.08f
                    if (e.kind != 3) {
                        e.x += b.vx * 0.03f
                        e.y += b.vy * 0.03f
                    }
                    b.hitSet.add(e)
                    b.hits++
                    burst(b.x, b.y, 0xFFFFD54F.toInt(), 3, 120f)
                    addText(e.x, e.y - e.r, b.dmg.toInt().toString(), 0xFFFFFFFF.toInt())
                    sfx.play("hit", 70L)
                    if (b.hits > b.pierce) {
                        b.life = 0f
                        break
                    }
                }
            }
        }
        bullets.removeAll { it.life <= 0f }

        // الجعارين الحامية
        if (orbCount > 0) {
            orbAngle += dt * 2.5f
            for (i in 0 until orbCount) {
                val a = orbAngle + i * 6.2832f / orbCount
                val ox = px + cos(a) * 90f * d
                val oy = py + sin(a) * 90f * d
                for (e in enemies) {
                    if (hypot(e.x - ox, e.y - oy) < e.r + 10f * d) {
                        e.hp -= 25f * dmgMul * dt
                        e.flash = 0.05f
                    }
                }
            }
        }

        // صاعقة رع
        if (lightLevel > 0) {
            lightTimer -= dt
            if (lightTimer <= 0f) {
                lightTimer = 2.2f
                val cand = enemies.filter { hypot(it.x - px, it.y - py) < 300f * d }.shuffled()
                for (e in cand.take(lightLevel + 1)) {
                    e.hp -= 22f * dmgMul
                    e.flash = 0.15f
                    bolts.add(Bolt(e.x, e.y, 0.25f))
                    addText(e.x, e.y - e.r, (22f * dmgMul).toInt().toString(), 0xFFFFF176.toInt())
                    burst(e.x, e.y, 0xFFFFF176.toInt(), 6, 160f)
                }
                if (cand.isNotEmpty()) sfx.play("zap", 100L)
            }
        }

        // الأعداء
        val far = max(w, h) * 1.6f
        val eit = enemies.iterator()
        while (eit.hasNext()) {
            val e = eit.next()
            if (e.flash > 0f) e.flash -= dt
            val dx = px - e.x
            val dy = py - e.y
            val dist = hypot(dx, dy)
            if (e.kind == 4) {
                if (dist > 170f * d && dist > 1f) {
                    e.x += dx / dist * e.speed * dt
                    e.y += dy / dist * e.speed * dt
                }
                e.cd -= dt
                if (e.cd <= 0f && dist < 330f * d) {
                    e.cd = 2.2f
                    val a = atan2(dy, dx)
                    ebullets.add(EBullet(e.x, e.y, cos(a) * 170f * d, sin(a) * 170f * d, 3f))
                }
            } else if (dist > e.r + 10f * d) {
                e.x += dx / dist * e.speed * dt
                e.y += dy / dist * e.speed * dt
            }
            if (dist < e.r + 14f * d) {
                if (hurtPlayer(e.dmg) && e.kind != 3 && dist > 1f) {
                    e.x -= dx / dist * 34f * d
                    e.y -= dy / dist * 34f * d
                }
            }
            if (e.hp <= 0f) {
                kills++
                dropGems(e)
                burst(e.x, e.y, enemyColor(e.kind), if (e.kind == 3) 30 else 6, 200f)
                sfx.play("kill", 60L)
                if (e.kind == 3) shake = max(shake, 0.8f)
                if (e.isFinal) finalDefeated = true
                eit.remove()
            } else if (dist > far && e.kind != 3) {
                eit.remove()
            }
        }

        // رصاص الأعداء
        val ebit = ebullets.iterator()
        while (ebit.hasNext()) {
            val b = ebit.next()
            b.x += b.vx * dt
            b.y += b.vy * dt
            b.life -= dt
            if (hypot(px - b.x, py - b.y) < 14f * d) {
                hurtPlayer(8f)
                ebit.remove()
            } else if (b.life <= 0f) {
                ebit.remove()
            }
        }

        // الجواهر
        val git = gems.iterator()
        while (git.hasNext()) {
            val g = git.next()
            val dx = px - g.x
            val dy = py - g.y
            val dist = hypot(dx, dy)
            if (dist < magnet * d && dist > 1f) {
                g.x += dx / dist * 320f * d * dt
                g.y += dy / dist * 320f * d * dt
            }
            if (dist < 16f * d) {
                if (g.value == 0) {
                    hp = min(maxHp, hp + 20f)
                    addText(px, py - 30f * d, "+20", 0xFF66FF66.toInt())
                    burst(px, py, 0xFF66FF66.toInt(), 8, 120f)
                } else {
                    xp += g.value
                    burst(px, py, 0xFF29D3E8.toInt(), 3, 80f)
                }
                sfx.play("gem", 50L)
                git.remove()
            }
        }

        // الجسيمات والنصوص والصواعق
        val pit = particles.iterator()
        while (pit.hasNext()) {
            val p = pit.next()
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.life -= dt
            if (p.life <= 0f) pit.remove()
        }
        val tit = texts.iterator()
        while (tit.hasNext()) {
            val t = tit.next()
            t.y -= 40f * d * dt
            t.life -= dt
            if (t.life <= 0f) tit.remove()
        }
        val bit = bolts.iterator()
        while (bit.hasNext()) {
            val b = bit.next()
            b.life -= dt
            if (b.life <= 0f) bit.remove()
        }

        if (finalDefeated) {
            finalDefeated = false
            endRun(true)
            return
        }

        // الموت
        if (hp <= 0f) {
            hp = 0f
            endRun(false)
        }
    }

    private fun endRun(won: Boolean) {
        victory = won
        score = kills * 10 + time.toInt() + (if (won) 1000 else 0)
        val base = kills / 2 + time.toInt() / 10 + (if (won) 200 else 0)
        coinsEarned = (base * (1f + 0.1f * shopLv[3])).toInt()
        coins += coinsEarned
        val ed = prefs.edit()
        if (score > best) {
            best = score
            ed.putInt("best", best)
        }
        ed.putInt("coins", coins)
        ed.apply()
        deadTimer = 0f
        sfx.play(if (won) "level" else "die", 0L)
        shake = 0.8f
        state = 3
    }

    // ================= الرسم =================
    private fun drawGame(c: Canvas) {
        ensureShaders()
        if (state == 0 || state == 5) {
            drawMenuScene(c)
            if (state == 0) drawMenu(c) else drawShop(c)
            return
        }
        c.save()
        if (shake > 0f) {
            c.translate(
                (Random.nextFloat() - 0.5f) * shake * 24f * d,
                (Random.nextFloat() - 0.5f) * shake * 24f * d
            )
        }
        drawWorld(c)
        c.restore()
        drawOverlays(c)
        when (state) {
            2 -> drawLevelUp(c)
            3 -> drawGameOver(c)
            4 -> drawPause(c)
        }
    }

    private fun sprite(c: Canvas, idx: Int, cx: Float, cy: Float, size: Float, flip: Boolean, flash: Boolean) {
        val col = idx % 8
        val row = idx / 8
        srcR.set(col * 128, row * 128, col * 128 + 128, row * 128 + 128)
        val half = size / 2f
        dstR.set(cx - half, cy - half, cx + half, cy + half)
        if (flip) {
            c.save()
            c.scale(-1f, 1f, cx, cy)
        }
        c.drawBitmap(atlas, srcR, dstR, spritePaint)
        if (flash) c.drawBitmap(atlas, srcR, dstR, flashPaint)
        if (flip) c.restore()
    }

    private fun drawDecor(c: Canvas, type: Int, x: Float, y: Float) {
        val st = curStage
        when (type) {
            0 -> sprite(c, 27 + st, x, y - 18f * d, 56f * d, false, false)
            1 -> sprite(c, 24 + st, x, y - 40f * d, 100f * d, false, false)
            2 -> sprite(c, if (st == 2) 31 else 30, x, y - 30f * d, 80f * d, false, false)
            else -> when (st) {
                0 -> sprite(c, 32, x, y - 20f * d, 64f * d, false, false)
                1 -> sprite(c, 33, x, y, 110f * d, false, false)
                else -> sprite(c, 34, x, y, 96f * d, false, false)
            }
        }
    }

    private fun drawWorld(c: Canvas) {
        val st = curStage
        c.drawColor(stageBase[st])
        val camX = px - w / 2f
        val camY = py - h / 2f
        val g = 90f * d
        val gx0 = floor(camX / g).toInt()
        val gy0 = floor(camY / g).toInt()
        val nx = (w / g).toInt() + 2
        val ny = (h / g).toInt() + 3

        // أرضية (صورة تتكرر)
        val gsh = groundShaders[st]
        gMatrix.reset()
        val gsc = 230f * d / 256f
        gMatrix.setScale(gsc, gsc)
        gMatrix.postTranslate(-camX, -camY)
        gsh.setLocalMatrix(gMatrix)
        groundPaint.shader = gsh
        c.drawRect(-40f * d, -40f * d, w + 40f * d, h + 40f * d, groundPaint)

        // زينة
        for (i in -1..nx) {
            for (j in -1..ny) {
                val gx = gx0 + i
                val gy = gy0 + j
                val hs = hash(gx, gy)
                if (hs % 9 == 0) {
                    val t = (hs / 9) % 4
                    val ox = ((hs / 36) % 100) / 100f * g * 0.8f + g * 0.1f
                    val oy = ((hs / 3600) % 100) / 100f * g * 0.8f + g * 0.1f
                    drawDecor(c, t, gx * g - camX + ox, gy * g - camY + oy)
                }
            }
        }

        // الجواهر
        for (gm in gems) {
            val x = gm.x - camX
            val y = gm.y - camY + sin(clock * 4f + gm.x) * 2f * d
            if (gm.value == 0) {
                sprite(c, 22, x, y, 32f * d, false, false)
            } else {
                val gi = when (gm.value) {
                    1 -> 18
                    2 -> 19
                    3 -> 20
                    else -> 21
                }
                sprite(c, gi, x, y, (if (gm.value >= 5) 34f else 26f) * d, false, false)
            }
        }

        // الجعارين الحامية
        if (orbCount > 0) {
            for (i in 0 until orbCount) {
                val a = orbAngle + i * 6.2832f / orbCount
                val x = px + cos(a) * 90f * d - camX
                val y = py + sin(a) * 90f * d - camY
                circle(c, x, y, 18f * d, 0x4426C6A8)
                sprite(c, 35, x, y, 36f * d, (cos(a + 1.57f) < 0f), false)
            }
        }

        // الأعداء
        for (e in enemies) drawEnemy(c, e, camX, camY)

        // رصاص الأعداء
        for (b in ebullets) {
            sprite(c, 37, b.x - camX, b.y - camY, 28f * d, false, false)
        }

        // الطلقات
        for (b in bullets) {
            val bx = b.x - camX
            val by = b.y - camY
            val deg = atan2(b.vy, b.vx) * 57.2958f
            c.save()
            c.rotate(deg, bx, by)
            sprite(c, 23, bx, by, 44f * d, false, false)
            c.restore()
        }

        // الصواعق
        for (bl in bolts) {
            val x = bl.x - camX
            val y = bl.y - camY
            val al = bl.life / 0.25f
            path.reset()
            var cy = y - 260f * d
            path.moveTo(x + (Random.nextFloat() - 0.5f) * 20f * d, cy)
            while (cy < y - 40f * d) {
                cy += 40f * d
                path.lineTo(x + (Random.nextFloat() - 0.5f) * 30f * d, cy)
            }
            path.lineTo(x, y)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 8f * d
            paint.color = withAlpha(0xFFFFF176.toInt(), al * 0.35f)
            c.drawPath(path, paint)
            paint.strokeWidth = 3f * d
            paint.color = withAlpha(0xFFFFFFFF.toInt(), al)
            c.drawPath(path, paint)
            paint.style = Paint.Style.FILL
        }

        drawPlayer(c, w / 2f, h / 2f)

        // حلقات الدرع
        if (shield > 0) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2.5f * d
            for (k in 0 until shield) {
                paint.color = withAlpha(0xFF4FC3F7.toInt(), 0.5f + 0.3f * sin(clock * 4f + k))
                c.drawCircle(w / 2f, h / 2f, (26f + k * 5f) * d, paint)
            }
            paint.style = Paint.Style.FILL
        }

        // الجسيمات
        for (p in particles) {
            circle(
                c, p.x - camX, p.y - camY, p.size * (0.4f + 0.6f * p.life / p.maxLife),
                withAlpha(p.color, p.life / p.maxLife)
            )
        }

        // أرقام الضرر
        if (enemies.size < 80) {
            for (t in texts) {
                txt(c, t.text, t.x - camX, t.y - camY, 14f, withAlpha(t.color, t.life / 0.7f))
            }
        }
    }

    private fun drawEnemy(c: Canvas, e: Enemy, camX: Float, camY: Float) {
        val sx = e.x - camX
        val sy = e.y - camY
        if (sx < -120f * d || sx > w + 120f * d || sy < -120f * d || sy > h + 120f * d) return
        val r = e.r
        val fr = (clock * 8f + e.phase).toInt() and 1
        val many = enemies.size > 100
        var idx = 8
        var size = r * 4.8f
        when (e.kind) {
            0 -> { idx = 8; size = r * 4.8f }
            1 -> { idx = 10; size = r * 4.4f }
            2 -> { idx = 12; size = r * 4.4f }
            4 -> { idx = 14; size = r * 5.6f }
            else -> { idx = 16; size = r * 4.8f }
        }
        if (!many) sprite(c, 36, sx, sy + size * 0.34f, size * 0.8f, false, false)
        sprite(c, idx + fr, sx, sy, size, (px < e.x), (e.flash > 0f && !many))
        if (e.kind == 3) {
            val bw = r * 2f
            paint.style = Paint.Style.FILL
            paint.color = 0xFF000000.toInt()
            c.drawRect(sx - bw / 2, sy - size * 0.55f, sx + bw / 2, sy - size * 0.55f + 7f * d, paint)
            paint.color = 0xFFE53935.toInt()
            c.drawRect(
                sx - bw / 2, sy - size * 0.55f,
                sx - bw / 2 + bw * max(0f, e.hp / e.maxHp), sy - size * 0.55f + 7f * d, paint
            )
        }
    }

    private fun drawPlayer(c: Canvas, sx: Float, sy: Float) {
        val bob = if (moving) 0f else sin(clock * 3f) * 1.5f * d
        sprite(c, 36, sx, sy + 24f * d, 56f * d, false, false)
        if (state == 1 && hurtCd > 0f && ((clock * 20f).toInt() % 2 == 0)) return
        val fr = if (moving) ((clock * 10f).toInt() and 1) else 0
        sprite(c, heroIdx(hero, fr), sx, sy + bob, 64f * d, (faceX < 0f), false)
    }

    private fun drawOverlays(c: Canvas) {
        paint.style = Paint.Style.FILL
        val dusk = (sin(time * 0.03f) + 1f) / 2f * 0.25f
        paint.color = withAlpha(0xFF2A1B4D.toInt(), dusk)
        c.drawRect(0f, 0f, w, h, paint)
        c.drawRect(0f, 0f, w, h, vigPaint)
        if (flashScreen > 0f) {
            paint.color = withAlpha(0xFFFFFFFF.toInt(), flashScreen * 0.4f)
            c.drawRect(0f, 0f, w, h, paint)
        }
        if (state == 1 && hp / maxHp < 0.3f) {
            paint.color = withAlpha(0xFFB71C1C.toInt(), 0.12f + 0.1f * sin(clock * 6f))
            c.drawRect(0f, 0f, w, h, paint)
        }
        drawHud(c)

        // عصا التحكم
        if (joyActive && state == 1) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * d
            paint.color = 0x88FFFFFF.toInt()
            c.drawCircle(joyBaseX, joyBaseY, 60f * d, paint)
            paint.strokeWidth = 1.5f * d
            paint.color = 0x44FFFFFF
            c.drawCircle(joyBaseX, joyBaseY, 30f * d, paint)
            paint.style = Paint.Style.FILL
            val dx = joyX - joyBaseX
            val dy = joyY - joyBaseY
            val len = hypot(dx, dy)
            val m = min(len, 60f * d)
            val kx = if (len > 0f) joyBaseX + dx / len * m else joyBaseX
            val ky = if (len > 0f) joyBaseY + dy / len * m else joyBaseY
            circle(c, kx, ky, 24f * d, 0xAAFFFFFF.toInt())
            circle(c, kx, ky, 14f * d, 0x66FFC83D)
        }

        if (bossWarn > 0f && state == 1) {
            val a = 0.5f + 0.5f * sin(clock * 10f)
            txt(c, "الزعيم قادم!", w / 2f, h * 0.22f, 30f, withAlpha(0xFFFF5252.toInt(), a))
        }
        if (stageBanner > 0f) {
            val a = min(1f, stageBanner)
            txt(c, "المرحلة " + (curStage + 1), w / 2f, h * 0.3f, 34f, withAlpha(0xFFFFC83D.toInt(), a))
            txt(c, stageNames[curStage], w / 2f, h * 0.3f + 34f * d, 22f, withAlpha(0xFFFFFFFF.toInt(), a))
        }
    }

    private fun drawHud(c: Canvas) {
        val top = 30f * d
        paint.style = Paint.Style.FILL
        // شريط الخبرة
        paint.color = 0x66000000
        rect.set(12f * d, top, w - 12f * d, top + 10f * d)
        c.drawRoundRect(rect, 5f * d, 5f * d, paint)
        val frac = min(1f, xp.toFloat() / xpNeed)
        if (frac > 0.01f) {
            paint.color = 0xFF29D3E8.toInt()
            rect.set(12f * d, top, 12f * d + (w - 24f * d) * frac, top + 10f * d)
            c.drawRoundRect(rect, 5f * d, 5f * d, paint)
        }
        // شريط الصحة
        paint.color = 0x88000000.toInt()
        rect.set(12f * d, top + 20f * d, 12f * d + 170f * d, top + 40f * d)
        c.drawRoundRect(rect, 6f * d, 6f * d, paint)
        val hf = max(0f, hp / maxHp)
        if (hf > 0.01f) {
            paint.color = 0xFFE53935.toInt()
            rect.set(12f * d, top + 20f * d, 12f * d + 170f * d * hf, top + 40f * d)
            c.drawRoundRect(rect, 6f * d, 6f * d, paint)
            paint.color = 0x44FFFFFF
            rect.set(12f * d, top + 20f * d, 12f * d + 170f * d * hf, top + 29f * d)
            c.drawRoundRect(rect, 6f * d, 6f * d, paint)
        }
        txt(c, "${hp.toInt()} / ${maxHp.toInt()}", 12f * d + 85f * d, top + 35f * d, 12f, 0xFFFFFFFF.toInt())

        val m = time.toInt() / 60
        val s = time.toInt() % 60
        txt(c, String.format("%02d:%02d", m, s), w / 2f, top + 36f * d, 22f, 0xFFFFE082.toInt())
        txt(c, "مستوى $level", w - 60f * d, top + 36f * d, 16f, 0xFFFFFFFF.toInt())
        txt(c, "قتلى $kills", 12f * d + 85f * d, top + 62f * d, 15f, 0xFFFFFFFF.toInt())

        // زر الإيقاف المؤقت
        if (state == 1) {
            circle(c, w - 28f * d, 92f * d, 18f * d, 0x88000000.toInt())
            paint.color = 0xFFFFFFFF.toInt()
            c.drawRect(w - 28f * d - 6f * d, 92f * d - 7f * d, w - 28f * d - 2f * d, 92f * d + 7f * d, paint)
            c.drawRect(w - 28f * d + 2f * d, 92f * d - 7f * d, w - 28f * d + 6f * d, 92f * d + 7f * d, paint)
        }
    }

    private fun pyramid(c: Canvas, cx: Float, baseY: Float, hw: Float, hg: Float) {
        paint.style = Paint.Style.FILL
        paint.color = 0xFFD9993F.toInt()
        path.reset()
        path.moveTo(cx - hw, baseY)
        path.lineTo(cx, baseY - hg)
        path.lineTo(cx, baseY)
        path.close()
        c.drawPath(path, paint)
        paint.color = 0xFFA8702E.toInt()
        path.reset()
        path.moveTo(cx, baseY - hg)
        path.lineTo(cx + hw, baseY)
        path.lineTo(cx, baseY)
        path.close()
        c.drawPath(path, paint)
    }

    private fun dune(c: Canvas, baseY: Float, amp: Float, freq: Float, off: Float, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        path.reset()
        path.moveTo(0f, h)
        var xx = 0f
        while (xx <= w + 20f * d) {
            path.lineTo(xx, baseY + sin(xx / w * freq + off) * amp)
            xx += 20f * d
        }
        path.lineTo(w, h)
        path.close()
        c.drawPath(path, paint)
    }

    private fun drawMenuScene(c: Canvas) {
        paint.style = Paint.Style.FILL
        c.drawRect(0f, 0f, w, h, skyPaint)
        for (i in 0 until 40) {
            val x = (hash(i, 1) % 1000) / 1000f * w
            val y = (hash(i, 2) % 1000) / 1000f * h * 0.35f
            val a = 0.4f + 0.6f * sin(clock * 2f + i)
            circle(c, x, y, 1.3f * d, withAlpha(0xFFFFFFFF.toInt(), a))
        }
        circle(c, w * 0.75f, h * 0.38f, 60f * d, 0x33FFE082)
        circle(c, w * 0.75f, h * 0.38f, 40f * d, 0xFFFFD54F.toInt())
        pyramid(c, w * 0.22f, h * 0.52f, 80f * d, 105f * d)
        pyramid(c, w * 0.55f, h * 0.52f, 105f * d, 140f * d)
        pyramid(c, w * 0.88f, h * 0.52f, 50f * d, 66f * d)
        dune(c, h * 0.53f, h * 0.012f, 6f, 0f, 0xFFD9B873.toInt())
        dune(c, h * 0.6f, h * 0.015f, 5f, 2f, 0xFFC9A55F.toInt())
        // البطل المختار
        c.save()
        c.translate(w / 2f, h * 0.5f)
        c.scale(2.2f, 2.2f)
        drawPlayer(c, 0f, 0f)
        c.restore()
    }

    private fun drawMenu(c: Canvas) {
        txt(c, "حارس النيل", w / 2f, h * 0.15f, 56f, 0xFFFFC83D.toInt())
        txt(c, "نجُ من جحافل الموتى", w / 2f, h * 0.15f + 38f * d, 20f, 0xFFFFFFFF.toInt())
        txt(c, "أفضل نتيجة: $best", w * 0.28f, h * 0.27f, 16f, 0xFF29D3E8.toInt())
        txt(c, "العملات: $coins", w * 0.72f, h * 0.27f, 16f, 0xFFFFD54F.toInt())

        // بطاقات الأبطال
        for (i in 0..4) {
            menuCard(i)
            val unlocked = (unlockedMask and (1 shl i)) != 0
            paint.style = Paint.Style.FILL
            paint.color = if (unlocked) 0xEE2A3F6B.toInt() else 0xEE3A3A3A.toInt()
            c.drawRoundRect(rect, 14f * d, 14f * d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (hero == i) 4f * d else 1.5f * d
            paint.color = if (hero == i) 0xFFFFC83D.toInt() else 0x88FFFFFF.toInt()
            c.drawRoundRect(rect, 14f * d, 14f * d, paint)
            paint.style = Paint.Style.FILL
            txt(c, heroNames[i], rect.centerX(), rect.top + rect.height() * 0.38f, 11f, 0xFFFFFFFF.toInt())
            txt(c, heroDescs[i], rect.centerX(), rect.top + rect.height() * 0.64f, 9f, 0xFFB8C7E6.toInt())
            if (unlocked) {
                if (hero == i) txt(c, "مختار", rect.centerX(), rect.top + rect.height() * 0.88f, 10f, 0xFF66FF66.toInt())
            } else {
                txt(c, "مقفول: " + heroCost[i], rect.centerX(), rect.top + rect.height() * 0.88f, 10f, 0xFFFFD54F.toInt())
            }
        }

        // زر البدء
        startBtn()
        paint.style = Paint.Style.FILL
        val pulse = 0.85f + 0.15f * sin(clock * 3f)
        paint.color = withAlpha(0xFFE08A1E.toInt(), pulse)
        c.drawRoundRect(rect, 28f * d, 28f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * d
        paint.color = 0xFFFFE082.toInt()
        c.drawRoundRect(rect, 28f * d, 28f * d, paint)
        paint.style = Paint.Style.FILL
        txt(c, "ابدأ اللعب", rect.centerX(), rect.centerY() + 8f * d, 22f, 0xFFFFFFFF.toInt())

        shopBtn()
        paint.style = Paint.Style.FILL
        paint.color = 0xFF2A3F6B.toInt()
        c.drawRoundRect(rect, 28f * d, 28f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * d
        paint.color = 0xFFFFC83D.toInt()
        c.drawRoundRect(rect, 28f * d, 28f * d, paint)
        paint.style = Paint.Style.FILL
        txt(c, "المتجر", rect.centerX(), rect.centerY() + 7f * d, 17f, 0xFFFFFFFF.toInt())

        if (menuMsgT > 0f) {
            txt(c, menuMsg, w / 2f, h * 0.82f, 16f, 0xFFFF8A80.toInt())
        }
    }

    private fun drawShop(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0xE6101830.toInt()
        c.drawRect(0f, 0f, w, h, paint)
        txt(c, "المتجر", w / 2f, h * 0.09f, 38f, 0xFFFFC83D.toInt())
        txt(c, "العملات: $coins", w / 2f, h * 0.145f, 20f, 0xFFFFD54F.toInt())
        for (i in 0..4) {
            shopRect(i)
            paint.style = Paint.Style.FILL
            paint.color = 0xFF2A3F6B.toInt()
            c.drawRoundRect(rect, 14f * d, 14f * d, paint)
            paint.color = upColors[i]
            c.drawRoundRect(rect.left, rect.top, rect.left + 10f * d, rect.bottom, 5f * d, 5f * d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * d
            paint.color = 0x88FFFFFF.toInt()
            c.drawRoundRect(rect, 14f * d, 14f * d, paint)
            paint.style = Paint.Style.FILL
            val cx = rect.centerX()
            txt(c, shopNames[i], cx, rect.top + rect.height() * 0.42f, 19f, 0xFFFFFFFF.toInt())
            txt(c, shopDescs[i], cx, rect.top + rect.height() * 0.76f, 13f, 0xFFB8C7E6.toInt())
            txt(c, shopLv[i].toString() + "/5", rect.left + rect.width() * 0.13f, rect.centerY() + 6f * d, 16f, 0xFFFFD54F.toInt())
            val priceText = if (shopLv[i] >= 5) "أقصى" else shopPrice(i).toString()
            txt(c, priceText, rect.right - rect.width() * 0.12f, rect.centerY() + 6f * d, 16f, 0xFFFFD54F.toInt())
        }
        backBtn()
        paint.style = Paint.Style.FILL
        paint.color = 0xFF8E2424.toInt()
        c.drawRoundRect(rect, 24f * d, 24f * d, paint)
        txt(c, "رجوع", rect.centerX(), rect.centerY() + 8f * d, 22f, 0xFFFFFFFF.toInt())
        if (menuMsgT > 0f) {
            txt(c, menuMsg, w / 2f, h * 0.865f, 15f, 0xFFFF8A80.toInt())
        }
    }

    private fun drawLevelUp(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0xBB000000.toInt()
        c.drawRect(0f, 0f, w, h, paint)
        txt(c, "ارتقيت! اختر قوة", w / 2f, h * 0.2f, 34f, 0xFFFFC83D.toInt())
        for (i in 0..2) {
            cardRect(i)
            val id = choices[i]
            paint.style = Paint.Style.FILL
            paint.color = 0xFF2A3F6B.toInt()
            c.drawRoundRect(rect, 16f * d, 16f * d, paint)
            paint.color = upColors[id]
            c.drawRoundRect(rect.left, rect.top, rect.left + 12f * d, rect.bottom, 6f * d, 6f * d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * d
            paint.color = 0xFFFFC83D.toInt()
            c.drawRoundRect(rect, 16f * d, 16f * d, paint)
            paint.style = Paint.Style.FILL
            txt(c, upNames[id], rect.centerX(), rect.centerY() - 6f * d, 24f, 0xFFFFFFFF.toInt())
            txt(c, upDescs[id], rect.centerX(), rect.centerY() + 24f * d, 15f, 0xFFB8C7E6.toInt())
        }
    }

    private fun drawPause(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0xCC000000.toInt()
        c.drawRect(0f, 0f, w, h, paint)
        txt(c, "إيقاف مؤقت", w / 2f, h * 0.3f, 38f, 0xFFFFC83D.toInt())
        rect.set(w * 0.2f, h * 0.42f, w * 0.8f, h * 0.42f + 56f * d)
        paint.color = 0xFF2E7D32.toInt()
        c.drawRoundRect(rect, 24f * d, 24f * d, paint)
        txt(c, "متابعة", rect.centerX(), rect.centerY() + 8f * d, 22f, 0xFFFFFFFF.toInt())
        rect.set(w * 0.2f, h * 0.52f, w * 0.8f, h * 0.52f + 56f * d)
        paint.color = 0xFF8E2424.toInt()
        c.drawRoundRect(rect, 24f * d, 24f * d, paint)
        txt(c, "القائمة الرئيسية", rect.centerX(), rect.centerY() + 8f * d, 22f, 0xFFFFFFFF.toInt())
    }

    private fun drawGameOver(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0xCC3A0A0A.toInt()
        c.drawRect(0f, 0f, w, h, paint)
        txt(c, if (victory) "النصر لحارس النيل!" else "هلكت يا حارس", w / 2f, h * 0.25f, 46f, if (victory) 0xFFFFD54F.toInt() else 0xFFFF6B6B.toInt())
        txt(c, "النتيجة: $score", w / 2f, h * 0.36f, 28f, 0xFFFFFFFF.toInt())
        txt(c, "أفضل نتيجة: $best", w / 2f, h * 0.42f, 20f, 0xFF29D3E8.toInt())
        txt(c, "قتلى: $kills   —   مستوى: $level", w / 2f, h * 0.48f, 18f, 0xFFDDDDDD.toInt())
        txt(c, "عملات: +$coinsEarned  (المجموع $coins)", w / 2f, h * 0.55f, 20f, 0xFFFFD54F.toInt())
        if (deadTimer > 0.8f) {
            val a = ((sin(clock * 3f) + 1f) / 2f * 155f + 100f).toInt()
            txt(c, "المس الشاشة للعب مرة أخرى", w / 2f, h * 0.68f, 24f, (a shl 24) or 0xFFFFFF)
            txt(c, "المس هنا للقائمة الرئيسية", w / 2f, h * 0.82f, 18f, 0xFFCCCCCC.toInt())
        }
    }
}
