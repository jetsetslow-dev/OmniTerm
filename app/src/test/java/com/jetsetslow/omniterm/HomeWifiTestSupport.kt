package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.AppRepository

/** Makes the one home Wi-Fi list exactly [names], as if the user had entered them. */
internal suspend fun AppRepository.saveHomeWifi(vararg names: String) {
    changeHomeWifi { names.toList() }
}
