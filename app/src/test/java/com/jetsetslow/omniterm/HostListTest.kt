package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.HostMetrics
import com.jetsetslow.omniterm.data.ServerEntity
import com.jetsetslow.omniterm.data.TunnelEntity
import com.jetsetslow.omniterm.data.TunnelKinds
import com.jetsetslow.omniterm.data.WolTargetEntity
import com.jetsetslow.omniterm.ui.BulkHostEdit
import com.jetsetslow.omniterm.ui.DEVICE_LOCAL_SETTINGS
import com.jetsetslow.omniterm.ui.HostSort
import com.jetsetslow.omniterm.ui.filterHosts
import com.jetsetslow.omniterm.ui.SortDirection
import com.jetsetslow.omniterm.ui.sortHosts
import com.jetsetslow.omniterm.ui.sshCommandFor
import com.jetsetslow.omniterm.ui.HostWolMenuAction
import com.jetsetslow.omniterm.ui.hostWolMenuAction
import com.jetsetslow.omniterm.ui.cutOffHosts
import com.jetsetslow.omniterm.ui.tunnelsNotForAll
import com.jetsetslow.omniterm.ui.wolTargetFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** The Hosts tab's sorting, copied SSH command and Wake-on-LAN match. */
class HostListTest {

    private fun host(id: Int, name: String, status: String = "online", latency: Int = 10, host: String = "$name.lan") =
        ServerEntity(id = id, name = name, host = host, username = "admin", status = status, lastLatency = latency)

    // Loaded by name, as the database returns them.
    private val hosts = listOf(
        host(1, "alpha", status = "offline"),
        host(2, "bravo", latency = 40),
        host(3, "charlie", status = "connecting"),
        host(4, "delta", latency = 5),
    )
    private val health = mapOf(1 to -1, 2 to 80, 3 to 30, 4 to 95)

    private fun order(
        sort: HostSort,
        live: Map<Int, HostMetrics> = emptyMap(),
        direction: SortDirection = SortDirection.Natural,
        from: List<ServerEntity> = hosts,
    ) =
        sortHosts(from, sort, health = { health.getValue(it.id) }, live = { live[it.id] }, direction = direction).map { it.name }

    private fun reading(cpu: Float, memUsed: Long, memTotal: Long = 100) =
        HostMetrics(cpu, memUsed, memTotal, 0, 0, 0f, 0f, 0f, 0, 0)

    @Test
    fun `name keeps the loaded order`() {
        assertEquals(listOf("alpha", "bravo", "charlie", "delta"), order(HostSort.Name))
    }

    @Test
    fun `name sorts by name itself, case-insensitively, whatever order the list arrived in`() {
        // Owner, 2026-12-12: "in servers tab sorting by name didn't actually sort by name".
        // The list arrives in the database's ORDER BY name, whose collation is
        // case-sensitive ("NAS" before "alpha"); the sort must not just trust it.
        val shuffled = listOf(
            host(3, "charlie", status = "connecting"),
            host(1, "Alpha", status = "offline"),
            host(4, "delta", latency = 5),
            host(2, "BRAVO", latency = 40),
        )
        assertEquals(
            listOf("Alpha", "BRAVO", "charlie", "delta"),
            order(HostSort.Name, from = shuffled),
        )
        assertEquals(
            listOf("delta", "charlie", "BRAVO", "Alpha"),
            order(HostSort.Name, direction = SortDirection.Reversed, from = shuffled),
        )
        // Ties in the other orders keep this same name order, not the arrival order.
        val live = shuffled.associate { it.id to reading(cpu = 40f, memUsed = 50) }
        assertEquals(
            listOf("Alpha", "BRAVO", "charlie", "delta"),
            order(HostSort.Cpu, live, from = shuffled),
        )
    }

    // The Servers tab's visible list is one definition (filterHosts) shared by the list and
    // by Select All — owner, 2026-12-12: Select All ignored the group filter and selected
    // hosts it hid. These pin the filter itself; the ViewModel wiring is pinned in
    // SavedSessionRemovalRobolectricTest.
    @Test
    fun `the group chip shows only that group, and All shows every group`() {
        val grouped = listOf(
            host(1, "alpha").copy(groupName = "Lab"),
            host(2, "bravo").copy(groupName = "Work"),
            host(3, "charlie").copy(groupName = "Lab"),
        )
        fun shown(groups: Set<String>) = filterHosts(grouped, "", groups, "All", emptySet()).map { it.name }
        assertEquals(listOf("alpha", "charlie"), shown(setOf("Lab")))
        assertEquals(listOf("alpha", "bravo", "charlie"), shown(emptySet()))
        assertEquals(emptyList<String>(), shown(setOf("Missing")))
    }

    @Test
    fun `the status chip splits online, probed-offline and the rest`() {
        val mixed = listOf(
            host(1, "alpha", status = "online"),
            host(2, "bravo", status = "offline").copy(autoRefresh = true),
            host(3, "charlie", status = "offline").copy(autoRefresh = false),
            host(4, "delta", status = "offline"),
            host(5, "echo", status = "connecting"),
        )
        fun shown(status: String) = filterHosts(mixed, "", emptySet(), status, probedIds = setOf(4)).map { it.name }
        assertEquals(listOf("alpha"), shown("Online"))
        // Offline means probed-offline: auto-refresh on, or probed (charlie is neither).
        assertEquals(listOf("bravo", "delta"), shown("Offline"))
        assertEquals(listOf("charlie", "echo"), shown("Other"))
        assertEquals(listOf("alpha", "bravo", "charlie", "delta", "echo"), shown("All"))
    }

    @Test
    fun `search still finds by name through the shared filter`() {
        assertEquals(
            listOf("bravo"),
            filterHosts(hosts, "BRAV", emptySet(), "All", emptySet()).map { it.name },
        )
        assertEquals(
            emptyList<String>(),
            filterHosts(hosts, "bravo", setOf("Lab"), "All", emptySet()).map { it.name },
        )
    }

    @Test
    fun `search finds by group and by tag, not only by name and address`() {
        // Owner, 2026-12-12: the Servers search should filter by tags and groups too.
        val grouped = listOf(
            host(1, "alpha").copy(groupName = "Lab", tags = "db, prod"),
            host(2, "bravo").copy(groupName = "Work", tags = "web"),
            host(3, "charlie").copy(groupName = "Lab", tags = "cache"),
        )
        fun shown(query: String) = filterHosts(grouped, query, emptySet(), "All", emptySet()).map { it.name }
        assertEquals(listOf("alpha", "charlie"), shown("lab"))
        assertEquals(listOf("alpha"), shown("prod"))
        assertEquals(listOf("alpha"), shown("#db"))
        // A group or tag word only counts on its own host: bravo is neither Lab nor db.
        assertEquals(listOf("bravo"), shown("work"))
        assertEquals(emptyList<String>(), shown("missing"))
    }

    @Test
    fun `several groups and tags can narrow together`() {
        // Owner, 2026-12-12: hundreds of hosts need multi-pick groups and tags, not one at a time.
        val fleet = listOf(
            host(1, "alpha").copy(groupName = "Lab", tags = "db, prod"),
            host(2, "bravo").copy(groupName = "Work", tags = "db"),
            host(3, "charlie").copy(groupName = "Lab", tags = "web"),
            host(4, "delta").copy(groupName = "Play", tags = "db, prod"),
        )
        fun names(groups: Set<String>, tags: Set<String> = emptySet(), tagsAll: Boolean = false) =
            filterHosts(fleet, "", groups, "All", emptySet(), tags = tags, tagsAll = tagsAll).map { it.name }
        assertEquals(listOf("alpha", "bravo", "charlie"), names(setOf("Lab", "Work")))
        assertEquals(listOf("alpha", "bravo", "charlie", "delta"), names(emptySet(), tags = setOf("db", "web")))
        assertEquals(listOf("alpha", "delta"), names(emptySet(), tags = setOf("db", "prod"), tagsAll = true))
        assertEquals(listOf("alpha"), names(setOf("Lab"), tags = setOf("prod")))
        assertEquals(emptyList<String>(), names(setOf("Lab"), tags = setOf("db", "web"), tagsAll = true))
    }

    @Test
    fun `status puts online hosts first and keeps names in order within each`() {
        assertEquals(listOf("bravo", "delta", "charlie", "alpha"), order(HostSort.Status))
    }

    @Test
    fun `health puts the lowest score first and unscored hosts last`() {
        assertEquals(listOf("charlie", "bravo", "delta", "alpha"), order(HostSort.Health))
    }

    @Test
    fun `latency is fastest first with hosts that are not online last`() {
        assertEquals(listOf("delta", "bravo", "alpha", "charlie"), order(HostSort.Latency))
    }

    @Test
    fun `cpu use is highest first from the card's reading, and hosts without one last in name order`() {
        // alpha is offline and charlie still being checked: neither has a reading, as on their cards.
        val live = mapOf(2 to reading(cpu = 12f, memUsed = 90), 4 to reading(cpu = 73.5f, memUsed = 20))
        assertEquals(listOf("delta", "bravo", "alpha", "charlie"), order(HostSort.Cpu, live))
    }

    @Test
    fun `memory use is highest first, and a reading without a memory total counts as none`() {
        val live = mapOf(
            1 to reading(cpu = 5f, memUsed = 0, memTotal = 0),
            2 to reading(cpu = 12f, memUsed = 90),
            4 to reading(cpu = 73.5f, memUsed = 20),
        )
        assertEquals(listOf("bravo", "delta", "alpha", "charlie"), order(HostSort.Memory, live))
    }

    @Test
    fun `equal readings keep the name order`() {
        val live = hosts.associate { it.id to reading(cpu = 40f, memUsed = 50) }
        assertEquals(listOf("alpha", "bravo", "charlie", "delta"), order(HostSort.Cpu, live))
        assertEquals(listOf("alpha", "bravo", "charlie", "delta"), order(HostSort.Memory, live))
    }

    // Owner, 2026-12-01: "sort order is hardcoded, it should be user selectable i.e. online or
    // offline first, cpu high or low first, name ascending or descending". Each order runs the
    // other way too; hosts nothing is known about stay last either way.

    @Test
    fun `name runs Z to A the other way`() {
        assertEquals(listOf("delta", "charlie", "bravo", "alpha"), order(HostSort.Name, direction = SortDirection.Reversed))
    }

    @Test
    fun `status the other way puts offline hosts first and keeps names in order within each`() {
        assertEquals(listOf("alpha", "charlie", "bravo", "delta"), order(HostSort.Status, direction = SortDirection.Reversed))
    }

    @Test
    fun `health the other way is the highest score first, unscored hosts still last`() {
        assertEquals(listOf("delta", "bravo", "charlie", "alpha"), order(HostSort.Health, direction = SortDirection.Reversed))
    }

    @Test
    fun `latency the other way is slowest first, hosts that are not online still last`() {
        assertEquals(listOf("bravo", "delta", "alpha", "charlie"), order(HostSort.Latency, direction = SortDirection.Reversed))
    }

    @Test
    fun `cpu and memory the other way are lowest first, hosts without a reading still last`() {
        val live = mapOf(
            1 to reading(cpu = 5f, memUsed = 0, memTotal = 0),
            2 to reading(cpu = 12f, memUsed = 90),
            4 to reading(cpu = 73.5f, memUsed = 20),
        )
        assertEquals(listOf("alpha", "bravo", "delta", "charlie"), order(HostSort.Cpu, live, SortDirection.Reversed))
        assertEquals(listOf("delta", "bravo", "alpha", "charlie"), order(HostSort.Memory, live, SortDirection.Reversed))
    }

    @Test
    fun `the direction is kept as a setting a backup carries, and defaults to each order's own`() {
        assertEquals(SortDirection.Natural, SortDirection.fromSetting(null))
        assertEquals(SortDirection.Natural, SortDirection.fromSetting("bogus"))
        assertEquals(SortDirection.Reversed, SortDirection.fromSetting(SortDirection.Reversed.settingValue))
        assertFalse("a settings backup carries the direction", "host_sort_direction" in DEVICE_LOCAL_SETTINGS)
        // Natural is today's order for every key, so a phone without the setting sorts as before.
        for (sort in HostSort.entries) assertEquals(order(sort), order(sort, direction = SortDirection.Natural))
    }

    @Test
    fun `an unknown saved sort falls back to name`() {
        assertEquals(HostSort.Name, HostSort.fromSetting("bogus"))
        assertEquals(HostSort.Health, HostSort.fromSetting("health"))
        // The two new orders are kept as the "host_sort" setting, which a backup of settings carries.
        assertEquals(HostSort.Cpu, HostSort.fromSetting("cpu"))
        assertEquals(HostSort.Memory, HostSort.fromSetting("memory"))
        assertFalse("a settings backup carries the sort", "host_sort" in DEVICE_LOCAL_SETTINGS)
    }

    // Bulk edit (owner, 2026-12-12): the selection gets the editor's settings except the
    // per-host identity; unset fields change nothing.
    @Test
    fun `bulk edit with nothing set changes nothing, identity included`() {
        val srv = host(1, "alpha").copy(groupName = "Lab", tags = "db", tunnelId = 5, tunnelHost = "10.0.0.5")
        assertEquals(srv, BulkHostEdit().applyTo(srv))
    }

    @Test
    fun `bulk edit applies the settings it sets and adds tags without removing any`() {
        val srv = host(1, "alpha").copy(groupName = "Lab", tags = "db", notes = "old", keepAlive = 30)
        val edited = BulkHostEdit(
            groupName = " Work ",
            serverColor = "Ocean",
            addTags = "prod, DB",
            keepAlive = 60,
            notes = "new note",
            inFleet = false,
            compression = true,
            persistentSession = true,
            agentForwarding = true,
        ).applyTo(srv)
        assertEquals("Work", edited.groupName)
        assertEquals("Ocean", edited.serverColor)
        assertEquals("db, prod", edited.tags)
        assertEquals(60, edited.keepAlive)
        assertEquals("new note", edited.notes)
        assertFalse(edited.inFleet)
        assertEquals(true, edited.sshCompression)
        assertEquals(true, edited.persistentSession)
        assertEquals(true, edited.agentForwarding)
        // The per-host identity is never part of a bulk edit.
        assertEquals(srv.name, edited.name)
        assertEquals(srv.host, edited.host)
        assertEquals(srv.port, edited.port)
        assertEquals(srv.username, edited.username)
        assertEquals(srv.autoRefresh, edited.autoRefresh)
    }

    @Test
    fun `bulk edit switches credentials like the editor and retargets tunnels whole`() {
        val srv = host(1, "alpha").copy(
            authType = "password", authKeyAlias = "old-key", authProfileId = null,
            tunnelId = 5, tunnelHost = "10.0.0.5",
        )
        val profiled = BulkHostEdit(credentialProfileId = 7).applyTo(srv)
        assertEquals("profile", profiled.authType)
        assertEquals(7, profiled.authProfileId)
        assertNull(profiled.authKeyAlias)
        assertEquals(5, profiled.tunnelId)
        assertEquals("10.0.0.5", profiled.tunnelHost)

        val keyed = BulkHostEdit(credentialKeyAlias = "main-key").applyTo(profiled)
        assertEquals("key", keyed.authType)
        assertEquals("main-key", keyed.authKeyAlias)
        assertNull(keyed.authProfileId)

        val direct = BulkHostEdit(tunnelTouched = true, tunnelId = null).applyTo(keyed)
        assertNull(direct.tunnelId)
        assertEquals("", direct.tunnelHost)
    }

    // A bulk edit picks no hostname, and each Access hostname is one server.
    @Test
    fun `bulk edit offers an Access tunnel only to hosts whose address is one of its hostnames`() {
        val edge = TunnelEntity(id = 1, name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "")
        val home = TunnelEntity(id = 2, name = "Home", kind = TunnelKinds.WIREGUARD, config = "")
        val names = mapOf(1 to listOf("ssh.example.com", "nas.example.com"))
        val ssh = host(1, "ssh").copy(host = "SSH.example.com")
        val nas = host(2, "nas").copy(host = "nas.example.com")
        val lan = host(3, "lan").copy(host = "nas.lan")
        fun withheld(vararg hosts: ServerEntity, known: Map<Int, List<String>>? = names) =
            tunnelsNotForAll(listOf(edge, home), known, hosts.toList(), hosts.toList())
        assertEquals(emptyList<TunnelEntity>(), withheld(ssh, nas))
        assertEquals(listOf(edge), withheld(ssh, lan))
        assertEquals(listOf(edge), withheld(lan, known = mapOf(1 to listOf("ssh.example.com"))))
        // The hostname this host picked is cleared by the edit, so it does not count.
        assertEquals(listOf(edge), withheld(lan.copy(tunnelId = 1, tunnelHost = "nas.example.com")))
        // What goes through the tunnel is the jump host's address, not the host's own.
        assertEquals(listOf(edge), withheld(ssh.copy(proxyType = "ssh", proxyHost = "bastion.lan")))
        assertEquals(emptyList<TunnelEntity>(), withheld(lan.copy(proxyType = "ssh", proxyHost = "ssh.example.com")))
        assertEquals("nothing is offered before the hostnames are read", listOf(edge), withheld(ssh, known = null))
    }

    // A linked host keeps the address its jump host had when it was picked; the jump host's address now is dialled.
    @Test
    fun `bulk edit judges a linked host by the current address of its jump host`() {
        val edge = TunnelEntity(id = 1, name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "")
        fun withheld(kept: String, now: String): List<TunnelEntity> {
            val jump = host(1, "bastion").copy(host = now)
            val linked = host(2, "nas").copy(host = "nas.lan", proxyType = "ssh", proxyHost = kept, jumpHostId = 1)
            return tunnelsNotForAll(listOf(edge), mapOf(1 to listOf("ssh.example.com")), listOf(linked), listOf(jump, linked))
        }
        assertEquals("moved to an Access hostname", emptyList<TunnelEntity>(), withheld(kept = "bastion.lan", now = "ssh.example.com"))
        assertEquals("moved away from one", listOf(edge), withheld(kept = "ssh.example.com", now = "bastion.lan"))
    }

    // Editing a jump host can leave the hosts behind it unable to reach it through their Access tunnel.
    @Test
    fun `cut off hosts are the ones that reached their jump host before and cannot after`() {
        val names = mapOf(1 to listOf("ssh.example.com", "nas.example.com"))
        val jump = host(1, "bastion").copy(tunnelId = 1, tunnelHost = "ssh.example.com")
        val inner = host(2, "inner").copy(
            host = "inner.lan", proxyType = "ssh", proxyHost = "bastion.lan", jumpHostId = 1, tunnelId = 1,
        )
        val servers = listOf(jump, inner)
        fun cut(edited: ServerEntity, access: Map<Int, List<String>> = names): List<String> =
            cutOffHosts(listOf(edited), servers, access).map { it.name }

        assertEquals("the jump host leaves the tunnel", listOf("inner"), cut(jump.copy(tunnelId = null, tunnelHost = "")))
        assertEquals("its Access address changes", listOf("inner"), cut(jump.copy(tunnelHost = "gone.example.com")))
        assertEquals("it moves to another Access hostname", emptyList<String>(), cut(jump.copy(tunnelHost = "nas.example.com")))
        assertEquals("only its name changes", emptyList<String>(), cut(jump.copy(name = "renamed")))
        assertEquals("another kind of tunnel cannot be judged", emptyList<String>(), cut(jump.copy(tunnelId = null, tunnelHost = ""), access = emptyMap()))
        assertEquals("it could not connect before either", emptyList<String>(), cut(jump.copy(tunnelId = null, tunnelHost = ""), access = mapOf(1 to listOf("other.example.com"))))
    }

    // A bulk edit can move the hosts behind a jump host along with it.
    @Test
    fun `hosts that leave the tunnel together with their jump host are not cut off`() {
        val names = mapOf(1 to listOf("ssh.example.com"))
        val jump = host(1, "bastion").copy(tunnelId = 1, tunnelHost = "ssh.example.com")
        fun behind(id: Int, name: String) = host(id, name).copy(
            host = "$name.lan", proxyType = "ssh", proxyHost = "bastion.lan", jumpHostId = 1, tunnelId = 1,
        )
        val servers = listOf(jump, behind(2, "moved"), behind(3, "left"))
        fun direct(host: ServerEntity) = host.copy(tunnelId = null, tunnelHost = "")
        assertEquals(listOf("left"), cutOffHosts(listOf(direct(servers[0]), direct(servers[1])), servers, names).map { it.name })
        assertEquals(emptyList<String>(), cutOffHosts(servers.map(::direct), servers, names).map { it.name })
    }

    // Already on that tunnel, the jump host is dialled at the hostname it names there.
    @Test
    fun `bulk edit counts the hostname a jump host names on the same tunnel`() {
        val edge = TunnelEntity(id = 1, name = "Edge", kind = TunnelKinds.CLOUDFLARE_ACCESS, config = "")
        val linked = host(2, "nas").copy(host = "nas.lan", proxyType = "ssh", proxyHost = "bastion.lan", jumpHostId = 1)
        fun withheld(jumpTunnel: Int?, alsoTheJumpHost: Boolean = false): List<TunnelEntity> {
            val jump = host(1, "bastion").copy(host = "bastion.lan", tunnelId = jumpTunnel, tunnelHost = "ssh.example.com")
            val picked = if (alsoTheJumpHost) listOf(jump, linked) else listOf(linked)
            return tunnelsNotForAll(listOf(edge), mapOf(1 to listOf("ssh.example.com")), picked, listOf(jump, linked))
        }
        assertEquals("on the same tunnel", emptyList<TunnelEntity>(), withheld(jumpTunnel = 1))
        assertEquals("on another tunnel", listOf(edge), withheld(jumpTunnel = 2))
        assertEquals("on none", listOf(edge), withheld(jumpTunnel = null))
        assertEquals("the edit clears the hostname the jump host names", listOf(edge), withheld(jumpTunnel = 1, alsoTheJumpHost = true))
    }

    @Test
    fun `bulk credential switch clears the host password, leaving credentials alone keeps it`() {
        val srv = host(1, "alpha").copy(authType = "password", authPassword = "fixturepass123")

        // Switching to a profile: the profile supplies its own credential, so the host's
        // stored password must not survive to be offered beside it.
        assertNull(BulkHostEdit(credentialProfileId = 7).applyTo(srv).authPassword)
        // Switching to a key: no password is offered beside the key either.
        assertNull(BulkHostEdit(credentialKeyAlias = "main-key").applyTo(srv).authPassword)
        // No credential switch (the host stays on password sign-in): its password is kept.
        assertEquals("fixturepass123", BulkHostEdit().applyTo(srv).authPassword)
        assertEquals("fixturepass123", BulkHostEdit(groupName = "Lab").applyTo(srv).authPassword)
    }

    @Test
    fun `the ssh command names the port only when it is not 22`() {
        assertEquals("ssh admin@nas.lan", sshCommandFor(host(1, "nas"), "admin"))
        assertEquals("ssh -p 2222 root@nas.lan", sshCommandFor(host(1, "nas").copy(port = 2222), "root"))
    }

    @Test
    fun `the ssh command goes through the jump host or proxy`() {
        val jump = host(1, "db").copy(proxyType = "ssh", proxyHost = "bastion", proxyPort = 2200, proxyUser = "ops")
        assertEquals("ssh -J ops@bastion:2200 admin@db.lan", sshCommandFor(jump, "admin"))
        val socks = host(1, "db").copy(proxyType = "socks5", proxyHost = "fe80::1", proxyPort = 1080)
        assertEquals("ssh -o 'ProxyCommand=nc -X 5 -x [fe80::1]:1080 %h %p' admin@db.lan", sshCommandFor(socks, "admin"))
    }

    @Test
    fun `a wake target matches the host by address only`() {
        val targets = listOf(
            WolTargetEntity(id = 1, name = "nas", macAddress = "00:11:22:33:44:55", ipAddress = ""),
            WolTargetEntity(id = 2, name = "desk", macAddress = "00:11:22:33:44:66", ipAddress = " 192.168.1.20 "),
        )
        assertEquals(2, wolTargetFor(host(1, "desk", host = "192.168.1.20"), targets)?.id)
        // A target without an address never matches, even by name.
        assertNull(wolTargetFor(host(1, "nas", host = "nas.lan"), targets))
    }

    @Test
    fun `a host's wake menu wakes its linked target or offers set-up at any status`() {
        val target = WolTargetEntity(id = 2, name = "desk", macAddress = "00:11:22:33:44:66", ipAddress = "192.168.1.20")
        for (status in listOf("online", "offline", "connecting", "paused")) {
            assertEquals(
                HostWolMenuAction.Wake(target),
                hostWolMenuAction(host(1, "desk", status = status, host = "192.168.1.20"), listOf(target)),
            )
            assertEquals(
                HostWolMenuAction.SetUp,
                hostWolMenuAction(host(1, "nas", status = status, host = "nas.lan"), listOf(target)),
            )
        }
    }
}
