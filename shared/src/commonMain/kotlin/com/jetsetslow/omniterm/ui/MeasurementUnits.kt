package com.jetsetslow.omniterm.ui

enum class MeasurementSystem(val settingValue: String) {
    Metric("metric"),
    Imperial("imperial");

    companion object {
        fun fromSetting(value: String?): MeasurementSystem =
            entries.firstOrNull { it.settingValue == value } ?: Metric
    }
}

fun celsiusToDisplay(celsius: Float, system: MeasurementSystem): Float =
    if (system == MeasurementSystem.Imperial) celsius * 9f / 5f + 32f else celsius

fun displayTemperatureToCelsius(value: Float, system: MeasurementSystem): Float =
    if (system == MeasurementSystem.Imperial) (value - 32f) * 5f / 9f else value

fun temperatureUnit(system: MeasurementSystem): String =
    if (system == MeasurementSystem.Imperial) "°F" else "°C"

fun formatTemperature(
    celsius: Float,
    system: MeasurementSystem,
    decimals: Int = 0,
): String {
    val value = celsiusToDisplay(celsius, system).toDouble()
    return formatLocalDecimal(value, decimals) + temperatureUnit(system)
}
