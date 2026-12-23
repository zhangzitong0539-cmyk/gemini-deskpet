package com.gemini.deskpet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

enum class ParticleType {
    HEART, STAR, DUST, NOTE, FISH
}

/**
 * Purple pixel-art cat mascot with:
 * - 7 animated states (IDLE, WALKING, THINKING, TYPING, HAPPY, FALLING, SLEEPING)
 * - 4-wall rotation support (BOTTOM=0, LEFT=90, RIGHT=-90, TOP=180)
 * - Explicit horizontal flip (unflipped cat faces local -X with tail on local +X)
 * - Spring squish-and-stretch ("Q弹回弹")
 * - Built-in pixel particle system (hearts, stars, landing dust puffs)
 */
class GeminiPetView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var life: Float,
        val maxLife: Float,
        val type: ParticleType,
        val color: Int,
        val size: Float
    )

    var petState: PetState = PetState.IDLE
        set(value) {
            if (field != value) {
                field = value
                stateStartMs = SystemClock.uptimeMillis()
                invalidate()
            }
        }

    var petAlpha: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.25f, 1.0f)
            alpha = field
        }

    /**
     * Unflipped cat has face on local -X and tail on local +X.
     * Set flipHorizontal = true to face local +X (tail on local -X).
     */
    var flipHorizontal: Boolean = false

    /** 0f = bottom, 90f = left wall, -90f = right wall, 180f = top ceiling */
    var targetWallRotation: Float = 0f
    private var currentWallRotation: Float = 0f

    var targetTiltDegrees: Float = 0f
    private var currentTiltDegrees: Float = 0f

    var isDefyingGravity: Boolean = false

    private var stateStartMs = SystemClock.uptimeMillis()
    private var squishStartMs = 0L
    private var isSquishing = false
    private var lastFrameMs = SystemClock.uptimeMillis()

    private val particles = mutableListOf<Particle>()

    private val paint = Paint().apply {
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    // Purple pixel cat palette
    private val colCatMain = Color.parseColor("#8774E8")
    private val colCatLight = Color.parseColor("#9D8DF1")
    private val colCatDark = Color.parseColor("#6855C7")
    private val colEye = Color.parseColor("#181336")
    private val colBubbleBg = Color.parseColor("#E2E8F0")
    private val colBubbleBorder = Color.parseColor("#64748B")
    private val colLaptop = Color.parseColor("#CBD5E1")
    private val colLaptopDark = Color.parseColor("#64748B")
    private val colSleepZ = Color.parseColor("#CBD5E1")
    private val colShadow = Color.parseColor("#2A000000")

    private val colHeart = Color.parseColor("#FB7185")
    private val colStarGold = Color.parseColor("#FDE047")
    private val colStarCyan = Color.parseColor("#38BDF8")
    private val colDust = Color.parseColor("#CBD5E1")

    private val frameRunnable = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 16L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        lastFrameMs = SystemClock.uptimeMillis()
        removeCallbacks(frameRunnable)
        post(frameRunnable)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameRunnable)
        super.onDetachedFromWindow()
    }

    fun triggerSquish() {
        squishStartMs = SystemClock.uptimeMillis()
        isSquishing = true
        invalidate()
    }

    fun spawnParticles(type: ParticleType, count: Int = 5) {
        for (i in 0 until count) {
            val angle = when (type) {
                ParticleType.HEART, ParticleType.NOTE -> -Math.PI / 2.0 + Random.nextDouble(-0.9, 0.9)
                ParticleType.STAR -> Random.nextDouble(0.0, Math.PI * 2.0)
                ParticleType.DUST -> -Math.PI / 2.0 + Random.nextDouble(-1.3, 1.3)
                ParticleType.FISH -> Math.PI / 2.0 + Random.nextDouble(-0.4, 0.4)
            }
            val speed = when (type) {
                ParticleType.HEART, ParticleType.NOTE -> Random.nextFloat() * 4f + 3f
                ParticleType.STAR -> Random.nextFloat() * 7f + 4f
                ParticleType.DUST -> Random.nextFloat() * 4f + 2f
                ParticleType.FISH -> Random.nextFloat() * 3f + 4f
            }
            val color = when (type) {
                ParticleType.HEART -> colHeart
                ParticleType.STAR -> if (i % 2 == 0) colStarGold else colStarCyan
                ParticleType.DUST -> colDust
                ParticleType.NOTE -> Color.parseColor("#A78BFA")
                ParticleType.FISH -> Color.parseColor("#38BDF8")
            }
            val startX = when (type) {
                ParticleType.DUST -> 11.5f + Random.nextFloat() * 6f - 3f
                else -> 11.5f + Random.nextFloat() * 4f - 2f
            }
            val startY = when (type) {
                ParticleType.DUST -> 19.5f
                ParticleType.HEART, ParticleType.NOTE -> 9.0f
                ParticleType.FISH -> 3.0f
                else -> 12.5f
            }
            particles.add(
                Particle(
                    x = startX,
                    y = startY,
                    vx = (cos(angle) * speed).toFloat(),
                    vy = (sin(angle) * speed).toFloat(),
                    life = 0f,
                    maxLife = Random.nextFloat() * 0.4f + 0.55f,
                    type = type,
                    color = color,
                    size = if (type == ParticleType.DUST) 0.85f else 1.0f
                )
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val dtFrame = ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
        lastFrameMs = now

        val tSec = (now - stateStartMs) / 1000f

        val grid = 24f
        val unit = minOf(width, height) / grid
        val offsetX = (width - unit * grid) / 2f
        val offsetY = (height - unit * grid) / 2f

        // Shortest-angle interpolation for wall rotation & tilt
        var diff = targetWallRotation - currentWallRotation
        while (diff > 180f) diff -= 360f
        while (diff < -180f) diff += 360f
        currentWallRotation += diff * 0.22f
        currentTiltDegrees += (targetTiltDegrees - currentTiltDegrees) * 0.18f

        // Squish spring
        var sx = 1f
        var sy = 1f
        if (isSquishing) {
            val dt = (now - squishStartMs) / 1000f
            if (dt > 0.55f) {
                isSquishing = false
            } else {
                val decay = exp(-6.5f * dt)
                val osc = sin(dt * 24f)
                sx = 1f + 0.25f * decay * osc
                sy = 1f - 0.22f * decay * osc
            }
        }

        var bobY = 0f
        when (petState) {
            PetState.IDLE -> bobY = sin(tSec * 2.4f) * 0.15f
            PetState.WALKING -> bobY = abs(sin(tSec * 11f)) * -0.45f
            PetState.THINKING -> bobY = sin(tSec * 3.0f) * 0.15f
            PetState.TYPING -> bobY = sin(tSec * 16f) * 0.12f
            PetState.HAPPY -> {
                val hop = abs(sin(tSec * 5.2f))
                bobY = -hop * 1.8f
                if (!isSquishing) {
                    sx = 1f - hop * 0.06f
                    sy = 1f + hop * 0.08f
                }
            }
            PetState.FALLING -> bobY = sin(tSec * 14f) * 0.25f
            PetState.SLEEPING -> bobY = 0f
        }

        canvas.save()
        canvas.translate(offsetX, offsetY)

        // Wall rotation around view center (12, 12) + tilt
        canvas.save()
        val center = 12f * unit
        canvas.rotate(currentWallRotation + currentTiltDegrees, center, center)

        // Wall/ground shadow under feet
        if (petState != PetState.FALLING) {
            val shadowScale = if (petState == PetState.HAPPY) 0.78f else 1.0f
            paint.color = colShadow
            val shadowW = 12f * shadowScale
            drawPx(canvas, unit, (grid - shadowW) / 2f - 0.5f, 20.8f, shadowW, 0.8f)
        }

        // Flip & squish around bottom-center feet anchor
        val pivotX = 12f * unit
        val pivotY = 20.8f * unit
        val flipX = if (flipHorizontal) -1f else 1f
        canvas.scale(sx * flipX, sy, pivotX, pivotY)
        canvas.translate(0f, bobY * unit)

        if (petState == PetState.SLEEPING) {
            drawSleepingCat(canvas, unit, tSec)
        } else {
            drawAwakeCat(canvas, unit, tSec)
        }

        drawStateIndicator(canvas, unit, tSec)

        // Anti-gravity aura sparkle when cat decides to defy gravity!
        if (isDefyingGravity && petState != PetState.SLEEPING) {
            val pulse = abs(sin(tSec * 5f))
            paint.color = colStarCyan
            paint.alpha = (160 + (pulse * 95).toInt()).coerceIn(0, 255)
            drawPx(canvas, unit, 11.0f, 6.2f - pulse * 0.5f, 1.0f, 1.0f)
            paint.color = colStarGold
            drawPx(canvas, unit, 18.8f, 9.0f + pulse * 0.4f, 0.8f, 0.8f)
            paint.alpha = 255
        }

        canvas.restore()

        // Particles in screen space
        updateAndDrawParticles(canvas, unit, dtFrame)

        canvas.restore()
    }

    private fun drawAwakeCat(canvas: Canvas, unit: Float, tSec: Float) {
        val tailSpeed = when (petState) {
            PetState.HAPPY, PetState.WALKING -> 9f
            PetState.FALLING -> 16f
            else -> 3.5f
        }
        val tailWag = sin(tSec * tailSpeed) * 0.6f
        paint.color = colCatDark
        drawPx(canvas, unit, 16.5f, 16.0f, 1.5f, 1.2f)
        drawPx(canvas, unit, 17.8f, 15.0f + tailWag * 0.4f, 1.4f, 1.2f)
        drawPx(canvas, unit, 18.8f, 13.8f + tailWag * 0.8f, 1.3f, 1.3f)
        drawPx(canvas, unit, 19.6f, 12.6f + tailWag, 1.2f, 1.2f)

        // Back legs
        paint.color = colCatDark
        when (petState) {
            PetState.WALKING -> {
                val strideA = sin(tSec * 11f) * 1.1f
                val strideB = -strideA
                drawPx(canvas, unit, 8.2f + strideA * 0.6f, 17.5f - maxOf(0f, strideA) * 0.5f, 1.3f, 2.9f)
                drawPx(canvas, unit, 12.6f + strideB * 0.6f, 17.5f - maxOf(0f, strideB) * 0.5f, 1.3f, 2.9f)
            }
            PetState.FALLING -> {
                val flail = sin(tSec * 20f) * 0.8f
                drawPx(canvas, unit, 8.0f, 17.2f + flail, 1.3f, 2.8f)
                drawPx(canvas, unit, 12.6f, 17.2f - flail, 1.3f, 2.8f)
            }
            else -> {
                drawPx(canvas, unit, 8.2f, 17.5f, 1.3f, 3.0f)
                drawPx(canvas, unit, 12.6f, 17.5f, 1.3f, 3.0f)
            }
        }

        // Pointy cat ears
        paint.color = colCatMain
        drawPx(canvas, unit, 6.0f, 8.5f, 1.2f, 1.5f)
        drawPx(canvas, unit, 6.0f, 9.5f, 2.4f, 1.5f)

        drawPx(canvas, unit, 15.3f, 8.5f, 1.2f, 1.5f)
        drawPx(canvas, unit, 14.1f, 9.5f, 2.4f, 1.5f)

        // Blocky cat body
        paint.color = colCatMain
        drawPx(canvas, unit, 6.0f, 10.8f, 10.5f, 7.0f)
        paint.color = colCatLight
        drawPx(canvas, unit, 7.2f, 10.8f, 8.1f, 1.0f)

        // Front legs
        paint.color = colCatMain
        when (petState) {
            PetState.WALKING -> {
                val strideA = -sin(tSec * 11f) * 1.1f
                val strideB = -strideA
                drawPx(canvas, unit, 6.2f + strideA * 0.6f, 17.5f - maxOf(0f, strideA) * 0.5f, 1.4f, 2.9f)
                drawPx(canvas, unit, 14.8f + strideB * 0.6f, 17.5f - maxOf(0f, strideB) * 0.5f, 1.4f, 2.9f)
            }
            PetState.FALLING -> {
                val flail = cos(tSec * 20f) * 0.9f
                drawPx(canvas, unit, 5.8f, 16.5f + flail, 1.4f, 2.8f)
                drawPx(canvas, unit, 15.0f, 16.5f - flail, 1.4f, 2.8f)
            }
            PetState.TYPING -> {
                paint.color = colLaptopDark
                drawPx(canvas, unit, 2.0f, 18.8f, 5.2f, 0.9f)
                paint.color = colLaptop
                drawPx(canvas, unit, 2.2f, 16.0f, 1.0f, 3.0f)
                drawPx(canvas, unit, 3.0f, 18.2f, 4.0f, 0.8f)

                val pawL = sin(tSec * 22f) * 0.45f
                val pawR = cos(tSec * 22f) * 0.45f
                paint.color = colCatMain
                drawPx(canvas, unit, 5.2f, 16.6f + pawL, 1.5f, 1.4f)
                drawPx(canvas, unit, 6.8f, 17.5f + pawR, 1.4f, 2.8f)
                drawPx(canvas, unit, 14.8f, 17.5f, 1.4f, 3.0f)
            }
            PetState.HAPPY -> {
                val wave = sin(tSec * 12f) * 0.5f
                drawPx(canvas, unit, 6.2f, 17.5f, 1.4f, 3.0f)
                drawPx(canvas, unit, 14.8f, 17.5f, 1.4f, 3.0f)
                drawPx(canvas, unit, 16.2f, 12.2f + wave, 1.5f, 2.4f)
                drawPx(canvas, unit, 16.8f, 11.2f + wave, 1.2f, 1.2f)
            }
            else -> {
                drawPx(canvas, unit, 6.2f, 17.5f, 1.4f, 3.0f)
                drawPx(canvas, unit, 14.8f, 17.5f, 1.4f, 3.0f)
            }
        }

        // Eyes
        val isBlinking = (tSec % 3.6f) > 3.45f
        paint.color = colEye
        when {
            petState == PetState.FALLING -> {
                drawPx(canvas, unit, 7.6f, 12.8f, 0.7f, 0.7f)
                drawPx(canvas, unit, 8.3f, 13.4f, 0.7f, 0.7f)
                drawPx(canvas, unit, 7.6f, 14.0f, 0.7f, 0.7f)

                drawPx(canvas, unit, 14.2f, 12.8f, 0.7f, 0.7f)
                drawPx(canvas, unit, 13.5f, 13.4f, 0.7f, 0.7f)
                drawPx(canvas, unit, 14.2f, 14.0f, 0.7f, 0.7f)
            }
            isBlinking -> {
                drawPx(canvas, unit, 7.8f, 13.8f, 1.7f, 0.6f)
                drawPx(canvas, unit, 13.0f, 13.8f, 1.7f, 0.6f)
            }
            petState == PetState.HAPPY -> {
                drawPx(canvas, unit, 7.8f, 13.5f, 0.6f, 0.6f)
                drawPx(canvas, unit, 8.3f, 12.9f, 0.7f, 0.6f)
                drawPx(canvas, unit, 8.9f, 13.5f, 0.6f, 0.6f)

                drawPx(canvas, unit, 12.9f, 13.5f, 0.6f, 0.6f)
                drawPx(canvas, unit, 13.4f, 12.9f, 0.7f, 0.6f)
                drawPx(canvas, unit, 14.0f, 13.5f, 0.6f, 0.6f)
            }
            else -> {
                drawPx(canvas, unit, 7.8f, 13.0f, 1.6f, 1.7f)
                drawPx(canvas, unit, 13.0f, 13.0f, 1.6f, 1.7f)
            }
        }
    }

    private fun drawSleepingCat(canvas: Canvas, unit: Float, tSec: Float) {
        val breathe = sin(tSec * 1.6f) * 0.15f
        paint.color = colCatDark
        drawPx(canvas, unit, 16.5f, 18.8f, 2.5f, 1.2f)

        paint.color = colCatMain
        drawPx(canvas, unit, 6.2f, 13.6f + breathe, 1.4f, 1.4f)
        drawPx(canvas, unit, 14.8f, 13.6f + breathe, 1.4f, 1.4f)
        drawPx(canvas, unit, 6.0f, 14.8f + breathe, 11.0f, 5.5f - breathe)
        paint.color = colCatLight
        drawPx(canvas, unit, 7.2f, 14.8f + breathe, 8.6f, 0.8f)

        paint.color = colEye
        drawPx(canvas, unit, 7.8f, 17.2f + breathe, 1.7f, 0.6f)
        drawPx(canvas, unit, 12.8f, 17.2f + breathe, 1.7f, 0.6f)
    }

    private fun drawStateIndicator(canvas: Canvas, unit: Float, tSec: Float) {
        when (petState) {
            PetState.THINKING -> {
                paint.color = colBubbleBorder
                drawPx(canvas, unit, 7.8f, 2.6f, 7.0f, 3.8f)
                paint.color = colBubbleBg
                drawPx(canvas, unit, 8.3f, 3.1f, 6.0f, 2.8f)
                drawPx(canvas, unit, 10.8f, 6.5f, 1.0f, 0.8f)
                drawPx(canvas, unit, 10.4f, 7.5f, 0.7f, 0.6f)

                val activeDot = ((tSec * 3.5f).toInt()) % 3
                for (i in 0..2) {
                    paint.color = if (i == activeDot) colCatMain else colEye
                    val dy = if (i == activeDot) -0.3f else 0f
                    drawPx(canvas, unit, 9.4f + i * 1.6f, 4.1f + dy, 0.8f, 0.8f)
                }
            }
            PetState.SLEEPING -> {
                val drift = (tSec * 0.8f) % 1.8f
                paint.color = colSleepZ
                val zx = 16.5f + drift * 0.5f
                val zy = 10.5f - drift * 1.4f
                drawPx(canvas, unit, zx, zy, 1.8f, 0.45f)
                drawPx(canvas, unit, zx + 0.6f, zy + 0.45f, 0.6f, 0.45f)
                drawPx(canvas, unit, zx, zy + 0.9f, 1.8f, 0.45f)

                drawPx(canvas, unit, 14.5f, 12.2f - drift * 0.7f, 1.1f, 0.35f)
                drawPx(canvas, unit, 14.9f, 12.55f - drift * 0.7f, 0.4f, 0.35f)
                drawPx(canvas, unit, 14.5f, 12.9f - drift * 0.7f, 1.1f, 0.35f)
            }
            else -> Unit
        }
    }

    private fun updateAndDrawParticles(canvas: Canvas, unit: Float, dt: Float) {
        val iter = particles.iterator()
        while (iter.hasNext()) {
            val p = iter.next()
            p.life += dt
            if (p.life >= p.maxLife) {
                iter.remove()
                continue
            }
            p.x += p.vx * dt
            p.y += p.vy * dt
            if (p.type == ParticleType.DUST) {
                p.vy += 4f * dt
            } else {
                p.vy -= 1.5f * dt
            }

            val alphaRatio = (1f - p.life / p.maxLife).coerceIn(0f, 1f)
            paint.color = p.color
            paint.alpha = (alphaRatio * 255).toInt()

            when (p.type) {
                ParticleType.HEART -> {
                    val s = p.size * 0.55f
                    drawPx(canvas, unit, p.x - s, p.y - s, s, s)
                    drawPx(canvas, unit, p.x + s * 0.2f, p.y - s, s, s)
                    drawPx(canvas, unit, p.x - s, p.y, s * 2.2f, s)
                    drawPx(canvas, unit, p.x - s * 0.4f, p.y + s, s, s)
                }
                ParticleType.STAR -> {
                    val s = p.size * 0.65f
                    drawPx(canvas, unit, p.x - s, p.y, s * 3f, s)
                    drawPx(canvas, unit, p.x, p.y - s, s, s * 3f)
                }
                ParticleType.DUST -> {
                    drawPx(canvas, unit, p.x, p.y, p.size, p.size)
                }
                ParticleType.NOTE -> {
                    val s = p.size * 0.55f
                    drawPx(canvas, unit, p.x, p.y, s, s * 2.5f)
                    drawPx(canvas, unit, p.x - s, p.y + s * 1.8f, s * 1.5f, s)
                    drawPx(canvas, unit, p.x + s * 0.6f, p.y, s * 1.4f, s * 0.8f)
                }
                ParticleType.FISH -> {
                    // Cute mini pixel fish
                    val s = p.size * 0.7f
                    drawPx(canvas, unit, p.x - s, p.y, s * 2.4f, s * 1.4f)
                    drawPx(canvas, unit, p.x + s * 1.4f, p.y - s * 0.4f, s * 0.8f, s * 2.2f)
                }
            }
        }
        paint.alpha = 255
    }

    private fun drawPx(canvas: Canvas, unit: Float, gx: Float, gy: Float, gw: Float, gh: Float) {
        rect.set(gx * unit, gy * unit, (gx + gw) * unit, (gy + gh) * unit)
        canvas.drawRect(rect, paint)
    }
}
