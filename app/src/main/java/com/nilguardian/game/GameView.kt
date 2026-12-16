package com.nilguardian.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class GameView(context: Context) : SurfaceView(context), SurfaceHolder.Callback, Runnable {

    // kind: 0 جعران, 1 مومياء, 2 جندي, 3 زعيم
    private class Enemy(
        var x: Float, var y: Float, var hp: Float, val maxHp: Float,
        val speed: Float, val r: Float, val dmg: Float, val kind: Int
    )

    private class Bullet(
        var x: Float, var y: Float, val vx: Float, val vy: Float,
        var life: Float, val dmg: Float, val pierce: Int
    ) {
        var hits = 0
        val hitSet = HashSet<Enemy>()
    }

    private class Gem(var x: Float, var y: Float, val value: Int)

    private val d = resources.displayMetrics.density
    private val prefs = context.getSharedPreferences("nile_guardian", Context.MODE_PRIVATE)

    private var thread: Thread? = null
    @Volatile private var running = false
    @Volatile private var w = 1080f
    @Volatile private var h = 1920f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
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

    private var dmgMul = 1f
    private var fireRate = 1.2f
    private var speedMul = 1f
    private var projCount = 1
    private var pierce = 0
    private var magnet = 70f
    private var orbCount = 0
    private var orbAngle = 0f

    private var fireTimer = 0f
    private var spawnTimer = 0f
    private var nextBoss = 80f
    private var bossCount = 0

    private val enemies = ArrayList<Enemy>()
    private val bullets = ArrayList<Bullet>()
    private val gems = ArrayList<Gem>()
    private val choices = IntArray(3)

    private val upNames = arrayOf(
        "قوة رع", "سرعة حورس", "خطوات أنوبيس", "سهم إضافي",
        "بركة النيل", "مغناطيس العنخ", "سهم نافذ", "جعران حامي"
    )
    private val upDescs = arrayOf(
        "ضرر الطلقات +25%",
        "سرعة الإطلاق +20%",
        "سرعة الحركة +12%",
        "طلقة إضافية في كل هجمة",
        "صحة قصوى +25 وعلاج 50%",
        "نطاق جذب الجواهر +40%",
        "الطلقة تخترق عدوًا إضافيًا",
        "جعران يدور حولك ويصيب الأعداء"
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
                    draw(c)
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

    // ================= المنطق =================
    private fun resetGame() {
        px = 0f; py = 0f
        hp = 100f; maxHp = 100f; hurtCd = 0f
        level = 1; xp = 0; xpNeed = 5
        dmgMul = 1f; fireRate = 1.2f; speedMul = 1f
        projCount = 1; pierce = 0; magnet = 70f
        orbCount = 0; orbAngle = 0f
        fireTimer = 0f; spawnTimer = 0.5f
        nextBoss = 80f; bossCount = 0
        time = 0f; kills = 0
        enemies.clear(); bullets.clear(); gems.clear()
    }

    private fun update(dt: Float) {
        clock += dt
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
        val all = (0..7).toMutableList()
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
    }

    private fun dropGems(e: Enemy) {
        if (e.kind == 3) {
            repeat(8) {
                gems.add(
                    Gem(
                        e.x + (Random.nextFloat() - 0.5f) * 60f * d,
                        e.y + (Random.nextFloat() - 0.5f) * 60f * d, 5
                    )
                )
            }
        } else {
            val v = when (e.kind) {
                0 -> 1
                1 -> 2
                else -> 3
            }
            gems.add(Gem(e.x, e.y, v))
        }
    }

    private fun play(dt: Float) {
        if (xp >= xpNeed) {
            xp -= xpNeed
            level++
            xpNeed = 4 + level * 3
            startLevelUp()
            return
        }
        time += dt
        hurtCd = max(0f, hurtCd - dt)

        // حركة اللاعب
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
                for (i in 0 until projCount) {
                    val a = base + (i - (projCount - 1) / 2f) * 0.18f
                    bullets.add(
                        Bullet(
                            px, py, cos(a) * 420f * d, sin(a) * 420f * d,
                            1.2f, 8f * dmgMul, pierce
                        )
                    )
                }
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
                    b.hitSet.add(e)
                    b.hits++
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
                    }
                }
            }
        }

        // الأعداء
        val far = max(w, h) * 1.6f
        val eit = enemies.iterator()
        while (eit.hasNext()) {
            val e = eit.next()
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
            }
            if (e.hp <= 0f) {
                kills++
                dropGems(e)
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
                xp += g.value
                git.remove()
            }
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
            state = 3
        }
    }

    // ================= الرسم =================
    private fun txt(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int) {
        textPaint.textSize = size * d
        textPaint.color = color
        c.drawText(s, x, y, textPaint)
    }

        override fun draw(c: Canvas) {
        c.drawColor(0xFFD9B873.toInt())
        val camX = px - w / 2f
        val camY = py - h / 2f

        // أرضية رملية
        val g = 90f * d
        paint.style = Paint.Style.FILL
        paint.color = 0xFFD0AA62.toInt()
        val gx0 = floor(camX / g).toInt()
        val gy0 = floor(camY / g).toInt()
        val nx = (w / g).toInt() + 2
        val ny = (h / g).toInt() + 2
        for (i in 0..nx) {
            for (j in 0..ny) {
                val gx = gx0 + i
                val gy = gy0 + j
                if (((gx + gy) and 1) == 0) {
                    val sx = gx * g - camX
                    val sy = gy * g - camY
                    c.drawRect(sx, sy, sx + g, sy + g, paint)
                }
            }
        }

        if (state != 0) {
            // الجواهر
            paint.color = 0xFF29D3E8.toInt()
            for (gm in gems) {
                c.drawCircle(gm.x - camX, gm.y - camY, 5f * d, paint)
            }
            // الجعارين الحامية
            if (orbCount > 0) {
                paint.color = 0xFF1ABC9C.toInt()
                for (i in 0 until orbCount) {
                    val a = orbAngle + i * 6.2832f / orbCount
                    c.drawCircle(
                        px + cos(a) * 90f * d - camX,
                        py + sin(a) * 90f * d - camY, 9f * d, paint
                    )
                }
            }
            // الأعداء
            for (e in enemies) drawEnemy(c, e, camX, camY)
            // الطلقات
            paint.color = 0xFFFFB300.toInt()
            for (b in bullets) {
                c.drawCircle(b.x - camX, b.y - camY, 5f * d, paint)
            }
            drawPlayer(c)
            drawHud(c)
        }

        // عصا التحكم
        if (joyActive && state == 1) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * d
            paint.color = 0x88FFFFFF.toInt()
            c.drawCircle(joyBaseX, joyBaseY, 60f * d, paint)
            paint.style = Paint.Style.FILL
            val dx = joyX - joyBaseX
            val dy = joyY - joyBaseY
            val len = hypot(dx, dy)
            val m = min(len, 60f * d)
            val kx = if (len > 0f) joyBaseX + dx / len * m else joyBaseX
            val ky = if (len > 0f) joyBaseY + dy / len * m else joyBaseY
            paint.color = 0xAAFFFFFF.toInt()
            c.drawCircle(kx, ky, 24f * d, paint)
        }

        when (state) {
            0 -> drawMenu(c)
            2 -> drawLevelUp(c)
            3 -> drawGameOver(c)
        }
    }

    private fun drawEnemy(c: Canvas, e: Enemy, camX: Float, camY: Float) {
        val sx = e.x - camX
        val sy = e.y - camY
        if (sx < -100f * d || sx > w + 100f * d || sy < -100f * d || sy > h + 100f * d) return
        paint.style = Paint.Style.FILL
        when (e.kind) {
            0 -> {
                paint.color = 0xFF0E7C7B.toInt()
                c.drawCircle(sx, sy, e.r, paint)
                paint.color = 0xFFFFFFFF.toInt()
                c.drawCircle(sx - e.r * 0.35f, sy - e.r * 0.3f, e.r * 0.2f, paint)
                c.drawCircle(sx + e.r * 0.35f, sy - e.r * 0.3f, e.r * 0.2f, paint)
            }
            1 -> {
                paint.color = 0xFFEADFC8.toInt()
                c.drawCircle(sx, sy, e.r, paint)
                paint.color = 0xFF8D7B5A.toInt()
                c.drawRect(sx - e.r, sy - e.r * 0.1f, sx + e.r, sy + e.r * 0.1f, paint)
                c.drawRect(sx - e.r * 0.8f, sy + e.r * 0.4f, sx + e.r * 0.8f, sy + e.r * 0.55f, paint)
                paint.color = 0xFFD32F2F.toInt()
                c.drawCircle(sx - e.r * 0.35f, sy - e.r * 0.4f, e.r * 0.15f, paint)
                c.drawCircle(sx + e.r * 0.35f, sy - e.r * 0.4f, e.r * 0.15f, paint)
            }
            2 -> {
                paint.color = 0xFF5B2A86.toInt()
                c.drawCircle(sx, sy, e.r, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3f * d
                paint.color = 0xFFFFC83D.toInt()
                c.drawCircle(sx, sy, e.r * 0.7f, paint)
                paint.style = Paint.Style.FILL
                paint.color = 0xFFFFFFFF.toInt()
                c.drawCircle(sx - e.r * 0.3f, sy - e.r * 0.2f, e.r * 0.13f, paint)
                c.drawCircle(sx + e.r * 0.3f, sy - e.r * 0.2f, e.r * 0.13f, paint)
            }
            else -> {
                paint.color = 0xFF9B1B30.toInt()
                c.drawCircle(sx, sy, e.r, paint)
                paint.color = 0xFFFFC83D.toInt()
                path.reset()
                path.moveTo(sx - e.r * 0.7f, sy - e.r * 0.6f)
                path.lineTo(sx - e.r * 0.4f, sy - e.r * 1.4f)
                path.lineTo(sx, sy - e.r * 0.8f)
                path.lineTo(sx + e.r * 0.4f, sy - e.r * 1.4f)
                path.lineTo(sx + e.r * 0.7f, sy - e.r * 0.6f)
                path.close()
                c.drawPath(path, paint)
                paint.color = 0xFFFFFFFF.toInt()
                c.drawCircle(sx - e.r * 0.3f, sy - e.r * 0.1f, e.r * 0.12f, paint)
                c.drawCircle(sx + e.r * 0.3f, sy - e.r * 0.1f, e.r * 0.12f, paint)
                // شريط صحة الزعيم
                val bw = e.r * 2f
                paint.color = 0xFF000000.toInt()
                c.drawRect(sx - bw / 2, sy - e.r * 1.7f, sx + bw / 2, sy - e.r * 1.55f, paint)
                paint.color = 0xFFE53935.toInt()
                c.drawRect(
                    sx - bw / 2, sy - e.r * 1.7f,
                    sx - bw / 2 + bw * max(0f, e.hp / e.maxHp), sy - e.r * 1.55f, paint
                )
            }
        }
    }

    private fun drawPlayer(c: Canvas) {
        val sx = w / 2f
        val sy = h / 2f
        paint.style = Paint.Style.FILL
        paint.color = 0x44000000
        c.drawOval(sx - 16f * d, sy + 12f * d, sx + 16f * d, sy + 22f * d, paint)
        val blink = hurtCd > 0f && ((clock * 20f).toInt() % 2 == 0)
        paint.color = if (blink) 0x88FFD54F.toInt() else 0xFFFFD54F.toInt()
        c.drawCircle(sx, sy, 15f * d, paint)
        paint.color = if (blink) 0x882E86DE.toInt() else 0xFF2E86DE.toInt()
        path.reset()
        path.moveTo(sx - 15f * d, sy - 4f * d)
        path.lineTo(sx, sy - 28f * d)
        path.lineTo(sx + 15f * d, sy - 4f * d)
        path.close()
        c.drawPath(path, paint)
        paint.color = 0xFF1B2A49.toInt()
        c.drawCircle(sx - 5f * d, sy + 1f * d, 2f * d, paint)
        c.drawCircle(sx + 5f * d, sy + 1f * d, 2f * d, paint)
    }

    private fun drawHud(c: Canvas) {
        val top = 28f * d
        paint.style = Paint.Style.FILL
        // شريط الخبرة
        paint.color = 0x55000000
        c.drawRect(0f, top, w, top + 8f * d, paint)
        paint.color = 0xFF29D3E8.toInt()
        c.drawRect(0f, top, w * min(1f, xp.toFloat() / xpNeed), top + 8f * d, paint)
        // شريط الصحة
        val bx = 16f * d
        val by = top + 20f * d
        paint.color = 0x88000000.toInt()
        c.drawRect(bx, by, bx + 150f * d, by + 14f * d, paint)
        paint.color = 0xFFE53935.toInt()
        c.drawRect(bx, by, bx + 150f * d * max(0f, hp / maxHp), by + 14f * d, paint)
        // نصوص
        val m = time.toInt() / 60
        val s = time.toInt() % 60
        txt(c, String.format("%02d:%02d", m, s), w / 2f, by + 22f * d, 20f, 0xFF3E2A10.toInt())
        txt(c, "مستوى $level", w - 70f * d, by + 22f * d, 16f, 0xFF3E2A10.toInt())
        txt(c, "قتلى $kills", 70f * d, by + 46f * d, 16f, 0xFF3E2A10.toInt())
    }

    private fun drawMenu(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0xCC1B2A49.toInt()
        c.drawRect(0f, 0f, w, h, paint)
        txt(c, "حارس النيل", w / 2f, h * 0.33f, 54f, 0xFFFFC83D.toInt())
        txt(c, "نجُ من جحافل الموتى", w / 2f, h * 0.33f + 44f * d, 20f, 0xFFFFFFFF.toInt())
        txt(c, "أفضل نتيجة: $best", w / 2f, h * 0.5f, 22f, 0xFF29D3E8.toInt())
        val a = ((sin(clock * 3f) + 1f) / 2f * 155f + 100f).toInt()
        txt(c, "المس الشاشة للبدء", w / 2f, h * 0.62f, 26f, (a shl 24) or 0xFFFFFF)
        txt(c, "اسحب بإصبعك للتحرك — الهجوم تلقائي", w / 2f, h * 0.72f, 16f, 0xFFCCCCCC.toInt())
    }

    private fun drawLevelUp(c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.color = 0xBB000000.toInt()
        c.drawRect(0f, 0f, w, h, paint)
        txt(c, "ارتقيت! اختر قوة", w / 2f, h * 0.2f, 34f, 0xFFFFC83D.toInt())
        for (i in 0..2) {
            cardRect(i)
            paint.color = 0xFF2A3F6B.toInt()
            c.drawRoundRect(rect, 16f * d, 16f * d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * d
            paint.color = 0xFFFFC83D.toInt()
            c.drawRoundRect(rect, 16f * d, 16f * d, paint)
            paint.style = Paint.Style.FILL
            txt(c, upNames[choices[i]], rect.centerX(), rect.centerY() - 6f * d, 24f, 0xFFFFFFFF.toInt())
            txt(c, upDescs[choices[i]], rect.centerX(), rect.centerY() + 24f * d, 16f, 0xFFB8C7E6.toInt())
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
