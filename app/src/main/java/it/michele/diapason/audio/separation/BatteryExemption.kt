package it.michele.diapason.audio.separation

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import it.michele.diapason.data.appDataStore
import kotlinx.coroutines.flow.first

/**
 * To save battery, some phones (Samsung's "Freecess") freeze apps that are not on screen, even
 * during a separation: about 1.5 minutes after the screen turns off it stops until the screen
 * comes back. An app exempt from battery optimisation is left running. Android asks the user
 * with its own dialog; Diapason asks once, at the first separation.
 */
object BatteryExemption {

    private const val TAG = "BatteryExemption"
    private val ASKED = booleanPreferencesKey("battery_exemption_asked")

    /** Shows Android's dialog if the app is not exempt yet and the user was never asked. */
    @SuppressLint("BatteryLife") // a long separation is exactly the case the exemption is for
    suspend fun askOnce(context: Context) {
        val power = context.getSystemService(PowerManager::class.java)
        if (power.isIgnoringBatteryOptimizations(context.packageName)) return
        if (context.appDataStore.data.first()[ASKED] == true) return
        context.appDataStore.edit { it[ASKED] = true }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "No battery optimisation dialog on this phone", e)
        }
    }
}
