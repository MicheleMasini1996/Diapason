package it.michele.diapason.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/** Which headphones or speaker the music plays through. */
object AudioOutputs {

    private val MUSIC = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

    // Older phones cannot say where music goes: it goes to headphones when any are connected.
    private val PRIORITY = listOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_HEARING_AID,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    )

    /**
     * A short name for the current music output, e.g. "bluetooth:Galaxy Buds2 Pro": the same
     * headphones always get the same name. Empty when the phone cannot tell.
     */
    fun current(context: Context): String {
        val device = musicDevice(context.getSystemService(AudioManager::class.java)) ?: return ""
        return "${kind(device.type)}:${device.productName}"
    }

    private fun musicDevice(audioManager: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT >= 33) return audioManager.getAudioDevicesForAttributes(MUSIC).firstOrNull()
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return PRIORITY.firstNotNullOfOrNull { type -> outputs.firstOrNull { it.type == type } }
    }

    private fun kind(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID,
        -> "bluetooth"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired"
        AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "usb"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "speaker"
        else -> "type$type"
    }
}
