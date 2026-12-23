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

/**
 * Purple pixel-art cat mascot matching the user's reference screenshot:
 * - Blocky cosmic-purple pixel cat with pointy ears, 4 stubby legs, and wagging tail
 * - 5 states matching the reference strip:
 *   1. IDLE: standing + gentle tail wag + blinking
 *   2. THINKING: pixel thought bubble (...) above head
 *   3. TYPING: paws tapping on a mini pixel laptop
 *   4. HAPPY: waving paw + happy ^ ^ eyes + bounce
 *   5. SLEEPING: curled low + closed eyes + floating Z z
 * - Spring squish-and-stretch ("Q弹回弹") on tap
 */
class GeminiPetView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var petState: PetState = PetState.IDLE
        set(value) {
            field = value
            stateStartMs = SystemClock.uptimeMillis()
            invalidate()
        }

    var petAlpha: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.25f, 1.0f)
            alpha = field
        }

    private var stateStartMs = SystemClock.uptimeMillis()
    private var squishStartMs = 0L
    private var isSquishing = false

    private val paint = Paint().apply {
        isAntiAlias = false // Crisp pixel art edges
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    // Purple pixel cat palette (matching screenshot)
    private val colCatMain = Color.parseColor("#8774E8")     // Cosmic Violet
    private val colCatLight = Color.parseColor("#9D8DF1")    // Soft Highlight
    private val colCatDark = Color.parseColor("#6855C7")     // Back legs / tail shade
    private val colEye = Color.parseColor("#181336")         // Deep Pixel Eye
    private val colBubbleBg = Color.parseColor("#E2E8F0")    // Thought bubble
    private val colBubbleBorder = Color.parseColor("#64748B")
    private val colLaptop = Color.parseColor("#CBD5E1")      // Mini laptop
    private val colLaptopDark = Color.parseColor("#64748B")
    private val colSleepZ = Color.parseColor("#CBD5E1")      // Z z
    private val colShadow = Color.parseColor("#2A000000")

    private val frameRunnable = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 33L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val tSec = (now - stateStartMs) / 1000f

        val grid = 24f
        val unit = minOf(width, height) / grid
        val offsetX = (width - unit * grid) / 2f
        val offsetY = (height - unit * grid) / 2f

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
                sx = 1f + 0.24f * decay * osc
                sy = 1f - 0.22f * decay * osc
            }
        }

        var bobY = 0f
        when (petState) {
            PetState.IDLE -> bobY = sin(tSec * 2.4f) * 0.15f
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
            PetState.SLEEPING -> bobY = 0f
        }

        canvas.save()
        canvas.translate(offsetX, offsetY)

        // Ground shadow
        val shadowScale = if (petState == PetState.HAPPY) 0.78f else 1.0f
        paint.color = colShadow
        val shadowW = 12f * shadowScale
        drawPx(canvas, unit, (grid - shadowW) / 2f - 0.5f, 20.8f, shadowW, 0.8f)

        val pivotX = 11.5f * unit
        val pivotY = 20.8f * unit
        canvas.scale(sx, sy, pivotX, pivotY)
        canvas.translate(0f, bobY * unit)

        if (petState == PetState.SLEEPING) {
            drawSleepingCat(canvas, unit, tSec)
        } else {
            drawAwakeCat(canvas, unit, tSec)
        }

        drawStateIndicator(canvas, unit, tSec)

        canvas.restore()
    }

    private fun drawAwakeCat(canvas: Canvas, unit: Float, tSec: Float) {
        // 1. Curved pixel tail on the right
        val tailWag = sin(tSec * if (petState == PetState.HAPPY) 9f else 3.5f) * 0.55f
        paint.color = colCatDark
        drawPx(canvas, unit, 16.5f, 16.0f, 1.5f, 1.2f)
        drawPx(canvas, unit, 17.8f, 15.0f + tailWag * 0.4f, 1.4f, 1.2f)
        drawPx(canvas, unit, 18.8f, 13.8f + tailWag * 0.8f, 1.3f, 1.3f)
        drawPx(canvas, unit, 19.6f, 12.6f + tailWag, 1.2f, 1.2f)

        // 2. Back legs (darker purple for depth)
        paint.color = colCatDark
        drawPx(canvas, unit, 8.2f, 17.5f, 1.3f, 3.0f)
        drawPx(canvas, unit, 12.6f, 17.5f, 1.3f, 3.0f)

        // 3. Pointy cat ears
        paint.color = colCatMain
        drawPx(canvas, unit, 6.0f, 8.5f, 1.2f, 1.5f)
        drawPx(canvas, unit, 6.0f, 9.5f, 2.4f, 1.5f)

        drawPx(canvas, unit, 15.3f, 8.5f, 1.2f, 1.5f)
        drawPx(canvas, unit, 14.1f, 9.5f, 2.4f, 1.5f)

        // 4. Blocky cat body
        paint.color = colCatMain
        drawPx(canvas, unit, 6.0f, 10.8f, 10.5f, 7.0f)
        // Subtle top highlight
        paint.color = colCatLight
        drawPx(canvas, unit, 7.2f, 10.8f, 8.1f, 1.0f)

        // 5. Front legs (animated for TYPING / HAPPY)
        paint.color = colCatMain
        when (petState) {
            PetState.TYPING -> {
                // Mini pixel laptop in front on the left
                paint.color = colLaptopDark
                drawPx(canvas, unit, 2.0f, 18.8f, 5.2f, 0.9f)
                paint.color = colLaptop
                drawPx(canvas, unit, 2.2f, 16.0f, 1.0f, 3.0f)
                drawPx(canvas, unit, 3.0f, 18.2f, 4.0f, 0.8f)

                // Front paws tapping
                val pawL = sin(tSec * 22f) * 0.45f
                val pawR = cos(tSec * 22f) * 0.45f
                paint.color = colCatMain
                drawPx(canvas, unit, 5.2f, 16.6f + pawL, 1.5f, 1.4f)
                drawPx(canvas, unit, 6.8f, 17.5f + pawR, 1.4f, 2.8f)
                drawPx(canvas, unit, 14.8f, 17.5f, 1.4f, 3.0f)
            }
            PetState.HAPPY -> {
                // Raised waving paw on the right!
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

        // 6. Eyes
        val isBlinking = (tSec % 3.6f) > 3.45f
        paint.color = colEye
        when {
            isBlinking -> {
                drawPx(canvas, unit, 7.8f, 13.8f, 1.7f, 0.6f)
                drawPx(canvas, unit, 13.0f, 13.8f, 1.7f, 0.6f)
            }
            petState == PetState.HAPPY -> {
                // Happy ^ ^ pixel eyes
                drawPx(canvas, unit, 7.8f, 13.5f, 0.6f, 0.6f)
                drawPx(canvas, unit, 8.3f, 12.9f, 0.7f, 0.6f)
                drawPx(canvas, unit, 8.9f, 13.5f, 0.6f, 0.6f)

                drawPx(canvas, unit, 12.9f, 13.5f, 0.6f, 0.6f)
                drawPx(canvas, unit, 13.4f, 12.9f, 0.7f, 0.6f)
                drawPx(canvas, unit, 14.0f, 13.5f, 0.6f, 0.6f)
            }
            else -> {
                // Classic square pixel eyes like the screenshot
                drawPx(canvas, unit, 7.8f, 13.0f, 1.6f, 1.7f)
                drawPx(canvas, unit, 13.0f, 13.0f, 1.6f, 1.7f)
            }
        }
    }

    private fun drawSleepingCat(canvas: Canvas, unit: Float, tSec: Float) {
        val breathe = sin(tSec * 1.6f) * 0.15f
        // Flattened curled purple cat body
        paint.color = colCatDark
        drawPx(canvas, unit, 16.5f, 18.8f, 2.5f, 1.2f) // tucked tail

        paint.color = colCatMain
        // Low ears
        drawPx(canvas, unit, 6.2f, 13.6f + breathe, 1.4f, 1.4f)
        drawPx(canvas, unit, 14.8f, 13.6f + breathe, 1.4f, 1.4f)
        // Low body
        drawPx(canvas, unit, 6.0f, 14.8f + breathe, 11.0f, 5.5f - breathe)
        paint.color = colCatLight
        drawPx(canvas, unit, 7.2f, 14.8f + breathe, 8.6f, 0.8f)

        // Closed sleepy eyes
        paint.color = colEye
        drawPx(canvas, unit, 7.8f, 17.2f + breathe, 1.7f, 0.6f)
        drawPx(canvas, unit, 12.8f, 17.2f + breathe, 1.7f, 0.6f)
    }

    private fun drawStateIndicator(canvas: Canvas, unit: Float, tSec: Float) {
        when (petState) {
            PetState.THINKING -> {
                // Pixel thought bubble (...) above head like screenshot
                paint.color = colBubbleBorder
                drawPx(canvas, unit, 7.8f, 2.6f, 7.0f, 3.8f)
                paint.color = colBubbleBg
                drawPx(canvas, unit, 8.3f, 3.1f, 6.0f, 2.8f)
                // Little bubble tail
                paint.color = colBubbleBg
                drawPx(canvas, unit, 10.8f, 6.5f, 1.0f, 0.8f)
                drawPx(canvas, unit, 10.4f, 7.5f, 0.7f, 0.6f)

                // Animated 3 dots
                val activeDot = ((tSec * 3.5f).toInt()) % 3
                for (i in 0..2) {
                    paint.color = if (i == activeDot) colCatMain else colEye
                    val dy = if (i == activeDot) -0.3f else 0f
                    drawPx(canvas, unit, 9.4f + i * 1.6f, 4.1f + dy, 0.8f, 0.8f)
                }
            }
            PetState.SLEEPING -> {
                // Floating Z z like screenshot
                val drift = (tSec * 0.8f) % 1.8f
                paint.color = colSleepZ
                val zx = 16.5f + drift * 0.5f
                val zy = 10.5f - drift * 1.4f
                drawPx(canvas, unit, zx, zy, 1.8f, 0.45f)
                drawPx(canvas, unit, zx + 0.6f, zy + 0.45f, 0.6f, 0.45f)
                drawPx(canvas, unit, zx, zy + 0.9f, 1.8f, 0.45f)

                // Smaller z
                drawPx(canvas, unit, 14.5f, 12.2f - drift * 0.7f, 1.1f, 0.35f)
                drawPx(canvas, unit, 14.9f, 12.55f - drift * 0.7f, 0.4f, 0.35f)
                drawPx(canvas, unit, 14.5f, 12.9f - drift * 0.7f, 1.1f, 0.35f)
            }
            else -> Unit
        }
    }

    private fun drawPx(canvas: Canvas, unit: Float, gx: Float, gy: Float, gw: Float, gh: Float) {
        rect.set(gx * unit, gy * unit, (gx + gw) * unit, (gy + gh) * unit)
        canvas.drawRect(rect, paint)
    }
}
