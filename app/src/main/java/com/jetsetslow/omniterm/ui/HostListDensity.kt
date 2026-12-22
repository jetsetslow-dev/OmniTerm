package com.jetsetslow.omniterm.ui

import androidx.annotation.StringRes
import com.jetsetslow.omniterm.R

/**
 * How much room a card on the Hosts list takes. Comfortable is the default; Compact keeps the same
 * card with tighter padding and a collapsed status row for long fleets. Stored as an app setting
 * (the same table as the host sort), so it is part of backups and needs no schema change.
 */
enum class HostListDensity(val settingValue: String, @StringRes val label: Int) {
    Comfortable("comfortable", R.string.host_density_comfortable),
    Compact("compact", R.string.host_density_compact);

    companion object {
        const val SETTING_KEY = "host_density"
        fun fromSetting(value: String?): HostListDensity = entries.firstOrNull { it.settingValue == value } ?: Comfortable
    }
}
