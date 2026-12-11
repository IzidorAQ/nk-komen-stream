package si.nkkomen.stream

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs

/** Stanje telefona med prenosom: baterija, temperatura, pregrevanje, prost prostor. */
class Health(private val context: Context) {

    enum class Level { OK, WARN, BAD }

    data class Snapshot(
        val batteryPct: Int?,
        val charging: Boolean,
        val batteryTempC: Float?,
        val thermalStatus: Int,
        val freeBytes: Long,
    )

    private val power = context.getSystemService(PowerManager::class.java)

    fun read(): Snapshot {
        val b: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val temp = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val free = runCatching { StatFs(Environment.getExternalStorageDirectory().path).availableBytes }.getOrDefault(-1L)
        return Snapshot(
            batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            batteryTempC = if (temp != Int.MIN_VALUE) temp / 10f else null,
            thermalStatus = runCatching { power?.currentThermalStatus }.getOrNull() ?: PowerManager.THERMAL_STATUS_NONE,
            freeBytes = free,
        )
    }

    companion object {
        fun thermalName(s: Int) = when (s) {
            PowerManager.THERMAL_STATUS_NONE -> "normalno"
            PowerManager.THERMAL_STATUS_LIGHT -> "toplo"
            PowerManager.THERMAL_STATUS_MODERATE -> "vroče"
            PowerManager.THERMAL_STATUS_SEVERE -> "PREGRETO"
            PowerManager.THERMAL_STATUS_CRITICAL -> "KRITIČNO"
            PowerManager.THERMAL_STATUS_EMERGENCY, PowerManager.THERMAL_STATUS_SHUTDOWN -> "IZKLOP!"
            else -> "?"
        }

        fun thermalLevel(s: Int) = when {
            s >= PowerManager.THERMAL_STATUS_SEVERE -> Level.BAD
            s >= PowerManager.THERMAL_STATUS_MODERATE -> Level.WARN
            else -> Level.OK
        }
    }
}
