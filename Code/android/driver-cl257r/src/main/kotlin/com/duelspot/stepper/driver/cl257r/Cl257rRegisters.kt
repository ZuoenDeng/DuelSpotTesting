package com.duelspot.stepper.driver.cl257r

/**
 * CL257R-ABZ 寄存器与参数表（摘自《CL257R-ABZ 步进使用手册 V1.1》）。
 *
 * 地址规则：Pgg-nn -> 0xggnn，例如 P0B-12 -> 0x0B12（十进制 2834）。
 * 32 位参数占两个连续寄存器，低字在前（可用 wordOrder 切换）。
 */
object Cl257rRegisters {
    // P0B 监控组
    const val DI_STATUS = 0x0B04
    const val DO_STATUS = 0x0B05
    const val BUS_VOLTAGE = 0x0B06
    const val STATUS_WORD = 0x0B07
    const val ERROR_CODE = 0x0B08
    const val GIVEN_POSITION = 0x0B10
    const val FEEDBACK_POSITION = 0x0B12
    const val ENCODER_POSITION = 0x0B14
    const val POSITION_ERROR = 0x0B18
    const val SPEED_COMMAND = 0x0B20
    const val SPEED_COMMAND_PULSE = 0x0B21
    const val SPEED_FEEDBACK = 0x0B23
    const val SPEED_FEEDBACK_PULSE = 0x0B24

    // P0D 辅助功能组
    const val CONTROL_WORD = 0x0D00
    const val PARAMETER_ACTION = 0x0D02
    const val FAULT_RESET = 0x0D03
    const val POSITION_CLEAR = 0x0D04

    // P10 总线控制组
    const val NEGATIVE_SOFT_LIMIT = 0x1011
    const val POSITIVE_SOFT_LIMIT = 0x1013
    const val TARGET_POSITION = 0x1030
    const val POSITIONING_SPEED = 0x1032
    const val ACCEL_TIME = 0x1033
    const val DECEL_TIME = 0x1034
    const val JOG_SPEED = 0x1035
    const val JOG_ACCEL_TIME = 0x1036
    const val JOG_DECEL_TIME = 0x1037
    const val HOMING_MODE = 0x1038
    const val HOMING_SPEED = 0x1039
    const val HOMING_CREEP_SPEED = 0x103A
    const val HOMING_ACCEL_TIME = 0x103B
    const val HOMING_OFFSET = 0x103C

    // 其它组
    const val RATED_CURRENT = 0x0003
    const val ENCODER_TYPE = 0x0011
    const val ENCODER_LINES = 0x0013
    const val ENCODER_DIRECTION = 0x0017
    const val CONTROL_ALGORITHM = 0x0200
    const val MODBUS_PARITY = 0x0222
    const val PULSES_PER_REV = 0x0501
    const val SOFT_LIMIT_MODE = 0x050F
    const val IN_POSITION_THRESHOLD = 0x0519
    const val POSITION_ERROR_LIMIT = 0x051D
}

/** 参数位宽 */
enum class ParamWidth { BIT16, BIT32 }

/** 访问权限 */
enum class ParamAccess { RW, RO }

data class ParamDef(
    val code: String,
    val address: Int,
    val width: ParamWidth,
    val access: ParamAccess,
    val name: String,
    val unit: String = "",
    val range: String = "",
    val defaultValue: Int? = null,
    val enumText: Map<Int, String> = emptyMap(),
)

/**
 * 手册中常用参数目录。第二步做运动控制时只需要在这里补充，不用改界面。
 */
object Cl257rParamCatalog {

    val items: List<ParamDef> = listOf(
        // P00 步进电机参数
        ParamDef("P00-03", 0x0003, ParamWidth.BIT16, ParamAccess.RW, "额定电流", "mA", "100~7000", 7000),
        ParamDef("P00-11", 0x0011, ParamWidth.BIT16, ParamAccess.RW, "编码器类型", "", "48/16/32", 48,
            mapOf(48 to "ABZ 增量式", 16 to "绝对值式", 32 to "磁感应式")),
        ParamDef("P00-13", 0x0013, ParamWidth.BIT16, ParamAccess.RW, "编码器线数", "", "0~8388608", 4000),
        ParamDef("P00-17", 0x0017, ParamWidth.BIT16, ParamAccess.RW, "编码器方向", "", "0/1", 0,
            mapOf(0 to "默认", 1 to "反向")),
        // P02 基本控制参数
        ParamDef("P02-00", 0x0200, ParamWidth.BIT16, ParamAccess.RW, "步进控制算法", "", "1/3", 3,
            mapOf(1 to "开环控制", 3 to "闭环控制")),
        ParamDef("P02-02", 0x0202, ParamWidth.BIT16, ParamAccess.RW, "默认方向", "", "0/1", 0,
            mapOf(0 to "默认", 1 to "反向")),
        ParamDef("P02-22", 0x0222, ParamWidth.BIT16, ParamAccess.RW, "Modbus 校验设置", "", "0~3", 0,
            mapOf(0 to "无校验 1 停止位", 1 to "无校验 2 停止位", 2 to "偶校验 1 停止位", 3 to "奇校验 1 停止位")),
        // P05 位置控制参数
        ParamDef("P05-01", 0x0501, ParamWidth.BIT16, ParamAccess.RW, "每转位置指令数（细分）", "P/r", "0~1048576", 1000),
        ParamDef("P05-0F", 0x050F, ParamWidth.BIT16, ParamAccess.RW, "软件限位设置", "", "0/1", 0,
            mapOf(0 to "无效", 1 to "回零后有效")),
        ParamDef("P05-19", 0x0519, ParamWidth.BIT16, ParamAccess.RW, "定位完成信号阈值", "编码器单位", "1~65535", 20),
        ParamDef("P05-1D", 0x051D, ParamWidth.BIT16, ParamAccess.RW, "位置误差过大阈值", "编码器单位", "1~1073741824", 4000),
        ParamDef("P05-1F", 0x051F, ParamWidth.BIT16, ParamAccess.RW, "DI 触发定位的目标类型", "", "0/1", 0,
            mapOf(0 to "相对", 1 to "绝对")),
        // P0B 监控参数（只读）
        ParamDef("P0B-04", 0x0B04, ParamWidth.BIT16, ParamAccess.RO, "DI 输入信号监视"),
        ParamDef("P0B-05", 0x0B05, ParamWidth.BIT16, ParamAccess.RO, "DO 输出信号监视"),
        ParamDef("P0B-06", 0x0B06, ParamWidth.BIT16, ParamAccess.RO, "母线电压", "0.1V"),
        ParamDef("P0B-07", 0x0B07, ParamWidth.BIT16, ParamAccess.RO, "驱动状态字"),
        ParamDef("P0B-08", 0x0B08, ParamWidth.BIT16, ParamAccess.RO, "驱动错误码", "", "", null,
            mapOf(1 to "过流", 2 to "欠压", 3 to "过压", 4 to "动力线错误", 5 to "超差")),
        ParamDef("P0B-10", 0x0B10, ParamWidth.BIT32, ParamAccess.RO, "给定位置", "指令单位"),
        ParamDef("P0B-12", 0x0B12, ParamWidth.BIT32, ParamAccess.RO, "反馈位置", "指令单位"),
        ParamDef("P0B-14", 0x0B14, ParamWidth.BIT32, ParamAccess.RO, "反馈位置", "编码器单位"),
        ParamDef("P0B-18", 0x0B18, ParamWidth.BIT32, ParamAccess.RO, "位置误差", "编码器单位"),
        ParamDef("P0B-20", 0x0B20, ParamWidth.BIT16, ParamAccess.RO, "速度指令", "rpm"),
        ParamDef("P0B-21", 0x0B21, ParamWidth.BIT32, ParamAccess.RO, "速度指令", "pulse/s"),
        ParamDef("P0B-23", 0x0B23, ParamWidth.BIT16, ParamAccess.RO, "速度反馈", "rpm"),
        ParamDef("P0B-24", 0x0B24, ParamWidth.BIT32, ParamAccess.RO, "速度反馈", "pulse/s"),
        // P0D 辅助功能
        ParamDef("P0D-00", 0x0D00, ParamWidth.BIT16, ParamAccess.RW, "总线控制字", "", "bit0~bit6", 0),
        ParamDef("P0D-02", 0x0D02, ParamWidth.BIT16, ParamAccess.RW, "参数操作", "", "0/1/2", 0,
            mapOf(0 to "无操作", 1 to "复位", 2 to "保存")),
        ParamDef("P0D-03", 0x0D03, ParamWidth.BIT16, ParamAccess.RW, "故障复位", "", "0/1", 0),
        ParamDef("P0D-04", 0x0D04, ParamWidth.BIT16, ParamAccess.RW, "位置清零", "", "0/1", 0),
        // P10 总线控制
        ParamDef("P10-11", 0x1011, ParamWidth.BIT32, ParamAccess.RW, "负软限位", "指令单位", "-1073741824~1073741824", Int.MIN_VALUE),
        ParamDef("P10-13", 0x1013, ParamWidth.BIT32, ParamAccess.RW, "正软限位", "指令单位", "-1073741824~1073741824", Int.MAX_VALUE),
        ParamDef("P10-30", 0x1030, ParamWidth.BIT32, ParamAccess.RW, "定位模式目标位置", "指令单位", "-1073741824~1073741824", 50000),
        ParamDef("P10-32", 0x1032, ParamWidth.BIT16, ParamAccess.RW, "定位模式速度", "rpm", "0~6000", 60),
        ParamDef("P10-33", 0x1033, ParamWidth.BIT16, ParamAccess.RW, "定位模式加速度时间", "ms", "0~6000", 100),
        ParamDef("P10-34", 0x1034, ParamWidth.BIT16, ParamAccess.RW, "定位模式减速度时间", "ms", "0~6000", 100),
        ParamDef("P10-35", 0x1035, ParamWidth.BIT16, ParamAccess.RW, "JOG 速度", "rpm", "0~6000", 120),
        ParamDef("P10-36", 0x1036, ParamWidth.BIT16, ParamAccess.RW, "JOG 加速时间", "ms", "0~6000", 100),
        ParamDef("P10-37", 0x1037, ParamWidth.BIT16, ParamAccess.RW, "JOG 减速时间", "ms", "0~6000", 100),
        ParamDef("P10-38", 0x1038, ParamWidth.BIT16, ParamAccess.RW, "回零模式", "", "1~14、17~35", 17),
        ParamDef("P10-39", 0x1039, ParamWidth.BIT16, ParamAccess.RW, "回零速度", "rpm", "0~6000", 120),
        ParamDef("P10-3A", 0x103A, ParamWidth.BIT16, ParamAccess.RW, "回零查询速度", "rpm", "0~6000", 60),
        ParamDef("P10-3B", 0x103B, ParamWidth.BIT16, ParamAccess.RW, "回零加减速时间", "ms", "0~6000", 100),
        ParamDef("P10-3C", 0x103C, ParamWidth.BIT32, ParamAccess.RW, "回零原点偏移", "指令单位", "", 0),
        // P11 多段位置
        ParamDef("P11-00", 0x1100, ParamWidth.BIT16, ParamAccess.RW, "多段位置运行方式", "", "0/1/2", 1,
            mapOf(0 to "DI 切换运行", 1 to "按次数循环", 2 to "循环运行")),
        ParamDef("P11-07", 0x1107, ParamWidth.BIT16, ParamAccess.RW, "循环次数", "", "1~65535", 0),
    )

    private val byCode = items.associateBy { it.code.uppercase() }

    fun byCode(code: String): ParamDef? = byCode[code.trim().uppercase()]

    /** 解析 "P0B-12" / "0B-12" / "0x0B12"，返回地址与参数定义（可能为空） */
    fun resolve(input: String): ParamDef? {
        val text = input.trim().uppercase()
        byCode(text)?.let { return it }
        val hex = Regex("^0X([0-9A-F]{4})$").find(text)
        if (hex != null) {
            val address = hex.groupValues[1].toInt(16)
            return items.firstOrNull { it.address == address }
        }
        val match = Regex("^P?([0-9A-F]{2})-([0-9A-F]{2})$").find(text)
            ?: return null
        val address = (match.groupValues[1].toInt(16) shl 8) or match.groupValues[2].toInt(16)
        return items.firstOrNull { it.address == address }
    }

    fun addressOf(group: Int, index: Int): Int = ((group shl 8) or index) and 0xFFFF

    fun formatAddress(address: Int): String = "0x" + address.toString(16).uppercase().padStart(4, '0')
}
