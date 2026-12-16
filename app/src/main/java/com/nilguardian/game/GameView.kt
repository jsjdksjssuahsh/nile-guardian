package com.nilguardian.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable {

    // kind: 0 جعران, 1 مومياء, 2 جندي أنوبيس, 3 زعيم
    private class Enemy(
        var x: Float, var y: Float, var hp: Float, val maxHp: Float,
        val speed: Float, val r: Float, val dmg: Float, val kind: Int
    ) {
        var flash = 0f
        val phase = Random.nextFloat() * 6.28f
    }

    private class Bullet(
        var x: Float, var y: Float, val vx: Float, val vy: Float,
        var life: Float, val dmg: Float, val pierce: Int
    ) {
        var hits = 0
        val hitSet = HashSet<Enemy>()
    }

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
            try {
                tr.stop()
                tr.reloadStaticData()
                tr.play()
            } catch (e: Exception) {
            }
        }
    }

    private val d = resources.displayMetrics.density
    private val prefs = context.getSharedPreferences("nile_guardian", Context.MODE_PRIVATE)
    private val sfx = Sfx()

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

    // ---- حالة اللعبة ----
    // 0 قائمة، 1 لعب، 2 اختيار قوة، 3 نهاية
    private var state = 0
    private var clock = 0f
    private var time = 0f
    private var kills = 0
    private var deadTimer = 0f
    private var score = 0
    private var best = prefs.getInt("best", 0)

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

    private var fireTimer = 0f
    private var spawnTimer = 0f
    private var nextBoss = 80f
    private var bossCount = 0

    private var shake = 0f
    private var flashScreen = 0f
    private var bossWarn = 0f

    private val enemies = ArrayList<Enemy>()
    private val bullets = ArrayList<Bullet>()
    private val gems = ArrayList<Gem>()
    private val particles = ArrayList<Particle>()
    private val texts = ArrayList<FloatText>()
    private val bolts = ArrayList<Bolt>()
    private val choices = IntArray(3)

    private val upNames = arrayOf(
        "قوة رع", "سرعة حورس", "خطوات أنوبيس", "سهم إضافي",
        "بركة النيل", "مغناطيس العنخ", "سهم نافذ", "جعران حامي", "صاعقة رع"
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
        "صواعق تضرب الأعداء القريبين"
    )
    private val upColors = intArrayOf(
        0xFFE53935.toInt(), 0xFFFFB300.toInt(), 0xFF8E24AA.toInt(),
        0xFF43A047.toInt(), 0xFF29B6F6.toInt(), 0xFF26C6DA.toInt(),
        0xFFFF7043.toInt(), 0xFF1ABC9C.toInt(), 0xFFFFF176.toInt()
    )

    init {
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
            val c: Canvas? = try {
                holder.lockCanvas()
            } catch (e: Exception) {
                null
            }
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
        if (particles.size > 350) return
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
        if (texts.size < 50) texts.add(FloatText(x, y, s, 0.7f, color))
    }

    private fun enemyColor(kind: Int): Int = when (kind) {
        0 -> 0xFF1ABC9C.toInt()
        1 -> 0xFFEADFC8.toInt()
        2 -> 0xFF8E44AD.toInt()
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
        fireTimer = 0f; spawnTimer = 0.5f
        nextBoss = 80f; bossCount = 0
        time = 0f; kills = 0
        shake = 0f; flashScreen = 0f; bossWarn = 0f
        moving = false; faceX = 1f
        enemies.clear(); bullets.clear(); gems.clear()
        particles.clear(); texts.clear(); bolts.clear()
    }

    private fun update(dt: Float) {
        clock += dt
        shake = max(0f, shake - dt * 2f)
        flashScreen = max(0f, flashScreen - dt * 2f)
        bossWarn = max(0f, bossWarn - dt)
        val hasTap = tapPending
        tapPending = false
        val tx = tapX
        val ty = tapY
        when (state) {
            0 -> if (hasTap) {
                resetGame(); state = 1
            }
            3 -> {
                deadTimer += dt
                if (hasTap && deadTimer > 0.8f) {
                    resetGame(); state = 1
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
            1 -> play(dt)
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
        val all = (0..8).toMutableList()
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
        }
    }

    private fun spawnEnemy() {
        val ang = Random.nextFloat() * 6.2832f
        val dist = max(w, h) * 0.65f
        val ex = px + cos(ang) * dist
        val ey = py + sin(ang) * dist
        val scale = 1f + time / 60f
        val spd = 1f + min(time, 300f) / 500f
        val roll = Random.nextFloat()
        when {
            roll < 0.35f -> enemies.add(Enemy(ex, ey, 6f * scale, 6f * scale, 95f * d * spd, 9f * d, 6f, 0))
            roll < 0.85f -> enemies.add(Enemy(ex, ey, 14f * scale, 14f * scale, 60f * d * spd, 14f * d, 10f, 1))
            else -> enemies.add(Enemy(ex, ey, 30f * scale, 30f * scale, 45f * d * spd, 18f * d, 15f, 2))
        }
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
        if (gems.size > 400) gems.removeAt(0)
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
                if (kotlin.math.abs(dx) > 4f * d) faceX = dx / len
            }
        }

        // ظهور الأعداء
        spawnTimer -= dt
        if (spawnTimer <= 0f) {
            spawnTimer = max(0.25f, 1.1f - time * 0.006f)
            val n = 1 + (time / 45f).toInt()
            if (enemies.size < 220) repeat(n) { spawnEnemy() }
        }
        if (time >= nextBoss) {
            nextBoss += 80f
            spawnBoss()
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
                if (b.hitSet.contains(e)) continue
                if (hypot(e.x - b.x, e.y - b.y) < e.r + 5f * d) {
                    e.hp -= b.dmg
                    e.flash = 0.08f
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
            if (dist > 1f) {
                e.x += dx / dist * e.speed * dt
                e.y += dy / dist * e.speed * dt
            }
            if (dist < e.r + 14f * d && hurtCd <= 0f) {
                hp -= e.dmg
                hurtCd = 0.6f
                shake = max(shake, 0.5f)
                burst(px, py, 0xFFE53935.toInt(), 8, 150f)
                sfx.play("hurt", 150L)
            }
            if (e.hp <= 0f) {
                kills++
                dropGems(e)
                burst(e.x, e.y, enemyColor(e.kind), if (e.kind == 3) 40 else 10, 200f)
                sfx.play("kill", 60L)
                if (e.kind == 3) shake = max(shake, 0.8f)
                eit.remove()
            } else if (dist > far && e.kind != 3) {
                eit.remove()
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

        // الموت
        if (hp <= 0f) {
            hp = 0f
            score = kills * 10 + time.toInt()
            if (score > best) {
                best = score
                prefs.edit().putInt("best", best).apply()
            }
            deadTimer = 0f
            sfx.play("die", 0L)
            shake = 0.8f
            state = 3
        }
    }

    // ================= الرسم =================
    private fun drawGame(c: Canvas) {
        ensureShaders()
        if (state == 0) {
            drawMenuScene(c)
            drawMenu(c)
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
        }
    }

    private fun drawDecor(c: Canvas, type: Int, x: Float, y: Float) {
        paint.style = Paint.Style.FILL
        paint.color = 0x33000000
        c.drawOval(x - 14f * d, y - 3f * d, x + 14f * d, y + 5f * d, paint)
        when (type) {
            0 -> {
                circle(c, x, y - 4f * d, 10f * d, 0xFF8D8478.toInt())
                circle(c, x - 3f * d, y - 7f * d, 5f * d, 0xFFA8A092.toInt())
            }
            1 -> {
                line(c, x, y, x + 4f * d, y - 30f * d, 4f * d, 0xFF7B4F2A.toInt())
                for (i in 0..4) {
                    val a = i * 1.2566f - 1.57f
                    line(
                        c, x + 4f * d, y - 30f * d,
                        x + 4f * d + cos(a) * 20f * d, y - 30f * d + sin(a) * 10f * d + 4f * d,
                        5f * d, 0xFF2E7D32.toInt()
                    )
                }
            }
            else -> {
                paint.color = 0xFFC9A66B.toInt()
                c.drawRect(x - 6f * d, y - 26f * d, x + 6f * d, y, paint)
                paint.color = 0xFFA8854C.toInt()
                c.drawRect(x - 8f * d, y - 30f * d, x + 8f * d, y - 26f * d, paint)
                paint.color = 0xFF8C6B38.toInt()
                c.drawRect(x + 2f * d, y - 26f * d, x + 6f * d, y, paint)
            }
        }
    }

    private fun drawWorld(c: Canvas) {
        c.drawColor(0xFFDCB878.toInt())
        val camX = px - w / 2f
        val camY = py - h / 2f
        val g = 90f * d
        val gx0 = floor(camX / g).toInt()
        val gy0 = floor(camY / g).toInt()
        val nx = (w / g).toInt() + 2
        val ny = (h / g).toInt() + 3

        // أرضية
        paint.style = Paint.Style.FILL
        for (i in 0..nx) {
            for (j in 0..ny) {
                val gx = gx0 + i
                val gy = gy0 + j
                if (((gx + gy) and 1) == 0) {
                    paint.color = 0xFFD2AC66.toInt()
                    val sx = gx * g - camX
                    val sy = gy * g - camY
                    c.drawRect(sx, sy, sx + g, sy + g, paint)
                }
            }
        }
        // زينة (نخيل، صخور، أعمدة)
        for (i in 0..nx) {
            for (j in 0..ny) {
                val gx = gx0 + i
                val gy = gy0 + j
                val hs = hash(gx, gy)
                if (hs % 9 == 0) {
                    val t = (hs / 9) % 3
                    val ox = ((hs / 27) % 100) / 100f * g * 0.8f + g * 0.1f
                    val oy = ((hs / 2700) % 100) / 100f * g * 0.8f + g * 0.1f
                    drawDecor(c, t, gx * g - camX + ox, gy * g - camY + oy)
                }
            }
        }

        // الجواهر
        for (gm in gems) {
            val x = gm.x - camX
            val y = gm.y - camY
            if (gm.value == 0) {
                circle(c, x, y, 9f * d, 0x55FF5252)
                circle(c, x, y, 6f * d, 0xFFE53935.toInt())
                line(c, x - 3f * d, y, x + 3f * d, y, 2f * d, 0xFFFFFFFF.toInt())
                line(c, x, y - 3f * d, x, y + 3f * d, 2f * d, 0xFFFFFFFF.toInt())
            } else {
                val col = when (gm.value) {
                    1 -> 0xFF29D3E8.toInt()
                    2 -> 0xFF66BB6A.toInt()
                    3 -> 0xFFFFA726.toInt()
                    else -> 0xFFAB47BC.toInt()
                }
                circle(c, x, y, 8f * d, withAlpha(col, 0.3f))
                paint.style = Paint.Style.FILL
                paint.color = col
                path.reset()
                path.moveTo(x, y - 7f * d)
                path.lineTo(x + 5f * d, y)
                path.lineTo(x, y + 7f * d)
                path.lineTo(x - 5f * d, y)
                path.close()
                c.drawPath(path, paint)
                circle(c, x - 1f * d, y - 2f * d, 1.5f * d, 0xCCFFFFFF.toInt())
            }
        }

        // الجعارين الحامية
        if (orbCount > 0) {
            for (i in 0 until orbCount) {
                val a = orbAngle + i * 6.2832f / orbCount
                val x = px + cos(a) * 90f * d - camX
                val y = py + sin(a) * 90f * d - camY
                circle(c, x, y, 14f * d, 0x4426C6A8)
                circle(c, x, y, 9f * d, 0xFF1ABC9C.toInt())
                circle(c, x - 2f * d, y - 3f * d, 3f * d, 0xCCFFFFFF.toInt())
                line(c, x, y - 9f * d, x, y + 9f * d, 1.5f * d, 0xFF0B5E50.toInt())
            }
        }

        // الأعداء
        for (e in enemies) drawEnemy(c, e, camX, camY)

        // الطلقات
        for (b in bullets) {
            val bx = b.x - camX
            val by = b.y - camY
            val a = atan2(b.vy, b.vx)
            for (k in 1..3) {
                circle(
                    c, bx - cos(a) * k * 5f * d, by - sin(a) * k * 5f * d,
                    (5f - k) * d, withAlpha(0xFFFF9800.toInt(), 0.5f - k * 0.12f)
                )
            }
            circle(c, bx, by, 8f * d, 0x66FFB300)
            circle(c, bx, by, 5f * d, 0xFFFFE082.toInt())
            circle(c, bx, by, 2.5f * d, 0xFFFFFFFF.toInt())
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

        // الجسيمات
        for (p in particles) {
            circle(
                c, p.x - camX, p.y - camY, p.size * (0.4f + 0.6f * p.life / p.maxLife),
                withAlpha(p.color, p.life / p.maxLife)
            )
        }

        // أرقام الضرر
        for (t in texts) {
            txt(c, t.text, t.x - camX, t.y - camY, 14f, withAlpha(t.color, t.life / 0.7f))
        }
    }

    private fun drawEnemy(c: Canvas, e: Enemy, camX: Float, camY: Float) {
        val sx = e.x - camX
        val sy = e.y - camY
        if (sx < -100f * d || sx > w + 100f * d || sy < -100f * d || sy > h + 100f * d) return
        val ang = atan2(py - e.y, px - e.x)
        val ca = cos(ang)
        val sa = sin(ang)
        val r = e.r
        paint.style = Paint.Style.FILL
        paint.color = 0x33000000
        c.drawOval(sx - r, sy + r * 0.6f, sx + r, sy + r * 1.1f, paint)

        when (e.kind) {
            0 -> {
                val sw = sin(clock * 16f + e.phase) * r * 0.35f
                val leg = 0xFF063B3A.toInt()
                for (i in -1..1) {
                    line(c, sx - r * 0.5f, sy + i * r * 0.45f, sx - r * 1.2f, sy + i * r * 0.6f + sw, 2f * d, leg)
                    line(c, sx + r * 0.5f, sy + i * r * 0.45f, sx + r * 1.2f, sy + i * r * 0.6f - sw, 2f * d, leg)
                }
                circle(c, sx, sy, r, 0xFF0E7C7B.toInt())
                circle(c, sx - r * 0.3f, sy - r * 0.3f, r * 0.35f, 0x5546D6D3)
                line(c, sx, sy - r, sx, sy + r, 1.5f * d, leg)
                circle(c, sx + ca * r * 0.9f, sy + sa * r * 0.9f, r * 0.45f, leg)
                circle(c, sx + ca * r * 1.05f - sa * r * 0.2f, sy + sa * r * 1.05f + ca * r * 0.2f, r * 0.12f, 0xFFFFFFFF.toInt())
                circle(c, sx + ca * r * 1.05f + sa * r * 0.2f, sy + sa * r * 1.05f - ca * r * 0.2f, r * 0.12f, 0xFFFFFFFF.toInt())
            }
            1 -> {
                val arm = 0xFFD7C9A5.toInt()
                line(
                    c, sx - sa * r * 0.6f, sy + ca * r * 0.6f,
                    sx + ca * r * 1.5f - sa * r * 0.5f, sy + sa * r * 1.5f + ca * r * 0.5f, 3f * d, arm
                )
                line(
                    c, sx + sa * r * 0.6f, sy - ca * r * 0.6f,
                    sx + ca * r * 1.5f + sa * r * 0.5f, sy + sa * r * 1.5f - ca * r * 0.5f, 3f * d, arm
                )
                circle(c, sx, sy, r, 0xFFEADFC8.toInt())
                for (i in -1..1) {
                    line(
                        c, sx - r * 0.9f, sy + i * r * 0.45f - r * 0.15f,
                        sx + r * 0.9f, sy + i * r * 0.45f + r * 0.15f, 2f * d, 0xFF8D7B5A.toInt()
                    )
                }
                val ex = sx + ca * r * 0.4f
                val ey = sy + sa * r * 0.4f
                circle(c, ex - sa * r * 0.28f, ey + ca * r * 0.28f, r * 0.25f, 0x55FF1744)
                circle(c, ex + sa * r * 0.28f, ey - ca * r * 0.28f, r * 0.25f, 0x55FF1744)
                circle(c, ex - sa * r * 0.28f, ey + ca * r * 0.28f, r * 0.13f, 0xFFFF1744.toInt())
                circle(c, ex + sa * r * 0.28f, ey - ca * r * 0.28f, r * 0.13f, 0xFFFF1744.toInt())
            }
            2 -> {
                circle(c, sx, sy, r, 0xFF5B2A86.toInt())
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3f * d
                paint.color = 0xFFFFC83D.toInt()
                c.drawCircle(sx, sy, r * 0.75f, paint)
                paint.style = Paint.Style.FILL
                val hx = sx + ca * r * 0.9f
                val hy = sy + sa * r * 0.9f
                circle(c, hx, hy, r * 0.55f, 0xFF2B1240.toInt())
                paint.color = 0xFF2B1240.toInt()
                for (sg in intArrayOf(-1, 1)) {
                    path.reset()
                    path.moveTo(hx + sg * r * 0.45f, hy - r * 0.2f)
                    path.lineTo(hx + sg * r * 0.25f, hy - r * 1.1f)
                    path.lineTo(hx + sg * r * 0.05f, hy - r * 0.3f)
                    path.close()
                    c.drawPath(path, paint)
                }
                circle(c, hx - r * 0.2f, hy - r * 0.05f, r * 0.12f, 0xFFFFEB3B.toInt())
                circle(c, hx + r * 0.2f, hy - r * 0.05f, r * 0.12f, 0xFFFFEB3B.toInt())
            }
            else -> {
                val pulse = 1.35f + 0.08f * sin(clock * 5f)
                circle(c, sx, sy, r * pulse, 0x33FF1744)
                val arm = 0xFF7A1424.toInt()
                line(
                    c, sx - sa * r * 0.7f, sy + ca * r * 0.7f,
                    sx + ca * r * 1.4f - sa * r * 0.6f, sy + sa * r * 1.4f + ca * r * 0.6f, 6f * d, arm
                )
                line(
                    c, sx + sa * r * 0.7f, sy - ca * r * 0.7f,
                    sx + ca * r * 1.4f + sa * r * 0.6f, sy + sa * r * 1.4f - ca * r * 0.6f, 6f * d, arm
                )
                circle(c, sx, sy, r, 0xFF9B1B30.toInt())
                paint.style = Paint.Style.FILL
                paint.color = 0xFFFFC83D.toInt()
                path.reset()
                path.moveTo(sx - r * 0.7f, sy - r * 0.6f)
                path.lineTo(sx - r * 0.4f, sy - r * 1.4f)
                path.lineTo(sx, sy - r * 0.8f)
                path.lineTo(sx + r * 0.4f, sy - r * 1.4f)
                path.lineTo(sx + r * 0.7f, sy - r * 0.6f)
                path.close()
                c.drawPath(path, paint)
                circle(c, sx - r * 0.3f, sy - r * 0.1f, r * 0.16f, 0xFFFFEB3B.toInt())
                circle(c, sx + r * 0.3f, sy - r * 0.1f, r * 0.16f, 0xFFFFEB3B.toInt())
                circle(c, sx - r * 0.3f, sy - r * 0.1f, r * 0.07f, 0xFF000000.toInt())
                circle(c, sx + r * 0.3f, sy - r * 0.1f, r * 0.07f, 0xFF000000.toInt())
                val bw = r * 2f
                paint.color = 0xFF000000.toInt()
                c.drawRect(sx - bw / 2, sy - r * 1.8f, sx + bw / 2, sy - r * 1.62f, paint)
                paint.color = 0xFFE53935.toInt()
                c.drawRect(
                    sx - bw / 2, sy - r * 1.8f,
                    sx - bw / 2 + bw * max(0f, e.hp / e.maxHp), sy - r * 1.62f, paint
                )
            }
        }
        if (e.flash > 0f) circle(c, sx, sy, r, 0x99FFFFFF.toInt())
    }

    private fun drawPlayer(c: Canvas, sx: Float, sy: Float) {
        val bob = if (moving) sin(clock * 14f) * 2f * d else sin(clock * 3f) * 1f * d
        paint.style = Paint.Style.FILL
        paint.color = 0x44000000
        c.drawOval(sx - 16f * d, sy + 14f * d, sx + 16f * d, sy + 24f * d, paint)
        if (state == 1 && hurtCd > 0f && ((clock * 20f).toInt() % 2 == 0)) return
        val side = if (faceX >= 0f) 1f else -1f
        val sway = -side * 4f * d + sin(clock * 6f) * 2f * d

        // عصا العنخ
        line(c, sx + side * 14f * d, sy - 12f * d + bob, sx + side * 14f * d, sy + 18f * d + bob, 2.5f * d, 0xFFFFC83D.toInt())
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f * d
        paint.color = 0xFFFFC83D.toInt()
        c.drawCircle(sx + side * 14f * d, sy - 15f * d + bob, 3.5f * d, paint)
        paint.style = Paint.Style.FILL

        // العباءة
        paint.color = 0xFF1F3C88.toInt()
        path.reset()
        path.moveTo(sx - 10f * d, sy - 6f * d + bob)
        path.lineTo(sx + 10f * d, sy - 6f * d + bob)
        path.lineTo(sx + 14f * d + sway, sy + 20f * d)
        path.lineTo(sx - 14f * d + sway, sy + 20f * d)
        path.close()
        c.drawPath(path, paint)

        // الثوب
        paint.color = 0xFFF5E6C8.toInt()
        rect.set(sx - 9f * d, sy - 8f * d + bob, sx + 9f * d, sy + 16f * d)
        c.drawRoundRect(rect, 5f * d, 5f * d, paint)
        paint.color = 0xFFFFC83D.toInt()
        c.drawRect(sx - 9f * d, sy + 4f * d + bob, sx + 9f * d, sy + 8f * d + bob, paint)
        c.drawOval(sx - 11f * d, sy - 10f * d + bob, sx + 11f * d, sy - 3f * d + bob, paint)

        // غطاء الرأس (نمس)
        paint.color = 0xFF2E86DE.toInt()
        path.reset()
        path.moveTo(sx - 8f * d, sy - 27f * d + bob)
        path.lineTo(sx + 8f * d, sy - 27f * d + bob)
        path.lineTo(sx + 12f * d, sy - 5f * d + bob)
        path.lineTo(sx - 12f * d, sy - 5f * d + bob)
        path.close()
        c.drawPath(path, paint)
        for (i in 0..2) {
            val y = sy - 20f * d + i * 5f * d + bob
            line(c, sx - 11f * d, y, sx - 6f * d, y, 1.5f * d, 0xFFFFC83D.toInt())
            line(c, sx + 6f * d, y, sx + 11f * d, y, 1.5f * d, 0xFFFFC83D.toInt())
        }

        // الوجه
        val fx = sx + side * 1f * d
        circle(c, fx, sy - 16f * d + bob, 7f * d, 0xFFC68642.toInt())
        circle(c, fx - 2.5f * d + side * 1f * d, sy - 17f * d + bob, 1.3f * d, 0xFF1B2A49.toInt())
        circle(c, fx + 2.5f * d + side * 1f * d, sy - 17f * d + bob, 1.3f * d, 0xFF1B2A49.toInt())
        line(c, sx - 8f * d, sy - 24f * d + bob, sx + 8f * d, sy - 24f * d + bob, 2.5f * d, 0xFFFFC83D.toInt())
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
        // نجوم
        for (i in 0 until 40) {
            val x = (hash(i, 1) % 1000) / 1000f * w
            val y = (hash(i, 2) % 1000) / 1000f * h * 0.45f
            val a = 0.4f + 0.6f * sin(clock * 2f + i)
            circle(c, x, y, 1.3f * d, withAlpha(0xFFFFFFFF.toInt(), a))
        }
        // الشمس
        circle(c, w * 0.72f, h * 0.55f, 70f * d, 0x33FFE082)
        circle(c, w * 0.72f, h * 0.55f, 46f * d, 0xFFFFD54F.toInt())
        // الأهرامات
        pyramid(c, w * 0.25f, h * 0.7f, 90f * d, 120f * d)
        pyramid(c, w * 0.6f, h * 0.7f, 120f * d, 160f * d)
        pyramid(c, w * 0.85f, h * 0.7f, 60f * d, 80f * d)
        // الكثبان
        dune(c, h * 0.72f, h * 0.015f, 6f, 0f, 0xFFD9B873.toInt())
        dune(c, h * 0.8f, h * 0.02f, 5f, 2f, 0xFFC9A55F.toInt())
        // الحارس
        c.save()
        c.translate(w / 2f, h * 0.66f)
        c.scale(2.2f, 2.2f)
        drawPlayer(c, 0f, 0f)
        c.restore()
    }

    private fun drawMenu(c: Canvas) {
        txt(c, "حارس النيل", w / 2f, h * 0.2f, 56f, 0xFFFFC83D.toInt())
        txt(c, "نجُ من جحافل الموتى", w / 2f, h * 0.2f + 40f * d, 20f, 0xFFFFFFFF.toInt())
        txt(c, "أفضل نتيجة: $best", w / 2f, h * 0.33f, 22f, 0xFF29D3E8.toInt())
        val a = ((sin(clock * 3f) + 1f) / 2f * 155f + 100f).toInt()
        txt(c, "المس الشاشة للبدء", w / 2f, h * 0.88f, 26f, (a shl 24) or 0xFFFFFF)
        txt(c, "اسحب بإصبعك للتحرك — الهجوم تلقائي", w / 2f, h * 0.93f, 15f, 0xFFFFFFFF.toInt())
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
            txt(c, upDescs[id], rect.centerX(), rect.centerY() + 24f * d, 16f, 0xFFB8C7E6.toInt())
        }
    }

    private fun drawGameOver(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0xCC3A0A0A.toInt()
        c.drawRect(0f, 0f, w, h, paint)
        txt(c, "هلكت يا حارس", w / 2f, h * 0.3f, 46f, 0xFFFF6B6B.toInt())
        txt(c, "النتيجة: $score", w / 2f, h * 0.42f, 28f, 0xFFFFFFFF.toInt())
        txt(c, "أفضل نتيجة: $best", w / 2f, h * 0.48f, 20f, 0xFF29D3E8.toInt())
        txt(c, "قتلى: $kills   —   مستوى: $level", w / 2f, h * 0.54f, 18f, 0xFFDDDDDD.toInt())
        if (deadTimer > 0.8f) {
            val a = ((sin(clock * 3f) + 1f) / 2f * 155f + 100f).toInt()
            txt(c, "المس الشاشة للعب مرة أخرى", w / 2f, h * 0.68f, 24f, (a shl 24) or 0xFFFFFF)
        }
    }
}
