package com.gemini.deskpet

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch

class MainActivity : AppCompatActivity() {

    private lateinit var previewPetView: GeminiPetView
    private lateinit var btnToggleOverlay: MaterialButton
    private lateinit var txtSizeLabel: TextView
    private lateinit var txtAlphaLabel: TextView

    private val prefs by lazy { getSharedPreferences("deskpet_prefs", Context.MODE_PRIVATE) }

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
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        txtSizeLabel = findViewById(R.id.txtSizeLabel)
        txtAlphaLabel = findViewById(R.id.txtAlphaLabel)

        val chipGroupState = findViewById<ChipGroup>(R.id.chipGroupState)
        val seekSize = findViewById<SeekBar>(R.id.seekSize)
        val seekAlpha = findViewById<SeekBar>(R.id.seekAlpha)
        val switchGravity = findViewById<MaterialSwitch>(R.id.switchGravity)
        val switchEdgeWalk = findViewById<MaterialSwitch>(R.id.switchEdgeWalk)
        val switchDefyGravity = findViewById<MaterialSwitch>(R.id.switchDefyGravity)
        val switchHaptic = findViewById<MaterialSwitch>(R.id.switchHaptic)
        val switchJustPet = findViewById<MaterialSwitch>(R.id.switchJustPet)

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
        switchDefyGravity.isChecked = prefs.getBoolean("defy_gravity_allowed", true)
        switchHaptic.isChecked = prefs.getBoolean("haptic_enabled", true)
        switchJustPet.isChecked = prefs.getBoolean("just_pet", false)

        val btnFeedFish = findViewById<MaterialButton>(R.id.btnFeedFish)
        val btnRecenter = findViewById<MaterialButton>(R.id.btnRecenter)

        previewPetView.setOnClickListener {
            previewPetView.triggerSquish()
            previewPetView.spawnParticles(ParticleType.HEART, 4)
            previewPetView.spawnParticles(ParticleType.NOTE, 2)
        }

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
                R.id.chipSleeping -> PetState.SLEEPING
                else -> PetState.IDLE
            }
            previewPetView.petState = state
            sendUpdateToService(Intent().putExtra(PetOverlayService.EXTRA_STATE, state.name))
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
