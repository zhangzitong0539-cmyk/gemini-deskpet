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
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

class PetOverlayService : Service(), SensorEventListener {

    companion object {
        const val ACTION_START = "com.gemini.deskpet.START"
        const val ACTION_STOP = "com.gemini.deskpet.STOP"
        const val ACTION_UPDATE = "com.gemini.deskpet.UPDATE"

        const val EXTRA_SIZE_DP = "size_dp"
        const val EXTRA_ALPHA = "alpha"
        const val EXTRA_STATE = "state"
        const val EXTRA_JUST_PET = "just_pet"
        const val EXTRA_GRAVITY = "gravity_enabled"
        const val EXTRA_EDGE_WALK = "edge_walk_enabled"
        const val EXTRA_HAPTIC = "haptic_enabled"

        private const val CHANNEL_ID = "gemini_deskpet_channel"
        private const val NOTIF_ID = 1001
        private const val AUTO_SLEEP_MS = 5 * 60 * 1000L

        var isRunning = false
            private set
    }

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

    // Edge walking AI
    private var isWalking = false
    private var walkDir = 1f
    private var nextWalkSwitchMs = SystemClock.uptimeMillis() + 3500L
    private var manualStateUntilMs = 0L

    private val physicsRunnable = object : Runnable {
        override fun run() {
            stepPhysics()
            handler.postDelayed(this, 16L)
        }
    }

    private val autoSleepRunnable = Runnable {
        if (::petView.isInitialized && petView.petState != PetState.SLEEPING) {
            isWalking = false
            petView.petState = PetState.SLEEPING
            showBubble("Zzz... 休息一下")
        }
    }

    private val hideBubbleRunnable = Runnable {
        if (::bubbleView.isInitialized) {
            bubbleView.visibility = View.GONE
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
                if (intent.hasExtra(EXTRA_HAPTIC)) {
                    hapticEnabled = intent.getBooleanExtra(EXTRA_HAPTIC, true)
                }
                resetAutoSleepTimer()
            }
        }
        return START_STICKY
    }

    private fun setupOverlayView() {
        val prefs = getSharedPreferences("deskpet_prefs", Context.MODE_PRIVATE)
        petSizeDp = prefs.getInt("size_dp", 110)
        val savedAlpha = prefs.getFloat("alpha", 1.0f)
        justPetMode = prefs.getBoolean("just_pet", false)
        gravityEnabled = prefs.getBoolean("gravity_enabled", true)
        edgeWalkEnabled = prefs.getBoolean("edge_walk_enabled", true)
        hapticEnabled = prefs.getBoolean("haptic_enabled", true)

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        bubbleView = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.WHITE)
            setPadding(dpToPx(8), dpToPx(4), dpToPx(8), dpToPx(4))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#CC1E293B"))
                cornerRadius = dpToPx(10).toFloat()
            }
            visibility = View.GONE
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

        posX = prefs.getInt("pos_x", 120).toFloat()
        posY = prefs.getInt("pos_y", 360).toFloat()

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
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
        val ax = event.values[0] // +left, -right
        val ay = event.values[1] // +up, -down
        val az = event.values[2]

        // Map phone tilt to screen-space gravity (px/s^2)
        // Slight deadzone on X so holding upright doesn't drift constantly
        val cleanAx = if (abs(ax) < 1.1f) 0f else ax
        gravX = -cleanAx * 240f
        gravY = ay * 240f

        // Shake detection
        val totalAccel = sqrt(ax * ax + ay * ay + az * az)
        val now = SystemClock.uptimeMillis()
        if (totalAccel > 20.5f && now - lastShakeMs > 700L && !isDragging) {
            lastShakeMs = now
            velX += Random.nextFloat() * 900f - 450f
            velY -= 850f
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

        val dm = resources.displayMetrics
        val petPx = dpToPx(petSizeDp).toFloat()
        val bubbleExtraH = if (bubbleView.visibility == View.VISIBLE) bubbleView.height.toFloat() else 0f
        val minX = 0f
        val maxX = (dm.widthPixels - petPx).coerceAtLeast(10f)
        val minY = dpToPx(28).toFloat()
        val maxY = (dm.heightPixels - petPx - bubbleExtraH - dpToPx(16)).coerceAtLeast(minY + 10f)

        var moved = false

        if (gravityEnabled) {
            velX += gravX * dt
            velY += gravY * dt

            // Air damping
            velX *= 0.985f
            velY *= 0.992f

            posX += velX * dt
            posY += velY * dt

            // Edge collisions & bounce
            var hitEdge = false
            if (posX < minX) {
                posX = minX
                if (abs(velX) > 220f) hitEdge = true
                velX = -velX * 0.42f
            } else if (posX > maxX) {
                posX = maxX
                if (abs(velX) > 220f) hitEdge = true
                velX = -velX * 0.42f
            }

            if (posY < minY) {
                posY = minY
                if (abs(velY) > 260f) hitEdge = true
                velY = -velY * 0.42f
            } else if (posY > maxY) {
                posY = maxY
                if (abs(velY) > 280f) {
                    hitEdge = true
                    petView.spawnParticles(ParticleType.DUST, 5)
                }
                velY = -velY * 0.38f
                if (abs(velY) < 45f) velY = 0f
                // Ground friction when resting on bottom
                if (!isWalking) velX *= 0.86f
            }

            if (hitEdge) {
                petView.triggerSquish()
                vibrate(14L)
            }

            // Tilt body based on horizontal speed / tilt
            val onGround = posY >= maxY - 4f || posY <= minY + 4f
            petView.targetTiltDegrees = if (onGround && abs(velX) < 60f) {
                0f
            } else {
                (velX * 0.018f).coerceIn(-24f, 24f)
            }

            // Switch between FALLING and grounded states
            val speed = sqrt(velX * velX + velY * velY)
            if (!onGround && speed > 360f && petView.petState != PetState.HAPPY) {
                petView.petState = PetState.FALLING
            } else if (onGround && petView.petState == PetState.FALLING && abs(velY) < 80f) {
                petView.petState = PetState.IDLE
            }

            moved = true
        }

        // Autonomous screen-edge walking AI
        val canAutoWalk = edgeWalkEnabled &&
            now > manualStateUntilMs &&
            petView.petState != PetState.SLEEPING &&
            petView.petState != PetState.FALLING &&
            (!gravityEnabled || posY >= maxY - 6f)

        if (canAutoWalk) {
            if (now > nextWalkSwitchMs) {
                isWalking = !isWalking
                if (isWalking) {
                    walkDir = if (Random.nextBoolean()) 1f else -1f
                    petView.petState = PetState.WALKING
                    nextWalkSwitchMs = now + Random.nextLong(2600L, 5200L)
                } else {
                    petView.petState = PetState.IDLE
                    nextWalkSwitchMs = now + Random.nextLong(2200L, 4500L)
                }
            }

            if (isWalking) {
                val walkSpeed = dpToPx(42).toFloat()
                posX += walkDir * walkSpeed * dt
                if (posX <= minX) {
                    posX = minX
                    walkDir = 1f
                } else if (posX >= maxX) {
                    posX = maxX
                    walkDir = -1f
                }
                petView.facingLeft = walkDir < 0f
                moved = true
            }
        }

        if (moved) {
            layoutParams.x = posX.toInt()
            layoutParams.y = posY.toInt()
            runCatching { windowManager.updateViewLayout(container, layoutParams) }
        }
    }

    private fun setupTouchHandling() {
        var initialX = 0f
        var initialY = 0f
        var touchStartX = 0f
        var touchStartY = 0f
        var lastMoveX = 0f
        var lastMoveY = 0f
        var lastMoveMs = 0L
        var flingVx = 0f
        var flingVy = 0f
        var movedBeyondSlop = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!movedBeyondSlop) {
                longPressTriggered = true
                vibrate(25L)
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            }
        }

        petView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = posX
                    initialY = posY
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    lastMoveX = event.rawX
                    lastMoveY = event.rawY
                    lastMoveMs = SystemClock.uptimeMillis()
                    flingVx = 0f
                    flingVy = 0f
                    movedBeyondSlop = false
                    longPressTriggered = false
                    isDragging = true
                    isWalking = false
                    handler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchStartX
                    val dy = event.rawY - touchStartY
                    if (!movedBeyondSlop && (abs(dx) > 12 || abs(dy) > 12)) {
                        movedBeyondSlop = true
                        handler.removeCallbacks(longPressRunnable)
                        petView.petState = PetState.FALLING
                    }
                    if (movedBeyondSlop) {
                        val now = SystemClock.uptimeMillis()
                        val dt = ((now - lastMoveMs) / 1000f).coerceAtLeast(0.008f)
                        flingVx = ((event.rawX - lastMoveX) / dt).coerceIn(-2400f, 2400f)
                        flingVy = ((event.rawY - lastMoveY) / dt).coerceIn(-2400f, 2400f)
                        lastMoveX = event.rawX
                        lastMoveY = event.rawY
                        lastMoveMs = now

                        posX = initialX + dx
                        posY = initialY + dy
                        petView.targetTiltDegrees = (flingVx * 0.012f).coerceIn(-22f, 22f)
                        layoutParams.x = posX.toInt()
                        layoutParams.y = posY.toInt()
                        windowManager.updateViewLayout(container, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    isDragging = false
                    lastPhysicsMs = SystemClock.uptimeMillis()

                    if (movedBeyondSlop) {
                        if (gravityEnabled) {
                            velX = flingVx * 0.7f
                            velY = flingVy * 0.7f
                        } else {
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
            // Double tap = big happy jump + star & heart burst!
            if (gravityEnabled) velY = -950f
            isWalking = false
            manualStateUntilMs = now + 4500L
            petView.petState = PetState.HAPPY
            petView.spawnParticles(ParticleType.HEART, 6)
            petView.spawnParticles(ParticleType.STAR, 6)
            showBubble("✨ 超级开心！")
            vibrate(28L)
            return
        }

        petView.spawnParticles(ParticleType.HEART, 4)

        if (justPetMode) {
            val msgs = listOf("✨ 摸摸头~", "✦ 好舒服!", "💜 贴贴!", "⭐ Q弹~")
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
