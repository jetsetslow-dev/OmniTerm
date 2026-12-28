package com.jetsetslow.omniterm

import com.jetsetslow.omniterm.data.RemoteCommands
import com.jetsetslow.omniterm.data.RemoteParsers
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.data.SimDockerVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies the shell that compose actions/deploys generate is syntactically valid (so a quoting
 * bug can't ship as a runtime "command failed" surprise) and is podman-aware.
 */
class ComposeCommandTest {
    @Test fun updatePreservesPullOutputAndNamesEveryStage() {
        val command = RemoteCommands.dockerComposeAction("fixture", "/srv/fixture", "compose.yml", "update")
        assertTrue("pull output must not be discarded", !command.contains("pull --ignore-buildable 2>/dev/null"))
        for (stage in listOf("[1/4] Pulling images", "[2/4] Building images", "[3/4] Recreating services", "[4/4] Checking services")) {
            assertTrue("missing stage $stage", command.contains(stage))
        }
        assertTrue("non-fatal pull failure must be visible", command.contains("Warning:"))
        assertValidShell(command)
    }

    @Test fun replicaActionsQuoteOnlyTheObservedIdsWithoutCompose() {
        for (runtime in listOf("docker", "podman")) {
            for (action in listOf("start", "stop", "restart", "pause", "unpause", "remove")) {
                val verb = if (action == "remove") "rm -f" else action
                val command = RemoteCommands.dockerContainersAction(listOf("first", "second", "first"), action, runtime)
                org.junit.Assert.assertEquals("$runtime $verb 'first' 'second' 2>&1", command)
                assertValidShell(command)
            }
            val quoted = RemoteCommands.dockerContainersAction(listOf("a'; echo injected"), "stop", runtime)
            assertValidShell(quoted)
            assertTrue(quoted.contains(RemoteCommands.shellQuote("a'; echo injected")))
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun emptyReplicaActionsAreRefused() {
        RemoteCommands.dockerContainersAction(emptyList(), "stop", "docker")
    }

    private fun assertValidShell(script: String) {
        // Skip silently if there's no bash on the build machine.
        val bash = TestShell.find("bash") ?: return
        val error = TestShell.syntaxError(script, bash)
        assertTrue("shell syntax error:\n$error\n--- script ---\n$script", error == null)
    }

    @Test
    fun deploy_command_is_valid_shell() {
        // Path with a space to prove quoting holds.
        val cmd = RemoteCommands.composeDeploy("/srv/my stack/docker-compose.yml", "my_stack")
        assertValidShell(cmd)
    }

    /**
     * The new file arrives on stdin, byte for byte, and nothing before the staging step reads it:
     * the fake `docker` swallows its stdin on every call, as a tool that reads it would.
     */
    @Test
    fun deploy_writes_exactly_what_arrives_on_stdin() {
        org.junit.Assume.assumeTrue(TestShell.sh != null)
        val dir = java.nio.file.Files.createTempDirectory("omniterm-deploy").toFile()
        try {
            val bin = File(dir, "bin").apply { mkdirs() }
            File(bin, "docker").apply {
                writeText("#!/bin/sh\ncat >/dev/null\necho \"docker \$*\" >> \"${dir.absolutePath}/calls\"\nexit 0\n")
                setExecutable(true)
            }
            val path = "${dir.absolutePath}/stack dir/compose.yml"
            val yaml = "services:\n  web:\n    image: \"nginx:1.27\" # it's ünïcode \$HOME `x` \\ %s\n"
            // A live file already there, so the deploy backs it up — and must remove that
            // backup again once the deploy succeeds, not leave stale configs behind.
            File(path).apply { parentFile.mkdirs(); writeText("services:\n  old:\n    image: old\n") }
            val output = TestShell.run(
                RemoteCommands.composeDeploy(path, "probe", runtime = "docker"),
                stdin = yaml,
                env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin"),
            ).output
            assertTrue(output, output.contains("OMNITERM_DEPLOY_OK"))
            org.junit.Assert.assertEquals(yaml, File(path).readText())
            assertTrue("the backup is removed once the deploy succeeds", !File("$path.omniterm.bak").exists())
            assertTrue(File(dir, "calls").readText().contains("up -d"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deploy_resolves_runtime_and_validates_before_swap() {
        val path = "/srv/example/docker-compose.yml"
        val cmd = RemoteCommands.composeDeploy(path, "example_stack")
        assertTrue("resolves usable docker|podman", cmd.contains("docker ps") && cmd.contains("podman ps"))
        assertTrue("falls back to standalone compose", cmd.contains("docker-compose") && cmd.contains("podman-compose"))
        assertTrue("prefers podman-compose when Podman is the usable runtime", cmd.indexOf("grep -qi podman") < cmd.indexOf("docker-compose"))
        assertTrue("validates with config before swapping", cmd.contains("config > /dev/null"))
        assertTrue("backs up the live file", cmd.contains(".omniterm.bak"))
        assertTrue("removes the backup after a successful deploy", cmd.contains("rm -f '$path.omniterm.bak'"))
        assertTrue("restores on failure", cmd.contains("restoring previous compose file"))
        assertTrue("emits success sentinel", cmd.contains("OMNITERM_DEPLOY_OK"))
        // Operates on the EXACT absolute file via -f, never a guessed relative name.
        assertTrue("uses mktemp staging", cmd.contains("mktemp"))
        assertTrue("stages the file from stdin", cmd.contains("cat > \"\$tmp\"") && !cmd.contains("base64"))
        assertTrue("resolving the runtime reads no stdin", cmd.startsWith("{ ") && cmd.contains("; } </dev/null"))
        assertTrue("uses -f with the absolute compose path", cmd.contains("-f '$path'"))
        assertTrue("up runs against the same -f path", cmd.contains("-f '$path' -p 'example_stack' up -d"))
        assertTrue("removes failed new stack file", cmd.contains("removing new compose file"))
        // The new file is staged to a temp and only moved in AFTER validation.
        val stageIdx = cmd.indexOf("mktemp")
        val validateIdx = cmd.indexOf("config > /dev/null")
        val moveIdx = cmd.indexOf("mv \"\$tmp\" '$path'")
        assertTrue(stageIdx in 0 until validateIdx)
        assertTrue(validateIdx in 0 until moveIdx)
    }

    @Test
    fun deploy_passes_every_profile_to_validation_and_up() {
        // A profiled service starts only when its profile is named; without the flags the deploy
        // used to report success while Compose silently skipped it.
        val cmd = RemoteCommands.composeDeploy(
            "/srv/app/docker-compose.yml", "app", profiles = listOf("debug", "tools", "debug", " "),
        )
        assertTrue(cmd, cmd.contains("-f \"\$tmp\" -p 'app' --profile 'debug' --profile 'tools' config > /dev/null"))
        assertTrue(cmd, cmd.contains("-f '/srv/app/docker-compose.yml' -p 'app' --profile 'debug' --profile 'tools' up -d"))
        // Duplicates and blanks collapse to one flag per profile: staged config, then both
        // branches of the podman-aware `up` carry the same single `--profile 'debug'`.
        assertEquals("duplicates and blanks collapse", 3, cmd.split("--profile 'debug'").size - 1)
        assertValidShell(cmd)

        val multifile = RemoteCommands.composeDeploy(
            composeFilePath = "/srv/app/compose.override.yml",
            project = "app",
            workingDir = "/srv/app",
            configFiles = "compose.yml,compose.override.yml",
            profiles = listOf("debug"),
        )
        assertTrue(multifile, multifile.contains("-f '/srv/app/compose.yml' -f \"\$tmp\" -p 'app' --profile 'debug' config > /dev/null"))
        assertTrue(multifile, multifile.contains("-f '/srv/app/compose.override.yml' -p 'app' --profile 'debug' up -d"))
        assertValidShell(multifile)
    }

    @Test
    fun deploy_without_profiles_is_unchanged() {
        val cmd = RemoteCommands.composeDeploy("/srv/app/docker-compose.yml", "app")
        assertTrue(cmd, !cmd.contains("--profile"))
        val action = RemoteCommands.dockerComposeAction("app", "/srv/app", "compose.yml", "up")
        assertTrue(action, !action.contains("--profile"))
    }

    @Test
    fun stack_actions_pass_profiles_to_every_lifecycle_verb() {
        for (action in listOf("up", "pull", "build", "down", "logs", "ps", "update")) {
            val cmd = RemoteCommands.dockerComposeAction(
                "proj", "/srv/proj", "compose.yml", action, profiles = listOf("debug", "tools"),
            )
            assertTrue("$action carries the profiles", cmd.contains("--profile 'debug' --profile 'tools'"))
            assertValidShell(cmd)
        }
        // Update reaches pull, build, up and ps through the same flags.
        val update = RemoteCommands.dockerComposeAction(
            "proj", "/srv/proj", "compose.yml", "update", profiles = listOf("debug"),
        )
        for (verb in listOf("pull", "build --pull", "up -d", "ps")) {
            assertTrue("update $verb carries the profile", update.contains("--profile 'debug' $verb"))
        }
        // A profile named like a shell metacharacter stays one quoted argument.
        val hostile = RemoteCommands.dockerComposeAction(
            "proj", "/srv/proj", "compose.yml", "build", profiles = listOf("x'; rm -rf / #"),
        )
        assertTrue(hostile, hostile.contains(RemoteCommands.shellQuote("x'; rm -rf / #")))
        assertValidShell(hostile)
    }

    @Test
    fun deploy_preserves_multifile_compose_chain() {
        val cmd = RemoteCommands.composeDeploy(
            composeFilePath = "/srv/app/compose.override.yml",
            project = "app",
            workingDir = "/srv/app",
            configFiles = "compose.yml,compose.override.yml",
        )
        assertTrue("base file kept in validation", cmd.contains("-f '/srv/app/compose.yml' -f \"\$tmp\" -p 'app' config > /dev/null"))
        assertTrue("base file kept in deploy", cmd.contains("-f '/srv/app/compose.yml' -f '/srv/app/compose.override.yml' -p 'app' up -d"))
        assertValidShell(cmd)
    }

    /**
     * A docker host: `docker compose` is available and every call is recorded. Containers are
     * not modelled: the test only needs what the app asked docker to do.
     */
    private class DockerComposeHost : AutoCloseable {
        val dir: File = java.nio.file.Files.createTempDirectory("omniterm-docker-compose").toFile()
        private val bin = File(dir, "bin").apply { mkdirs() }
        private val callsFile = File(dir, "calls")

        init {
            File(bin, "docker").apply {
                writeText(
                    "#!/bin/sh\n" +
                        "echo \"docker ${'$'}*\" >> ${RemoteCommands.shellQuote(callsFile.absolutePath)}\n" +
                        "exit 0\n",
                )
                setExecutable(true)
            }
        }

        fun calls(): String = callsFile.takeIf { it.exists() }?.readText().orEmpty()

        /** Runs [action] for project `p`, service `w` (or none), as the host's sh would. */
        fun run(action: String, service: String? = null, replicas: Int? = null): Pair<String, Int> {
            val command = RemoteCommands.dockerComposeAction("p", dir.absolutePath, "compose.yml", action, service, replicas, runtime = "docker")
            return TestShell.run(command, env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin")).let { it.output to it.exit }
        }

        override fun close() { dir.deleteRecursively() }
    }

    /**
     * Scaling one service of a Docker stack names it: `up -d --scale web=3` alone starts or
     * recreates every service of the project, so a stopped sibling came back up. The docker
     * side is the one executed, on a fake docker host.
     */
    @Test
    fun docker_compose_scale_names_the_service_it_scales() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        DockerComposeHost().use { host ->
            val (output, code) = host.run("scale", "web", 3)
            assertEquals(output, 0, code)
            assertTrue(host.calls(), host.calls().contains("up -d --scale web=3 web"))
        }
    }

    /**
     * Follow logs names the service it was asked for; the stack-wide follow names none, and
     * must not pass an empty quoted service.
     */
    @Test
    fun follow_logs_names_only_the_service_it_was_asked_for() {
        val service = RemoteCommands.dockerComposeAction("p", "/srv/p", "compose.yml", "followLogs", service = "worker")
        assertTrue(service, service.contains("logs -f --tail 100 ${RemoteCommands.shellQuote("worker")}"))
        val stack = RemoteCommands.dockerComposeAction("p", "/srv/p", "compose.yml", "followLogs")
        assertTrue(stack, stack.contains("logs -f --tail 100"))
        assertTrue(stack, !stack.contains("''"))
    }

    /**
     * A podman-compose host: `up` creates every container of the stack each time, reports those
     * that already exist as "already in use", starts them anyway and exits 125, as 1.4 does. With
     * [scales] false it ignores `--scale`, as every release before 1.4 does. Containers live in a
     * file as `name service number project`; a fake `podman` reads and removes them.
     */
    private class PodmanComposeHost(private val scales: Boolean = true) : AutoCloseable {
        val dir: File = java.nio.file.Files.createTempDirectory("omniterm-podman-compose").toFile()
        private val bin = File(dir, "bin").apply { mkdirs() }
        val state = File(dir, "containers").apply { writeText("") }

        init {
            val d = dir.absolutePath
            script(
                "podman-compose",
                """
                echo "podman-compose ${'$'}*" >> "$d/calls"
                case " ${'$'}* " in
                *" down --help "*) echo "  --remove-orphans  Remove containers for services not defined"; exit 0 ;;
                *" config --services "*) echo w; exit 0 ;;
                *" up "*)
                  n=1; ${if (scales) "for a; do case ${'$'}a in w=*) n=${'$'}{a#w=} ;; esac; done" else ":"}
                  rc=0; i=1
                  while [ "${'$'}i" -le "${'$'}n" ]; do
                    if grep -q "^p_w_${'$'}i " "$d/containers"; then
                      echo "Error: creating container storage: the container name \"p_w_${'$'}i\" is already in use by abc${'$'}i. You have to remove that container to be able to reuse that name: that name is already in use" >&2
                      rc=125
                    else echo "p_w_${'$'}i w ${'$'}i p" >> "$d/containers"; fi
                    echo "p_w_${'$'}i"; i=${'$'}((i + 1))
                  done
                  exit ${'$'}rc ;;
                esac
                """,
            )
            script(
                "podman",
                """
                echo "podman ${'$'}*" >> "$d/calls"
                case "${'$'}1" in
                inspect) for n; do :; done; awk -v n="${'$'}n" '${'$'}1 == n { print ${'$'}4 }' "$d/containers" ;;
                rm) shift; [ "${'$'}1" = -f ] && shift
                  for n; do grep -v "^${'$'}n " "$d/containers" > "$d/next"; mv "$d/next" "$d/containers"; echo "${'$'}n"; done ;;
                ps) shift; proj=; svc=; quiet=0; fmt=
                  while [ ${'$'}# -gt 0 ]; do
                    case ${'$'}1 in
                    -aq) quiet=1 ;;
                    --filter) shift; case ${'$'}1 in
                      label=io.podman.compose.project=*) proj=${'$'}{1#label=io.podman.compose.project=} ;;
                      label=com.docker.compose.service=*) svc=${'$'}{1#label=com.docker.compose.service=} ;; esac ;;
                    --format) shift; fmt=${'$'}1 ;;
                    esac; shift
                  done
                  awk -v p="${'$'}proj" -v s="${'$'}svc" -v q="${'$'}quiet" -v f="${'$'}fmt" '${'$'}4 == p && (s == "" || ${'$'}2 == s) {
                    if (q == 1) print ${'$'}1; else if (f ~ /container-number/) print ${'$'}1, ${'$'}3; else print ${'$'}1, ${'$'}2 }' "$d/containers" ;;
                esac
                """,
            )
        }

        private fun script(name: String, body: String) =
            File(bin, name).apply { writeText("#!/bin/sh\n" + body.trimIndent() + "\n"); setExecutable(true) }

        fun names(): List<String> = state.readLines().filter { it.isNotBlank() }.map { it.substringBefore(' ') }.sorted()

        fun calls(): String = File(dir, "calls").takeIf { it.exists() }?.readText().orEmpty()

        /** Runs [action] for project `p`, service `w`, as the host's sh would; output and exit code. */
        fun run(action: String, replicas: Int? = null): Pair<String, Int> {
            val command = RemoteCommands.dockerComposeAction("p", dir.absolutePath, "compose.yml", action, "w", replicas, runtime = "podman")
            return TestShell.run(command, env = path).let { it.output to it.exit }
        }

        /** Deploys [yaml] as project `p` through the builder's deploy script; output and exit code. */
        fun deploy(yaml: String, removeOrphans: Boolean): Pair<String, Int> {
            val command = RemoteCommands.composeDeploy("${dir.absolutePath}/compose.yml", "p", runtime = "podman", removeOrphans = removeOrphans)
            return TestShell.run(command, stdin = yaml, env = path).let { it.output to it.exit }
        }

        private val path get() = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin")

        override fun close() { dir.deleteRecursively() }
    }

    /**
     * A deploy that drops a service removes its container. Compose otherwise leaves it running as
     * an orphan, and podman-compose ignores --remove-orphans, so the app removes those itself.
     */
    @Test
    fun deploy_that_drops_a_service_removes_its_container() {
        val docker = RemoteCommands.composeDeploy("/srv/app/compose.yml", "app", removeOrphans = true)
        assertTrue(docker, docker.contains("-p 'app' up -d --remove-orphans"))
        assertValidShell(docker)
        assertTrue(!RemoteCommands.composeDeploy("/srv/app/compose.yml", "app").contains("--remove-orphans"))

        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        PodmanComposeHost().use { host ->
            host.state.writeText("p_old_1 old 1 p\nq_old_1 old 1 q\n")
            val (output, code) = host.deploy("services:\n  w:\n    image: alpine\n", removeOrphans = true)
            assertEquals(output, 0, code)
            assertTrue(output, output.contains("Removed p_old_1") && output.contains("OMNITERM_DEPLOY_OK"))
            assertEquals(listOf("p_w_1", "q_old_1"), host.names())
        }
    }

    @Test
    fun podman_compose_up_on_a_running_stack_succeeds() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        PodmanComposeHost().use { host ->
            assertEquals(0, host.run("up").second)
            val (output, code) = host.run("up")
            assertEquals(output, 0, code)
            assertTrue(output, output.contains("p_w_1") && !output.contains("already in use"))

            host.state.writeText("p_w_1 w 1 someone-else\n")
            val (foreign, foreignCode) = host.run("up")
            assertEquals("a container another project owns is a real conflict", 125, foreignCode)
            assertTrue(foreign, foreign.contains("already in use"))
        }
    }

    @Test
    fun podman_compose_scales_both_ways_and_removes_only_its_own_containers() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        PodmanComposeHost().use { host ->
            host.state.writeText("p_old_1 old 1 p\nq_w_2 w 2 q\n")
            assertEquals(0, host.run("up").second)
            val (up, upCode) = host.run("scale", 3)
            assertEquals(up, 0, upCode)
            assertEquals(listOf("p_old_1", "p_w_1", "p_w_2", "p_w_3", "q_w_2"), host.names())

            val (down, downCode) = host.run("scale", 1)
            assertEquals(down, 0, downCode)
            assertTrue(down, down.contains("Removed p_w_3") && down.contains("Removed p_w_2"))
            assertEquals(listOf("p_old_1", "p_w_1", "q_w_2"), host.names())

            assertEquals(0, host.run("removeOrphans").second)
            assertEquals(listOf("p_w_1", "q_w_2"), host.names())

            assertEquals(0, host.run("serviceRemove").second)
            assertEquals(listOf("q_w_2"), host.names())

            host.run("down")
            assertTrue(host.calls(), host.calls().contains("down --remove-orphans"))
        }
    }

    @Test
    fun podman_compose_that_cannot_scale_says_so() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        PodmanComposeHost(scales = false).use { host ->
            val (output, code) = host.run("scale", 2)
            assertTrue(output, code != 0)
            assertTrue(output, output.contains("podman-compose made 1 of 2 containers for w. Scaling a service needs podman-compose 1.4 or later."))
        }
    }

    @Test
    fun podman_compose_update_recreates_with_the_pulled_images() {
        val cmd = RemoteCommands.dockerComposeAction("proj", "/srv/proj", "compose.yml", "update", runtime = "podman")
        assertTrue(cmd, cmd.contains("up -d --force-recreate --remove-orphans"))
        assertValidShell(cmd)
    }

    @Test
    fun stack_actions_are_podman_aware_and_valid() {
        for (action in listOf("up", "down", "restart", "pull", "logs", "config", "ps", "update", "build")) {
            val cmd = RemoteCommands.dockerComposeAction("proj", "/srv/proj", "docker-compose.yml", action)
            assertTrue("$action resolves compose runtime", cmd.contains("docker ps") && cmd.contains("podman ps"))
            assertValidShell(cmd)
        }
    }

    @Test
    fun update_builds_dockerfile_images_and_tolerates_pull_failures() {
        val cmd = RemoteCommands.dockerComposeAction("proj", "/srv/proj", "docker-compose.yml", "update")
        // Build step is present so Dockerfile-based (build:) services are (re)built rather than
        // pulled from a registry, which is what caused the login error.
        assertTrue("update builds images", cmd.contains("build --pull"))
        // A pull failure (e.g. private-registry login) must not abort the build + recreate.
        assertTrue("pull is non-fatal", cmd.contains("--ignore-buildable") || cmd.contains("|| true"))
        assertTrue("update recreates containers", cmd.contains("up -d"))
        assertValidShell(cmd)
    }

    @Test
    fun build_action_only_builds_without_recreating() {
        val cmd = RemoteCommands.dockerComposeAction("proj", "/srv/proj", "docker-compose.yml", "build")
        assertTrue("build action builds with --pull", cmd.contains("build --pull"))
        assertTrue("build action does not recreate", !cmd.contains("up -d"))
        assertValidShell(cmd)
    }

    @Test
    fun docker_volumes_command_is_valid_shell() {
        assertValidShell(RemoteCommands.DOCKER_VOLUMES)
    }

    @Test
    fun docker_ps_uses_runtime_correct_compose_label_placeholders() {
        // Docker exposes labels via the `.Label "key"` method; Podman's psReporter has no such
        // method and exposes `.Labels` as an indexable map. Each branch must use its own syntax,
        // or `podman ps` fails with `can't evaluate field Label in type containers.psReporter`.
        assertTrue(
            "docker branch uses the .Label method",
            RemoteCommands.DOCKER_PS.contains("""{{.Label "com.docker.compose.project"}}"""),
        )
        assertTrue(
            "podman branch indexes the .Labels map",
            RemoteCommands.DOCKER_PS.contains("""{{index .Labels "com.docker.compose.project"}}"""),
        )
        assertTrue("branches on the podman runtime", RemoteCommands.DOCKER_PS.contains("grep -qi podman"))
        assertValidShell(RemoteCommands.DOCKER_PS)
    }

    @Test
    fun docker_restarts_uses_runtime_correct_id_placeholder() {
        // Docker's inspect template field is `.Id`; Podman's is `.ID` (its `.Id` errors with
        // `can't evaluate field Id`). Both expose `.RestartCount`.
        assertTrue("docker branch uses .Id", RemoteCommands.DOCKER_RESTARTS.contains("{{.Id}}{{\"\\t\"}}{{.RestartCount}}"))
        assertTrue("podman branch uses .ID", RemoteCommands.DOCKER_RESTARTS.contains("podman\\t{{.ID}}\\t{{.RestartCount}}"))
        assertValidShell(RemoteCommands.DOCKER_RESTARTS)
    }

    /**
     * Docker's `inspect --format` prints a written `\t` as it stands: only a template string makes a
     * tab there. The rows then had one field, so every restart count was 0 and no network showed its
     * subnet or containers. The fake docker answers as Docker 29 does.
     */
    @Test
    fun docker_inspect_rows_reach_the_parsers_with_real_tabs() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        val dir = java.nio.file.Files.createTempDirectory("inspect").toFile()
        try {
            File(dir, "docker").apply {
                writeText(
                    """
                    #!/bin/sh
                    case "${'$'}1" in ps) echo abc123456789; exit 0 ;; esac
                    while [ "${'$'}1" != --format ]; do shift; done
                    printf '%s\n' "${'$'}2" | sed -e "s/{{\"\\\\t\"}}/$(printf '\t')/g" -e 's/{{.Id}}/abc123456789/' \
                      -e 's/{{.RestartCount}}/7/' -e 's/{{.Name}}/bridge/' -e 's/{{len .Containers}}/2/' \
                      -e 's/{{range .IPAM.Config}}//; s/{{end}}//' -e 's/{{.Subnet}}/192.0.2.0\/24/' -e 's/{{.Gateway}}/192.0.2.1/'
                    """.trimIndent() + "\n",
                )
                setExecutable(true)
            }
            fun run(command: String) = TestShell.run(command, env = mapOf("PATH" to "${dir.absolutePath}:/usr/bin:/bin")).output
            assertEquals(mapOf("docker:abc123456789" to 7), RemoteParsers.parseDockerRestartCounts(run(RemoteCommands.DOCKER_RESTARTS)))

            val listed = "docker\t2f259bab93aa\tbridge\tbridge\n"
            val details = run(RemoteCommands.dockerNetworkInspect(RemoteParsers.parseDockerNetworks(listed)))
            val bridge = RemoteParsers.parseDockerNetworks(listed + details).single()
            assertEquals(listOf("192.0.2.0/24", "192.0.2.1", 2), listOf(bridge.subnet, bridge.gateway, bridge.containerCount))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun compose_actions_can_pin_docker_or_podman_runtime() {
        val docker = RemoteCommands.dockerComposeAction("proj", "/srv/proj", "compose.yml", "ps", runtime = "docker")
        val podman = RemoteCommands.dockerComposeAction("proj", "/srv/proj", "compose.yml", "ps", runtime = "podman")
        assertTrue(docker.contains("OT_CR=docker"))
        assertTrue(docker.contains("docker compose"))
        assertTrue(podman.contains("OT_CR=podman"))
        assertTrue(podman.contains("podman-compose"))
        assertValidShell(docker)
        assertValidShell(podman)
    }

    @Test
    fun pinned_podman_compose_never_falls_back_to_docker_compose() {
        val cmd = RemoteCommands.dockerComposeAction("proj", "/srv/proj", "compose.yml", "up", runtime = "podman")
        assertTrue("pinned Podman uses Podman's compose wrapper when available", cmd.contains("podman compose"))
        assertTrue("pinned Podman may use the Podman provider", cmd.contains("podman-compose"))
        assertTrue(
            "native podman-compose must win over podman compose's potentially Docker-backed dispatcher",
            cmd.indexOf("command -v podman-compose") < cmd.indexOf("podman compose version"),
        )
        assertTrue("pinned Podman must not silently deploy with Docker Compose", !cmd.contains("docker-compose"))
        assertValidShell(cmd)
    }

    @Test
    fun container_resource_actions_can_pin_runtime() {
        assertTrue(RemoteCommands.dockerAction("abc", "stop", runtime = "podman").startsWith("podman stop"))
        val image = SimDockerImage(id = "abc", repository = "nginx", tag = "latest", size = "", created = "", runtime = "podman")
        assertEquals("podman rmi 'nginx:latest' 2>&1", RemoteCommands.dockerImagesRemove(listOf(image)))
        assertEquals("podman rmi -f 'nginx:latest' 2>&1", RemoteCommands.dockerImagesRemove(listOf(image), force = true))
        assertValidShell(RemoteCommands.dockerImageUsers(listOf(image, image.copy(repository = "<none>", tag = "<none>", runtime = "docker"))))
        assertTrue(RemoteCommands.dockerNetworkAction("net", "remove", runtime = "podman").startsWith("podman network rm"))
    }

    /** Never forced, and the runtime's own words are shown unless the volume was already gone. */
    @Test
    fun removing_a_volume_is_not_forced_and_reads_clearly_when_it_is_gone() {
        fun answer(runtime: String, said: String, code: Int): Pair<String, Int> {
            val fake = "$runtime() { [ \"\$*\" = 'volume rm it'\\''s' ] || { echo \"asked: \$*\"; return 9; }; echo '$said' >&2; return $code; }; "
            val result = TestShell.run(fake + RemoteCommands.dockerVolumeRemove("it's", runtime))
            return result.output.trim() to result.exit
        }
        val gone = "Volume it's is already gone. Nothing was removed." to 0
        assertEquals(gone, answer("docker", "Error response from daemon: get x: no such volume", 1))
        assertEquals(gone, answer("docker", "Error: No such volume: x", 1))
        assertEquals(gone, answer("podman", "Error: no volume with name \"x\" found: no such volume", 1))
        val used = "Error response from daemon: remove x: volume is in use - [c0ffee]"
        assertEquals(used to 1, answer("docker", used, 1))
        assertEquals("x" to 0, answer("podman", "x", 0))
        listOf("docker", "podman", "").forEach { assertFalse("--force" in RemoteCommands.dockerVolumeRemove("x", it) || " -f" in RemoteCommands.dockerVolumeRemove("x", it)) }
    }

    /** Docker before 20.10 has no State column: asking for it failed, and every volume looked unanswerable. */
    @Test
    fun volume_users_are_asked_in_words_every_runtime_knows() {
        val volume = SimDockerVolume(name = "data", driver = "local", mountpoint = "", runtime = "docker")
        val command = RemoteCommands.dockerVolumeUsers(listOf(volume, volume.copy(name = "db", runtime = "podman")))
        assertFalse(command, ".State" in command)
        val fake = "docker() { echo 'web (Up 2 hours)'; }; podman() { return 1; }; "
        assertEquals(
            "a runtime that cannot answer leaves no mark",
            mapOf(0 to listOf("web (Up 2 hours)")),
            RemoteParsers.parseImageUsers(TestShell.run(fake + command).output),
        )
    }

    @Test
    fun volume_prune_prunes_named_unused_volumes_on_docker_and_podman() {
        val cmd = RemoteCommands.dockerPruneVolumes()
        assertTrue(cmd.contains("volume prune -a -f"))
        assertValidShell(cmd)
    }

    @Test
    fun service_actions_support_systemd_and_openrc() {
        val restart = RemoteCommands.serviceAction("nginx", "restart")
        assertTrue(restart.contains("systemctl restart"))
        assertTrue(restart.contains("rc-service"))
        assertTrue(restart.contains("restart"))
        assertValidShell(restart)

        val enable = RemoteCommands.serviceAction("nginx", "enable")
        assertTrue(enable.contains("systemctl enable"))
        assertTrue(enable.contains("rc-update add"))
        assertTrue(enable.contains("default"))
        assertValidShell(enable)

        val disable = RemoteCommands.serviceAction("nginx", "disable")
        assertTrue(disable.contains("systemctl disable"))
        assertTrue(disable.contains("rc-update delete"))
        assertTrue(disable.contains("-a"))
        assertValidShell(disable)
    }

    /**
     * Runs the Podman text-fallback `awk` from DOCKER_VOLUMES against a realistic
     * `podman system df -v` capture, then feeds the result through the real parser. This pins both
     * the awk state machine (blank line between heading and column header must NOT end the section)
     * and the name/links/size column mapping.
     */
    @Test
    fun podman_volume_awk_feeds_parser_correctly() {
        val awk = listOf("/usr/bin/awk", "/bin/awk").firstOrNull { File(it).exists() } ?: return
        val sample = """
            Images space usage:

            REPOSITORY  TAG     IMAGE ID      CREATED     SIZE   SHARED SIZE  UNIQUE SIZE  CONTAINERS
            nginx       latest  abc123def456  2 days ago  187MB  0B           187MB        1

            Local Volumes space usage:

            VOLUME NAME  LINKS       SIZE
            pgdata       2           1.234GB
            cache_vol    0           0B
            media        1           512.5MB

        """.trimIndent()

        // The exact awk program embedded in DOCKER_VOLUMES (the part between `awk '` and its closing quote).
        // As the shell hands it over: inside single quotes nothing changes, so no unescaping here.
        // Rewriting `\$` to `$` once hid that awk was really given `\$1`, which no awk parses.
        val program = RemoteCommands.DOCKER_VOLUMES
            .substringAfter("awk '").substringBefore("'); OT_C=")

        val p = ProcessBuilder(awk, program).redirectErrorStream(false).start()
        p.outputStream.bufferedWriter().use { it.write(sample) }
        val tsv = p.inputStream.bufferedReader().readText().lineSequence().filter { it.isNotEmpty() }
            .joinToString("\n") { "podman\t$it" }
        assertTrue("awk accepted the program", p.waitFor() == 0)

        val vols = com.jetsetslow.omniterm.data.RemoteParsers.parseDockerVolumes(tsv)
        assertTrue("parsed 3 volumes (got ${vols.size}): $tsv", vols.size == 3)
        val pg = vols.first { it.name == "pgdata" }
        assertTrue(pg.size == "1.234GB")
        assertTrue("pgdata has 2 links so in-use", pg.inUse)
        val cache = vols.first { it.name == "cache_vol" }
        assertTrue("cache_vol has 0 links so unused", !cache.inUse)
        assertTrue(vols.any { it.name == "media" && it.size == "512.5MB" })
    }

    @Test
    fun profiles_are_resolved_host_side_under_the_stack_flags() {
        val cmd = RemoteCommands.composeProfiles("proj", "/srv/proj", "compose.yml,override.yml", runtime = "docker")
        assertTrue(cmd, cmd.contains("cd '/srv/proj'"))
        assertTrue(cmd, cmd.contains("-f 'compose.yml' -f 'override.yml' -p 'proj'"))
        assertTrue(cmd, cmd.contains("config --profiles"))
        assertValidShell(cmd)
        assertEquals(
            listOf("debug", "tools"),
            com.jetsetslow.omniterm.data.RemoteCommands.parseComposeProfiles("debug\n\n tools \ndebug\r\n"),
        )
        assertEquals(
            emptyList<String>(),
            com.jetsetslow.omniterm.data.RemoteCommands.parseComposeProfiles(""),
        )
    }

    @Test
    fun profiles_parsing_keeps_only_single_token_profile_lines() {
        // Host chatter around `config --profiles` (warnings, level= lines, quoted or
        // spaced text) is not a profile name and must never become a --profile flag.
        val out = """
            level=warning msg="profiles ignored"
            WARNING: No services to build
            debug
            "quoted-profile"
            'single-quoted'
            two words
            tools-1.2_x
            debug
            has/slash
            semi;colon
            under_score.
        """.trimIndent()
        assertEquals(
            listOf("debug", "tools-1.2_x", "under_score."),
            com.jetsetslow.omniterm.data.RemoteCommands.parseComposeProfiles(out),
        )
        assertEquals(
            emptyList<String>(),
            com.jetsetslow.omniterm.data.RemoteCommands.parseComposeProfiles("time=1 level=info msg=ok\nno profiles here\n"),
        )
    }

    @Test
    fun deploy_temps_carry_the_staged_file_marker_and_the_trap() {
        val cmd = RemoteCommands.composeDeploy("/srv/app/docker-compose.yml", "app")
        assertTrue(cmd, cmd.contains(".omniterm-part-"))
        assertTrue(cmd, cmd.contains("trap 'rm -f \"\$tmp\" \"\$err\"' EXIT"))
        assertValidShell(cmd)
    }
}
