package com.duelspot.stepper.app

import android.content.Context
import com.duelspot.stepper.core.modbus.SerialParity

/** 串口与换算参数的持久化（对应 Web 版的 localStorage） */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("cl257r-settings", Context.MODE_PRIVATE)

    var useMockDevice: Boolean
        get() = prefs.getBoolean("useMock", false)
        set(value) = prefs.edit().putBoolean("useMock", value).apply()

    var nodePath: String
        get() = prefs.getString("nodePath", "/dev/ttyS1") ?: "/dev/ttyS1"
        set(value) = prefs.edit().putString("nodePath", value).apply()

    var slaveId: Int
        get() = prefs.getInt("slaveId", 3)
        set(value) = prefs.edit().putInt("slaveId", value).apply()

    var baudRate: Int
        get() = prefs.getInt("baudRate", 9600)
        set(value) = prefs.edit().putInt("baudRate", value).apply()

    var parity: SerialParity
        get() = runCatching { SerialParity.valueOf(prefs.getString("parity", "NONE")!!) }
            .getOrDefault(SerialParity.NONE)
        set(value) = prefs.edit().putString("parity", value.name).apply()

    var stopBits: Int
        get() = prefs.getInt("stopBits", 1)
        set(value) = prefs.edit().putInt("stopBits", value).apply()

    var timeoutMs: Long
        get() = prefs.getLong("timeoutMs", 300)
        set(value) = prefs.edit().putLong("timeoutMs", value).apply()

    var retries: Int
        get() = prefs.getInt("retries", 1)
        set(value) = prefs.edit().putInt("retries", value).apply()

    var pulsesPerRev: Int
        get() = prefs.getInt("pulsesPerRev", 1000)
        set(value) = prefs.edit().putInt("pulsesPerRev", value).apply()

    var leadMm: Float
        get() = prefs.getFloat("leadMm", 4.0f)
        set(value) = prefs.edit().putFloat("leadMm", value).apply()

    var pollingEnabled: Boolean
        get() = prefs.getBoolean("pollingEnabled", true)
        set(value) = prefs.edit().putBoolean("pollingEnabled", value).apply()

    var pollingIntervalMs: Long
        get() = prefs.getLong("pollingIntervalMs", 500)
        set(value) = prefs.edit().putLong("pollingIntervalMs", value).apply()
}
