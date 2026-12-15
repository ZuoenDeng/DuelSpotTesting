package com.duelspot.stepper.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 测试记录持久化（SharedPreferences + JSON）与 CSV 导出 */
class RecordsStore(private val context: Context) {

    private val prefs = context.getSharedPreferences("duelspot", Context.MODE_PRIVATE)

    fun load(): List<TestRecord> {
        val raw = prefs.getString(KEY_RECORDS, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val obj = array.optJSONObject(index) ?: return@mapNotNull null
                TestRecord(
                    seq = obj.optInt("seq"),
                    time = obj.optString("time"),
                    travelMm = obj.optDouble("travelMm"),
                    forceKg = obj.optDouble("forceKg"),
                    holdSec = obj.optDouble("holdSec"),
                    pressureKg = obj.optDouble("pressureKg"),
                    resistanceOhm = obj.optDouble("resistanceOhm"),
                    pass = obj.optBoolean("pass"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun save(records: List<TestRecord>) {
        val array = JSONArray()
        records.take(AppConfig.MAX_RECORDS).forEach { record ->
            array.put(
                JSONObject().apply {
                    put("seq", record.seq)
                    put("time", record.time)
                    put("travelMm", record.travelMm)
                    put("forceKg", record.forceKg)
                    put("holdSec", record.holdSec)
                    put("pressureKg", record.pressureKg)
                    put("resistanceOhm", record.resistanceOhm)
                    put("pass", record.pass)
                },
            )
        }
        prefs.edit().putString(KEY_RECORDS, array.toString()).apply()
    }

    fun append(record: TestRecord): List<TestRecord> {
        val records = (listOf(record) + load()).take(AppConfig.MAX_RECORDS)
        save(records)
        return records
    }

    fun nextSeq(records: List<TestRecord> = load()): Int =
        (records.maxOfOrNull { it.seq } ?: 0) + 1

    fun loadProcess(): ProcessSettings = ProcessSettings(
        travelMm = prefs.getFloat(KEY_TRAVEL, 0f).toDouble(),
        forceKg = prefs.getFloat(KEY_FORCE, 0f).toDouble(),
        holdSec = prefs.getFloat(KEY_HOLD, 0f).toDouble(),
        stepMm = prefs.getFloat(KEY_STEP, 0.1f).toDouble(),
    )

    fun saveProcess(process: ProcessSettings) {
        prefs.edit()
            .putFloat(KEY_TRAVEL, process.travelMm.toFloat())
            .putFloat(KEY_FORCE, process.forceKg.toFloat())
            .putFloat(KEY_HOLD, process.holdSec.toFloat())
            .putFloat(KEY_STEP, process.stepMm.toFloat())
            .apply()
    }

    fun loadCalibration(): CalibrationView = CalibrationView(
        pulsesPerRev = prefs.getInt("calib.pulses", 1000),
        leadMm = prefs.getFloat("calib.lead", 4.0f).toDouble(),
    )

    fun saveCalibration(calibration: CalibrationView) {
        prefs.edit()
            .putInt("calib.pulses", calibration.pulsesPerRev)
            .putFloat("calib.lead", calibration.leadMm.toFloat())
            .apply()
    }

    /** 导出 CSV 到应用外部目录，返回文件路径 */
    fun exportCsv(records: List<TestRecord>): File {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val name = "测试记录_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA).format(Date())}.csv"
        val file = File(dir, name)
        val builder = StringBuilder("\uFEFF")
        builder.appendLine("流水号,时间,行程(mm),受力设定(kg),保持(s),压力实测(kg),电阻实测(Ω),判定")
        records.forEach { record ->
            builder.appendLine(
                listOf(
                    record.seq,
                    record.time,
                    "%.2f".format(record.travelMm),
                    "%.3f".format(record.forceKg),
                    "%.1f".format(record.holdSec),
                    "%.3f".format(record.pressureKg),
                    "%.1f".format(record.resistanceOhm),
                    if (record.pass) "合格" else "不合格",
                ).joinToString(","),
            )
        }
        file.writeText(builder.toString(), Charsets.UTF_8)
        return file
    }

    fun nowText(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())

    private companion object {
        const val KEY_RECORDS = "records.v1"
        const val KEY_TRAVEL = "process.travel"
        const val KEY_FORCE = "process.force"
        const val KEY_HOLD = "process.hold"
        const val KEY_STEP = "process.step"
    }
}
