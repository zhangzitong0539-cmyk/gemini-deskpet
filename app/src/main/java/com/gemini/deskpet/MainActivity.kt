package com.gemini.deskpet

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import kotlin.math.hypot
import kotlin.math.pow

class MainActivity : AppCompatActivity() {

    private lateinit var previewPetView: GeminiPetView
    private lateinit var txtPreviewHint: TextView
    private lateinit var btnToggleOverlay: MaterialButton
    private lateinit var txtSizeLabel: TextView
    private lateinit var txtAlphaLabel: TextView

    private val prefs by lazy { getSharedPreferences("deskpet_prefs", Context.MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            startPetService()
        } else {
            Toast.makeText(this, "需要开启「悬浮窗权限」才能显示在桌面上哦", Toast.LENGTH_LONG).show()
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        checkOverlayAndStart()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewPetView = findViewById(R.id.previewPetView)
        txtPreviewHint = findViewById(R.id.txtPreviewHint)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        txtSizeLabel = findViewById(R.id.txtSizeLabel)
        txtAlphaLabel = findViewById(R.id.txtAlphaLabel)

        val chipGroupState = findViewById<ChipGroup>(R.id.chipGroupState)
        val chipGroupHead = findViewById<ChipGroup>(R.id.chipGroupHead)
        val chipGroupFace = findViewById<ChipGroup>(R.id.chipGroupFace)
        val chipGroupNeck = findViewById<ChipGroup>(R.id.chipGroupNeck)

        val seekSize = findViewById<SeekBar>(R.id.seekSize)
        val seekAlpha = findViewById<SeekBar>(R.id.seekAlpha)
        val switchGravity = findViewById<MaterialSwitch>(R.id.switchGravity)
        val switchEdgeWalk = findViewById<MaterialSwitch>(R.id.switchEdgeWalk)
        val switchWallJump = findViewById<MaterialSwitch>(R.id.switchWallJump)
        val switchDefyGravity = findViewById<MaterialSwitch>(R.id.switchDefyGravity)
        val switchHaptic = findViewById<MaterialSwitch>(R.id.switchHaptic)
        val switchJustPet = findViewById<MaterialSwitch>(R.id.switchJustPet)

        val btnFeedFish = findViewById<MaterialButton>(R.id.btnFeedFish)
        val btnRecenter = findViewById<MaterialButton>(R.id.btnRecenter)
        val btnWallJump = findViewById<MaterialButton>(R.id.btnWallJump)
        val btnHiss = findViewById<MaterialButton>(R.id.btnHiss)

        val savedSize = prefs.getInt("size_dp", 110)
        val savedAlpha = prefs.getFloat("alpha", 1.0f)

        seekSize.progress = (savedSize - 64).coerceIn(0, 136)
        txtSizeLabel.text = "桌宠大小：$savedSize dp"

        val alphaPct = (savedAlpha * 100).toInt().coerceIn(35, 100)
        seekAlpha.progress = alphaPct - 35
        txtAlphaLabel.text = "透明度：$alphaPct%"
        previewPetView.petAlpha = savedAlpha

        switchGravity.isChecked = prefs.getBoolean("gravity_enabled", true)
        switchEdgeWalk.isChecked = prefs.getBoolean("edge_walk_enabled", true)
        switchWallJump.isChecked = prefs.getBoolean("wall_jump_enabled", true)
        switchDefyGravity.isChecked = prefs.getBoolean("defy_gravity_allowed", true)
        switchHaptic.isChecked = prefs.getBoolean("haptic_enabled", true)
        switchJustPet.isChecked = prefs.getBoolean("just_pet", false)

        // Restore accessories
        val headAcc = runCatching { HeadAccessory.valueOf(prefs.getString("head_acc", "NONE") ?: "NONE") }.getOrDefault(HeadAccessory.NONE)
        val faceAcc = runCatching { FaceAccessory.valueOf(prefs.getString("face_acc", "NONE") ?: "NONE") }.getOrDefault(FaceAccessory.NONE)
        val neckAcc = runCatching { NeckAccessory.valueOf(prefs.getString("neck_acc", "NONE") ?: "NONE") }.getOrDefault(NeckAccessory.NONE)
        previewPetView.accessories = PetAccessories(headAcc, faceAcc, neckAcc)

        chipGroupHead.check(
            when (headAcc) {
                HeadAccessory.CROWN -> R.id.headCrown
                HeadAccessory.WITCH_HAT -> R.id.headWitch
                HeadAccessory.SPROUT -> R.id.headSprout
                HeadAccessory.HALO -> R.id.headHalo
                HeadAccessory.HEADPHONES -> R.id.headHeadphones
                HeadAccessory.BOW -> R.id.headBow
                HeadAccessory.NONE -> R.id.headNone
            }
        )
        chipGroupFace.check(
            when (faceAcc) {
                FaceAccessory.SUNGLASSES -> R.id.faceSunglasses
                FaceAccessory.BLUSH -> R.id.faceBlush
                FaceAccessory.NONE -> R.id.faceNone
            }
        )
        chipGroupNeck.check(
            when (neckAcc) {
                NeckAccessory.SCARF -> R.id.neckScarf
                NeckAccessory.BELL -> R.id.neckBell
                NeckAccessory.BOWTIE -> R.id.neckBowtie
                NeckAccessory.NONE -> R.id.neckNone
            }
        )

        setupPreviewTailGrab()

        btnFeedFish.setOnClickListener {
            previewPetView.triggerSquish()
            previewPetView.petState = PetState.HAPPY
            previewPetView.spawnParticles(ParticleType.FISH, 3)
            previewPetView.spawnParticles(ParticleType.HEART, 4)
            if (PetOverlayService.isRunning) {
                startService(Intent(this, PetOverlayService::class.java).apply {
                    action = PetOverlayService.ACTION_FEED_FISH
                })
            } else {
                Toast.makeText(this, "先开启悬浮宠，就能在桌面上投喂啦 🐟", Toast.LENGTH_SHORT).show()
            }
        }

        btnRecenter.setOnClickListener {
            if (PetOverlayService.isRunning) {
                startService(Intent(this, PetOverlayService::class.java).apply {
                    action = PetOverlayService.ACTION_RECENTER
                })
            } else {
                Toast.makeText(this, "悬浮宠还没开启哦", Toast.LENGTH_SHORT).show()
            }
        }

        btnWallJump.setOnClickListener {
            previewPetView.petState = PetState.JUMPING
            previewPetView.triggerSquish(1.1f)
            previewPetView.spawnParticles(ParticleType.WIND, 5)
            if (PetOverlayService.isRunning) {
                startService(Intent(this, PetOverlayService::class.java).apply {
                    action = PetOverlayService.ACTION_WALL_JUMP
                })
            }
        }

        btnHiss.setOnClickListener {
            triggerPreviewHiss()
            if (PetOverlayService.isRunning) {
                startService(Intent(this, PetOverlayService::class.java).apply {
                    action = PetOverlayService.ACTION_HISS
                })
            }
        }

        btnToggleOverlay.setOnClickListener {
            if (PetOverlayService.isRunning) {
                stopPetService()
            } else {
                requestStartWithPermissions()
            }
        }

        chipGroupState.setOnCheckedStateChangeListener { _, checkedIds ->
            val state = when (checkedIds.firstOrNull()) {
                R.id.chipWalking -> PetState.WALKING
                R.id.chipThinking -> PetState.THINKING
                R.id.chipTyping -> PetState.TYPING
                R.id.chipHappy -> PetState.HAPPY
                R.id.chipJumping -> PetState.JUMPING
                R.id.chipHissing -> PetState.HISSING
                R.id.chipSleeping -> PetState.SLEEPING
                else -> PetState.IDLE
            }
            previewPetView.petState = state
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_STATE, state.name))
        }

        chipGroupHead.setOnCheckedStateChangeListener { _, checkedIds ->
            val sel = when (checkedIds.firstOrNull()) {
                R.id.headCrown -> HeadAccessory.CROWN
                R.id.headWitch -> HeadAccessory.WITCH_HAT
                R.id.headSprout -> HeadAccessory.SPROUT
                R.id.headHalo -> HeadAccessory.HALO
                R.id.headHeadphones -> HeadAccessory.HEADPHONES
                R.id.headBow -> HeadAccessory.BOW
                else -> HeadAccessory.NONE
            }
            previewPetView.accessories = previewPetView.accessories.copy(head = sel)
            previewPetView.triggerSquish(0.8f)
            previewPetView.spawnParticles(ParticleType.STAR, 4)
            prefs.edit().putString("head_acc", sel.name).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_HEAD_ACC, sel.name))
        }

        chipGroupFace.setOnCheckedStateChangeListener { _, checkedIds ->
            val sel = when (checkedIds.firstOrNull()) {
                R.id.faceSunglasses -> FaceAccessory.SUNGLASSES
                R.id.faceBlush -> FaceAccessory.BLUSH
                else -> FaceAccessory.NONE
            }
            previewPetView.accessories = previewPetView.accessories.copy(face = sel)
            previewPetView.triggerSquish(0.8f)
            previewPetView.spawnParticles(ParticleType.STAR, 4)
            prefs.edit().putString("face_acc", sel.name).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_FACE_ACC, sel.name))
        }

        chipGroupNeck.setOnCheckedStateChangeListener { _, checkedIds ->
            val sel = when (checkedIds.firstOrNull()) {
                R.id.neckScarf -> NeckAccessory.SCARF
                R.id.neckBell -> NeckAccessory.BELL
                R.id.neckBowtie -> NeckAccessory.BOWTIE
                else -> NeckAccessory.NONE
            }
            previewPetView.accessories = previewPetView.accessories.copy(neck = sel)
            previewPetView.triggerSquish(0.8f)
            previewPetView.spawnParticles(ParticleType.STAR, 4)
            prefs.edit().putString("neck_acc", sel.name).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_NECK_ACC, sel.name))
        }

        seekSize.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val sizeDp = 64 + progress
                txtSizeLabel.text = "桌宠大小：$sizeDp dp"
                prefs.edit().putInt("size_dp", sizeDp).apply()
                sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_SIZE_DP, sizeDp))
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        seekAlpha.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = 35 + progress
                val alphaVal = pct / 100f
                txtAlphaLabel.text = "透明度：$pct%"
                previewPetView.petAlpha = alphaVal
                prefs.edit().putFloat("alpha", alphaVal).apply()
                sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_ALPHA, alphaVal))
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) = Unit
        })

        switchGravity.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("gravity_enabled", isChecked).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_GRAVITY, isChecked))
        }

        switchEdgeWalk.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("edge_walk_enabled", isChecked).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_EDGE_WALK, isChecked))
        }

        switchWallJump.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("wall_jump_enabled", isChecked).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_WALL_JUMP, isChecked))
        }

        switchDefyGravity.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("defy_gravity_allowed", isChecked).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_DEFY_GRAVITY, isChecked))
        }

        switchHaptic.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("haptic_enabled", isChecked).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_HAPTIC, isChecked))
        }

        switchJustPet.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("just_pet", isChecked).apply()
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_JUST_PET, isChecked))
        }
    }

    private fun triggerPreviewHiss() {
        previewPetView.setTailGrabOffset(0f, 0f, false)
        previewPetView.petState = PetState.HISSING
        previewPetView.triggerSquish(1.35f)
        previewPetView.spawnParticles(ParticleType.ANGER, 4)
        previewPetView.spawnParticles(ParticleType.HISS, 7)
        txtPreviewHint.text = "💢 哈——！别拽我尾巴！"
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({
            if (previewPetView.petState == PetState.HISSING) {
                previewPetView.petState = PetState.IDLE
                txtPreviewHint.text = "点身体 Q 弹 · 拽尾巴触发哈气！"
            }
        }, 2200L)
    }

    private fun setupPreviewTailGrab() {
        var grabbingTail = false
        var startX = 0f
        var startY = 0f
        var stretchDist = 0f

        val breakRunnable = Runnable {
            if (grabbingTail) {
                grabbingTail = false
                triggerPreviewHiss()
            }
        }

        previewPetView.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (previewPetView.isPointOnTail(event.rawX, event.rawY)) {
                        grabbingTail = true
                        startX = event.rawX
                        startY = event.rawY
                        stretchDist = 0f
                        previewPetView.setTailGrabOffset(0f, 0f, true)
                        previewPetView.triggerSquish(0.75f)
                        txtPreviewHint.text = "😳 呜…松手！马上挣脱啦…"
                        handler.postDelayed(breakRunnable, 1250L)
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!grabbingTail) return@setOnTouchListener false
                    val (dgx, dgy) = previewPetView.screenDeltaToLocalGrid(
                        event.rawX - startX,
                        event.rawY - startY
                    )
                    val rawDist = hypot(dgx.toDouble(), dgy.toDouble()).toFloat()
                    val elastic = if (rawDist > 0f) minOf(5.2f, rawDist.toDouble().pow(0.85).toFloat() * 1.15f) else 0f
                    val scale = if (rawDist > 0f) elastic / rawDist else 0f
                    stretchDist = elastic
                    previewPetView.setTailGrabOffset(dgx * scale, dgy * scale, true)
                    if (elastic > 3.8f) {
                        handler.removeCallbacks(breakRunnable)
                        grabbingTail = false
                        triggerPreviewHiss()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    handler.removeCallbacks(breakRunnable)
                    if (grabbingTail) {
                        grabbingTail = false
                        previewPetView.setTailGrabOffset(0f, 0f, false)
                        if (stretchDist > 2.2f) {
                            triggerPreviewHiss()
                        } else {
                            previewPetView.triggerSquish(0.9f)
                            txtPreviewHint.text = "点身体 Q 弹 · 拽尾巴触发哈气！"
                        }
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }

        previewPetView.setOnClickListener {
            previewPetView.triggerSquish()
            previewPetView.spawnParticles(ParticleType.HEART, 4)
            previewPetView.spawnParticles(ParticleType.NOTE, 2)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshToggleButton()
    }

    private fun refreshToggleButton() {
        if (PetOverlayService.isRunning) {
            btnToggleOverlay.text = "关闭桌面悬浮宠"
            btnToggleOverlay.setBackgroundColor(getColor(android.R.color.holo_red_dark))
        } else {
            btnToggleOverlay.text = "开启桌面悬浮宠"
            btnToggleOverlay.setBackgroundColor(0xFF3B82F6.toInt())
        }
    }

    private fun requestStartWithPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        checkOverlayAndStart()
    }

    private fun checkOverlayAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
        } else {
            startPetService()
        }
    }

    private fun startPetService() {
        val intent = Intent(this, PetOverlayService::class.java).apply {
            action = PetOverlayService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        btnToggleOverlay.postDelayed({ refreshToggleButton() }, 250L)
        Toast.makeText(this, "Gemini 桌宠已放到桌面上啦 ✨", Toast.LENGTH_SHORT).show()
    }

    private fun stopPetService() {
        val intent = Intent(this, PetOverlayService::class.java).apply {
            action = PetOverlayService.ACTION_STOP
        }
        startService(intent)
        btnToggleOverlay.postDelayed({ refreshToggleButton() }, 250L)
    }

    private fun sendUpdateToService(extraIntent: Intent) {
        if (!PetOverlayService.isRunning) return
        val intent = Intent(this, PetOverlayService::class.java).apply {
            action = PetOverlayService.ACTION_UPDATE
            putExtras(extraIntent)
        }
        startService(intent)
    }
}
