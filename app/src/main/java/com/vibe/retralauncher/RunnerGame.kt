package com.vibe.retralauncher

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.random.Random

/** Endless runner mini-game starring the Liliput pixel-person icon, with optional Freenet leaderboard. */
class LiliputRunActivity : LcdScreen() {
    override val screenTitle = "Liliput Run"
    override val scrolls = false
    private var gameView: LiliputRunnerView? = null
    private var leaderboardRow: View? = null
    private var resumed = false
    private val engineLazy = lazy { LiliputEngine.acquire(this) }
    private val engine by engineLazy
    private var nodeUp = false
    private var showingBoard = false
    private var boardLoading = false
    private var boardError: String? = null
    private var boardEntries: List<JSONObject> = emptyList()

    override fun build() {
        if (showingBoard) {
            buildLeaderboard()
            return
        }
        gameView?.pauseLoop()
        val view = LiliputRunnerView(this, p) { newBest -> onNewBest(newBest) }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = Lcd.dp(this@LiliputRunActivity, 6) }
        }
        gameView = view
        add(view)
        add(Lcd.text(this, t("Tap to jump, tap again in mid-air to double jump"), 13f, p.dim).apply {
            setPadding(0, Lcd.dp(this@LiliputRunActivity, 6), 0, 0)
        })
        leaderboardRow = Lcd.row(this, p, t("Freenet leaderboard"), ">") {
            showingBoard = true
            loadLeaderboard()
        }.apply {
            visibility = if (nodeUp) View.VISIBLE else View.GONE
        }
        add(leaderboardRow!!)
        if (resumed) view.resumeLoop()
    }

    private fun buildLeaderboard() {
        gameView?.pauseLoop()
        gameView = null
        leaderboardRow = null
        val localBest = getSharedPreferences("mini_apps", MODE_PRIVATE).getInt("runner_best", 0)
        add(Lcd.keyRow(this, p, listOf(t("Back"), t("Refresh")), 15f) { k ->
            if (k == t("Back")) { showingBoard = false; render() } else loadLeaderboard()
        })
        if (boardLoading) add(Lcd.text(this, t("Reading leaderboard…"), 15f, p.dim))
        boardError?.let { add(Lcd.wrapped(this, it, p.dim)) }

        val box = Lcd.box(this, p, t("Freenet leaderboard"))
        if (boardEntries.isEmpty() && !boardLoading) {
            box.addView(Lcd.wrapped(this, t("No scores on Freenet yet."), p.dim))
        } else {
            val me = MessagesKey.number(this)
            boardEntries.forEachIndexed { idx, row ->
                val author = row.optString("author")
                val name = row.optString("name").ifBlank { RadicaMath.short(author) }
                val prefix = if (author == me) "* " else ""
                box.addView(Lcd.row(this, p, "${idx + 1}. $prefix${name.take(18)}", "${row.optInt("score")}"))
            }
        }
        add(box)

        val who = MessagesKey.who(this)
        if (who != null && localBest > 0) {
            add(Lcd.row(this, p, t("Publish my best ({0})", localBest), ">") {
                submitBest(who, localBest, quiet = false)
            })
        } else if (who == null) {
            add(Lcd.text(this, t("Set up Identity or Viso to post your score on Freenet."), 13f, p.dim))
        }
    }

    override fun onResume() {
        resumed = true
        super.onResume()
        if (!showingBoard) gameView?.resumeLoop()
        FreenetNode.probe(this) { up ->
            if (isDestroyed || isFinishing) return@probe
            if (up != nodeUp) {
                nodeUp = up
                if (!showingBoard) leaderboardRow?.visibility = if (up) View.VISIBLE else View.GONE
            }
        }
    }

    override fun onPause() {
        resumed = false
        gameView?.pauseLoop()
        super.onPause()
    }

    override fun onDestroy() {
        if (engineLazy.isInitialized()) engine.release()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (showingBoard) {
            showingBoard = false
            render()
        } else {
            super.onBackPressed()
        }
    }

    private fun playerName(): String {
        val me = MessagesKey.number(this) ?: return ""
        return VisoVault.personas(this).firstOrNull { it.optString("pk") == me }?.optString("name").orEmpty()
    }

    private fun onNewBest(score: Int) {
        if (!nodeUp) return
        val who = MessagesKey.who(this) ?: return
        submitBest(who, score, quiet = true)
    }

    private fun loadLeaderboard() {
        boardLoading = true; boardError = null; render()
        engine.call("runnerLeaderboard", JSONArray()) { r ->
            if (isDestroyed) return@call
            boardLoading = false
            r.onSuccess { raw ->
                val arr = JSONArray(raw)
                boardEntries = (0 until arr.length()).map { arr.getJSONObject(it) }
            }.onFailure { boardError = it.message }
            if (showingBoard) render()
        }
    }

    private fun submitBest(who: JSONObject, score: Int, quiet: Boolean) {
        if (!quiet) { boardLoading = true; boardError = null; render() }
        engine.call("runnerSubmitScore", JSONArray().put(who).put(score).put(playerName())) { r ->
            if (isDestroyed) return@call
            boardLoading = false
            r.onSuccess { raw ->
                val arr = JSONArray(raw)
                boardEntries = (0 until arr.length()).map { arr.getJSONObject(it) }
                if (!quiet) Toast.makeText(this, t("Score published"), Toast.LENGTH_SHORT).show()
            }.onFailure {
                if (!quiet) boardError = it.message
            }
            if (showingBoard) render()
        }
    }
}

private class LiliputRunnerView(
    context: Context,
    private val p: ThemeManager.Palette,
    private val onNewBest: (Int) -> Unit
) : View(context) {

    private enum class State { READY, PLAYING, GAME_OVER }

    private class Obstacle(
        var x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val kind: RunnerMath.ObstacleKind
    )

    private class Coin(var x: Float, val y: Float, val size: Float, var collected: Boolean = false)
    private class Particle(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float)
    private class FloatingPopup(var x: Float, var y: Float, var life: Float, val text: String)

    private val prefs = context.getSharedPreferences("mini_apps", Context.MODE_PRIVATE)
    private val d = context.resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val liliputIcon: Drawable? = context.getDrawable(R.drawable.ic_launcher_fg)?.mutate()?.apply {
        setTint(p.fg)
    }

    private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.fg }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.dim }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.bg }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.card }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.divider
        style = Paint.Style.STROKE
        strokeWidth = maxOf(1f, dp(0.75f))
    }
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.divider; strokeWidth = dp(1.2f) }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.accent }
    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.fg; strokeWidth = dp(2f) }

    private val lblTitle = context.t("LILIPUT RUN")
    private val lblTapJump = context.t("Tap to jump")
    private val lblGameOver = context.t("GAME OVER")
    private val lblNewBest = context.t("NEW BEST!")
    private val lblPlayAgain = context.t("Tap to play again")

    private val font: Typeface = LcdTextView.font(context)
    private val hudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        typeface = font
        textSize = dp(20f) * ThemeManager.textScale(context)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.dim
        typeface = font
        textSize = dp(15f) * ThemeManager.textScale(context)
        textAlign = Paint.Align.CENTER
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.fg
        typeface = font
        textSize = dp(28f) * ThemeManager.textScale(context)
        textAlign = Paint.Align.CENTER
    }
    private val accentTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = p.accentText
        typeface = font
        textSize = dp(16f) * ThemeManager.textScale(context)
        textAlign = Paint.Align.CENTER
    }

    private var state = State.READY
    private var shouldRun = false
    private var loopActive = false
    private var lastFrameMs = 0L
    private var gameOverAtMs = 0L

    private var playerY = 0f // dp above ground
    private var playerVy = 0f
    private var jumpsUsed = 0
    private var runAnimTime = 0f

    private var distance = 0f
    private var bonusScore = 0
    private var score = 0
    private var bestScore = prefs.getInt("runner_best", 0)
    private var newBest = false

    private val obstacles = ArrayList<Obstacle>()
    private val coins = ArrayList<Coin>()
    private val particles = ArrayList<Particle>()
    private val popups = ArrayList<FloatingPopup>()
    private var nextSpawnDist = 280f
    private var groundScroll = 0f
    private var cloudScroll = 0f
    private var downY = 0f
    private var swipedDown = false

    private val playerSizeDp = 42f
    private val playerXFrac = 0.16f

    private val frameTick = object : Runnable {
        override fun run() {
            if (!loopActive || !isAttachedToWindow) {
                loopActive = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(1L, 45L)) / 1000f
            lastFrameMs = now
            if (state == State.PLAYING) step(dt) else stepIdle(dt)
            invalidate()
            postOnAnimation(this)
        }
    }

    fun resumeLoop() {
        shouldRun = true
        startLoopIfAttached()
    }

    fun pauseLoop() {
        shouldRun = false
        stopLoop()
    }

    private fun startLoopIfAttached() {
        if (!shouldRun || loopActive || !isAttachedToWindow) return
        loopActive = true
        lastFrameMs = SystemClock.uptimeMillis()
        removeCallbacks(frameTick)
        postOnAnimation(frameTick)
    }

    private fun stopLoop() {
        loopActive = false
        removeCallbacks(frameTick)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startLoopIfAttached()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    private fun startNewGame() {
        state = State.PLAYING
        playerY = 0f
        playerVy = 0f
        jumpsUsed = 0
        distance = 0f
        bonusScore = 0
        score = 0
        newBest = false
        obstacles.clear()
        coins.clear()
        particles.clear()
        popups.clear()
        nextSpawnDist = 280f
        triggerJump()
        resumeLoop()
        invalidate()
    }

    private fun triggerJump() {
        if (jumpsUsed >= 2) return
        playerVy = if (jumpsUsed == 0) RunnerMath.JUMP_VELOCITY else RunnerMath.DOUBLE_JUMP_VELOCITY
        jumpsUsed++
        Sounds.key(context)
        val px = widthDp() * playerXFrac + playerSizeDp * 0.4f
        repeat(5) {
            particles += Particle(
                px + Random.nextFloat() * 10f - 5f,
                playerY + 2f,
                -40f - Random.nextFloat() * 80f,
                20f + Random.nextFloat() * 70f,
                0.35f
            )
        }
    }

    private fun widthDp(): Float = if (width > 0) width / d else 360f

    private fun stepIdle(dt: Float) {
        runAnimTime += dt
    }

    private fun step(dt: Float) {
        runAnimTime += dt
        val speed = RunnerMath.speedForScore(score)
        val dx = speed * dt
        distance += dx * 0.08f
        score = distance.toInt() + bonusScore
        groundScroll = (groundScroll + dx) % 40f
        cloudScroll = (cloudScroll + dx * 0.25f) % 240f

        val (ny, nvy, landed) = RunnerMath.stepJump(playerY, playerVy, dt)
        val wasAir = playerY > 0f
        playerY = ny
        playerVy = nvy
        if (landed) {
            if (wasAir) {
                val px = widthDp() * playerXFrac + playerSizeDp * 0.4f
                repeat(4) {
                    particles += Particle(px + Random.nextFloat() * 12f - 6f, 2f, -30f - Random.nextFloat() * 60f, 30f + Random.nextFloat() * 40f, 0.25f)
                }
            }
            jumpsUsed = 0
        }

        // Spawn obstacles & coins with comfortable spacing
        nextSpawnDist -= dx
        if (nextSpawnDist <= 0f) {
            spawnWave(widthDp() + 30f, speed)
            val minGap = (255f + speed * 0.34f).coerceAtMost(420f)
            val maxGap = minGap + 170f
            nextSpawnDist = minGap + Random.nextFloat() * (maxGap - minGap)
        }

        // Move obstacles
        val itObs = obstacles.iterator()
        while (itObs.hasNext()) {
            val o = itObs.next()
            o.x -= dx * if (o.kind == RunnerMath.ObstacleKind.FLYER) 1.08f else 1f
            if (o.x + o.w < -40f) itObs.remove()
        }

        // Move & collect coins
        val px = widthDp() * playerXFrac
        val playerBox = RunnerMath.Box(px + 6f, playerY + 2f, playerSizeDp - 12f, playerSizeDp - 6f)
        val itCoins = coins.iterator()
        while (itCoins.hasNext()) {
            val c = itCoins.next()
            c.x -= dx
            if (!c.collected && RunnerMath.overlaps(playerBox, RunnerMath.Box(c.x, c.y, c.size, c.size))) {
                c.collected = true
                bonusScore += 25
                score = distance.toInt() + bonusScore
                Sounds.key(context)
                popups += FloatingPopup(c.x, c.y + c.size, 0.65f, "+25")
            }
            if (c.collected || c.x + c.size < -20f) itCoins.remove()
        }

        // Particles & popups
        val itP = particles.iterator()
        while (itP.hasNext()) {
            val pt = itP.next()
            pt.x += pt.vx * dt
            pt.y = (pt.y + pt.vy * dt).coerceAtLeast(0f)
            pt.vy -= 300f * dt
            pt.life -= dt
            if (pt.life <= 0f) itP.remove()
        }
        val itPop = popups.iterator()
        while (itPop.hasNext()) {
            val pop = itPop.next()
            pop.y += 45f * dt
            pop.life -= dt
            if (pop.life <= 0f) itPop.remove()
        }

        // Collision check (generous inset so near-misses feel fair)
        for (o in obstacles) {
            val oBox = RunnerMath.Box(o.x, o.y, o.w, o.h)
            if (RunnerMath.overlaps(playerBox, oBox, inset = 7f)) {
                state = State.GAME_OVER
                gameOverAtMs = SystemClock.uptimeMillis()
                Sounds.back(context)
                if (score > bestScore) {
                    bestScore = score
                    newBest = true
                    prefs.edit().putInt("runner_best", bestScore).apply()
                    onNewBest(bestScore)
                }
                break
            }
        }
    }

    private fun spawnWave(startX: Float, speed: Float) {
        val roll = Random.nextFloat()
        val canFly = score >= 250
        val obs = when {
            canFly && roll < 0.16f -> Obstacle(startX, if (Random.nextBoolean()) 38f else 70f, 30f, 20f, RunnerMath.ObstacleKind.FLYER)
            roll < 0.50f -> Obstacle(startX, 0f, 26f, 32f + Random.nextFloat() * 10f, RunnerMath.ObstacleKind.PIPE)
            roll < 0.82f -> Obstacle(startX, 0f, 24f + Random.nextFloat() * 14f, 24f, RunnerMath.ObstacleKind.SPIKES)
            else -> Obstacle(startX, 0f, 24f, 44f, RunnerMath.ObstacleKind.BLOCK)
        }
        obstacles += obs

        if (Random.nextFloat() < 0.6f) {
            val coinY = if (obs.kind == RunnerMath.ObstacleKind.FLYER) 18f else obs.y + obs.h + 24f
            coins += Coin(startX + obs.w * 0.5f - 8f, coinY, 16f)
        } else if (speed > 320f && Random.nextFloat() < 0.35f) {
            coins += Coin(startX + obs.w + 75f, 30f + Random.nextFloat() * 34f, 16f)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y
                swipedDown = false
                when (state) {
                    State.READY -> startNewGame()
                    State.PLAYING -> {
                        triggerJump()
                        if (!loopActive) resumeLoop()
                        invalidate()
                    }
                    State.GAME_OVER -> {
                        if (SystemClock.uptimeMillis() - gameOverAtMs > 320L) {
                            startNewGame()
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (state == State.PLAYING && !swipedDown && event.y - downY > dp(34f) && playerY > 0f) {
                    swipedDown = true
                    playerVy = minOf(playerVy, RunnerMath.FAST_FALL_VELOCITY)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (state == State.PLAYING && !swipedDown) {
                    playerVy = RunnerMath.cutJump(playerVy)
                }
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRoundRect(0f, 0f, w, h, dp(10f), dp(10f), cardPaint)
        canvas.drawRoundRect(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f), dp(10f), dp(10f), borderPaint)

        val groundY = h * 0.78f

        val cloudY1 = groundY - dp(125f)
        val cloudY2 = groundY - dp(165f)
        for (i in -1..3) {
            val cx = dp(i * 240f - cloudScroll)
            drawCloud(canvas, cx + dp(30f), cloudY1)
            drawCloud(canvas, cx + dp(145f), cloudY2)
        }

        canvas.drawLine(dp(12f), groundY, w - dp(12f), groundY, groundPaint)
        val stepPx = dp(40f)
        val offsetPx = dp(groundScroll)
        var gx = dp(16f) - offsetPx
        var idx = 0
        while (gx < w - dp(16f)) {
            if (gx >= dp(12f)) {
                val len = if (idx % 2 == 0) dp(10f) else dp(5f)
                val py = groundY + dp(if (idx % 3 == 0) 8f else 14f)
                canvas.drawLine(gx, py, (gx + len).coerceAtMost(w - dp(12f)), py, dividerPaint)
            }
            gx += stepPx
            idx++
        }

        coins.forEach { c ->
            if (c.collected) return@forEach
            val cx = dp(c.x + c.size * 0.5f)
            val cy = groundY - dp(c.y + c.size * 0.5f)
            val spin = abs(cos((runAnimTime * 5f + c.x * 0.05f).toDouble())).toFloat().coerceAtLeast(0.28f)
            val rw = dp(c.size * 0.5f) * spin
            val rh = dp(c.size * 0.5f)
            canvas.drawOval(cx - rw, cy - rh, cx + rw, cy + rh, accentPaint)
            canvas.drawOval(cx - rw * 0.45f, cy - rh * 0.45f, cx + rw * 0.45f, cy + rh * 0.45f, bgPaint)
        }

        obstacles.forEach { o ->
            val left = dp(o.x)
            val bottom = groundY - dp(o.y)
            val right = left + dp(o.w)
            val top = bottom - dp(o.h)
            when (o.kind) {
                RunnerMath.ObstacleKind.PIPE -> drawPipe(canvas, left, top, right, bottom)
                RunnerMath.ObstacleKind.SPIKES -> drawSpikes(canvas, left, top, right, bottom)
                RunnerMath.ObstacleKind.BLOCK -> drawBlock(canvas, left, top, right, bottom)
                RunnerMath.ObstacleKind.FLYER -> drawFlyer(canvas, left, top, right, bottom)
            }
        }

        particles.forEach { pt ->
            val sz = dp(3.5f) * (pt.life / 0.35f).coerceIn(0.2f, 1f)
            val px = dp(pt.x)
            val py = groundY - dp(pt.y)
            canvas.drawRect(px - sz, py - sz, px + sz, py + sz, dimPaint)
        }

        val px = dp(widthDp() * playerXFrac)
        val pSize = dp(playerSizeDp)
        val bob = if (playerY <= 0f && state == State.PLAYING) {
            if (((runAnimTime * 11f).toInt() % 2) == 0) 0f else dp(2.5f)
        } else 0f
        val pBottom = groundY - dp(playerY) - bob
        drawLiliputPlayer(canvas, px, pBottom, pSize)

        popups.forEach { pop ->
            canvas.drawText(pop.text, dp(pop.x + 8f), groundY - dp(pop.y), accentTextPaint)
        }

        val pad = dp(14f)
        hudPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(context.t("SCORE {0}", "%05d".format(score)), pad, pad + dp(18f), hudPaint)
        hudPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(context.t("BEST {0}", "%05d".format(bestScore)), w - pad, pad + dp(18f), hudPaint)

        if (state == State.READY) {
            canvas.drawText(lblTitle, w / 2f, h * 0.36f, titlePaint)
            canvas.drawText(lblTapJump, w / 2f, h * 0.44f, subPaint)
        } else if (state == State.GAME_OVER) {
            val boxW = (w * 0.72f).coerceAtLeast(dp(200f))
            val boxH = dp(138f)
            val bx = (w - boxW) / 2f
            val by = h * 0.24f
            canvas.drawRoundRect(bx, by, bx + boxW, by + boxH, dp(10f), dp(10f), bgPaint)
            canvas.drawRoundRect(bx, by, bx + boxW, by + boxH, dp(10f), dp(10f), borderPaint)
            canvas.drawText(lblGameOver, w / 2f, by + dp(38f), titlePaint)
            if (newBest) {
                canvas.drawText(lblNewBest, w / 2f, by + dp(64f), accentTextPaint)
            } else {
                canvas.drawText(context.t("Score: {0}", score), w / 2f, by + dp(64f), subPaint)
            }
            canvas.drawText(lblPlayAgain, w / 2f, by + dp(102f), subPaint)
        }
    }

    private fun drawLiliputPlayer(canvas: Canvas, left: Float, bottom: Float, size: Float) {
        val icon = liliputIcon
        if (icon != null) {
            val full = size * (108f / 48f)
            val inset = full * (30f / 108f)
            val dl = (left - inset).toInt()
            val dt = (bottom - full + inset).toInt()
            icon.setBounds(dl, dt, (dl + full).toInt(), (dt + full).toInt())
            canvas.save()
            if (playerY > 0f) {
                val tilt = (-playerVy / 100f).coerceIn(-8f, 8f)
                canvas.rotate(tilt, left + size * 0.5f, bottom - size * 0.5f)
            }
            icon.draw(canvas)
            canvas.restore()
        } else {
            canvas.drawRect(left, bottom - size, left + size, bottom, fgPaint)
        }
    }

    private fun drawCloud(canvas: Canvas, x: Float, y: Float) {
        canvas.drawRect(x, y, x + dp(34f), y + dp(8f), dividerPaint)
        canvas.drawRect(x + dp(8f), y - dp(6f), x + dp(24f), y, dividerPaint)
    }

    private fun drawPipe(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val lipH = dp(10f)
        val inset = dp(3f)
        canvas.drawRect(l + inset, t + lipH, r - inset, b, fgPaint)
        canvas.drawRect(l, t, r, t + lipH, accentPaint)
        canvas.drawRect(l + inset * 1.6f, t + lipH + dp(2f), l + inset * 2.4f, b - dp(2f), bgPaint)
    }

    private fun drawSpikes(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val count = if (r - l > dp(34f)) 3 else 2
        val sw = (r - l) / count
        for (i in 0 until count) {
            val sl = l + i * sw
            val sr = sl + sw
            val mid = (sl + sr) * 0.5f
            val h = b - t
            canvas.drawRect(sl + sw * 0.12f, b - h * 0.45f, sr - sw * 0.12f, b, fgPaint)
            canvas.drawRect(mid - sw * 0.22f, b - h * 0.78f, mid + sw * 0.22f, b - h * 0.45f, fgPaint)
            canvas.drawRect(mid - sw * 0.1f, t, mid + sw * 0.1f, b - h * 0.78f, accentPaint)
        }
    }

    private fun drawBlock(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val size = r - l
        var y = b
        while (y > t + dp(2f)) {
            val top = (y - size).coerceAtLeast(t)
            canvas.drawRect(l, top, r, y - dp(1.5f), fgPaint)
            val pad = dp(4f)
            if (y - top > pad * 2.5f) {
                canvas.drawRect(l + pad, top + pad, r - pad, y - dp(1.5f) - pad, accentPaint)
            }
            y -= size
        }
    }

    private fun drawFlyer(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val flap = ((runAnimTime * 9f).toInt() % 2) == 0
        val cy = (t + b) * 0.5f
        canvas.drawRect(l + dp(4f), cy - dp(5f), r - dp(4f), cy + dp(5f), fgPaint)
        val wingY = if (flap) t else cy + dp(2f)
        canvas.drawRect(l + dp(8f), wingY, r - dp(10f), wingY + dp(7f), accentPaint)
        canvas.drawRect(l, cy - dp(2f), l + dp(5f), cy + dp(2f), accentPaint)
    }
}
