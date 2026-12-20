package com.swaralab.feature.studio

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.swaralab.domain.model.GearRoute

/**
 * Reads the real audio hardware so the stage follows the headphones actually
 * plugged in, instead of assuming the phone speaker. Wireless headphones
 * report as Bluetooth, wired as WIRED, and USB mics/interfaces as USB.
 */
object AudioRouteDetector {
    fun detect(context: Context): GearRoute {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return GearRoute.SPEAKER
        val outputs = runCatching {
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        }.getOrNull() ?: return GearRoute.SPEAKER
        var wired = false
        var usb = false
        var bluetooth = false
        for (device in outputs) {
            when (device.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                -> wired = true
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY,
                -> usb = true
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                -> bluetooth = true
                else -> Unit
            }
        }
        return when {
            wired -> GearRoute.WIRED
            usb -> GearRoute.USB
            bluetooth -> GearRoute.BLUETOOTH
            else -> GearRoute.SPEAKER
        }
    }
}
