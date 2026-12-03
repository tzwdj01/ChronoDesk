package com.chronodesk.app.data.model

data class WeatherCity(
    val name: String,
    val latitude: Double,
    val longitude: Double
) {
    val coordinateKey: String
        get() = String.format(java.util.Locale.US, "%.4f_%.4f", latitude, longitude)
}

data class ClockSettings(
    val is24Hour: Boolean = true,
    val showSeconds: Boolean = true,
    val keepScreenOn: Boolean = true,
    val screenOnPolicy: String = "CHARGING_ONLY", // "SYSTEM", "CHARGING_ONLY", "ALWAYS"
    val nightModeOption: String = "AUTO", // "AUTO", "FORCE_NIGHT", "FORCE_DAY"
    val dayThemeStyle: String = "COLOR",   // "COLOR" (日间彩色), "INK" (纯黑白灰全水墨)
    val autoNightDim: Boolean = true,
    val allowNightSleep: Boolean = false, // 夜间时段 (22:00-07:00) 是否允许释放常亮锁交由系统自动息屏/变暗
    val nightDimStartHour: Int = 22,
    val nightDimEndHour: Int = 7,
    val nightBrightness: Float = 0.08f,
    val normalBrightness: Float = -1.0f, // -1.0f 遵循系统亮度
    val autoRefreshIntervalMinutes: Int = 10,
    val useMockData: Boolean = false,
    val autoLocation: Boolean = false,
    val cityName: String = "北京",
    val latitude: Double = 39.9042,
    val longitude: Double = 116.4074,
    val additionalCities: String = "",     // 额外城市列表，格式: "城市:纬度:经度;城市:纬度:经度"
    val quotaWidthPercent: Int = 38,       // 右侧额度看板宽度占比 (28% ~ 50%)
    val quotaCardDensity: String = "NORMAL", // COMPACT, NORMAL, SPACIOUS
    val quotaDisplayMode: String = "NUMBERS_ONLY", // NUMBERS_ONLY, PROGRESS_BAR
    val quotaProviderOrder: String = "CHATGPT,ANTIGRAVITY,DEEPSEEK",
    val clockScale: Float = 1.0f,          // 时钟缩放比例 (0.6f ~ 1.8f)
    val clockOffsetX: Float = 0f,          // 时钟水平偏移 (-300f ~ 300f)
    val clockOffsetY: Float = 0f,          // 时钟垂直偏移 (-200f ~ 200f)
    val showTeslaOnHome: Boolean = true,   // 首页时钟下方是否显示车辆电量与续航胶囊
    val orientationMode: String = "AUTO"   // 屏幕方向策略: "AUTO"(自动跟随), "LANDSCAPE"(锁定横屏), "PORTRAIT"(锁定竖屏)
) {
    val isNumbersOnlyMode: Boolean
        get() = !quotaDisplayMode.equals("PROGRESS_BAR", ignoreCase = true)

    val isPureInkDayStyle: Boolean
        get() = dayThemeStyle.equals("INK", ignoreCase = true)

    val normalizedDayThemeStyle: String
        get() = if (isPureInkDayStyle) "INK" else "COLOR"

    val normalizedOrientationMode: String
        get() = when (orientationMode.trim().uppercase(java.util.Locale.US)) {
            "LANDSCAPE" -> "LANDSCAPE"
            "PORTRAIT" -> "PORTRAIT"
            else -> "AUTO"
        }

    fun orderedProviders(): List<String> {
        val canonical = listOf("CHATGPT", "ANTIGRAVITY", "DEEPSEEK")
        val parsed = quotaProviderOrder.split(",")
            .map { it.trim().uppercase(java.util.Locale.US) }
            .filter { it in canonical }
            .distinct()
        return parsed + canonical.filterNot { it in parsed }
    }
    /**
     * 判断当前是否处于设定的夜间熄屏/调暗时段
     */
    fun isNightTimeWindow(currentHour: Int): Boolean {
        if (!autoNightDim) return false
        return if (nightDimStartHour > nightDimEndHour) {
            currentHour >= nightDimStartHour || currentHour < nightDimEndHour
        } else if (nightDimStartHour < nightDimEndHour) {
            currentHour in nightDimStartHour until nightDimEndHour
        } else {
            false
        }
    }

    /**
     * 根据充电状态、时间段及常亮策略计算是否保持屏幕常亮
     * 1. 仅在开启 allowNightSleep 且处于夜间时段时释放常亮锁，交由系统自动熄屏/变暗
     * 2. 默认按 screenOnPolicy 判定（ALWAYS/CHARGING_ONLY 全天候保持亮屏）
     */
    fun shouldKeepScreenOn(isCharging: Boolean, currentHour: Int): Boolean {
        if (allowNightSleep && isNightTimeWindow(currentHour)) {
            return false
        }
        return when (screenOnPolicy) {
            "ALWAYS" -> true
            "CHARGING_ONLY" -> isCharging
            "SYSTEM" -> false
            else -> isCharging
        }
    }
    /**
     * 获取所有配置的天气城市（主城市 + 额外城市）
     * 严格按坐标去重，同名不同坐标的地点可同时添加
     */
    fun getAllCities(): List<WeatherCity> {
        val list = mutableListOf<WeatherCity>()
        if (cityName.isNotBlank()) {
            list.add(WeatherCity(cityName, latitude, longitude))
        }
        if (additionalCities.isNotBlank()) {
            additionalCities.split(";").forEach { item ->
                val parts = item.split(":")
                if (parts.size >= 3) {
                    val n = parts[0].trim()
                    val la = parts[1].toDoubleOrNull()
                    val lo = parts[2].toDoubleOrNull()
                    if (n.isNotBlank() && la != null && lo != null) {
                        val key = String.format(java.util.Locale.US, "%.4f_%.4f", la, lo)
                        if (list.none { it.coordinateKey == key }) {
                            list.add(WeatherCity(n, la, lo))
                        }
                    }
                }
            }
        }
        return list
    }

    /**
     * 判断当前是否处于夜间模式（支持自动时间段切换或手动强制切换）
     */
    fun isNightTime(currentHour: Int): Boolean {
        return when (nightModeOption) {
            "FORCE_NIGHT" -> true
            "FORCE_DAY" -> false
            else -> isNightTimeWindow(currentHour)
        }
    }
}
