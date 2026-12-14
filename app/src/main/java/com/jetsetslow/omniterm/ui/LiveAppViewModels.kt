package com.jetsetslow.omniterm.ui

import androidx.annotation.VisibleForTesting
import java.util.concurrent.ConcurrentHashMap

/**
 * The [AppViewModel]s constructed and not yet cleared. One left uncleared keeps its poll loop
 * probing every saved host. The unit tests share one process and one database, so a test that
 * leaves one behind has it write over the hosts of the tests after it: two such ViewModels wrote
 * unknown health over another test's host (PR #205). The tests' shared teardown fails when one
 * from an earlier test is still here.
 */
@VisibleForTesting
internal object LiveAppViewModels {
    private val live: MutableSet<AppViewModel> = ConcurrentHashMap.newKeySet()

    fun add(model: AppViewModel) {
        live += model
    }

    fun remove(model: AppViewModel) {
        live -= model
    }

    fun snapshot(): List<AppViewModel> = live.toList()
}
