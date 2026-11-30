package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.tunnel.TunnelProbe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where Nebula's Test connects: a host inside the overlay and its port, typed for the test and never saved. */
@Stable
internal class NebulaTestTarget {
    var host by mutableStateOf("")
    var port by mutableStateOf("22")
}

/** The test target's fields. The Test itself is in the editor's [EditorActionBar], on every page. */
@Composable
internal fun NebulaTestFields(target: NebulaTestTarget) {
    OutlinedTextField(
        value = target.host, onValueChange = { target.host = it }, singleLine = true,
        label = { Text(stringResource(R.string.vpn_nebula_test_host)) },
        modifier = Modifier.fillMaxWidth().testTag("vpn.nebula.host"),
    )
    OutlinedTextField(
        value = target.port, onValueChange = { target.port = it }, singleLine = true,
        label = { Text(stringResource(R.string.vpn_nebula_test_port)) },
        modifier = Modifier.fillMaxWidth().testTag("vpn.nebula.port"),
    )
}

/**
 * Tests only the pasted [config], through Nebula to [host]:[port]. An edit keeps its stored identity
 * off the screen. Gives whether it connected and the message to show: [success], or [successRunning]
 * when the tunnel was already up.
 */
internal suspend fun testNebulaDraft(
    config: String,
    host: String,
    port: String,
    success: String,
    successRunning: String,
): Pair<Boolean, String> = withContext(Dispatchers.IO) {
    runCatching { TunnelProbe.nebula(config, host, port.toIntOrNull() ?: 0) }
        .fold({ true to (if (it) successRunning else success) }, { false to (it.message ?: "The connection through Nebula failed.") })
}
