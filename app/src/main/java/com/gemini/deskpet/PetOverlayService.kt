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
import kotlin.math.abs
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

        const val EXTRA_SIZE_DP = "size_dp"
        const val EXTRA_ALPHA = "alpha"
        const val EXTRA_STATE = "state"
        const val EXTRA_JUST_PET = "just_pet"
        const val EXTRA_GRAVITY = "gravity_enabled"
        const val EXTRA_EDGE_WALK = "edge_walk_enabled"
        const val EXTRA_DEFY_GRAVITY = "defy_gravity_allowed"
        const val EXTRA_HAPTIC = "haptic_enabled"

        private const val CHANNEL_ID = "gemini_deskpet_channel"
        private const val NOTIF_ID = 1001
        private const val AUTO_SLEEP_MS = 5 * 60 * 1000L

        var isRunning = false
            private set
    }

    private data class TouchSample(val x: Float, val y: Float, val tMs: Long)
    private data class ScreenBounds(val minX: Float, val maxX: Float, val minY: Float, val maxY: Float)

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
    private var lastPhysicsMs = SystemClock.uptimeMillis()
    private var lastShakeMs = 0L
    private var lastTapMs = 0L

    // 4-Edge Walking & Autonomous Gravity Defiance AI
    private var attachedEdge: WallEdge? = WallEdge.BOTTOM
    private var isWalking = false
    private var walkDir = 1f
    private var nextWalkSwitchMs = SystemClock.uptimeMillis() + 3000L
    private var manualStateUntilMs = 0L

    private var catDefyingGravity = false
    private var nextDefyDecisionMs = SystemClock.uptimeMillis() + 9000L
    private var wallAttachCooldownMs = 0L

    private val physicsRunnable = object : Runnable {
        override fun run() {
            stepPhysics()
            handler.postDelayed(this, 16L)
        }
    }

    private val autoSleepRunnable = Runnable {
        if (::petView.isInitialized && petView.petState != PetState.SLEEPING) {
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
            ACTION_FEED_FISH -> {
                feedFish()
            }
            ACTION_RECENTER -> {
                recenterPet()
            }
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
                        isWalking = (st == PetState.WALKING)
                        manualStateUntilMs = SystemClock.uptimeMillis() + 8000L
                        petView.petState = st
                        showBubble(stateMessage(st))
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
                resetAutoSleepTimer()
            }
        }
        return START_STICKY
    }

    private fun feedFish() {
        if (!::petView.isInitialized) return
        val now = SystemClock.uptimeMillis()
        resetAutoSleepTimer()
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
        defyGravityAllowed = prefs.getBoolean("defy_gravity_allowed", true)
        hapticEnabled = prefs.getBoolean("haptic_enabled", true)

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

        // No FLAG_LAYOUT_NO_LIMITS so Android keeps the window strictly inside screen bounds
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
        if (totalAccel > 20.5f && now - lastShakeMs > 700L && !isDragging) {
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
        if (!::petView.isInitialized || isDragging) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastPhysicsMs) / 1000f).coerceIn(0.004f, 0.04f)
        lastPhysicsMs = now

        val b = getScreenBounds()
        val minX = b.minX
        val maxX = b.maxX
        val minY = b.minY
        val maxY = b.maxY

        // Autonomous decision: should the cat defy gravity right now?
        if (gravityEnabled && defyGravityAllowed && now > nextDefyDecisionMs && petView.petState != PetState.SLEEPING) {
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
                    // Gentle hop inward off the wall so it doesn't scrape and re-attach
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

            // Only run gravity movement when airborne (attachedEdge == null) or resting on BOTTOM (and not actively walking)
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

                if (!onGround && abs(velY) > 420f && petView.petState != PetState.HAPPY) {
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

        // Autonomous 4-edge walking AI
        val currentEdge = attachedEdge
        val canAutoWalk = edgeWalkEnabled &&
            currentEdge != null &&
            now > manualStateUntilMs &&
            petView.petState != PetState.SLEEPING &&
            petView.petState != PetState.FALLING &&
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

        // Always clamp position strictly inside screen bounds
        posX = posX.coerceIn(minX, maxX)
        posY = posY.coerceIn(minY, maxY)

        // Only update WindowManager when integer pixel coordinates actually change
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

    private fun detectNearestEdge(minX: Float, maxX: Float, minY: Float, maxY: Float): WallEdge {
        return when {
            posX <= minX + 12f -> WallEdge.LEFT
            posX >= maxX - 12f -> WallEdge.RIGHT
            posY <= minY + 12f -> WallEdge.TOP
            else -> WallEdge.BOTTOM
        }.also {
            attachedEdge = it
            petView.targetWallRotation = it.rotationDeg
        }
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
            if (!movedBeyondSlop) {
                longPressTriggered = true
                isDragging = false
                vibrate(25L)
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            }
        }

        petView.setOnTouchListener { _, event ->
            val b = getScreenBounds()
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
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
                    isDragging = false
                    lastPhysicsMs = SystemClock.uptimeMillis()

                    if (movedBeyondSlop) {
                        posX = posX.coerceIn(b.minX, b.maxX)
                        posY = posY.coerceIn(b.minY, b.maxY)

                        if (gravityEnabled) {
                            // Smooth fling velocity from recent touch window, capped so it never teleports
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
                            // Pause gravity-defiance briefly after a throw so it lands & bounces naturally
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
                PetState.FALLING, PetState.SLEEPING -> PetState.IDLE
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
        PetState.FALLING -> "🚀 起飞啦!"
        PetState.SLEEPING -> "Zzz... 睡觉中"
    }

    private fun showBubble(msg: String) {
        bubbleView.text = msg
        bubbleView.visibility = View.VISIBLE
        handler.removeCallbacks(hideBubbleRunnable)
        handler.postDelayed(hideBubbleRunnable, 2200L)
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
