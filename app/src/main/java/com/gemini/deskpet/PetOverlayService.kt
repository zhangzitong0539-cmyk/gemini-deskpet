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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import kotlin.math.abs

class PetOverlayService : Service() {

    companion object {
        const val ACTION_START = "com.gemini.deskpet.START"
        const val ACTION_STOP = "com.gemini.deskpet.STOP"
        const val ACTION_UPDATE = "com.gemini.deskpet.UPDATE"

        const val EXTRA_SIZE_DP = "size_dp"
        const val EXTRA_ALPHA = "alpha"
        const val EXTRA_STATE = "state"
        const val EXTRA_JUST_PET = "just_pet"

        private const val CHANNEL_ID = "gemini_deskpet_channel"
        private const val NOTIF_ID = 1001
        private const val AUTO_SLEEP_MS = 5 * 60 * 1000L

        var isRunning = false
            private set
    }

    private lateinit var windowManager: WindowManager
    private lateinit var container: LinearLayout
    private lateinit var petView: GeminiPetView
    private lateinit var bubbleView: TextView
    private lateinit var layoutParams: WindowManager.LayoutParams

    private val handler = Handler(Looper.getMainLooper())
    private var justPetMode = false
    private var petSizeDp = 110

    private val autoSleepRunnable = Runnable {
        if (::petView.isInitialized && petView.petState != PetState.SLEEPING) {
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
        setupOverlayView()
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
                        petView.petState = st
                        showBubble(stateMessage(st))
                    }
                }
                if (intent.hasExtra(EXTRA_JUST_PET)) {
                    justPetMode = intent.getBooleanExtra(EXTRA_JUST_PET, false)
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

        layoutParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = prefs.getInt("pos_x", 120)
            y = prefs.getInt("pos_y", 360)
        }

        setupTouchHandling()
        windowManager.addView(container, layoutParams)
    }

    private fun setupTouchHandling() {
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var isDragging = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!isDragging) {
                longPressTriggered = true
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(openIntent)
            }
        }

        petView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    isDragging = false
                    longPressTriggered = false
                    handler.postDelayed(longPressRunnable, 550L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (!isDragging && (abs(dx) > 12 || abs(dy) > 12)) {
                        isDragging = true
                        handler.removeCallbacks(longPressRunnable)
                    }
                    if (isDragging) {
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        windowManager.updateViewLayout(container, layoutParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPressRunnable)
                    if (isDragging) {
                        getSharedPreferences("deskpet_prefs", Context.MODE_PRIVATE).edit()
                            .putInt("pos_x", layoutParams.x)
                            .putInt("pos_y", layoutParams.y)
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
        petView.triggerSquish()

        if (petView.petState == PetState.SLEEPING) {
            petView.petState = PetState.IDLE
            showBubble("✨ 醒啦！")
            return
        }

        if (justPetMode) {
            val msgs = listOf("✨ 摸摸头~", "✦ 好舒服!", "💙 贴贴!", "⭐ Q弹~")
            showBubble(msgs.random())
        } else {
            val next = when (petView.petState) {
                PetState.IDLE -> PetState.THINKING
                PetState.THINKING -> PetState.TYPING
                PetState.TYPING -> PetState.HAPPY
                PetState.HAPPY -> PetState.IDLE
                PetState.SLEEPING -> PetState.IDLE
            }
            petView.petState = next
            showBubble(stateMessage(next))
        }
    }

    private fun stateMessage(state: PetState): String = when (state) {
        PetState.IDLE -> "✨ 待机中"
        PetState.THINKING -> "✦ Gemini 思考中..."
        PetState.TYPING -> "💻 努力敲代码"
        PetState.HAPPY -> "🎉 开心跳跃!"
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
        handler.removeCallbacksAndMessages(null)
        if (::container.isInitialized) {
            runCatching { windowManager.removeView(container) }
        }
        super.onDestroy()
    }
}
