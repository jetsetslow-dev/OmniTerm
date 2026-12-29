package com.jetsetslow.omniterm.data.tunnel

import com.google.common.truth.Truth.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TunnelSettingsConfigTest {
    @Test
    fun cloudflareToConfigMatchesOrgJsonBytes() {
        val values = listOf(
            CloudflareAccessSettings("ssh.example.com", "id-value-1", "secret-value-1"),
            CloudflareAccessSettings(
                listOf("ssh.example.com", "api.example.com/path"),
                "id/with/slash\"quote\\back\ncontrol\u2028line",
                "secret\tvalue",
            ),
        )
        for (settings in values) {
            val names = CloudflareAccessSettings.cleanHostnames(settings.hostnames)
            val expected = JSONObject()
                .put("hostname", names.firstOrNull().orEmpty())
                .put("clientId", settings.clientId)
                .put("clientSecret", settings.clientSecret)
            if (names.size > 1) expected.put("hostnames", JSONArray(names.drop(1)))
            assertThat(settings.toConfig()).isEqualTo(expected.toString())
        }
    }

    @Test
    fun tailscaleToConfigMatchesOrgJsonBytes() {
        val values = listOf(
            TailscaleSettings("https://headscale.example.com/", "tskey-auth-1", "pixel"),
            TailscaleSettings(" http://example.com/path ", " key/\"\\\n\u2028 ", " host "),
        )
        for (settings in values) {
            val expected = JSONObject()
                .put("controlUrl", settings.controlUrl.trim())
                .put("authKey", settings.authKey.trim())
                .put("hostname", settings.hostname.trim())
            assertThat(settings.toConfig()).isEqualTo(expected.toString())
        }
    }
}
