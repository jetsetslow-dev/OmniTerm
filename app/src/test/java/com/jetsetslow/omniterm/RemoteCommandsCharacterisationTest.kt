package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.data.SimDockerNetwork
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteCommandsCharacterisationTest {
    private val hostileId = "-leading \"id\"'; \$(printf x) `printf y`; ~/tmp\nβ"
    private val quotedHostileId = "'-leading \"id\"'\\''; \$(printf x) `printf y`; ~/tmp\nβ'"

    @Test
    fun broadcastTmuxSessionFiltersUnsafeRunIds() {
        assertEquals("omniterm-bc-run_42-A", RemoteCommands.broadcastTmuxSession("run_42-A"))
        assertEquals(
            "omniterm-bc--runidpwdwhoamitmpβ",
            RemoteCommands.broadcastTmuxSession("-run \"id\"'; \$(pwd) `whoami`; ~/tmp\nβ"),
        )
        assertEquals("omniterm-bc-omniterm", RemoteCommands.broadcastTmuxSession(" ;\n\t"))
    }

    @Test
    fun dockerImageRemoveTargetUsesTagUnlessEitherHalfIsUntagged() {
        val tagged = image(id = "abc123", repository = "registry.example/team/app", tag = "1.2.3")
        assertEquals("registry.example/team/app:1.2.3", RemoteCommands.dockerImageRemoveTarget(tagged))
        assertEquals("abc123", RemoteCommands.dockerImageRemoveTarget(tagged.copy(repository = "<none>")))
        assertEquals("abc123", RemoteCommands.dockerImageRemoveTarget(tagged.copy(tag = "<none>")))

        val hostile = tagged.copy(repository = hostileId, tag = "tag")
        assertEquals("$hostileId:tag", RemoteCommands.dockerImageRemoveTarget(hostile))
        assertEquals(
            "docker rmi ${RemoteCommands.shellQuote("$hostileId:tag")} 2>&1",
            RemoteCommands.dockerImagesRemove(listOf(hostile)),
        )
    }

    @Test
    fun dockerLogsQuotesContainerIds() {
        assertEquals("docker logs --tail 200 'web' 2>&1", RemoteCommands.dockerLogs("web", "docker"))
        assertEquals(
            "podman logs --tail 200 $quotedHostileId 2>&1",
            RemoteCommands.dockerLogs(hostileId, "podman"),
        )
    }

    @Test
    fun dockerFollowLogsQuotesContainerIds() {
        assertEquals("podman logs -f --tail 200 'web' 2>&1", RemoteCommands.dockerFollowLogs("web", "podman"))
        assertEquals(
            "docker logs -f --tail 200 $quotedHostileId 2>&1",
            RemoteCommands.dockerFollowLogs(hostileId, "docker"),
        )
    }

    @Test
    fun dockerStatsQuotesContainerIds() {
        val format = "'{{.CPUPerc}}\\t{{.MemUsage}}\\t{{.MemPerc}}\\t{{.NetIO}}\\t{{.BlockIO}}\\t{{.PIDs}}'"
        val cores = "echo '##OMNI-CORES'; { nproc || getconf _NPROCESSORS_ONLN; } 2>/dev/null"
        assertEquals(
            "docker stats --no-stream --format $format 'web' 2>&1; $cores",
            RemoteCommands.dockerStats("web", "docker"),
        )
        assertEquals(
            "podman stats --no-stream --format $format $quotedHostileId 2>&1; $cores",
            RemoteCommands.dockerStats(hostileId, "podman"),
        )
    }

    @Test
    fun dockerNetworkInspectQuotesNamesAndBranchesPerRuntime() {
        val networks = listOf(
            SimDockerNetwork(id = "abc123456789", name = hostileId, driver = "bridge", runtime = "docker"),
            SimDockerNetwork(id = "def123456789", name = "bridge", driver = "bridge", runtime = "docker"),
            SimDockerNetwork(id = "0123456789ab", name = "podman", driver = "bridge", runtime = "podman"),
        )
        // Docker's inspect prints a bare \\t as it stands, so its tabs are template strings.
        val dockerFormat = "'netinspect\\tdocker\\t{{.Name}}\\t{{len .Containers}}\\t{{range .IPAM.Config}}{{.Subnet}}\\t{{.Gateway}}\\t{{end}}'"
            .replace("\\t", "{{\"\\t\"}}")
        val podmanFormat = "'netinspect\\tpodman\\t{{.Name}}\\t{{len .Containers}}\\t{{range .Subnets}}{{.Subnet}}\\t{{.Gateway}}\\t{{end}}'"
        assertEquals(
            RemoteCommands.OT_HELPER +
                "ot 15 docker network inspect --format $dockerFormat $quotedHostileId 'bridge' 2>/dev/null; " +
                "ot 15 podman network inspect --format $podmanFormat 'podman' 2>/dev/null",
            RemoteCommands.dockerNetworkInspect(networks),
        )
        assertEquals("nothing to inspect is no command", "", RemoteCommands.dockerNetworkInspect(emptyList()))
    }

    @Test
    fun dockerExecShellQuotesContainerIds() {
        val shell = "sh -c 'command -v bash >/dev/null 2>&1 && exec bash || exec sh'"
        assertEquals("docker exec -it 'web' $shell", RemoteCommands.dockerExecShell("web", "docker"))
        assertEquals(
            "podman exec -it $quotedHostileId $shell",
            RemoteCommands.dockerExecShell(hostileId, "podman"),
        )
    }

    @Test
    fun dockerComposeExecShellCommandQuotesContainerIds() {
        assertEquals(
            "podman exec -it 'compose-web-1' sh",
            RemoteCommands.dockerComposeExecShellCommand("compose-web-1", "podman"),
        )
        assertEquals(
            "docker exec -it $quotedHostileId sh",
            RemoteCommands.dockerComposeExecShellCommand(hostileId, "docker"),
        )
    }

    @Test
    fun archiveCreateBuildsEachDocumentedFormat() {
        val entries = listOf("one.txt", "folder/two.txt")
        assertEquals(
            "cd '/srv/backups' && tar -czf 'bundle.tar.gz' 'one.txt' 'folder/two.txt' 2>&1",
            RemoteCommands.archiveCreate("/srv/backups", "bundle.tar.gz", entries, "tar.gz"),
        )
        assertEquals(
            "cd '/srv/backups' && tar -cf 'bundle.tar' 'one.txt' 'folder/two.txt' 2>&1",
            RemoteCommands.archiveCreate("/srv/backups", "bundle.tar", entries, "tar"),
        )
        assertEquals(
            "cd '/srv/backups' && zip -r -q 'bundle.zip' 'one.txt' 'folder/two.txt' 2>&1",
            RemoteCommands.archiveCreate("/srv/backups", "bundle.zip", entries, "zip"),
        )
        assertEquals(
            "cd '/srv/backups' && if command -v 7z >/dev/null 2>&1; then 7z a -y 'bundle.7z' 'one.txt' 'folder/two.txt' >/dev/null; " +
                "elif command -v 7zz >/dev/null 2>&1; then 7zz a -y 'bundle.7z' 'one.txt' 'folder/two.txt' >/dev/null; " +
                "elif command -v 7za >/dev/null 2>&1; then 7za a -y 'bundle.7z' 'one.txt' 'folder/two.txt' >/dev/null; " +
                "else echo '7-Zip is not installed on the host' >&2; false; fi 2>&1",
            RemoteCommands.archiveCreate("/srv/backups", "bundle.7z", entries, "7z"),
        )
    }

    @Test
    fun archiveCreateQuotesHostilePathsAndPreservesLiteralTilde() {
        val asFile = "'./" + quotedHostileId.drop(1)
        assertEquals(
            "cd $quotedHostileId && tar -cf $asFile $asFile './-leading' 2>&1",
            RemoteCommands.archiveCreate(hostileId, hostileId, listOf(hostileId, "-leading"), "tar"),
        )
        assertEquals(
            "cd '~/archives' && tar -czf 'bundle.tar.gz' 'one.txt' 2>&1",
            RemoteCommands.archiveCreate("~/archives", "bundle.tar.gz", listOf("one.txt"), "tar.gz"),
        )
    }

    @Test
    fun composeDeployExpandsHomeAndQuotesHostileProjectAndPath() {
        val homePath = "~/stack dir/it's-\$(printf x)-`printf y`-;-\nβ.yml"
        val command = RemoteCommands.composeDeploy(homePath, hostileId, runtime = "docker")
        val expanded = "\$HOME/${RemoteCommands.shellQuote(homePath.removePrefix("~/"))}"

        assertEquals("-f \"\$tmp\" -p $quotedHostileId", stagedFlags(command))
        assertEquals("-f $expanded -p $quotedHostileId", liveFlags(command))
    }

    @Test
    fun composeDeployResolvesRelativeAbsoluteAndHomeConfigPaths() {
        val command = RemoteCommands.composeDeploy(
            composeFilePath = "/srv/app/compose.override.yml",
            project = "app",
            workingDir = "/srv/app/",
            configFiles = "compose.yml, /srv/common.yml, ~/home.yml, compose.override.yml",
            runtime = "docker",
        )

        assertEquals(
            "-f '/srv/app/compose.yml' -f '/srv/common.yml' -f \$HOME/'home.yml' -f \"\$tmp\" -p 'app'",
            stagedFlags(command),
        )
        assertEquals(
            "-f '/srv/app/compose.yml' -f '/srv/common.yml' -f \$HOME/'home.yml' " +
                "-f '/srv/app/compose.override.yml' -p 'app'",
            liveFlags(command),
        )
    }

    @Test
    fun composeDeployPrependsReplacementWhenConfigChainHasNoMatch() {
        val workingDir = "/srv/stack dir\"'; \$(printf x) `printf y`;β"
        val base = "$workingDir/base file.yml"
        val override = "$workingDir/override.yml"
        val command = RemoteCommands.composeDeploy(
            composeFilePath = "$workingDir/new.yml",
            project = "app",
            workingDir = workingDir,
            configFiles = "base file.yml,override.yml",
            runtime = "docker",
        )

        assertEquals(
            "-f \"\$tmp\" -f ${RemoteCommands.shellQuote(base)} -f ${RemoteCommands.shellQuote(override)} -p 'app'",
            stagedFlags(command),
        )
        assertEquals(
            "-f ${RemoteCommands.shellQuote("$workingDir/new.yml")} -f ${RemoteCommands.shellQuote(base)} " +
                "-f ${RemoteCommands.shellQuote(override)} -p 'app'",
            liveFlags(command),
        )
    }

    private fun stagedFlags(command: String): String =
        command.substringAfter("if ! \$OT_COMPOSE ").substringBefore(" config > /dev/null")

    private fun liveFlags(command: String): String =
        command.substringAfter("else \$OT_COMPOSE ").substringBefore(" up -d")

    private fun image(id: String, repository: String, tag: String) = SimDockerImage(
        id = id,
        repository = repository,
        tag = tag,
        size = "1MB",
        created = "2 days ago",
    )
}
