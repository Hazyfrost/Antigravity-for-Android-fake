package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Interactive Pixel Robo-Cat: petting, sleep/wake, reactions, particles, purr audio and haptics. */
class MeowCatView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private enum class State { IDLE, PRESSED, PETTING, SLEEPING, SLEEP_PETTING, REACT_BITE, REACT_SWAT }

    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val cell = 11f * density
    private val baseX = 36f * density
    private val baseY = 54f * density
    private val sleepDropY = 4f * cell
    private val petSlop = 6f * density
    private val paint = Paint().apply { isAntiAlias = false }

    private val sound = MeowSoundEngine(context)
    private val random = Random(SystemClock.uptimeMillis())
    private var active = false
    private var state = if (random.nextBoolean()) State.SLEEPING else State.IDLE
    private var stateSince = SystemClock.uptimeMillis()
    private var lastInteractionAt = SystemClock.uptimeMillis()
    private var lastDownAt = 0L
    private var lastDownX = 0f
    private var lastDownY = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastMoveX = 0f
    private var lastMoveY = 0f
    private var movedForPet = false
    private var headHit = false
    private var reactionStartedAt = 0L
    private var reactionSecondPlayed = false
    private var reactionIsBite = true
    private var reactionCooldownUntil = 0L
    private var nextBlinkAt = SystemClock.uptimeMillis() + 2500L
    private var blinkUntil = 0L
    private var nextHeartAt = 0L
    private var nextPurrVibeAt = 0L
    private var nextZzzAt = 0L
    private var frameScheduled = false
    private val particles = mutableListOf<Particle>()

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        val cellDp: Float,
        val decay: Float,
        val sprite: Array<String>,
        var life: Float = 1f
    )

    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        if (active) {
            update(SystemClock.uptimeMillis())
            invalidate()
            scheduleFrame()
        }
    }

    private fun scheduleFrame() {
        if (!active || frameScheduled) return
        frameScheduled = true
        try {
            Choreographer.getInstance().postFrameCallback(frameCallback)
        } catch (_: Throwable) {
            frameScheduled = false
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (active) scheduleFrame()
    }

    override fun onDetachedFromWindow() {
        setActive(false)
        super.onDetachedFromWindow()
    }

    fun setActive(enable: Boolean) {
        if (active == enable) return
        active = enable
        if (enable) {
            lastInteractionAt = SystemClock.uptimeMillis()
            if (state == State.SLEEPING) nextZzzAt = SystemClock.uptimeMillis() + 600L
            scheduleFrame()
        } else {
            sound.stopPurr()
            sound.release()
            particles.clear()
            if (state == State.PETTING) state = State.IDLE
            if (state == State.SLEEP_PETTING) state = State.SLEEPING
            if (state == State.PRESSED) state = State.IDLE
            if (state == State.REACT_BITE || state == State.REACT_SWAT) state = State.IDLE
            invalidate()
        }
    }

    private fun now() = SystemClock.uptimeMillis()

    private fun isSleeping() = state == State.SLEEPING || state == State.SLEEP_PETTING

    private fun dist(dx: Float, dy: Float): Float = sqrt(dx * dx + dy * dy)

    private fun insideHead(x: Float, y: Float): Boolean {
        val left = baseX - cell
        val right = baseX + 17f * cell + cell
        val top = baseY + (if (isSleeping()) sleepDropY else 0f) - cell
        val bottom = top + 13f * cell
        return x >= left && x <= right && y >= top && y <= bottom
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!active) return false
        val x = event.x
        val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val t = now()
                downX = x
                downY = y
                lastMoveX = x
                lastMoveY = y
                movedForPet = false
                headHit = insideHead(x, y)
                if (!headHit) return false
                if (state == State.SLEEPING) {
                    val doubleTap = t - lastDownAt < 350L && dist(x - lastDownX, y - lastDownY) < 48f * density
                    lastDownAt = t
                    lastDownX = x
                    lastDownY = y
                    if (doubleTap) {
                        setState(State.IDLE, t)
                        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    }
                    return true
                }
                lastDownAt = t
                lastDownX = x
                lastDownY = y
                lastInteractionAt = t
                if (state == State.REACT_BITE || state == State.REACT_SWAT) return true
                if (t >= reactionCooldownUntil && random.nextFloat() < 0.14f) {
                    startReaction(t)
                    return true
                }
                setState(State.PRESSED, t)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!headHit) return false
                if (state == State.REACT_BITE || state == State.REACT_SWAT) return true
                val t = now()
                val step = dist(x - lastMoveX, y - lastMoveY)
                lastMoveX = x
                lastMoveY = y
                if (step > 0.2f) lastInteractionAt = t
                if (!movedForPet && dist(x - downX, y - downY) > petSlop) {
                    movedForPet = true
                    if (state == State.SLEEPING) setState(State.SLEEP_PETTING, t) else setState(State.PETTING, t)
                    sound.startPurr()
                    nextHeartAt = t
                    nextPurrVibeAt = t
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!headHit) return false
                val t = now()
                sound.stopPurr()
                when (state) {
                    State.SLEEP_PETTING -> setState(State.SLEEPING, t)
                    State.PETTING -> setState(State.IDLE, t)
                    State.PRESSED -> {
                        setState(State.IDLE, t)
                        if (event.actionMasked == MotionEvent.ACTION_UP) performClick()
                    }
                    else -> {}
                }
                headHit = false
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun setState(next: State, t: Long) {
        state = next
        stateSince = t
        if (next == State.SLEEPING) nextZzzAt = t + 250L
        if (next == State.IDLE) lastInteractionAt = t
    }

    private fun startReaction(t: Long) {
        sound.stopPurr()
        reactionIsBite = random.nextBoolean()
        state = if (reactionIsBite) State.REACT_BITE else State.REACT_SWAT
        stateSince = t
        reactionStartedAt = t
        reactionSecondPlayed = false
        reactionCooldownUntil = t + 4500L
        sound.playSnap()
        sound.vibrateSnap()
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        spawnExcl()
    }

    private fun update(t: Long) {
        when (state) {
            State.IDLE -> {
                if (t - lastInteractionAt > 15_000L) {
                    setState(State.SLEEPING, t)
                } else if (t >= nextBlinkAt && t >= blinkUntil) {
                    nextBlinkAt = t + 2200L + random.nextLong(2600L)
                    blinkUntil = t + 120L
                }
            }
            State.SLEEPING -> {
                if (t >= nextZzzAt) {
                    nextZzzAt = t + 900L
                    spawnZzz()
                }
            }
            State.PETTING, State.SLEEP_PETTING -> {
                if (t >= nextHeartAt) {
                    nextHeartAt = t + 1450L
                    spawnHeart()
                }
                if (t >= nextPurrVibeAt) {
                    nextPurrVibeAt = t + 1200L
                    sound.vibratePurr()
                }
                if (t - lastInteractionAt > 2200L) {
                    sound.stopPurr()
                    if (state == State.PETTING) setState(State.IDLE, t) else setState(State.SLEEPING, t)
                } else if (state == State.SLEEP_PETTING && t >= nextZzzAt) {
                    nextZzzAt = t + 900L
                    spawnZzz()
                }
            }
            State.REACT_BITE, State.REACT_SWAT -> {
                val elapsed = t - reactionStartedAt
                if (!reactionSecondPlayed && elapsed >= 190L) {
                    reactionSecondPlayed = true
                    sound.playSnap()
                }
                if (elapsed >= 600L) setState(State.IDLE, t)
            }
            else -> {}
        }
        val dt = 16.6f
        val it = particles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.life -= p.decay * dt
            if (p.life <= 0f) it.remove()
        }
    }

    private fun spawnHeart() {
        val px = (95f + random.nextFloat() * 64f) * density
        val py = baseY + (26f + random.nextFloat() * 14f) * density
        val vx = (random.nextFloat() - 0.5f) * 0.3f * density
        particles.add(Particle(px, py, vx, -0.75f * density, 3.2f, 0.018f, MeowCatSprites.heart))
    }

    private fun spawnZzz() {
        val sprite = if (random.nextFloat() > 0.45f) MeowCatSprites.zBig else MeowCatSprites.zSmall
        val px = (198f + random.nextFloat() * 10f) * density
        val py = baseY + 46f * density
        particles.add(Particle(px, py, 0.28f * density, -0.45f * density, 3.0f, 0.0085f, sprite))
    }

    private fun spawnExcl() {
        particles.add(Particle(214f * density, baseY + 36f * density, 0.08f * density, -0.35f * density, 4.0f, 0.022f, MeowCatSprites.excl))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = now()
        val sleeping = isSleeping()
        val breathe = if (sleeping) sin(t / 420.0).toFloat() * 1.2f * density else 0f
        val headDrop = if (sleeping) sleepDropY else 0f
        val wobble = if (state == State.PETTING || state == State.SLEEP_PETTING) {
            sin((t - stateSince) / 55.0).toFloat() * 1.6f * density
        } else {
            0f
        }

        // Shadow ellipse
        paint.color = 0x222F80FF
        canvas.drawOval(62f * density, 206f * density, 198f * density, 222f * density, paint)

        // Body (6 rows, starts 8 cells below baseY)
        drawMatrix(canvas, MeowCatSprites.body, baseX, baseY + 8f * cell + breathe, cell)
        if (state == State.REACT_SWAT) {
            val elapsed = t - reactionStartedAt
            val pawX = baseX + 10f * cell + (if (elapsed > 250L) 2f * cell else 0f)
            drawMatrix(canvas, MeowCatSprites.pawSwat, pawX, baseY + 4f * cell, cell)
        }

        val headKey = when {
            state == State.PRESSED -> "pressed"
            state == State.PETTING || state == State.SLEEP_PETTING -> "enjoy"
            state == State.REACT_BITE -> if (t - reactionStartedAt > 260L) "bite_chomp" else "bite_open"
            state == State.REACT_SWAT -> "swat"
            sleeping -> "blink"
            t < blinkUntil -> "blink"
            else -> "open"
        }
        val headMatrix = MeowCatSprites.headFrames[headKey] ?: MeowCatSprites.headOpen
        drawMatrix(canvas, headMatrix, baseX + wobble, baseY + headDrop, cell)

        for (p in particles) {
            paint.alpha = (p.life.coerceIn(0f, 1f) * 255f).toInt()
            drawMatrix(canvas, p.sprite, p.x, p.y, p.cellDp * density)
        }
        paint.alpha = 255
    }

    private fun drawMatrix(canvas: Canvas, matrix: Array<String>, x: Float, y: Float, sizePx: Float) {
        for (r in matrix.indices) {
            val row = matrix[r]
            for (c in row.indices) {
                val color = MeowCatSprites.colorFor(row[c])
                if (color == MeowCatSprites.TRANSPARENT || color == 0) continue
                paint.color = color
                val left = x + c * sizePx
                val top = y + r * sizePx
                canvas.drawRect(left, top, left + sizePx + 0.5f, top + sizePx + 0.5f, paint)
            }
        }
    }
}
