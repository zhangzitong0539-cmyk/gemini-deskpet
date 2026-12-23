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

/**
 * Custom pixel-art Canvas renderer for the Gemini desktop pet.
 * Inspired by Clawd & HachimiDeskpet:
 * - Blocky pixel mascot in a Gemini cosmic hoodie holding a mini pixel laptop
 * - 5 animated states: IDLE, THINKING, TYPING, HAPPY, SLEEPING
 * - Spring squish-and-stretch bounce on tap ("Q弹回弹")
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

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    // Gemini palette
    private val colHoodDark = Color.parseColor("#3B82F6")     // Gemini Blue
    private val colHoodMid = Color.parseColor("#60A5FA")      // Light Blue
    private val colHoodPurple = Color.parseColor("#8B5CF6")   // Cosmic Purple
    private val colHoodTrim = Color.parseColor("#A78BFA")     // Soft Lavender
    private val colFace = Color.parseColor("#FFE4C4")         // Warm Peach
    private val colBlush = Color.parseColor("#FDA4AF")        // Rosy Cheek
    private val colEye = Color.parseColor("#1E293B")          // Deep Slate
    private val colEyeShine = Color.parseColor("#FFFFFF")     // White
    private val colLaptopBody = Color.parseColor("#64748B")   // Slate Silver
    private val colLaptopDark = Color.parseColor("#475569")   // Darker Slate
    private val colStarGold = Color.parseColor("#FDE047")     // Sparkle Gold
    private val colStarBlue = Color.parseColor("#38BDF8")     // Sparkle Cyan
    private val colStarPink = Color.parseColor("#F472B6")     // Sparkle Pink
    private val colShadow = Color.parseColor("#33000000")     // Soft Ground Shadow

    private val frameRunnable = object : Runnable {
        override fun run() {
            invalidate()
            postDelayed(this, 33L) // ~30 fps smooth pixel animation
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

        // 24x24 virtual pixel grid
        val grid = 24f
        val unit = minOf(width, height) / grid
        val offsetX = (width - unit * grid) / 2f
        val offsetY = (height - unit * grid) / 2f

        // Compute squish spring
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

        // State-specific vertical bob / hop
        var bobY = 0f
        when (petState) {
            PetState.IDLE -> bobY = sin(tSec * 2.4f) * 0.25f
            PetState.THINKING -> bobY = sin(tSec * 3.2f) * 0.2f
            PetState.TYPING -> bobY = sin(tSec * 14f) * 0.15f
            PetState.HAPPY -> {
                val hop = abs(sin(tSec * 5.5f))
                bobY = -hop * 2.4f
                if (!isSquishing) {
                    sx = 1f - hop * 0.08f
                    sy = 1f + hop * 0.10f
                }
            }
            PetState.SLEEPING -> bobY = 0.8f + sin(tSec * 1.4f) * 0.15f
        }

        canvas.save()
        canvas.translate(offsetX, offsetY)

        // Ground shadow
        val shadowScale = if (petState == PetState.HAPPY) 0.75f else 1.0f
        paint.color = colShadow
        val shadowW = 11f * shadowScale
        val shadowX = (grid - shadowW) / 2f
        drawPxRect(canvas, unit, shadowX, 21.2f, shadowW, 0.9f, radius = unit * 0.4f)

        // Apply squish & bob around bottom-center anchor
        val pivotX = 12f * unit
        val pivotY = 21f * unit
        canvas.scale(sx, sy, pivotX, pivotY)
        canvas.translate(0f, bobY * unit)

        // 1. Floating Gemini pixel sparkles around character
        drawFloatingSparkles(canvas, unit, tSec)

        // 2. Cute Gemini Dino/Cat Hoodie Ears & Spikes
        paint.color = colHoodPurple
        drawPx(canvas, unit, 7f, 5f, 2f, 2f)   // Left ear
        drawPx(canvas, unit, 15f, 5f, 2f, 2f)  // Right ear
        paint.color = colHoodTrim
        drawPx(canvas, unit, 7.5f, 5.5f, 1f, 1f)
        drawPx(canvas, unit, 15.5f, 5.5f, 1f, 1f)

        // Top Gemini crest pixel
        paint.color = colStarGold
        drawPx(canvas, unit, 11.5f, 4.5f, 1f, 1f)

        // 3. Hoodie Head & Body
        paint.color = colHoodDark
        drawPx(canvas, unit, 6f, 7f, 12f, 13f)
        paint.color = colHoodMid
        drawPx(canvas, unit, 7f, 7f, 10f, 2f) // Top highlight

        // Side hoodie spikes (pixel dino/cat vibe like screenshot)
        paint.color = colHoodPurple
        drawPx(canvas, unit, 18f, 9f, 1f, 1.5f)
        drawPx(canvas, unit, 18f, 12f, 1f, 1.5f)
        drawPx(canvas, unit, 18f, 15f, 1f, 1.5f)

        // 4. Inner Face Area
        paint.color = colFace
        drawPx(canvas, unit, 7.5f, 9f, 9f, 5.5f)

        // Rosy cheeks
        paint.color = colBlush
        drawPx(canvas, unit, 8f, 12.5f, 1.2f, 0.9f)
        drawPx(canvas, unit, 14.8f, 12.5f, 1.2f, 0.9f)

        // 5. Eyes (state-dependent + blinking)
        drawEyes(canvas, unit, tSec)

        // 6. Paws & Mini Laptop
        val pawOffsetL = if (petState == PetState.TYPING) sin(tSec * 22f) * 0.4f else 0f
        val pawOffsetR = if (petState == PetState.TYPING) cos(tSec * 22f) * 0.4f else 0f

        // Mini laptop in center
        paint.color = colLaptopBody
        drawPx(canvas, unit, 8f, 14.5f, 8f, 5.5f)
        paint.color = colLaptopDark
        drawPx(canvas, unit, 8f, 19.2f, 8f, 0.8f)

        // Gemini 4-point pixel star logo on laptop back
        paint.color = if (petState == PetState.THINKING || petState == PetState.TYPING) {
            if (((tSec * 6).toInt() % 2) == 0) colStarGold else colStarBlue
        } else {
            Color.parseColor("#DBEAFE")
        }
        drawPx(canvas, unit, 11.5f, 16.5f, 1f, 1f)
        drawPx(canvas, unit, 11f, 16.8f, 2f, 0.4f)
        drawPx(canvas, unit, 11.8f, 16f, 0.4f, 2f)

        // Left & Right Paws holding/typing on laptop
        paint.color = colFace
        drawPx(canvas, unit, 6f, 14.5f + pawOffsetL, 2.2f, 2f)
        drawPx(canvas, unit, 15.8f, 14.5f + pawOffsetR, 2.2f, 2f)

        // 7. State-specific overhead indicators (Thinking stars / Sleep Zzz)
        drawStateOverlay(canvas, unit, tSec)

        canvas.restore()
    }

    private fun drawEyes(canvas: Canvas, unit: Float, tSec: Float) {
        val isBlinking = (tSec % 3.5f) > 3.35f
        paint.color = colEye
        when {
            petState == PetState.SLEEPING || isBlinking -> {
                drawPx(canvas, unit, 8.8f, 11.3f, 1.8f, 0.6f)
                drawPx(canvas, unit, 13.4f, 11.3f, 1.8f, 0.6f)
            }
            petState == PetState.HAPPY -> {
                // Happy ^ ^ pixel eyes
                drawPx(canvas, unit, 8.8f, 11.2f, 0.7f, 0.7f)
                drawPx(canvas, unit, 9.4f, 10.6f, 0.8f, 0.7f)
                drawPx(canvas, unit, 10.1f, 11.2f, 0.7f, 0.7f)

                drawPx(canvas, unit, 13.2f, 11.2f, 0.7f, 0.7f)
                drawPx(canvas, unit, 13.8f, 10.6f, 0.8f, 0.7f)
                drawPx(canvas, unit, 14.5f, 11.2f, 0.7f, 0.7f)
            }
            petState == PetState.THINKING -> {
                // Looking up/sideways
                drawPx(canvas, unit, 9f, 10.3f, 1.5f, 1.6f)
                drawPx(canvas, unit, 13.6f, 10.3f, 1.5f, 1.6f)
                paint.color = colEyeShine
                drawPx(canvas, unit, 9.8f, 10.5f, 0.5f, 0.5f)
                drawPx(canvas, unit, 14.4f, 10.5f, 0.5f, 0.5f)
            }
            else -> {
                // Cute standard pixel eyes
                drawPx(canvas, unit, 8.9f, 10.5f, 1.5f, 1.7f)
                drawPx(canvas, unit, 13.6f, 10.5f, 1.5f, 1.7f)
                paint.color = colEyeShine
                drawPx(canvas, unit, 9.1f, 10.7f, 0.5f, 0.5f)
                drawPx(canvas, unit, 13.8f, 10.7f, 0.5f, 0.5f)
            }
        }
    }

    private fun drawFloatingSparkles(canvas: Canvas, unit: Float, tSec: Float) {
        val speed = when (petState) {
            PetState.TYPING, PetState.HAPPY -> 3.8f
            PetState.SLEEPING -> 0.7f
            else -> 1.8f
        }
        val pts = listOf(
            Triple(3.2f, 15.5f, colStarBlue),
            Triple(20.0f, 9.5f, colStarBlue),
            Triple(19.6f, 15.2f, colStarPink),
            Triple(4.0f, 8.0f, colStarGold)
        )
        pts.forEachIndexed { idx, (bx, by, color) ->
            val dy = sin(tSec * speed + idx * 1.6f) * 0.7f
            paint.color = color
            drawPx(canvas, unit, bx, by + dy, 0.9f, 0.9f)
        }
    }

    private fun drawStateOverlay(canvas: Canvas, unit: Float, tSec: Float) {
        when (petState) {
            PetState.THINKING -> {
                // Orbiting Gemini thinking dots above head
                for (i in 0..2) {
                    val phase = (tSec * 4f + i * 1.2f)
                    val yOff = sin(phase) * 0.45f
                    paint.color = when (i) {
                        0 -> colStarBlue
                        1 -> colHoodPurple
                        else -> colStarGold
                    }
                    drawPx(canvas, unit, 10.2f + i * 1.6f, 2.2f + yOff, 0.9f, 0.9f)
                }
            }
            PetState.SLEEPING -> {
                // Floating pixel Zzz
                val drift = (tSec * 0.9f) % 2.0f
                paint.color = colStarBlue
                val zx = 17.5f + drift * 0.6f
                val zy = 5.5f - drift * 1.5f
                drawPx(canvas, unit, zx, zy, 1.4f, 0.4f)
                drawPx(canvas, unit, zx + 0.5f, zy + 0.4f, 0.5f, 0.4f)
                drawPx(canvas, unit, zx, zy + 0.8f, 1.4f, 0.4f)
            }
            PetState.HAPPY -> {
                // Burst stars
                val pulse = abs(sin(tSec * 6f))
                paint.color = colStarGold
                drawPx(canvas, unit, 11.5f, 1.6f - pulse * 0.6f, 1.1f, 1.1f)
            }
            else -> Unit
        }
    }

    private fun drawPx(canvas: Canvas, unit: Float, gx: Float, gy: Float, gw: Float, gh: Float) {
        rect.set(gx * unit, gy * unit, (gx + gw) * unit, (gy + gh) * unit)
        canvas.drawRect(rect, paint)
    }

    private fun drawPxRect(
        canvas: Canvas,
        unit: Float,
        gx: Float,
        gy: Float,
        gw: Float,
        gh: Float,
        radius: Float
    ) {
        rect.set(gx * unit, gy * unit, (gx + gw) * unit, (gy + gh) * unit)
        canvas.drawRoundRect(rect, radius, radius, paint)
    }
}
