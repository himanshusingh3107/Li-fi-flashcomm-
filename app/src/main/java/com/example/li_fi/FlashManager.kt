package com.example.li_fi

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

data class TransmissionProgress(
    val bitIndex: Int,
    val totalBits: Int,
    val currentChar: Char?,
    val charIndex: Int,
    val totalChars: Int,
    val isTorchOn: Boolean,
    val statusMessage: String,
    val binaryPreview: String
)

class FlashManager(private val context: Context) {

    companion object {
        private const val TAG = "FlashManager"
    }

    private val cameraManager: CameraManager? = try {
        context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    } catch (e: Throwable) {
        Log.e(TAG, "Error getting CameraManager service", e)
        null
    }

    private var cameraId: String? = null
    private var currentTorchState: Boolean? = null
    private var isHardwareTorchOn: Boolean = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id == cameraId) {
                isHardwareTorchOn = enabled
                currentTorchState = enabled
                Log.d(TAG, "System Torch Callback: Camera $id torch is now $enabled")
            }
        }

        override fun onTorchModeUnavailable(id: String) {
            if (id == cameraId) {
                Log.w(TAG, "System Torch Callback: Camera $id torch unavailable")
            }
        }
    }

    init {
        findCameraWithFlash()
        try {
            cameraManager?.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
        } catch (e: Throwable) {
            Log.w(TAG, "Could not register torch callback", e)
        }
    }

    fun findCameraWithFlash() {
        val manager = cameraManager ?: return
        try {
            val cameraIds = manager.cameraIdList
            if (cameraIds.isNullOrEmpty()) return

            for (id in cameraIds) {
                try {
                    val characteristics = manager.getCameraCharacteristics(id)
                    val hasFlash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    val facing = characteristics.get(CameraCharacteristics.LENS_FACING)
                    if (hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK) {
                        cameraId = id
                        Log.d(TAG, "Found rear camera with flash ID: $id")
                        return
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed reading characteristics for camera ID: $id", e)
                }
            }

            if (cameraId == null) {
                for (id in cameraIds) {
                    try {
                        val characteristics = manager.getCameraCharacteristics(id)
                        if (characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) {
                            cameraId = id
                            Log.d(TAG, "Found fallback camera with flash ID: $id")
                            return
                        }
                    } catch (e: Throwable) {
                        Log.w(TAG, "Failed reading characteristics for camera ID: $id", e)
                    }
                }
            }
        } catch (e: Throwable) {
            Log.e(TAG, "Error finding camera with flash", e)
        }
    }

    fun isFlashAvailable(): Boolean {
        if (cameraId == null) {
            findCameraWithFlash()
        }
        return cameraId != null
    }

    suspend fun setTorch(enabled: Boolean, force: Boolean = false) {
        val manager = cameraManager ?: return
        val id = cameraId ?: run {
            findCameraWithFlash()
            cameraId
        } ?: return

        // Skip redundant setTorchMode calls if already in the desired state
        if (!force && currentTorchState == enabled) return

        withContext(Dispatchers.Main) {
            try {
                manager.setTorchMode(id, enabled)
                currentTorchState = enabled
            } catch (e: Throwable) {
                Log.e(TAG, "Error setting torch to $enabled", e)
            }
        }
    }

    /**
     * Transmits text using visible light pulses.
     * Protocol:
     * 1. Preamble: Torch ON for 500ms, Torch OFF for 300ms.
     * 2. Per Character Byte:
     *    - Start Bit: 1 (Torch ON, delayMs)
     *    - 8 Data Bits (MSB to LSB, Torch ON for 1, OFF for 0, delayMs each)
     *    - Stop Bit: 0 (Torch OFF, delayMs)
     */
    suspend fun transmit(
        text: String,
        bitDelayMs: Long,
        onProgress: (TransmissionProgress) -> Unit
    ) = withContext(Dispatchers.Default) {
        val id = cameraId ?: throw IllegalStateException("Flashlight hardware not found or unavailable")

        // Enforce minimum 100ms delay to prevent Camera HAL rate-limiter glitches
        val safeBitDelay = maxOf(100L, bitDelayMs)

        val chars = text.toCharArray()
        val totalChars = chars.size
        val totalDataBits = totalChars * 10 // 1 start bit + 8 data bits + 1 stop bit per char

        val fullBinaryString = buildString {
            append("PREAMBLE [500ms ON / 300ms OFF]\n")
            for ((index, c) in chars.withIndex()) {
                val byteVal = c.code and 0xFF
                val dataBits = (7 downTo 0).map { b -> (byteVal shr b) and 1 }.joinToString("")
                append("[$index] '$c' (0x${byteVal.toString(16).uppercase().padStart(2, '0')}): Start[1] Data[$dataBits] Stop[0]\n")
            }
        }

        try {
            // STEP 0: Clean reset state with short hardware settling pause
            setTorch(false, force = true)
            delay(100)

            // STEP 1: WAKE-UP PREAMBLE
            onProgress(
                TransmissionProgress(
                    bitIndex = 0,
                    totalBits = totalDataBits,
                    currentChar = null,
                    charIndex = 0,
                    totalChars = totalChars,
                    isTorchOn = true,
                    statusMessage = "Transmitting Preamble (500ms ON)...",
                    binaryPreview = "PREAMBLE: WAKE-UP PULSE [ON]\n\n$fullBinaryString"
                )
            )
            setTorch(true, force = true)
            delay(500)

            if (!coroutineContext.isActive) return@withContext

            onProgress(
                TransmissionProgress(
                    bitIndex = 0,
                    totalBits = totalDataBits,
                    currentChar = null,
                    charIndex = 0,
                    totalChars = totalChars,
                    isTorchOn = false,
                    statusMessage = "Transmitting Preamble (300ms OFF)...",
                    binaryPreview = "PREAMBLE: CALIBRATION GAP [OFF]\n\n$fullBinaryString"
                )
            )
            setTorch(false, force = true)
            delay(300)

            if (!coroutineContext.isActive) return@withContext

            // STEP 2: CHARACTER TRANSMISSION
            var globalBitCounter = 0

            for ((charIdx, c) in chars.withIndex()) {
                val byteVal = c.code and 0xFF

                // Construct frame bits: Start Bit (1), Data Bits 7..0, Stop Bit (0)
                val frameBits = mutableListOf<Int>()
                frameBits.add(1) // Start Bit
                for (b in 7 downTo 0) {
                    frameBits.add((byteVal shr b) and 1) // Data Bits MSB to LSB
                }
                frameBits.add(0) // Stop Bit

                for (bitInFrame in frameBits.indices) {
                    if (!coroutineContext.isActive) return@withContext

                    val bitValue = frameBits[bitInFrame]
                    val isTorchOn = (bitValue == 1)

                    globalBitCounter++

                    val bitLabel = when (bitInFrame) {
                        0 -> "START"
                        9 -> "STOP"
                        else -> "D${8 - bitInFrame}"
                    }

                    val livePreview = buildString {
                        append("Transmitting Char ${charIdx + 1}/$totalChars: '$c'\n")
                        append("Frame: ")
                        for (i in frameBits.indices) {
                            if (i == bitInFrame) {
                                append("[${frameBits[i]}]")
                            } else {
                                append(" ${frameBits[i]} ")
                            }
                        }
                        append(" ($bitLabel)\n\n")
                        append(fullBinaryString)
                    }

                    onProgress(
                        TransmissionProgress(
                            bitIndex = globalBitCounter,
                            totalBits = totalDataBits,
                            currentChar = c,
                            charIndex = charIdx + 1,
                            totalChars = totalChars,
                            isTorchOn = isTorchOn,
                            statusMessage = "Transmitting char '${c}' ($globalBitCounter/$totalDataBits bits)",
                            binaryPreview = livePreview
                        )
                    )

                    setTorch(isTorchOn)
                    delay(safeBitDelay)
                }
            }

            // FINAL COMPLETION
            setTorch(false, force = true)
            onProgress(
                TransmissionProgress(
                    bitIndex = totalDataBits,
                    totalBits = totalDataBits,
                    currentChar = null,
                    charIndex = totalChars,
                    totalChars = totalChars,
                    isTorchOn = false,
                    statusMessage = "Sent successfully!",
                    binaryPreview = "COMPLETED TRANSMISSION ($totalChars Chars / $totalDataBits Bits)\n\n$fullBinaryString"
                )
            )

        } finally {
            // ALWAYS turn off flashlight on finish or cancellation
            setTorch(false, force = true)
        }
    }

    fun unregister() {
        try {
            cameraManager?.unregisterTorchCallback(torchCallback)
        } catch (e: Throwable) {
            Log.w(TAG, "Error unregistering torch callback", e)
        }
    }
}
