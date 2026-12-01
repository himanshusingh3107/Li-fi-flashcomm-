package com.example.li_fi

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.method.ScrollingMovementMethod
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
    }

    private lateinit var etMessage: EditText
    private lateinit var sbSpeed: SeekBar
    private lateinit var tvSpeedValue: TextView
    private lateinit var btnSend: Button
    private lateinit var btnStop: Button
    private lateinit var pbProgress: ProgressBar
    private lateinit var viewStatusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var tvTorchState: TextView
    private lateinit var tvBinaryPreview: TextView

    private var flashManager: FlashManager? = null
    private var transmissionJob: Job? = null

    private var bitDelayMs: Long = 150

    private val requestCameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (isGranted) {
                updateStatus("Ready", "#00E676")
                startTransmission()
            } else {
                Toast.makeText(
                    this,
                    "Camera permission is required to control flashlight.",
                    Toast.LENGTH_LONG
                ).show()
                updateStatus("Camera Permission Needed", "#FFD600")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            setContentView(R.layout.activity_main)
            initViews()
            setupListeners()
        } catch (e: Throwable) {
            Log.e(TAG, "Error inflating layout in onCreate", e)
            Toast.makeText(this, "Error opening app: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun getOrCreateFlashManager(): FlashManager {
        return flashManager ?: FlashManager(this).also { flashManager = it }
    }

    private fun initViews() {
        etMessage = findViewById(R.id.etMessage)
        sbSpeed = findViewById(R.id.sbSpeed)
        tvSpeedValue = findViewById(R.id.tvSpeedValue)
        btnSend = findViewById(R.id.btnSend)
        btnStop = findViewById(R.id.btnStop)
        pbProgress = findViewById(R.id.pbProgress)
        viewStatusDot = findViewById(R.id.viewStatusDot)
        tvStatus = findViewById(R.id.tvStatus)
        tvTorchState = findViewById(R.id.tvTorchState)
        tvBinaryPreview = findViewById(R.id.tvBinaryPreview)

        tvBinaryPreview.movementMethod = ScrollingMovementMethod()

        updateSpeedDisplay(150)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            updateStatus("Ready", "#00E676")
        } else {
            updateStatus("Camera Permission Needed", "#FFD600")
        }
    }

    private fun setupListeners() {
        sbSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                // Progress 0..350 maps to 50ms..400ms
                bitDelayMs = (progress + 50).toLong()
                updateSpeedDisplay(bitDelayMs)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnSend.setOnClickListener {
            val textToTransmit = etMessage.text.toString()
            if (textToTransmit.isEmpty()) {
                Toast.makeText(this, "Please enter a message to transmit!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED
            ) {
                startTransmission()
            } else {
                requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        btnStop.setOnClickListener {
            stopTransmission("Stopped by User")
        }
    }

    private fun updateSpeedDisplay(delayMs: Long) {
        val bps = if (delayMs > 0) String.format("%.1f", 1000.0 / delayMs) else "0.0"
        tvSpeedValue.text = "$delayMs ms / bit ($bps bps)"
    }

    private fun startTransmission() {
        val text = etMessage.text.toString()

        val manager = try {
            getOrCreateFlashManager()
        } catch (e: Throwable) {
            Log.e(TAG, "Error initializing FlashManager", e)
            updateStatus("Error: Camera Unavailable", "#FF5252")
            Toast.makeText(this, "Could not access Camera Flash", Toast.LENGTH_SHORT).show()
            return
        }

        if (!manager.isFlashAvailable()) {
            updateStatus("Error: Torch Unavailable", "#FF5252")
            Toast.makeText(this, "Camera Flash hardware not available on this device", Toast.LENGTH_LONG).show()
            return
        }

        setUiTransmittingState(true)

        transmissionJob = lifecycleScope.launch {
            try {
                manager.transmit(
                    text = text,
                    bitDelayMs = bitDelayMs,
                    onProgress = { progress ->
                        runOnUiThread {
                            updateProgressUi(progress)
                        }
                    }
                )
                setUiTransmittingState(false)
                updateStatus("Sent!", "#00E676")
                updateTorchStateUi(false)
            } catch (e: Exception) {
                e.printStackTrace()
                setUiTransmittingState(false)
                updateStatus("Error: ${e.localizedMessage}", "#FF5252")
                updateTorchStateUi(false)
            }
        }
    }

    private fun stopTransmission(reason: String) {
        transmissionJob?.cancel()
        transmissionJob = null

        lifecycleScope.launch {
            flashManager?.setTorch(false, force = true)
        }

        setUiTransmittingState(false)
        updateStatus(reason, "#FFD600")
        updateTorchStateUi(false)
    }

    private fun setUiTransmittingState(isTransmitting: Boolean) {
        btnSend.isEnabled = !isTransmitting
        etMessage.isEnabled = !isTransmitting
        sbSpeed.isEnabled = !isTransmitting

        btnStop.visibility = if (isTransmitting) View.VISIBLE else View.GONE

        if (!isTransmitting) {
            pbProgress.progress = 0
        }
    }

    private fun updateProgressUi(progress: TransmissionProgress) {
        if (progress.totalBits > 0) {
            val percent = (progress.bitIndex * 100) / progress.totalBits
            pbProgress.progress = percent
        }

        tvStatus.text = progress.statusMessage
        tvBinaryPreview.text = progress.binaryPreview

        updateTorchStateUi(progress.isTorchOn)

        if (progress.isTorchOn) {
            updateStatusDot("#FFD600") // Yellow active light
        } else {
            updateStatusDot("#00E676") // Green ready gap
        }
    }

    private fun updateTorchStateUi(isOn: Boolean) {
        if (isOn) {
            tvTorchState.text = "[ FLASH ON ]"
            tvTorchState.setTextColor(Color.parseColor("#121218"))
            tvTorchState.setBackgroundColor(Color.parseColor("#FFD600"))
        } else {
            tvTorchState.text = "[ FLASH OFF ]"
            tvTorchState.setTextColor(Color.parseColor("#A0A0B0"))
            tvTorchState.setBackgroundColor(Color.parseColor("#2A2A3C"))
        }
    }

    private fun updateStatus(text: String, colorHex: String) {
        tvStatus.text = text
        updateStatusDot(colorHex)
    }

    private fun updateStatusDot(colorHex: String) {
        val drawable = GradientDrawable()
        drawable.shape = GradientDrawable.OVAL
        drawable.setColor(Color.parseColor(colorHex))
        viewStatusDot.background = drawable
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            flashManager?.unregister()
        } catch (e: Throwable) {
            Log.w(TAG, "Error unregistering flashManager", e)
        }
    }
}
