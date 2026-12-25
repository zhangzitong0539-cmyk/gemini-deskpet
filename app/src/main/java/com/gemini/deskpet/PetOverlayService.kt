package com.gemini.deskpet

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class WallEdge(val rotationDeg: Float) {
    BOTTOM(0f),
    LEFT(90f),
    RIGHT(-90f),
    TOP(180f)
}

class PetOverlayService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START = "com.gemini.deskpet.START"
        const val ACTION_STOP = "com.gemini.deskpet.STOP"
        const val ACTION_UPDATE = "com.gemini.deskpet.UPDATE"
        const val ACTION_FEED_FISH = "com.gemini.deskpet.FEED_FISH"
        const val ACTION_RECENTER = "com.gemini.deskpet.RECENTER"
        const val ACTION_WALL_JUMP = "com.gemini.deskpet.WALL_JUMP"
        const val ACTION_HISS = "com.gemini.deskpet.HISS"

        const val EXTRA_SIZE_DP = "size_dp"
        const val EXTRA_ALPHA = "alpha"
        const val EXTRA_STATE = "state"
        const val EXTRA_JUST_PET = "just_pet"
        const val EXTRA_GRAVITY = "gravity_enabled"
        const val EXTRA_EDGE_WALK = "edge_walk_enabled"
        const val EXTRA_WALL_JUMP = "wall_jump_enabled"
        const val EXTRA_DEFY_GRAVITY = "defy_gravity_allowed"
        const val EXTRA_HAPTIC = "haptic_enabled"
        const val EXTRA_HEAD_ACC = "head_acc"
        const val EXTRA_FACE_ACC = "face_acc"
        const val EXTRA_NECK_ACC = "neck_acc"

        private const val CHANNEL_ID = "gemini_deskpet_channel"
        private const val NOTIF_ID = 1001
        private const val AUTO_SLEEP_MS = 5 * 60 * 1000L

        var isRunning = false
            private set
    }

    private data class TouchSample(val x: Float, val y: Float, val tMs: Long)
    private data class ScreenBounds(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)
    private data class JumpArc(
        val startX: Float,
        val startY: Float,
        val targetX: Float,
        val targetY: Float,
        val targetEdge: WallEdge,
        val arcHeight: Float,
        var elapsed: Float,
        val duration: Float,
        val remainingHops: Int,
        var windTimer: Float
    )

    private lateinit var windowManager: WindowManager
    private lateinit var sensorManager: SensorManager
    private var accelerometer: Sensor? = null

    private lateinit var container: LinearLayout
    private lateinit var petView: GeminiPetView
    private lateinit var bubbleView: TextView
    private lateinit var layoutParams: WindowManager.LayoutParams

    private val handler = Handler(Looper.getMainLooper())

    // Settings
    private var justPetMode = false
    private var gravityEnabled = true
    private var edgeWalkEnabled = true
    private var wallJumpEnabled = true
    private var defyGravityAllowed = true
    private var hapticEnabled = true
    private var petSizeDp = 110

    // Physics state (px, px/s)
    private var posX = 120f
    private var posY = 360f
    private var velX = 0f
    private var velY = 0f
    private var gravX = 0f
    private var gravY = 1800f
    private var isDragging = false
    private var isTailGrabbing = false
    private var tailStretchDist = 0f
    private var lastPhysicsMs = SystemClock.uptimeMillis()
    private var lastShakeMs = 0L
    private var lastTapMs = 0L

    // 4-Edge Walking, Wall-Jump & Autonomous Gravity Defiance AI
    private var attachedEdge: WallEdge? = WallEdge.BOTTOM
    private var isWalking = false
    private var walkDir = 1f
    private var nextWalkSwitchMs = SystemClock.uptimeMillis() + 3000L
    private var manualStateUntilMs = 0L

    private var catDefyingGravity = false
    private var nextDefyDecisionMs = SystemClock.uptimeMillis() + 9000L
    private var nextWallJumpMs = SystemClock.uptimeMillis() + 11000L
    private var wallAttachCooldownMs = 0L
    private var jumpArc: JumpArc? = null

    private val physicsRunnable = object : Runnable {
        override fun run() {
            stepPhysics()
            handler.postDelayed(this, 16L)
        }
    }

    private val autoSleepRunnable = Runnable {
        if (::petView.isInitialized && petView.petState != PetState.SLEEPING && jumpArc == null && !isTailGrabbing) {
            isWalking = false
            catDefyingGravity = false
            petView.isDefyingGravity = false
            petView.petState = PetState.SLEEPING
            showBubble("Zzz... 休息一下")
        }
    }

    private val hideBubbleRunnable = Runnable {
        if (::bubbleView.isInitialized) {
            bubbleView.visibility = View.INVISIBLE
        }
    }

    private val hissEndRunnable = Runnable {
        if (::petView.isInitialized && petView.petState == PetState.HISSING) {
            petView.petState = PetState.IDLE
        }
    }

    private val hissPuffRunnable = object : Runnable {
        override fun run() {
            if (::petView.isInitialized && petView.petState == PetState.HISSING) {
                petView.spawnParticles(ParticleType.HISS, 3)
                handler.postDelayed(this, 360L)
            }
        }
    }

    private val nextHopRunnable = Runnable {
        if (::petView.isInitialized && !isDragging && !isTailGrabbing) {
            startWallJump(0)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        setupOverlayView()
        registerSensorsIfNeeded()
        lastPhysicsMs = SystemClock.uptimeMillis()
        handler.post(physicsRunnable)
        resetAutoSleepTimer()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_FEED_FISH -> feedFish()
            ACTION_RECENTER -> recenterPet()
            ACTION_WALL_JUMP -> {
                val hops = if (Random.nextFloat() < 0.6f) 1 else 0
                startWallJump(hops)
            }
            ACTION_HISS -> triggerHissReaction()
            ACTION_UPDATE -> {
                intent.getIntExtra(EXTRA_SIZE_DP, -1).takeIf { it in 64..220 }?.let { newSize ->
                    petSizeDp = newSize
                    val px = dpToPx(petSizeDp)
                    petView.layoutParams = LinearLayout.LayoutParams(px, px)
                    windowManager.updateViewLayout(container, layoutParams)
                }
                if (intent.hasExtra(EXTRA_ALPHA)) {
                    petView.petAlpha = intent.getFloatExtra(EXTRA_ALPHA, 1.0f)
                }
                intent.getStringExtra(EXTRA_STATE)?.let { name ->
                    runCatching { PetState.valueOf(name) }.getOrNull()?.let { st ->
                        if (st == PetState.HISSING) {
                            triggerHissReaction()
                        } else if (st == PetState.JUMPING) {
                            startWallJump(1)
                        } else {
                            jumpArc = null
                            isWalking = (st == PetState.WALKING)
                            manualStateUntilMs = SystemClock.uptimeMillis() + 8000L
                            petView.petState = st
                            showBubble(stateMessage(st))
                        }
                    }
                }
                if (intent.hasExtra(EXTRA_JUST_PET)) {
                    justPetMode = intent.getBooleanExtra(EXTRA_JUST_PET, false)
                }
                if (intent.hasExtra(EXTRA_GRAVITY)) {
                    gravityEnabled = intent.getBooleanExtra(EXTRA_GRAVITY, true)
                    registerSensorsIfNeeded()
                    if (!gravityEnabled) {
                        velX = 0f
                        velY = 0f
                        petView.targetTiltDegrees = 0f
                    }
                }
                if (intent.hasExtra(EXTRA_EDGE_WALK)) {
                    edgeWalkEnabled = intent.getBooleanExtra(EXTRA_EDGE_WALK, true)
                    if (!edgeWalkEnabled && isWalking) {
                        isWalking = false
                        petView.petState = PetState.IDLE
                    }
                }
                if (intent.hasExtra(EXTRA_WALL_JUMP)) {
                    wallJumpEnabled = intent.getBooleanExtra(EXTRA_WALL_JUMP, true)
                }
                if (intent.hasExtra(EXTRA_DEFY_GRAVITY)) {
                    defyGravityAllowed = intent.getBooleanExtra(EXTRA_DEFY_GRAVITY, true)
                    if (!defyGravityAllowed) {
                        catDefyingGravity = false
                        petView.isDefyingGravity = false
                    }
                }
                if (intent.hasExtra(EXTRA_HAPTIC)) {
                    hapticEnabled = intent.getBooleanExtra(EXTRA_HAPTIC, true)
                }
                // Accessories update
                var curAcc = petView.accessories
                intent.getStringExtra(EXTRA_HEAD_ACC)?.let { n ->
                    runCatching { HeadAccessory.valueOf(n) }.getOrNull()?.let { curAcc = curAcc.copy(head = it) }
                }
                intent.getStringExtra(EXTRA_FACE_ACC)?.let { n ->
                    runCatching { FaceAccessory.valueOf(n) }.getOrNull()?.let { curAcc = curAcc.copy(face = it) }
                }
                intent.getStringExtra(EXTRA_NECK_ACC)?.let { n ->
                    runCatching { NeckAccessory.valueOf(n) }.getOrNull()?.let { curAcc = curAcc.copy(neck = it) }
                }
                petView.accessories = curAcc
                resetAutoSleepTimer()
            }
        }
        return START_STICKY
    }

    private fun triggerHissReaction(customMsg: String? = null) {
        val now = SystemClock.uptimeMillis()
        resetAutoSleepTimer()
        handler.removeCallbacks(nextHopRunnable)
        handler.removeCallbacks(hissEndRunnable)
        handler.removeCallbacks(hissPuffRunnable)

        jumpArc = null
        isWalking = false
        isTailGrabbing = false
        tailStretchDist = 0f
        manualStateUntilMs = now + 2600L

        petView.setTailGrabOffset(0f, 0f, false)
        petView.petState = PetState.HISSING
        petView.triggerSquish(1.35f)
        petView.spawnParticles(ParticleType.ANGER, 4)
        petView.spawnParticles(ParticleType.HISS, 7)

        if (gravityEnabled && !catDefyingGravity) {
            val b = getScreenBounds()
            if (posY >= b.maxY - 24f) {
                velY = -360f
                attachedEdge = null
                petView.targetWallRotation = 0f
            }
        }

        val msgs = listOf("💢 哈——！别拽我尾巴！", "😾 嘶哈！爪子拿开！", "🔥 哈气警告！再拽咬人啦！")
        showBubble(customMsg ?: msgs.random())
        vibrate(45L)

        handler.postDelayed(hissPuffRunnable, 360L)
        handler.postDelayed(hissEndRunnable, 2200L)
    }

    private fun startWallJump(remainingHops: Int) {
        if (!::petView.isInitialized || isDragging || isTailGrabbing) return
        val b = getScreenBounds()
        val now = SystemClock.uptimeMillis()
        resetAutoSleepTimer()

        val targetEdge = when (attachedEdge) {
            WallEdge.LEFT -> WallEdge.RIGHT
            WallEdge.RIGHT -> WallEdge.LEFT
            else -> if (posX < (b.minX + b.maxX) / 2f) WallEdge.RIGHT else WallEdge.LEFT
        }
        val targetX = if (targetEdge == WallEdge.LEFT) b.minX else b.maxX
        val minArcY = b.minY + dpToPx(24)
        val maxArcY = (b.maxY - dpToPx(36)).coerceAtLeast(minArcY + 20f)
        val targetY = minArcY + Random.nextFloat() * (maxArcY - minArcY)

        val dist = hypot((targetX - posX).toDouble(), (targetY - posY).toDouble()).toFloat()
        val duration = (dist / dpToPx(560).toFloat()).coerceIn(0.45f, 0.85f)

        isWalking = false
        attachedEdge = null
        catDefyingGravity = true
        petView.isDefyingGravity = true
        petView.targetWallRotation = 0f
        petView.flipHorizontal = targetX > posX
        petView.targetTiltDegrees = if (targetX > posX) -14f else 14f
        petView.petState = PetState.JUMPING
        petView.triggerSquish(1.1f)
        petView.spawnParticles(ParticleType.DUST, 4)
        petView.spawnParticles(ParticleType.WIND, 5)

        jumpArc = JumpArc(
            startX = posX,
            startY = posY,
            targetX = targetX,
            targetY = targetY,
            targetEdge = targetEdge,
            arcHeight = dpToPx(48) + Random.nextFloat() * dpToPx(48),
            elapsed = 0f,
            duration = duration,
            remainingHops = remainingHops,
            windTimer = 0f
        )

        manualStateUntilMs = now + 2600L
        nextWallJumpMs = now + Random.nextLong(9000L, 16000L)
        showBubble(listOf("⚡ 飞跃啦！", "🐾 接招！左右横跳！", "💨 咻——！").random())
        vibrate(18L)
    }

    private fun feedFish() {
        if (!::petView.isInitialized) return
        val now = SystemClock.uptimeMillis()
        resetAutoSleepTimer()
        jumpArc = null
        manualStateUntilMs = now + 4500L
        isWalking = false
        petView.petState = PetState.HAPPY
        petView.triggerSquish()
        petView.spawnParticles(ParticleType.FISH, 3)
        petView.spawnParticles(ParticleType.HEART, 5)
        petView.spawnParticles(ParticleType.NOTE, 3)
        showBubble("🐟 真香！谢谢主人~")
        vibrate(25L)
    }

    private fun recenterPet() {
        if (!::petView.isInitialized) return
        val b = getScreenBounds()
        jumpArc = null
        posX = (b.minX + b.maxX) / 2f
        posY = (b.minY + b.maxY) / 2f
        velX = 0f
        velY = 0f
        attachedEdge = null
        catDefyingGravity = false
        petView.isDefyingGravity = false
        petView.targetWallRotation = 0f
        petView.targetTiltDegrees = 0f
        petView.petState = PetState.IDLE
        petView.triggerSquish()
        petView.spawnParticles(ParticleType.STAR, 6)
        layoutParams.x = posX.toInt()
        layoutParams.y = posY.toInt()
        runCatching { windowManager.updateViewLayout(container, layoutParams) }
        showBubble("✨ 回来啦！")
        vibrate(18L)
    }

    private fun getScreenBounds(): ScreenBounds {
        val petPx = dpToPx(petSizeDp).toFloat()
        val bubbleH = if (::bubbleView.isInitialized && bubbleView.height > 0) {
            bubbleView.height.toFloat()
        } else {
            dpToPx(24).toFloat()
        }
        val totalH = petPx + bubbleH
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            val minX = insets.left.toFloat()
            val maxX = (bounds.width() - insets.right - petPx).coerceAtLeast(minX + 10f)
            val minY = insets.top.toFloat()
            val maxY = (bounds.height() - insets.bottom - totalH).coerceAtLeast(minY + 10f)
            ScreenBounds(minX, maxX, minY, maxY)
        } else {
            val dm = resources.displayMetrics
            val minX = 0f
            val maxX = (dm.widthPixels - petPx).coerceAtLeast(10f)
            val minY = dpToPx(28).toFloat()
            val maxY = (dm.heightPixels - totalH - dpToPx(24)).coerceAtLeast(minY + 10f)
            ScreenBounds(minX, maxX, minY, maxY)
        }
    }

    private fun setupOverlayView() {
        val prefs = getSharedPreferences("deskpet_prefs", Context.MODE_PRIVATE)
        petSizeDp = prefs.getInt("size_dp", 110)
        val savedAlpha = prefs.getFloat("alpha", 1.0f)
        justPetMode = prefs.getBoolean("just_pet", false)
        gravityEnabled = prefs.getBoolean("gravity_enabled", true)
        edgeWalkEnabled = prefs.getBoolean("edge_walk_enabled", true)
        wallJumpEnabled = prefs.getBoolean("wall_jump_enabled", true)
        defyGravityAllowed = prefs.getBoolean("defy_gravity_allowed", true)
        hapticEnabled = prefs.getBoolean("haptic_enabled", true)

        val headAcc = runCatching { HeadAccessory.valueOf(prefs.getString("head_acc", "NONE") ?: "NONE") }.getOrDefault(HeadAccessory.NONE)
        val faceAcc = runCatching { FaceAccessory.valueOf(prefs.getString("face_acc", "NONE") ?: "NONE") }.getOrDefault(FaceAccessory.NONE)
        val neckAcc = runCatching { NeckAccessory.valueOf(prefs.getString("neck_acc", "NONE") ?: "NONE") }.getOrDefault(NeckAccessory.NONE)

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        bubbleView = TextView(this).apply {
            textSize = 11f
            maxLines = 1
            text = " "
            setTextColor(Color.WHITE)
            setPadding(dpToPx(8), dpToPx(3), dpToPx(8), dpToPx(3))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC1E293B"))
                cornerRadius = dpToPx(10).toFloat()
            }
            visibility = View.INVISIBLE
        }

        val sizePx = dpToPx(petSizeDp)
        petView = GeminiPetView(this).apply {
            petAlpha = savedAlpha
            accessories = PetAccessories(headAcc, faceAcc, neckAcc)
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        }

        container.addView(bubbleView)
        container.addView(petView)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val b = getScreenBounds()
        posX = prefs.getInt("pos_x", ((b.minX + b.maxX) / 2f).toInt()).toFloat().coerceIn(b.minX, b.maxX)
        posY = prefs.getInt("pos_y", b.maxY.toInt()).toFloat().coerceIn(b.minY, b.maxY)

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = posX.toInt()
            y = posY.toInt()
        }

        setupTouchHandling()
        windowManager.addView(container, layoutParams)
    }

    private fun registerSensorsIfNeeded() {
        sensorManager.unregisterListener(this)
        if (gravityEnabled && accelerometer != null) {
            sensorManager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER || !gravityEnabled) return
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]

        val cleanAx = if (abs(ax) < 1.1f) 0f else ax
        gravX = -cleanAx * 240f
        gravY = ay * 240f

        val totalAccel = sqrt(ax * ax + ay * ay + az * az)
        val now = SystemClock.uptimeMillis()
        if (totalAccel > 20.5f && now - lastShakeMs > 700L && !isDragging && !isTailGrabbing && jumpArc == null) {
            lastShakeMs = now
            catDefyingGravity = false
            petView.isDefyingGravity = false
            attachedEdge = null
            petView.targetWallRotation = 0f

            velX += Random.nextFloat() * 800f - 400f
            velY -= 800f
            isWalking = false
            petView.petState = PetState.FALLING
            petView.spawnParticles(ParticleType.STAR, 8)
            showBubble("😵 晃晕啦！")
            vibrate(25L)
            resetAutoSleepTimer()
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun stepPhysics() {
        if (!::petView.isInitialized || isDragging || isTailGrabbing) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastPhysicsMs) / 1000f).coerceIn(0.004f, 0.04f)
        lastPhysicsMs = now

        val b = getScreenBounds()
        val minX = b.minX
        val maxX = b.maxX
        val minY = b.minY
        val maxY = b.maxY

        // 1. Parabolic Wall-to-Wall Jump Arc
        val arc = jumpArc
        if (arc != null) {
            arc.elapsed += dt
            arc.windTimer += dt
            val t = (arc.elapsed / arc.duration).coerceIn(0f, 1f)
            posX = arc.startX + (arc.targetX - arc.startX) * t
            posY = (arc.startY + (arc.targetY - arc.startY) * t - sin(t * PI).toFloat() * arc.arcHeight)
                .coerceIn(minY, maxY)

            if (arc.windTimer >= 0.09f) {
                arc.windTimer = 0f
                petView.spawnParticles(ParticleType.WIND, 2)
            }

            if (t >= 1f) {
                jumpArc = null
                posX = arc.targetX
                posY = arc.targetY.coerceIn(minY, maxY)
                attachedEdge = arc.targetEdge
                petView.targetWallRotation = arc.targetEdge.rotationDeg
                petView.targetTiltDegrees = 0f
                petView.triggerSquish(1.15f)
                petView.spawnParticles(ParticleType.DUST, 5)
                petView.petState = PetState.IDLE
                nextDefyDecisionMs = now + Random.nextLong(8000L, 15000L)
                vibrate(18L)

                if (arc.remainingHops > 0) {
                    handler.removeCallbacks(nextHopRunnable)
                    handler.postDelayed(nextHopRunnable, 160L)
                }
            }

            val newX = posX.toInt()
            val newY = posY.toInt()
            if (newX != layoutParams.x || newY != layoutParams.y) {
                layoutParams.x = newX
                layoutParams.y = newY
                runCatching { windowManager.updateViewLayout(container, layoutParams) }
            }
            return
        }

        // 2. Autonomous Wall-to-Wall Jump trigger
        if (wallJumpEnabled &&
            (attachedEdge == WallEdge.LEFT || attachedEdge == WallEdge.RIGHT) &&
            now > nextWallJumpMs &&
            now > manualStateUntilMs &&
            petView.petState != PetState.SLEEPING &&
            petView.petState != PetState.HISSING
        ) {
            val hops = if (Random.nextFloat() < 0.45f) 1 else 0
            startWallJump(hops)
            return
        }

        // 3. Autonomous decision: should the cat defy gravity right now?
        if (gravityEnabled && defyGravityAllowed && now > nextDefyDecisionMs &&
            petView.petState != PetState.SLEEPING && petView.petState != PetState.HISSING
        ) {
            val shouldDefy = if (attachedEdge != null && attachedEdge != WallEdge.BOTTOM) {
                Random.nextFloat() < 0.72f
            } else {
                Random.nextFloat() < 0.35f
            }
            if (shouldDefy != catDefyingGravity) {
                catDefyingGravity = shouldDefy
                petView.isDefyingGravity = catDefyingGravity
                if (catDefyingGravity) {
                    velX = 0f
                    velY = 0f
                    petView.spawnParticles(ParticleType.STAR, 4)
                    showBubble(listOf("😼 才不听重力的！", "✨ 反重力猫猫！", "🐾 本喵自己决定~").random())
                } else if (attachedEdge != null && attachedEdge != WallEdge.BOTTOM) {
                    val prevEdge = attachedEdge
                    attachedEdge = null
                    petView.targetWallRotation = 0f
                    wallAttachCooldownMs = now + 2200L
                    when (prevEdge) {
                        WallEdge.LEFT -> { posX += dpToPx(6); velX = 140f }
                        WallEdge.RIGHT -> { posX -= dpToPx(6); velX = -140f }
                        WallEdge.TOP -> { posY += dpToPx(6); velY = 120f }
                        else -> Unit
                    }
                    showBubble("🙃 算了，躺平...")
                }
            }
            nextDefyDecisionMs = now + Random.nextLong(7000L, 14000L)
        }

        val effectiveGravity = gravityEnabled && !catDefyingGravity

        if (effectiveGravity) {
            if (attachedEdge == WallEdge.TOP && gravY > 600f) {
                attachedEdge = null
                petView.targetWallRotation = 0f
                wallAttachCooldownMs = now + 2500L
                posY += dpToPx(8)
                velY = 140f
            }

            val shouldRunGravityMove = attachedEdge == null || (attachedEdge == WallEdge.BOTTOM && !isWalking)
            if (shouldRunGravityMove) {
                velX = (velX + gravX * dt).coerceIn(-2000f, 2000f)
                velY = (velY + gravY * dt).coerceIn(-2000f, 2000f)
                velX *= 0.985f
                velY *= 0.992f
                posX += velX * dt
                posY += velY * dt

                var hitEdge = false
                if (posX <= minX) {
                    posX = minX
                    val impactVx = abs(velX)
                    if (impactVx > 240f) hitEdge = true
                    velX = -velX * 0.40f
                    if (abs(velX) < 35f) velX = 0f
                    if (defyGravityAllowed && now > wallAttachCooldownMs && impactVx > 380f && Random.nextFloat() < 0.35f) {
                        attachToEdge(WallEdge.LEFT, now)
                    }
                } else if (posX >= maxX) {
                    posX = maxX
                    val impactVx = abs(velX)
                    if (impactVx > 240f) hitEdge = true
                    velX = -velX * 0.40f
                    if (abs(velX) < 35f) velX = 0f
                    if (defyGravityAllowed && now > wallAttachCooldownMs && impactVx > 380f && Random.nextFloat() < 0.35f) {
                        attachToEdge(WallEdge.RIGHT, now)
                    }
                }

                if (posY <= minY) {
                    posY = minY
                    val impactVy = abs(velY)
                    if (impactVy > 260f) hitEdge = true
                    velY = -velY * 0.40f
                    if (abs(velY) < 35f) velY = 0f
                    if (defyGravityAllowed && now > wallAttachCooldownMs && impactVy > 380f && Random.nextFloat() < 0.45f) {
                        attachToEdge(WallEdge.TOP, now)
                    }
                } else if (posY >= maxY) {
                    posY = maxY
                    if (abs(velY) > 300f) {
                        hitEdge = true
                        petView.spawnParticles(ParticleType.DUST, 5)
                    }
                    velY = -velY * 0.36f
                    if (abs(velY) < 55f) velY = 0f
                    velX *= 0.85f
                    if (abs(velX) < 25f) velX = 0f
                    if (attachedEdge == null) {
                        attachedEdge = WallEdge.BOTTOM
                        petView.targetWallRotation = 0f
                    }
                } else if (posY < maxY - 16f && attachedEdge == WallEdge.BOTTOM) {
                    attachedEdge = null
                }

                if (hitEdge) {
                    petView.triggerSquish()
                    vibrate(14L)
                }

                val onGround = posY >= maxY - 4f
                petView.targetTiltDegrees = if (onGround && abs(velX) < 60f) 0f else (velX * 0.016f).coerceIn(-22f, 22f)

                if (!onGround && abs(velY) > 420f && petView.petState != PetState.HAPPY && petView.petState != PetState.HISSING) {
                    petView.petState = PetState.FALLING
                } else if (onGround && petView.petState == PetState.FALLING && abs(velY) < 60f) {
                    petView.petState = PetState.IDLE
                }
            }
        } else {
            petView.targetTiltDegrees = 0f
            if (petView.petState == PetState.FALLING) {
                petView.petState = PetState.IDLE
            }
        }

        // 4. Autonomous 4-edge walking AI
        val currentEdge = attachedEdge
        val canAutoWalk = edgeWalkEnabled &&
            currentEdge != null &&
            now > manualStateUntilMs &&
            petView.petState != PetState.SLEEPING &&
            petView.petState != PetState.FALLING &&
            petView.petState != PetState.HISSING &&
            abs(velX) < 50f &&
            abs(velY) < 50f

        if (canAutoWalk && currentEdge != null) {
            if (now > nextWalkSwitchMs) {
                isWalking = !isWalking
                if (isWalking) {
                    walkDir = if (Random.nextBoolean()) 1f else -1f
                    petView.petState = PetState.WALKING
                    nextWalkSwitchMs = now + Random.nextLong(2800L, 5500L)
                } else {
                    petView.petState = PetState.IDLE
                    nextWalkSwitchMs = now + Random.nextLong(2000L, 4200L)
                }
            }

            if (isWalking) {
                val walkSpeed = dpToPx(44).toFloat()
                val canClimbWalls = defyGravityAllowed || !gravityEnabled
                when (currentEdge) {
                    WallEdge.BOTTOM -> {
                        posY = maxY
                        posX += walkDir * walkSpeed * dt
                        if (posX <= minX) {
                            posX = minX
                            if (canClimbWalls && Random.nextFloat() < 0.55f) switchWalkEdge(WallEdge.LEFT, -1f, now) else walkDir = 1f
                        } else if (posX >= maxX) {
                            posX = maxX
                            if (canClimbWalls && Random.nextFloat() < 0.55f) switchWalkEdge(WallEdge.RIGHT, -1f, now) else walkDir = -1f
                        }
                    }
                    WallEdge.LEFT -> {
                        posX = minX
                        posY += walkDir * walkSpeed * dt
                        if (posY <= minY) {
                            posY = minY
                            if (canClimbWalls && Random.nextFloat() < 0.55f) switchWalkEdge(WallEdge.TOP, 1f, now) else walkDir = 1f
                        } else if (posY >= maxY) {
                            posY = maxY
                            switchWalkEdge(WallEdge.BOTTOM, 1f, now)
                        }
                    }
                    WallEdge.RIGHT -> {
                        posX = maxX
                        posY += walkDir * walkSpeed * dt
                        if (posY <= minY) {
                            posY = minY
                            if (canClimbWalls && Random.nextFloat() < 0.55f) switchWalkEdge(WallEdge.TOP, -1f, now) else walkDir = 1f
                        } else if (posY >= maxY) {
                            posY = maxY
                            switchWalkEdge(WallEdge.BOTTOM, -1f, now)
                        }
                    }
                    WallEdge.TOP -> {
                        posY = minY
                        posX += walkDir * walkSpeed * dt
                        if (posX <= minX) {
                            posX = minX
                            if (canClimbWalls && Random.nextFloat() < 0.55f) switchWalkEdge(WallEdge.LEFT, 1f, now) else walkDir = 1f
                        } else if (posX >= maxX) {
                            posX = maxX
                            if (canClimbWalls && Random.nextFloat() < 0.55f) switchWalkEdge(WallEdge.RIGHT, 1f, now) else walkDir = -1f
                        }
                    }
                }

                updateFacingForEdge(attachedEdge ?: currentEdge, walkDir)
            }
        }

        posX = posX.coerceIn(minX, maxX)
        posY = posY.coerceIn(minY, maxY)

        val newX = posX.toInt()
        val newY = posY.toInt()
        if (newX != layoutParams.x || newY != layoutParams.y) {
            layoutParams.x = newX
            layoutParams.y = newY
            runCatching { windowManager.updateViewLayout(container, layoutParams) }
        }
    }

    private fun attachToEdge(edge: WallEdge, now: Long) {
        attachedEdge = edge
        petView.targetWallRotation = edge.rotationDeg
        velX = 0f
        velY = 0f
        if (edge != WallEdge.BOTTOM && defyGravityAllowed) {
            catDefyingGravity = true
            petView.isDefyingGravity = true
            nextDefyDecisionMs = now + Random.nextLong(8000L, 15000L)
        }
    }

    private fun switchWalkEdge(newEdge: WallEdge, newDir: Float, now: Long) {
        attachedEdge = newEdge
        walkDir = newDir
        petView.targetWallRotation = newEdge.rotationDeg
        if (newEdge != WallEdge.BOTTOM && defyGravityAllowed) {
            catDefyingGravity = true
            petView.isDefyingGravity = true
            nextDefyDecisionMs = now + Random.nextLong(8000L, 15000L)
        }
        updateFacingForEdge(newEdge, newDir)
    }

    private fun updateFacingForEdge(edge: WallEdge, dir: Float) {
        petView.flipHorizontal = when (edge) {
            WallEdge.BOTTOM -> dir > 0f
            WallEdge.LEFT -> dir > 0f
            WallEdge.RIGHT -> dir < 0f
            WallEdge.TOP -> dir < 0f
        }
    }

    private fun setupTouchHandling() {
        var initialX = 0f
        var initialY = 0f
        var touchStartX = 0f
        var touchStartY = 0f
        var movedBeyondSlop = false
        var longPressTriggered = false
        val samples = ArrayDeque<TouchSample>(8)

        val longPressRunnable = Runnable {
            if (!movedBeyondSlop && !isTailGrabbing) {
                longPressTriggered = true
                isDragging = false
                vibrate(25L)
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            }
        }

        val tailBreakRunnable = Runnable {
            if (isTailGrabbing) {
                triggerHissReaction()
            }
        }

        petView.setOnTouchListener { _, event ->
            val b = getScreenBounds()
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    handler.removeCallbacks(nextHopRunnable)
                    jumpArc = null

                    // Check if user grabbed the tail!
                    if (petView.isPointOnTail(event.rawX, event.rawY)) {
                        isTailGrabbing = true
                        isDragging = false
                        isWalking = false
                        tailStretchDist = 0f
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        petView.setTailGrabOffset(0f, 0f, true)
                        petView.triggerSquish(0.75f)
                        showBubble(listOf("😳 呜…别拽尾巴！", "🙀 喂！松手啦！", "💢 尾巴是禁区！").random(), 1300L)
                        vibrate(14L)
                        handler.postDelayed(tailBreakRunnable, 1250L)
                        return@setOnTouchListener true
                    }

                    initialX = posX
                    initialY = posY
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    samples.clear()
                    samples.addLast(TouchSample(event.rawX, event.rawY, SystemClock.uptimeMillis()))
                    movedBeyondSlop = false
                    longPressTriggered = false
                    isDragging = true
                    isWalking = false
                    velX = 0f
                    velY = 0f
                    handler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (isTailGrabbing) {
                        val (dgx, dgy) = petView.screenDeltaToLocalGrid(
                            event.rawX - touchStartX,
                            event.rawY - touchStartY
                        )
                        val rawDist = hypot(dgx.toDouble(), dgy.toDouble()).toFloat()
                        val maxStretch = 5.2f
                        val elastic = if (rawDist > 0f) minOf(maxStretch, rawDist.toDouble().pow(0.85).toFloat() * 1.15f) else 0f
                        val scale = if (rawDist > 0f) elastic / rawDist else 0f
                        tailStretchDist = elastic
                        petView.setTailGrabOffset(dgx * scale, dgy * scale, true)
                        if (elastic > 3.8f) {
                            handler.removeCallbacks(tailBreakRunnable)
                            triggerHissReaction()
                        }
                        return@setOnTouchListener true
                    }

                    val dx = event.rawX - touchStartX
                    val dy = event.rawY - touchStartY
                    if (!movedBeyondSlop && (abs(dx) > 12 || abs(dy) > 12)) {
                        movedBeyondSlop = true
                        handler.removeCallbacks(longPressRunnable)
                        attachedEdge = null
                        catDefyingGravity = false
                        petView.isDefyingGravity = false
                        petView.targetWallRotation = 0f
                        petView.petState = PetState.FALLING
                    }
                    if (movedBeyondSlop) {
                        val now = SystemClock.uptimeMillis()
                        samples.addLast(TouchSample(event.rawX, event.rawY, now))
                        while (samples.size > 6 || (samples.size > 2 && now - samples.first().tMs > 90L)) {
                            samples.removeFirst()
                        }

                        posX = (initialX + dx).coerceIn(b.minX, b.maxX)
                        posY = (initialY + dy).coerceIn(b.minY, b.maxY)

                        val instVx = if (samples.size >= 2) {
                            val first = samples.first()
                            val last = samples.last()
                            val dt = ((last.tMs - first.tMs) / 1000f).coerceAtLeast(0.01f)
                            (last.x - first.x) / dt
                        } else 0f
                        petView.targetTiltDegrees = (instVx * 0.012f).coerceIn(-22f, 22f)

                        layoutParams.x = posX.toInt()
                        layoutParams.y = posY.toInt()
                        runCatching { windowManager.updateViewLayout(container, layoutParams) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    handler.removeCallbacks(tailBreakRunnable)

                    if (isTailGrabbing) {
                        isTailGrabbing = false
                        petView.setTailGrabOffset(0f, 0f, false)
                        if (tailStretchDist > 2.2f) {
                            triggerHissReaction()
                        } else {
                            petView.triggerSquish(0.9f)
                            showBubble("😾 哼，下次不许拽了！")
                        }
                        tailStretchDist = 0f
                        return@setOnTouchListener true
                    }

                    isDragging = false
                    lastPhysicsMs = SystemClock.uptimeMillis()

                    if (movedBeyondSlop) {
                        posX = posX.coerceIn(b.minX, b.maxX)
                        posY = posY.coerceIn(b.minY, b.maxY)

                        if (gravityEnabled) {
                            val first = samples.firstOrNull()
                            val last = samples.lastOrNull()
                            if (first != null && last != null && last.tMs > first.tMs) {
                                val dt = ((last.tMs - first.tMs) / 1000f).coerceAtLeast(0.015f)
                                velX = ((last.x - first.x) / dt * 0.65f).coerceIn(-1600f, 1600f)
                                velY = ((last.y - first.y) / dt * 0.65f).coerceIn(-1600f, 1600f)
                            } else {
                                velX = 0f
                                velY = 0f
                            }
                            catDefyingGravity = false
                            petView.isDefyingGravity = false
                            nextDefyDecisionMs = SystemClock.uptimeMillis() + 5000L
                        } else {
                            velX = 0f
                            velY = 0f
                            petView.petState = PetState.IDLE
                            petView.targetTiltDegrees = 0f
                        }
                        getSharedPreferences("deskpet_prefs", Context.MODE_PRIVATE).edit()
                            .putInt("pos_x", posX.toInt())
                            .putInt("pos_y", posY.toInt())
                            .apply()
                    } else if (!longPressTriggered) {
                        onPetTapped()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun onPetTapped() {
        resetAutoSleepTimer()
        val now = SystemClock.uptimeMillis()
        val isDoubleTap = (now - lastTapMs) < 300L
        lastTapMs = now

        petView.triggerSquish()
        vibrate(18L)

        if (petView.petState == PetState.SLEEPING) {
            petView.petState = PetState.IDLE
            petView.spawnParticles(ParticleType.HEART, 5)
            showBubble("✨ 醒啦！")
            return
        }

        if (isDoubleTap) {
            if (gravityEnabled && !catDefyingGravity) velY = -900f
            isWalking = false
            manualStateUntilMs = now + 4500L
            petView.petState = PetState.HAPPY
            petView.spawnParticles(ParticleType.HEART, 6)
            petView.spawnParticles(ParticleType.STAR, 6)
            showBubble("✨ 超级开心！")
            vibrate(28L)
            return
        }

        petView.spawnParticles(ParticleType.HEART, 3)
        petView.spawnParticles(ParticleType.NOTE, 2)

        if (justPetMode) {
            val msgs = listOf("✨ 呼噜呼噜~", "✦ 好舒服!", "💜 贴贴!", "⭐ Q弹~")
            showBubble(msgs.random())
        } else {
            isWalking = false
            manualStateUntilMs = now + 6000L
            val next = when (petView.petState) {
                PetState.IDLE, PetState.WALKING -> PetState.THINKING
                PetState.THINKING -> PetState.TYPING
                PetState.TYPING -> PetState.HAPPY
                PetState.HAPPY -> PetState.IDLE
                PetState.FALLING, PetState.SLEEPING, PetState.JUMPING, PetState.HISSING -> PetState.IDLE
            }
            petView.petState = next
            showBubble(stateMessage(next))
        }
    }

    private fun stateMessage(state: PetState): String = when (state) {
        PetState.IDLE -> "✨ 待机中"
        PetState.WALKING -> "🐾 散步巡逻中~"
        PetState.THINKING -> "✦ Gemini 思考中..."
        PetState.TYPING -> "💻 努力敲代码"
        PetState.HAPPY -> "🎉 开心跳跃!"
        PetState.JUMPING -> "⚡ 起跳飞跃!"
        PetState.HISSING -> "💢 哈——！别拽我尾巴！"
        PetState.FALLING -> "🚀 起飞啦!"
        PetState.SLEEPING -> "Zzz... 睡觉中"
    }

    private fun showBubble(msg: String, duration: Long = 2200L) {
        bubbleView.text = msg
        bubbleView.visibility = View.VISIBLE
        handler.removeCallbacks(hideBubbleRunnable)
        handler.postDelayed(hideBubbleRunnable, duration)
    }

    private fun resetAutoSleepTimer() {
        handler.removeCallbacks(autoSleepRunnable)
        handler.postDelayed(autoSleepRunnable, AUTO_SLEEP_MS)
    }

    private fun vibrate(ms: Long) {
        if (!hapticEnabled) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(
                    VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_gemini_pet)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        sensorManager.unregisterListener(this)
        handler.removeCallbacksAndMessages(null)
        if (::container.isInitialized) {
            runCatching { windowManager.removeView(container) }
        }
        super.onDestroy()
    }
}
