package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.CredentialProfileEntity
import com.jetsetslow.omniterm.data.KubeClusterEntity
import com.jetsetslow.omniterm.data.NetworkShareEntity
import com.jetsetslow.omniterm.data.ProxmoxServerEntity
import com.jetsetslow.omniterm.data.ResourceUsage
import com.jetsetslow.omniterm.data.ResourceUser
import com.jetsetslow.omniterm.data.ResourceUser.Kind
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.SharedResource
import com.jetsetslow.omniterm.data.SnmpDeviceEntity
import com.jetsetslow.omniterm.data.TelnetHostEntity
import com.jetsetslow.omniterm.data.UsageRows
import com.jetsetslow.omniterm.data.inUseRefusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ResourceUsage]: every saved thing that points at a key, credential profile or tunnel, and which of them stop a delete. */
class ResourceUsageTest {

    private val keyProfile = CredentialProfileEntity(id = 7, profileName = "Key profile", username = "u", authType = "key", keyAlias = "fixturekey")
    private val passwordProfile = CredentialProfileEntity(id = 8, profileName = "Password profile", username = "u", authType = "password", password = "fixture-secret")
    // A password profile that still carries an old key alias does not use the key.
    private val staleAliasProfile = CredentialProfileEntity(id = 9, profileName = "Stale profile", username = "u", authType = "password", keyAlias = "fixturekey")

    private fun server(id: Int, authType: String = "password", authKeyAlias: String? = null, authProfileId: Int? = null, proxyKeyAlias: String? = null, tunnelId: Int? = null) =
        ServerEntity(
            id = id, name = "Host $id", host = "host$id.invalid", username = "u",
            authType = authType, authKeyAlias = authKeyAlias, authProfileId = authProfileId,
            proxyType = if (proxyKeyAlias != null) "ssh" else "none", proxyKeyAlias = proxyKeyAlias, tunnelId = tunnelId,
        )

    private fun share(id: Int, authProfileId: Int? = null, tunnelId: Int? = null) =
        NetworkShareEntity(id = id, name = "Share $id", protocol = "SFTP", address = "share$id.invalid", authProfileId = authProfileId, tunnelId = tunnelId)

    private val rows = UsageRows(
        servers = listOf(
            server(1, authType = "key", authKeyAlias = "fixturekey"),
            server(2, authType = "key", authKeyAlias = "otherkey"),
            server(3, authType = "profile", authProfileId = 7),
            server(4, authType = "profile", authProfileId = 8),
            server(5, proxyKeyAlias = "fixturekey"),
            // Signs in by password now; the alias left from before is not a use.
            server(6, authType = "password", authKeyAlias = "fixturekey", authProfileId = 8),
            server(10, tunnelId = 50),
        ),
        profiles = listOf(keyProfile, passwordProfile, staleAliasProfile),
        shares = listOf(share(20, authProfileId = 7), share(21, authProfileId = 8), share(22, tunnelId = 50)),
        snmpDevices = listOf(SnmpDeviceEntity(id = 30, name = "Switch", host = "switch.invalid", tunnelId = 50)),
        proxmoxServers = listOf(ProxmoxServerEntity(id = 40, name = "PVE", host = "pve.invalid", tunnelId = 50)),
        kubeClusters = listOf(KubeClusterEntity(id = 60, name = "Lab", server = "https://k8s.invalid:6443", tunnelId = 50), KubeClusterEntity(id = 61, name = "Direct", server = "https://k9s.invalid:6443")),
        telnetHosts = listOf(TelnetHostEntity(id = 70, name = "Core switch", host = "core.invalid", port = 23, tunnelId = 50), TelnetHostEntity(id = 71, name = "Direct", host = "edge.invalid", port = 23)),
    )

    private fun List<ResourceUser>.keys() = map { Triple(it.kind, it.id, it.via) }.toSet()

    @Test
    fun keyIsUsedByItsHostsItsJumpHostsAndItsProfilesWithTheirHostsAndShares() {
        val users = ResourceUsage.usageOf(SharedResource.Key("fixturekey"), rows)
        assertEquals(
            setOf(
                Triple(Kind.HOST, 1, null),
                Triple(Kind.HOST, 5, null),
                Triple(Kind.PROFILE, 7, null),
                Triple(Kind.HOST, 3, "Key profile"),
                Triple(Kind.SHARE, 20, "Key profile"),
            ),
            users.keys(),
        )
        // Only what points at the key itself stops its delete: the profile, not the profile's users.
        assertEquals(setOf(1 to Kind.HOST, 5 to Kind.HOST, 7 to Kind.PROFILE), ResourceUsage.blockers(SharedResource.Key("fixturekey"), rows).map { it.id to it.kind }.toSet())
        // Direct users come first, then those through a profile.
        assertTrue(users.takeWhile { it.direct }.size == 3 && users.drop(3).none { it.direct })
    }

    @Test
    fun keyHostCountCountsEachHostOnce() {
        assertEquals(3, ResourceUsage.hostCount(SharedResource.Key("fixturekey"), rows))
        assertEquals(1, ResourceUsage.hostCount(SharedResource.Key("otherkey"), rows))
        assertEquals(0, ResourceUsage.hostCount(SharedResource.Key("unusedkey"), rows))
        // One host using a key both to sign in and as its jump key is one host.
        val both = UsageRows(servers = listOf(server(1, authType = "key", authKeyAlias = "k", proxyKeyAlias = "k")))
        assertEquals(1, ResourceUsage.hostCount(SharedResource.Key("k"), both))
    }

    @Test
    fun aHostLinkedToAJumpHostUsesTheJumpHostsKeyAndProfileButDoesNotStopTheirDelete() {
        fun linked(id: Int, to: Int) = server(id).copy(proxyType = "ssh", jumpHostId = to)
        val linkedRows = rows.copy(
            servers = rows.servers + listOf(
                linked(11, to = 1),
                linked(12, to = 3),
                // One hop only: host 11's own jump host is not used by a host that jumps through 11.
                linked(13, to = 11),
                // A link left on a host that does not jump over SSH is not a use.
                linked(14, to = 1).copy(proxyType = "none"),
                // A host that uses the key itself is listed once, as itself.
                server(15, authType = "key", authKeyAlias = "fixturekey").copy(proxyType = "ssh", jumpHostId = 1),
            ),
        )
        val key = SharedResource.Key("fixturekey")
        val added = ResourceUsage.usageOf(key, linkedRows).keys() - ResourceUsage.usageOf(key, rows).keys()
        assertEquals(setOf(Triple(Kind.HOST, 11, "Host 1"), Triple(Kind.HOST, 12, "Host 3"), Triple(Kind.HOST, 15, null)), added)
        assertEquals(setOf(1, 5, 15), ResourceUsage.blockers(key, linkedRows).filter { it.kind == Kind.HOST }.map { it.id }.toSet())
        assertEquals(6, ResourceUsage.hostCount(key, linkedRows))
        assertEquals(
            setOf(Triple(Kind.HOST, 3, null), Triple(Kind.SHARE, 20, null), Triple(Kind.HOST, 12, "Host 3")),
            ResourceUsage.usageOf(SharedResource.Profile(7), linkedRows).keys(),
        )
    }

    @Test
    fun aBlankAliasIsUsedByNothing() {
        val rowsWithBlank = UsageRows(servers = listOf(server(1, authType = "key", authKeyAlias = "")))
        assertTrue(ResourceUsage.usageOf(SharedResource.Key(""), rowsWithBlank).isEmpty())
    }

    @Test
    fun profileIsUsedByItsHostsAndShares() {
        assertEquals(
            setOf(Triple(Kind.HOST, 3, null), Triple(Kind.SHARE, 20, null)),
            ResourceUsage.usageOf(SharedResource.Profile(7), rows).keys(),
        )
        // Host 6 kept profile 8's id after switching to a password: not a use.
        assertEquals(
            setOf(Triple(Kind.HOST, 4, null), Triple(Kind.SHARE, 21, null)),
            ResourceUsage.usageOf(SharedResource.Profile(8), rows).keys(),
        )
        assertTrue(ResourceUsage.usageOf(SharedResource.Profile(99), rows).isEmpty())
    }

    @Test
    fun tunnelIsUsedByEveryKindThatCanGoThroughOne() {
        val users = ResourceUsage.usageOf(SharedResource.Tunnel(50), rows)
        assertEquals(
            setOf(Triple(Kind.HOST, 10, null), Triple(Kind.SHARE, 22, null), Triple(Kind.SNMP_DEVICE, 30, null), Triple(Kind.PROXMOX_SERVER, 40, null), Triple(Kind.KUBE_CLUSTER, 60, null), Triple(Kind.TELNET_HOST, 70, null)),
            users.keys(),
        )
        assertEquals(users, ResourceUsage.blockers(SharedResource.Tunnel(50), rows))
        assertTrue(ResourceUsage.usageOf(SharedResource.Tunnel(51), rows).isEmpty())
    }

    @Test
    fun referencesOnlyBlanksEverySecretAndKeepsEveryReference() {
        val secret = "fixture-secret"
        val full = UsageRows(
            servers = listOf(server(1, authType = "key", authKeyAlias = "k", tunnelId = 50).copy(authPassword = secret, sudoPassword = secret, proxyPassword = secret)),
            profiles = listOf(passwordProfile.copy(sudoPassword = secret)),
            shares = listOf(share(20, authProfileId = 8).copy(password = secret)),
            snmpDevices = listOf(SnmpDeviceEntity(id = 30, name = "Switch", host = "s.invalid", community = secret, authPassword = secret, privPassword = secret, tunnelId = 50)),
            proxmoxServers = listOf(ProxmoxServerEntity(id = 40, name = "PVE", host = "p.invalid", tokenSecret = secret, tunnelId = 50)),
            kubeClusters = listOf(KubeClusterEntity(id = 60, name = "Lab", server = "https://k8s.invalid:6443", clientKeyPem = secret, token = secret, tunnelId = 50)),
            telnetHosts = listOf(TelnetHostEntity(id = 70, name = "Core switch", host = "core.invalid", port = 23, tunnelId = 50)),
        )
        val stripped = full.referencesOnly()
        assertTrue("a secret survived: $stripped", !stripped.toString().contains(secret))
        for (resource in listOf(SharedResource.Key("k"), SharedResource.Profile(8), SharedResource.Tunnel(50))) {
            assertEquals(ResourceUsage.usageOf(resource, full), ResourceUsage.usageOf(resource, stripped))
        }
    }

    @Test
    fun refusalNamesEveryUser() {
        val users = ResourceUsage.blockers(SharedResource.Tunnel(50), rows)
        assertEquals(
            "Still used by Host 10, Share 22, Switch, PVE, Lab, Core switch. Change them to use something else, or nothing, first.",
            inUseRefusal(users),
        )
    }
}
