package com.gemini.deskpet

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

enum class ParticleType {
    HEART, STAR, DUST, NOTE, FISH, ANGER, HISS, WIND
}

/**
 * Purple pixel-art cat mascot with:
 * - 9 animated states (IDLE, WALKING, THINKING, TYPING, HAPPY, JUMPING, HISSING, FALLING, SLEEPING)
 * - 4-wall rotation support (BOTTOM=0, LEFT=90, RIGHT=-90, TOP=180)
 * - Dress-up accessories (Head, Face, Neck)
 * - Elastic tail-grabbing & angry hissing physics
 * - Built-in pixel particle system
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

    var accessories: PetAccessories = PetAccessories()
        set(value) {
            field = value
            invalidate()
        }

    var flipHorizontal: Boolean = false
    var targetWallRotation: Float = 0f
    private var currentWallRotation: Float = 0f

    var targetTiltDegrees: Float = 0f
    private var currentTiltDegrees: Float = 0f

    var isDefyingGravity: Boolean = false

    // Tail grab state
    private var tailGrabActive: Boolean = false
    private var tailGrabX: Float = 0f
    private var tailGrabY: Float = 0f
    private var tailCurrentX: Float = 0f
    private var tailCurrentY: Float = 0f

    private var stateStartMs = SystemClock.uptimeMillis()
    private var squishStartMs = 0L
    private var squishStrength = 1.0f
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
    private val colWhite = Color.parseColor("#F8FAFC")
    private val colBubbleBg = Color.parseColor("#E2E8F0")
    private val colBubbleBorder = Color.parseColor("#64748B")
    private val colLaptop = Color.parseColor("#CBD5E1")
    private val colLaptopDark = Color.parseColor("#64748B")
    private val colSleepZ = Color.parseColor("#CBD5E1")
    private val colShadow = Color.parseColor("#2A000000")

    // Particles
    private val colHeart = Color.parseColor("#FB7185")
    private val colStarGold = Color.parseColor("#FDE047")
    private val colStarCyan = Color.parseColor("#38BDF8")
    private val colDust = Color.parseColor("#CBD5E1")
    private val colNote = Color.parseColor("#A78BFA")
    private val colFish = Color.parseColor("#38BDF8")
    private val colAnger = Color.parseColor("#EF4444")
    private val colHiss = Color.parseColor("#F1F5F9")
    private val colWind = Color.parseColor("#7DD3FC")

    // Accessories
    private val colGold = Color.parseColor("#FACC15")
    private val colGoldDark = Color.parseColor("#CA8A04")
    private val colRed = Color.parseColor("#EF4444")
    private val colRedDark = Color.parseColor("#B91C1C")
    private val colPink = Color.parseColor("#F472B6")
    private val colPinkSoft = Color.parseColor("#C7F472B6")
    private val colGreen = Color.parseColor("#4ADE80")
    private val colGreenDark = Color.parseColor("#16A34A")
    private val colWitch = Color.parseColor("#312E81")
    private val colWitchLight = Color.parseColor("#4338CA")
    private val colHeadphone = Color.parseColor("#38BDF8")
    private val colHeadphoneDark = Color.parseColor("#1E293B")
    private val colShades = Color.parseColor("#0F172A")
    private val colBowtie = Color.parseColor("#334155")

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

    fun triggerSquish(strength: Float = 1.0f) {
        squishStartMs = SystemClock.uptimeMillis()
        squishStrength = strength
        isSquishing = true
        invalidate()
    }

    fun setTailGrabOffset(dxGrid: Float, dyGrid: Float, active: Boolean) {
        tailGrabX = dxGrid
        tailGrabY = dyGrid
        tailGrabActive = active
    }

    private fun screenToLocalGrid(rawX: Float, rawY: Float): Pair<Float, Float> {
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        val unit = minOf(width, height) / 24f
        if (unit <= 0f) return 0f to 0f

        val offsetX = (width - unit * 24f) / 2f
        val offsetY = (height - unit * 24f) / 2f
        val sx = (rawX - loc[0] - offsetX) / unit
        val sy = (rawY - loc[1] - offsetY) / unit

        val angle = (-(currentWallRotation + currentTiltDegrees) * PI / 180.0)
        val dx = sx - 12f
        val dy = sy - 12f
        val rx = (dx * cos(angle) - dy * sin(angle) + 12f).toFloat()
        val ry = (dx * sin(angle) + dy * cos(angle) + 12f).toFloat()
        val gx = if (flipHorizontal) 24f - rx else rx
        return gx to ry
    }

    fun screenDeltaToLocalGrid(dxRaw: Float, dyRaw: Float): Pair<Float, Float> {
        val unit = minOf(width, height) / 24f
        if (unit <= 0f) return 0f to 0f
        val angle = (-(currentWallRotation + currentTiltDegrees) * PI / 180.0)
        val dx = dxRaw / unit
        val dy = dyRaw / unit
        val rx = (dx * cos(angle) - dy * sin(angle)).toFloat()
        val ry = (dx * sin(angle) + dy * cos(angle)).toFloat()
        return (if (flipHorizontal) -rx else rx) to ry
    }

    fun isPointOnTail(rawX: Float, rawY: Float): Boolean {
        if (petState == PetState.SLEEPING) return false
        val (gx, gy) = screenToLocalGrid(rawX, rawY)
        return gx in 15.8f..22.8f && gy in 10.2f..18.4f
    }

    fun spawnParticles(type: ParticleType, count: Int = 5) {
        val flipSign = if (flipHorizontal) 1f else -1f
        for (i in 0 until count) {
            val angle: Double
            val speed: Float
            val color: Int
            val startX: Float
            val startY: Float
            var size = 1.0f

            when (type) {
                ParticleType.HEART -> {
                    angle = -PI / 2.0 + Random.nextDouble(-0.9, 0.9)
                    speed = Random.nextFloat() * 4f + 3f
                    color = colHeart
                    startX = 11.5f + Random.nextFloat() * 4f - 2f
                    startY = 9.0f
                }
                ParticleType.NOTE -> {
                    angle = -PI / 2.0 + Random.nextDouble(-0.9, 0.9)
                    speed = Random.nextFloat() * 4f + 3f
                    color = colNote
                    startX = 11.5f + Random.nextFloat() * 4f - 2f
                    startY = 9.0f
                }
                ParticleType.STAR -> {
                    angle = Random.nextDouble(0.0, PI * 2.0)
                    speed = Random.nextFloat() * 7f + 4f
                    color = if (i % 2 == 0) colStarGold else colStarCyan
                    startX = 11.5f + Random.nextFloat() * 4f - 2f
                    startY = 12.5f
                }
                ParticleType.DUST -> {
                    angle = -PI / 2.0 + Random.nextDouble(-1.3, 1.3)
                    speed = Random.nextFloat() * 4f + 2f
                    color = colDust
                    startX = 11.5f + Random.nextFloat() * 6f - 3f
                    startY = 19.5f
                    size = 0.85f
                }
                ParticleType.FISH -> {
                    angle = PI / 2.0 + Random.nextDouble(-0.4, 0.4)
                    speed = Random.nextFloat() * 3f + 4f
                    color = colFish
                    startX = 11.5f + Random.nextFloat() * 4f - 2f
                    startY = 3.0f
                }
                ParticleType.ANGER -> {
                    angle = -PI / 2.0 + Random.nextDouble(-0.8, 0.8)
                    speed = Random.nextFloat() * 3.5f + 2.5f
                    color = colAnger
                    startX = 11.5f + Random.nextFloat() * 6f - 3f
                    startY = 7.5f
                    size = 1.15f
                }
                ParticleType.HISS -> {
                    val baseAngle = if (flipSign < 0f) PI else 0.0
                    angle = baseAngle + Random.nextDouble(-0.45, 0.45)
                    speed = Random.nextFloat() * 7f + 6f
                    color = colHiss
                    startX = 12f + flipSign * 6f
                    startY = 13.5f + Random.nextFloat() * 2f - 1f
                    size = 0.9f
                }
                ParticleType.WIND -> {
                    val baseAngle = if (flipSign < 0f) 0.0 else PI
                    angle = baseAngle + Random.nextDouble(-0.25, 0.25)
                    speed = Random.nextFloat() * 8f + 7f
                    color = if (i % 2 == 0) colWind else colWhite
                    startX = 12f - flipSign * 4f
                    startY = 10f + Random.nextFloat() * 7f
                    size = 1.0f
                }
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
                    size = size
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

        // Elastic tail spring
        val targetTx = if (tailGrabActive) tailGrabX else 0f
        val targetTy = if (tailGrabActive) tailGrabY else 0f
        val tailLerp = if (tailGrabActive) 0.38f else 0.26f
        tailCurrentX += (targetTx - tailCurrentX) * tailLerp
        tailCurrentY += (targetTy - tailCurrentY) * tailLerp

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
                sx = 1f + 0.25f * squishStrength * decay * osc
                sy = 1f - 0.22f * squishStrength * decay * osc
            }
        }

        var bobY = 0f
        var shakeX = 0f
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
            PetState.JUMPING -> {
                bobY = -abs(sin(tSec * 4.5f)) * 1.4f
                if (!isSquishing) {
                    sx = 1.12f
                    sy = 0.89f
                }
            }
            PetState.HISSING -> {
                shakeX = sin(tSec * 46f) * 0.28f
                bobY = abs(sin(tSec * 18f)) * -0.18f
                if (!isSquishing) {
                    sx = 1.05f
                    sy = 1.06f
                }
            }
            PetState.FALLING -> bobY = sin(tSec * 14f) * 0.25f
            PetState.SLEEPING -> bobY = 0f
        }

        if (tailGrabActive) {
            shakeX += sin(tSec * 38f) * 0.2f
        }

        canvas.save()
        canvas.translate(offsetX, offsetY)

        canvas.save()
        val center = 12f * unit
        canvas.rotate(currentWallRotation + currentTiltDegrees, center, center)

        if (petState != PetState.FALLING && petState != PetState.JUMPING) {
            val shadowScale = if (petState == PetState.HAPPY) 0.78f else 1.0f
            paint.color = colShadow
            val shadowW = 12f * shadowScale
            drawPx(canvas, unit, (grid - shadowW) / 2f - 0.5f, 20.8f, shadowW, 0.8f)
        }

        val pivotX = 12f * unit
        val pivotY = 20.8f * unit
        val flipX = if (flipHorizontal) -1f else 1f
        canvas.scale(sx * flipX, sy, pivotX, pivotY)
        canvas.translate(shakeX * unit, bobY * unit)

        if (petState == PetState.SLEEPING) {
            drawSleepingCat(canvas, unit, tSec)
        } else {
            drawAwakeCat(canvas, unit, tSec)
        }

        drawStateIndicator(canvas, unit, tSec)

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

        updateAndDrawParticles(canvas, unit, dtFrame)
        canvas.restore()
    }

    private fun drawTail(canvas: Canvas, unit: Float, tSec: Float) {
        if (petState == PetState.HISSING) {
            val shiver = sin(tSec * 42f) * 0.35f
            paint.color = colCatDark
            drawPx(canvas, unit, 16.2f, 14.5f, 2.0f, 2.2f)
            drawPx(canvas, unit, 17.5f + shiver * 0.4f, 11.8f, 2.4f, 3.2f)
            drawPx(canvas, unit, 17.8f + shiver, 8.8f, 2.7f, 3.4f)
            drawPx(canvas, unit, 18.2f + shiver * 1.2f, 6.8f, 2.2f, 2.4f)
            paint.color = colCatLight
            drawPx(canvas, unit, 18.3f + shiver, 9.2f, 0.9f, 2.4f)
            return
        }

        if (petState == PetState.JUMPING) {
            val flutter = sin(tSec * 18f) * 0.35f
            paint.color = colCatDark
            drawPx(canvas, unit, 16.2f, 14.8f, 2.0f, 1.3f)
            drawPx(canvas, unit, 18.0f, 14.4f + flutter * 0.4f, 2.0f, 1.3f)
            drawPx(canvas, unit, 19.8f, 14.0f + flutter * 0.8f, 2.0f, 1.2f)
            drawPx(canvas, unit, 21.4f, 13.7f + flutter, 1.4f, 1.1f)
            return
        }

        val tailSpeed = when {
            petState == PetState.HAPPY || petState == PetState.WALKING -> 9f
            petState == PetState.FALLING -> 16f
            tailGrabActive -> 28f
            else -> 3.5f
        }
        val tailWag = if (tailGrabActive) sin(tSec * tailSpeed) * 0.28f else sin(tSec * tailSpeed) * 0.6f

        val s0x = 16.5f
        val s0y = 16.0f
        val s1x = 17.8f + tailCurrentX * 0.32f
        val s1y = 15.0f + tailWag * 0.4f + tailCurrentY * 0.32f
        val s2x = 18.8f + tailCurrentX * 0.68f
        val s2y = 13.8f + tailWag * 0.8f + tailCurrentY * 0.68f
        val s3x = 19.6f + tailCurrentX
        val s3y = 12.6f + tailWag + tailCurrentY

        paint.color = colCatDark
        drawPx(canvas, unit, s0x, s0y, 1.5f, 1.2f)
        drawPx(canvas, unit, s1x, s1y, 1.4f, 1.2f)
        drawPx(canvas, unit, s2x, s2y, 1.3f, 1.3f)
        drawPx(canvas, unit, s3x, s3y, 1.2f, 1.2f)

        if (tailGrabActive) {
            paint.color = colAnger
            val pulse = 0.65f + abs(sin(tSec * 8f)) * 0.35f
            paint.alpha = (pulse * 255).toInt()
            drawPx(canvas, unit, s3x + 0.1f, s3y + 0.1f, 1.0f, 1.0f)
            paint.alpha = 255
        }
    }

    private fun drawAwakeCat(canvas: Canvas, unit: Float, tSec: Float) {
        val isHissing = petState == PetState.HISSING
        val isJumping = petState == PetState.JUMPING

        drawTail(canvas, unit, tSec)

        // Back legs
        paint.color = colCatDark
        when {
            petState == PetState.WALKING -> {
                val strideA = sin(tSec * 11f) * 1.1f
                val strideB = -strideA
                drawPx(canvas, unit, 8.2f + strideA * 0.6f, 17.5f - maxOf(0f, strideA) * 0.5f, 1.3f, 2.9f)
                drawPx(canvas, unit, 12.6f + strideB * 0.6f, 17.5f - maxOf(0f, strideB) * 0.5f, 1.3f, 2.9f)
            }
            petState == PetState.FALLING -> {
                val flail = sin(tSec * 20f) * 0.8f
                drawPx(canvas, unit, 8.0f, 17.2f + flail, 1.3f, 2.8f)
                drawPx(canvas, unit, 12.6f, 17.2f - flail, 1.3f, 2.8f)
            }
            isJumping -> {
                drawPx(canvas, unit, 7.6f, 17.2f, 1.4f, 2.0f)
                drawPx(canvas, unit, 13.8f, 17.0f, 2.2f, 1.7f)
            }
            isHissing -> {
                drawPx(canvas, unit, 7.6f, 17.4f, 1.4f, 3.2f)
                drawPx(canvas, unit, 13.2f, 17.4f, 1.4f, 3.2f)
            }
            else -> {
                drawPx(canvas, unit, 8.2f, 17.5f, 1.3f, 3.0f)
                drawPx(canvas, unit, 12.6f, 17.5f, 1.3f, 3.0f)
            }
        }

        // Pointy ears (flattened airplane ears when hissing or tail-grabbed)
        paint.color = colCatMain
        when {
            isHissing || tailGrabActive -> {
                drawPx(canvas, unit, 5.2f, 9.8f, 2.8f, 1.2f)
                drawPx(canvas, unit, 4.6f, 10.4f, 1.8f, 1.0f)
                drawPx(canvas, unit, 14.4f, 9.8f, 2.8f, 1.2f)
                drawPx(canvas, unit, 15.8f, 10.4f, 1.8f, 1.0f)
            }
            isJumping -> {
                drawPx(canvas, unit, 6.8f, 8.8f, 1.4f, 1.3f)
                drawPx(canvas, unit, 6.2f, 9.6f, 2.4f, 1.4f)
                drawPx(canvas, unit, 15.7f, 8.8f, 1.4f, 1.3f)
                drawPx(canvas, unit, 14.5f, 9.6f, 2.4f, 1.4f)
            }
            else -> {
                drawPx(canvas, unit, 6.0f, 8.5f, 1.2f, 1.5f)
                drawPx(canvas, unit, 6.0f, 9.5f, 2.4f, 1.5f)
                drawPx(canvas, unit, 15.3f, 8.5f, 1.2f, 1.5f)
                drawPx(canvas, unit, 14.1f, 9.5f, 2.4f, 1.5f)
            }
        }

        // Body
        paint.color = colCatMain
        if (isHissing) {
            drawPx(canvas, unit, 6.0f, 10.8f, 10.5f, 7.0f)
            drawPx(canvas, unit, 7.5f, 9.3f, 7.5f, 1.6f)
            drawPx(canvas, unit, 9.0f, 8.4f, 4.6f, 1.1f)
            paint.color = colCatLight
            drawPx(canvas, unit, 9.2f, 8.4f, 4.2f, 0.7f)
            drawPx(canvas, unit, 7.6f, 9.4f, 1.0f, 0.7f)
            drawPx(canvas, unit, 13.8f, 9.4f, 1.0f, 0.7f)
        } else {
            drawPx(canvas, unit, 6.0f, 10.8f, 10.5f, 7.0f)
            paint.color = colCatLight
            drawPx(canvas, unit, 7.2f, 10.8f, 8.1f, 1.0f)
        }

        drawNeckAccessory(
            canvas,
            unit,
            tSec,
            accessories.neck,
            16.1f,
            if (isJumping) 18f else if (petState == PetState.WALKING) 11f else 4.2f
        )

        // Front legs
        paint.color = colCatMain
        when {
            petState == PetState.WALKING -> {
                val strideA = -sin(tSec * 11f) * 1.1f
                val strideB = -strideA
                drawPx(canvas, unit, 6.2f + strideA * 0.6f, 17.5f - maxOf(0f, strideA) * 0.5f, 1.4f, 2.9f)
                drawPx(canvas, unit, 14.8f + strideB * 0.6f, 17.5f - maxOf(0f, strideB) * 0.5f, 1.4f, 2.9f)
            }
            petState == PetState.FALLING -> {
                val flail = cos(tSec * 20f) * 0.9f
                drawPx(canvas, unit, 5.8f, 16.5f + flail, 1.4f, 2.8f)
                drawPx(canvas, unit, 15.0f, 16.5f - flail, 1.4f, 2.8f)
            }
            isJumping -> {
                drawPx(canvas, unit, 4.4f, 15.6f, 2.2f, 1.5f)
                drawPx(canvas, unit, 5.0f, 17.0f, 1.8f, 1.6f)
                drawPx(canvas, unit, 15.2f, 17.2f, 2.1f, 1.6f)
            }
            isHissing -> {
                drawPx(canvas, unit, 5.5f, 17.4f, 1.5f, 3.2f)
                drawPx(canvas, unit, 15.2f, 17.4f, 1.5f, 3.2f)
            }
            petState == PetState.TYPING -> {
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
            petState == PetState.HAPPY -> {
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

        // Eyes & Mouth
        val isBlinking = (tSec % 3.6f) > 3.45f
        paint.color = colEye
        when {
            isHissing -> {
                drawPx(canvas, unit, 7.2f, 12.6f, 1.2f, 0.9f)
                drawPx(canvas, unit, 8.2f, 13.1f, 1.3f, 1.0f)
                drawPx(canvas, unit, 14.0f, 12.6f, 1.2f, 0.9f)
                drawPx(canvas, unit, 12.9f, 13.1f, 1.3f, 1.0f)
                paint.color = colWhite
                drawPx(canvas, unit, 8.3f, 13.2f, 0.5f, 0.5f)
                drawPx(canvas, unit, 13.0f, 13.2f, 0.5f, 0.5f)
                paint.color = colEye
                drawPx(canvas, unit, 9.6f, 14.8f, 3.0f, 1.9f)
                paint.color = colRed
                drawPx(canvas, unit, 10.1f, 15.8f, 2.0f, 0.8f)
                paint.color = colWhite
                drawPx(canvas, unit, 9.8f, 14.8f, 0.6f, 0.8f)
                drawPx(canvas, unit, 11.8f, 14.8f, 0.6f, 0.8f)
            }
            tailGrabActive -> {
                drawPx(canvas, unit, 7.4f, 12.8f, 0.8f, 0.7f)
                drawPx(canvas, unit, 8.2f, 13.4f, 0.8f, 0.7f)
                drawPx(canvas, unit, 7.4f, 14.0f, 0.8f, 0.7f)
                drawPx(canvas, unit, 14.2f, 12.8f, 0.8f, 0.7f)
                drawPx(canvas, unit, 13.4f, 13.4f, 0.8f, 0.7f)
                drawPx(canvas, unit, 14.2f, 14.0f, 0.8f, 0.7f)
                drawPx(canvas, unit, 10.4f, 15.0f, 1.6f, 0.6f)
            }
            petState == PetState.FALLING -> {
                drawPx(canvas, unit, 7.6f, 12.8f, 0.7f, 0.7f)
                drawPx(canvas, unit, 8.3f, 13.4f, 0.7f, 0.7f)
                drawPx(canvas, unit, 7.6f, 14.0f, 0.7f, 0.7f)
                drawPx(canvas, unit, 14.2f, 12.8f, 0.7f, 0.7f)
                drawPx(canvas, unit, 13.5f, 13.4f, 0.7f, 0.7f)
                drawPx(canvas, unit, 14.2f, 14.0f, 0.7f, 0.7f)
            }
            isJumping -> {
                drawPx(canvas, unit, 7.4f, 12.9f, 1.7f, 1.7f)
                drawPx(canvas, unit, 12.6f, 12.9f, 1.7f, 1.7f)
                paint.color = colWhite
                drawPx(canvas, unit, 7.6f, 13.1f, 0.6f, 0.6f)
                drawPx(canvas, unit, 12.8f, 13.1f, 0.6f, 0.6f)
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

        drawFaceAccessory(canvas, unit, accessories.face, 13.0f, false)
        drawHeadAccessory(canvas, unit, tSec, accessories.head, if (isHissing) 8.8f else 10.6f, 6.0f, 10.5f)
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

        drawNeckAccessory(canvas, unit, tSec, accessories.neck, 18.7f, 1.8f)

        paint.color = colEye
        drawPx(canvas, unit, 7.8f, 17.2f + breathe, 1.7f, 0.6f)
        drawPx(canvas, unit, 12.8f, 17.2f + breathe, 1.7f, 0.6f)

        drawFaceAccessory(canvas, unit, accessories.face, 17.2f + breathe, true)
        drawHeadAccessory(canvas, unit, tSec, accessories.head, 14.6f + breathe, 6.0f, 11.0f)
    }

    private fun drawHeadAccessory(
        canvas: Canvas,
        unit: Float,
        tSec: Float,
        headType: HeadAccessory,
        bodyTopY: Float,
        bodyX: Float,
        bodyW: Float
    ) {
        val centerX = bodyX + bodyW / 2f
        when (headType) {
            HeadAccessory.CROWN -> {
                val y = bodyTopY - 3.0f
                paint.color = colGoldDark
                drawPx(canvas, unit, centerX - 3.2f, y + 2.0f, 6.4f, 1.0f)
                paint.color = colGold
                drawPx(canvas, unit, centerX - 3.2f, y + 0.4f, 1.3f, 2.2f)
                drawPx(canvas, unit, centerX - 0.8f, y - 0.6f, 1.6f, 3.2f)
                drawPx(canvas, unit, centerX + 1.9f, y + 0.4f, 1.3f, 2.2f)
                drawPx(canvas, unit, centerX - 2.6f, y + 1.5f, 5.2f, 1.2f)
                paint.color = colRed
                drawPx(canvas, unit, centerX - 0.4f, y + 1.4f, 0.8f, 0.8f)
                paint.color = colStarCyan
                drawPx(canvas, unit, centerX - 2.2f, y + 1.5f, 0.7f, 0.7f)
                drawPx(canvas, unit, centerX + 1.5f, y + 1.5f, 0.7f, 0.7f)
            }
            HeadAccessory.WITCH_HAT -> {
                val y = bodyTopY - 0.9f
                paint.color = colWitch
                drawPx(canvas, unit, centerX - 5.2f, y, 10.4f, 1.2f)
                paint.color = colGold
                drawPx(canvas, unit, centerX - 3.3f, y - 1.0f, 6.6f, 1.0f)
                paint.color = colGoldDark
                drawPx(canvas, unit, centerX - 0.6f, y - 1.1f, 1.2f, 1.2f)
                paint.color = colWitchLight
                drawPx(canvas, unit, centerX - 3.0f, y - 2.4f, 6.0f, 1.4f)
                drawPx(canvas, unit, centerX - 2.0f, y - 3.8f, 4.4f, 1.4f)
                paint.color = colWitch
                drawPx(canvas, unit, centerX - 0.8f, y - 5.0f, 3.0f, 1.3f)
                drawPx(canvas, unit, centerX + 0.6f, y - 5.9f, 1.8f, 1.0f)
                drawPx(canvas, unit, centerX + 1.6f, y - 6.3f, 1.0f, 0.8f)
            }
            HeadAccessory.SPROUT -> {
                val sway = sin(tSec * 3.8f) * 0.35f
                paint.color = colGreenDark
                drawPx(canvas, unit, centerX - 0.4f, bodyTopY - 2.2f, 0.8f, 2.4f)
                paint.color = colGreen
                drawPx(canvas, unit, centerX - 2.8f + sway * 0.5f, bodyTopY - 3.2f, 2.4f, 1.2f)
                drawPx(canvas, unit, centerX - 3.3f + sway * 0.6f, bodyTopY - 3.8f, 1.5f, 0.9f)
                drawPx(canvas, unit, centerX + 0.4f + sway * 0.5f, bodyTopY - 3.4f, 2.5f, 1.2f)
                drawPx(canvas, unit, centerX + 1.6f + sway * 0.6f, bodyTopY - 4.1f, 1.5f, 0.9f)
            }
            HeadAccessory.HALO -> {
                val floatY = sin(tSec * 3.2f) * 0.45f
                val y = bodyTopY - 3.8f + floatY
                paint.color = colGold
                drawPx(canvas, unit, centerX - 3.0f, y, 6.0f, 0.9f)
                drawPx(canvas, unit, centerX - 3.8f, y + 0.6f, 1.2f, 0.8f)
                drawPx(canvas, unit, centerX + 2.6f, y + 0.6f, 1.2f, 0.8f)
                paint.color = colStarGold
                drawPx(canvas, unit, centerX - 2.6f, y + 1.1f, 5.2f, 0.7f)
            }
            HeadAccessory.HEADPHONES -> {
                paint.color = colHeadphoneDark
                drawPx(canvas, unit, bodyX - 0.3f, bodyTopY - 0.8f, bodyW + 0.6f, 1.1f)
                drawPx(canvas, unit, bodyX - 0.6f, bodyTopY, 1.1f, 3.6f)
                drawPx(canvas, unit, bodyX + bodyW - 0.5f, bodyTopY, 1.1f, 3.6f)
                paint.color = colHeadphone
                drawPx(canvas, unit, bodyX - 1.5f, bodyTopY + 1.8f, 1.8f, 3.2f)
                drawPx(canvas, unit, bodyX + bodyW - 0.3f, bodyTopY + 1.8f, 1.8f, 3.2f)
                paint.color = colWhite
                drawPx(canvas, unit, bodyX - 1.2f, bodyTopY + 2.3f, 0.6f, 1.0f)
                drawPx(canvas, unit, bodyX + bodyW + 0.3f, bodyTopY + 2.3f, 0.6f, 1.0f)
            }
            HeadAccessory.BOW -> {
                val bx = bodyX + bodyW - 2.4f
                val by = bodyTopY - 1.6f
                paint.color = colPink
                drawPx(canvas, unit, bx - 1.9f, by, 1.8f, 2.0f)
                drawPx(canvas, unit, bx + 0.8f, by, 1.8f, 2.0f)
                paint.color = colRed
                drawPx(canvas, unit, bx - 0.2f, by + 0.4f, 1.2f, 1.2f)
                paint.color = colWhite
                drawPx(canvas, unit, bx - 1.4f, by + 0.3f, 0.6f, 0.6f)
                drawPx(canvas, unit, bx + 1.5f, by + 0.3f, 0.6f, 0.6f)
            }
            HeadAccessory.NONE -> Unit
        }
    }

    private fun drawFaceAccessory(
        canvas: Canvas,
        unit: Float,
        faceType: FaceAccessory,
        eyeY: Float,
        sleeping: Boolean
    ) {
        when (faceType) {
            FaceAccessory.BLUSH -> {
                paint.color = colPinkSoft
                drawPx(canvas, unit, 6.4f, eyeY + 1.6f, 1.6f, 0.9f)
                drawPx(canvas, unit, 14.3f, eyeY + 1.6f, 1.6f, 0.9f)
            }
            FaceAccessory.SUNGLASSES -> {
                if (!sleeping) {
                    paint.color = colShades
                    drawPx(canvas, unit, 6.9f, eyeY - 0.2f, 3.3f, 2.1f)
                    drawPx(canvas, unit, 10.2f, eyeY + 0.2f, 2.2f, 0.8f)
                    drawPx(canvas, unit, 12.2f, eyeY - 0.2f, 3.3f, 2.1f)
                    drawPx(canvas, unit, 6.0f, eyeY + 0.1f, 1.0f, 0.6f)
                    drawPx(canvas, unit, 15.5f, eyeY + 0.1f, 1.0f, 0.6f)
                    paint.color = colWhite
                    drawPx(canvas, unit, 7.4f, eyeY + 0.1f, 0.8f, 0.5f)
                    drawPx(canvas, unit, 8.0f, eyeY + 0.6f, 0.6f, 0.5f)
                    drawPx(canvas, unit, 12.7f, eyeY + 0.1f, 0.8f, 0.5f)
                    drawPx(canvas, unit, 13.3f, eyeY + 0.6f, 0.6f, 0.5f)
                }
            }
            FaceAccessory.NONE -> Unit
        }
    }

    private fun drawNeckAccessory(
        canvas: Canvas,
        unit: Float,
        tSec: Float,
        neckType: NeckAccessory,
        neckY: Float,
        flutterSpeed: Float
    ) {
        when (neckType) {
            NeckAccessory.SCARF -> {
                val flutter = sin(tSec * flutterSpeed) * 0.45f
                paint.color = colRed
                drawPx(canvas, unit, 5.8f, neckY, 11.0f, 1.5f)
                paint.color = colRedDark
                drawPx(canvas, unit, 6.0f, neckY + 1.1f, 10.5f, 0.5f)
                paint.color = colRed
                drawPx(canvas, unit, 14.8f, neckY + 1.2f, 2.2f, 1.5f)
                drawPx(canvas, unit, 16.2f + flutter * 0.4f, neckY + 2.2f, 2.0f, 1.4f)
                paint.color = colGold
                drawPx(canvas, unit, 15.4f, neckY + 1.6f, 1.2f, 0.5f)
            }
            NeckAccessory.BELL -> {
                paint.color = colRed
                drawPx(canvas, unit, 6.0f, neckY, 10.5f, 1.1f)
                paint.color = colGoldDark
                drawPx(canvas, unit, 10.2f, neckY + 0.9f, 2.1f, 1.9f)
                paint.color = colGold
                drawPx(canvas, unit, 10.4f, neckY + 0.8f, 1.7f, 1.5f)
                paint.color = colEye
                drawPx(canvas, unit, 11.0f, neckY + 1.6f, 0.5f, 0.6f)
            }
            NeckAccessory.BOWTIE -> {
                val bx = 9.3f
                paint.color = colBowtie
                drawPx(canvas, unit, bx - 1.4f, neckY + 0.2f, 2.0f, 1.8f)
                drawPx(canvas, unit, bx + 2.0f, neckY + 0.2f, 2.0f, 1.8f)
                paint.color = colGold
                drawPx(canvas, unit, bx + 0.6f, neckY + 0.5f, 1.4f, 1.2f)
            }
            NeckAccessory.NONE -> Unit
        }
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
            PetState.HISSING -> {
                val pulse = if (sin(tSec * 14f) > 0f) 1.12f else 0.96f
                val ax = 4.2f
                val ay = 6.2f
                val seg = 0.95f * pulse
                val t = 0.45f
                paint.color = colAnger
                drawPx(canvas, unit, ax, ay, seg, t)
                drawPx(canvas, unit, ax + seg - t, ay - seg + t, t, seg)
                drawPx(canvas, unit, ax + seg + 0.55f, ay - seg + t, t, seg)
                drawPx(canvas, unit, ax + seg + 0.55f, ay, seg, t)
                drawPx(canvas, unit, ax, ay + 0.95f, seg, t)
                drawPx(canvas, unit, ax + seg - t, ay + 0.95f, t, seg)
                drawPx(canvas, unit, ax + seg + 0.55f, ay + 0.95f, seg, t)
                drawPx(canvas, unit, ax + seg + 0.55f, ay + 0.95f, t, seg)

                val cycle = (tSec * 5.2f) % 1f
                paint.color = colHiss
                paint.alpha = ((1f - cycle) * 255).toInt().coerceIn(0, 255)
                val puffX = 5.4f - cycle * 3.8f
                drawPx(canvas, unit, puffX, 14.5f, 1.3f, 0.7f)
                drawPx(canvas, unit, puffX + 0.6f, 15.6f, 1.1f, 0.6f)
                drawPx(canvas, unit, puffX + 0.2f, 13.4f, 1.0f, 0.6f)
                paint.alpha = 255
            }
            PetState.JUMPING -> {
                val cycle = (tSec * 7.5f) % 1f
                paint.alpha = (0.85f * (1f - cycle * 0.6f) * 255).toInt().coerceIn(0, 255)
                paint.color = colWind
                drawPx(canvas, unit, 17.8f + cycle * 2.5f, 11.4f, 2.2f, 0.6f)
                paint.color = colWhite
                drawPx(canvas, unit, 18.6f + cycle * 2.0f, 16.5f, 2.0f, 0.6f)
                paint.alpha = 255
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
            when (p.type) {
                ParticleType.DUST -> p.vy += 4f * dt
                ParticleType.HISS, ParticleType.WIND -> p.vx *= 0.94f
                else -> p.vy -= 1.5f * dt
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
                ParticleType.DUST -> drawPx(canvas, unit, p.x, p.y, p.size, p.size)
                ParticleType.NOTE -> {
                    val s = p.size * 0.55f
                    drawPx(canvas, unit, p.x, p.y, s, s * 2.5f)
                    drawPx(canvas, unit, p.x - s, p.y + s * 1.8f, s * 1.5f, s)
                    drawPx(canvas, unit, p.x + s * 0.6f, p.y, s * 1.4f, s * 0.8f)
                }
                ParticleType.FISH -> {
                    val s = p.size * 0.7f
                    drawPx(canvas, unit, p.x - s, p.y, s * 2.4f, s * 1.4f)
                    drawPx(canvas, unit, p.x + s * 1.4f, p.y - s * 0.4f, s * 0.8f, s * 2.2f)
                }
                ParticleType.ANGER -> {
                    val s = p.size * 0.5f
                    drawPx(canvas, unit, p.x - s, p.y - s, s, s * 2.2f)
                    drawPx(canvas, unit, p.x - s * 1.6f, p.y - s * 0.3f, s * 2.4f, s)
                }
                ParticleType.HISS -> drawPx(canvas, unit, p.x, p.y, p.size * 1.2f, p.size * 0.7f)
                ParticleType.WIND -> drawPx(canvas, unit, p.x, p.y, p.size * 2.4f, p.size * 0.55f)
            }
        }
        paint.alpha = 255
    }

    private fun drawPx(canvas: Canvas, unit: Float, gx: Float, gy: Float, gw: Float, gh: Float) {
        rect.set(gx * unit, gy * unit, (gx + gw) * unit, (gy + gh) * unit)
        canvas.drawRect(rect, paint)
    }
}
