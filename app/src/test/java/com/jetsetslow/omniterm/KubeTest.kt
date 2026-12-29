package com.jetsetslow.omniterm

import com.google.common.truth.Truth.assertThat
import com.jetsetslow.omniterm.data.Kube
import com.jetsetslow.omniterm.data.KubeDeployment
import com.jetsetslow.omniterm.data.KubeHealth
import com.jetsetslow.omniterm.data.KubePod
import com.jetsetslow.omniterm.data.KubeSetup
import com.jetsetslow.omniterm.data.KubeView
import com.jetsetslow.omniterm.data.RemoteCommands
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class KubeTest {
    @get:Rule val temp = TemporaryFolder()

    private fun row(vararg fields: String) = fields.joinToString("\t")

    @Test
    fun podRowsBecomePodsWithKubectlsStatus() {
        val output = listOf(
            row("default", "web-7d9f", "Running", "", "", "node-1", "10.42.0.7", "2026-11-01T10:00:00Z", "2026-11-01T09:59:58Z", "web sidecar", "true true", "0 2", "", "", ""),
            row("default", "api-1", "Running", "", "", "node-1", "10.42.0.8", "2026-11-01T10:00:00Z", "", "api", "false", "7", "CrashLoopBackOff", "", ""),
            row("jobs", "backup-29", "Succeeded", "", "", "node-2", "", "2026-11-01T10:00:00Z", "", "backup", "false", "0", "", "Completed", ""),
            row("default", "db-0", "Pending", "", "", "", "", "", "2026-11-01T10:00:00Z", "db", "", "", "", "", "ImagePullBackOff"),
            row("default", "old-1", "Running", "", "2026-11-01T10:05:00Z", "node-1", "", "2026-11-01T10:00:00Z", "", "old", "true", "0", "", "", ""),
            row("default", "gone-1", "Failed", "Evicted", "", "node-1", "", "2026-11-01T10:00:00Z", "", "gone", "", "", "", "", ""),
            // kubectl's stderr comes after its rows; it is no pod.
            "Warning: something is deprecated",
            row("Bad_NS", "x", "Running", "", "", "", "", "", "", "x", "true", "0", "", "", ""),
        ).joinToString("\n")

        val pods = Kube.parsePods(output)

        assertThat(pods.map { it.name }).containsExactly("web-7d9f", "api-1", "backup-29", "db-0", "old-1", "gone-1").inOrder()
        val web = pods[0]
        assertThat(web.status).isEqualTo("Running")
        assertThat(web.ready to web.total).isEqualTo(2 to 2)
        assertThat(web.restarts).isEqualTo(2)
        assertThat(web.containers).containsExactly("web", "sidecar").inOrder()
        assertThat(web.health).isEqualTo(KubeHealth.Ok)
        assertThat(pods[1].status).isEqualTo("CrashLoopBackOff")
        assertThat(pods[1].health).isEqualTo(KubeHealth.Failed)
        assertThat(pods[2].status).isEqualTo("Completed")
        assertThat(pods[2].health).isEqualTo(KubeHealth.Idle)
        assertThat(pods[3].status).isEqualTo("Init:ImagePullBackOff")
        assertThat(pods[3].health).isEqualTo(KubeHealth.Failed)
        // A pending pod with no start time yet is aged from its creation.
        assertThat(pods[3].startedAt).isEqualTo(Kube.parseTime("2026-11-01T10:00:00Z"))
        assertThat(pods[4].status).isEqualTo("Terminating")
        assertThat(pods[4].health).isEqualTo(KubeHealth.Progressing)
        assertThat(pods[5].status).isEqualTo("Evicted")
    }

    @Test
    fun aRunningPodWithAContainerNotReadyIsProgressing() {
        assertThat(Kube.podHealth("Running", 1, 2)).isEqualTo(KubeHealth.Progressing)
        assertThat(Kube.podHealth("ContainerCreating", 0, 1)).isEqualTo(KubeHealth.Progressing)
        assertThat(Kube.podHealth("Init:Error", 0, 1)).isEqualTo(KubeHealth.Failed)
    }

    @Test
    fun deploymentsServicesAndNodesParse() {
        val deployments = Kube.parseDeployments(
            listOf(
                row("default", "web", "3", "2", "3", "2", "2026-10-01T00:00:00Z", "nginx:1.27 busybox:1.36"),
                row("default", "idle", "0", "", "", "", "2026-10-01T00:00:00Z", "nginx:1.27"),
                row("default", "down", "2", "", "2", "", "2026-10-01T00:00:00Z", "nginx:1.27"),
            ).joinToString("\n"),
        )
        assertThat(deployments.map { it.health }).containsExactly(KubeHealth.Progressing, KubeHealth.Idle, KubeHealth.Failed).inOrder()
        assertThat(deployments[0].images).containsExactly("nginx:1.27", "busybox:1.36").inOrder()

        val services = Kube.parseServices(
            listOf(
                row("default", "kubernetes", "ClusterIP", "10.43.0.1", "443:/TCP,", "", "", "", "", "2026-10-01T00:00:00Z"),
                row("default", "web", "LoadBalancer", "10.43.5.9", "80:30080/TCP,443:30443/TCP,", "192.168.1.50", "", "", "", "2026-10-01T00:00:00Z"),
                row("default", "ext", "ExternalName", "", "", "", "", "", "db.example.com", "2026-10-01T00:00:00Z"),
            ).joinToString("\n"),
        )
        assertThat(services[0].ports).containsExactly("443/TCP")
        assertThat(services[1].ports).containsExactly("80:30080/TCP", "443:30443/TCP").inOrder()
        assertThat(services[1].external).containsExactly("192.168.1.50")
        assertThat(services[2].external).containsExactly("db.example.com")

        val labels = "{\"kubernetes.io/hostname\":\"node-1\",\"node-role.kubernetes.io/control-plane\":\"true\",\"node-role.kubernetes.io/master\":\"true\"}"
        val nodes = Kube.parseNodes(
            listOf(
                row("node-1", "True", "", "v1.31.2+k3s1", "192.168.1.10", "Debian GNU/Linux 13 (trixie)", "4", "16318324Ki", "2026-10-01T00:00:00Z", labels),
                row("node-2", "False", "true", "v1.31.2+k3s1", "192.168.1.11 fd00::11", "Debian", "3800m", "512Mi", "2026-10-01T00:00:00Z", "{}"),
            ).joinToString("\n"),
        )
        assertThat(nodes[0].roles).containsExactly("control-plane", "master").inOrder()
        assertThat(nodes[0].cpu).isEqualTo("4 CPU")
        assertThat(nodes[0].memory).isEqualTo("15.6 GiB")
        assertThat(nodes[0].health).isEqualTo(KubeHealth.Ok)
        assertThat(nodes[1].internalIp).isEqualTo("192.168.1.11")
        assertThat(nodes[1].cpu).isEqualTo("3.8 CPU")
        assertThat(nodes[1].memory).isEqualTo("512 MiB")
        assertThat(nodes[1].schedulable).isFalse()
        assertThat(nodes[1].health).isEqualTo(KubeHealth.Failed)
    }

    @Test
    fun setupNamesKubectlItsConfigAndContexts() {
        val setup = Kube.parseSetup(
            "@@kubectl k3s kubectl\n@@kubeconfig /home/u/.kube/config\ndefault\nprod\n@@current\nprod\n@@namespace\nshop\n",
        )!!
        assertThat(setup.kubectl).isEqualTo("k3s kubectl")
        assertThat(setup.kubeconfig).isEqualTo("/home/u/.kube/config")
        assertThat(setup.contexts).containsExactly("default", "prod").inOrder()
        assertThat(setup.currentContext).isEqualTo("prod")
        assertThat(setup.defaultNamespace).isEqualTo("shop")

        val bare = Kube.parseSetup("@@kubectl kubectl\n@@kubeconfig \n@@current\n@@namespace\n\n")!!
        assertThat(bare.kubeconfig).isNull()
        assertThat(bare.contexts).isEmpty()
        assertThat(bare.currentContext).isNull()
        assertThat(Kube.parseSetup("")).isNull()
    }

    @Test
    fun setupRejectsAKubectlTheScriptNeverPrints() {
        // Only the three commands the setup script itself resolves may be taken as the kubectl;
        // anything else in that slot would be typed into later commands as if it were kubectl.
        for (hostile in listOf("kubectl; rm -rf /", "/usr/bin/kubectl", "docker", "kubectl --kubeconfig=/etc/shadow")) {
            assertThat(Kube.parseSetup("@@kubectl $hostile\n@@kubeconfig \n@@current\n@@namespace\n")).isNull()
        }
        for (known in listOf("kubectl", "k3s kubectl", "microk8s kubectl")) {
            assertThat(Kube.parseSetup("@@kubectl $known\n@@kubeconfig \n@@current\n@@namespace\n")!!.kubectl)
                .isEqualTo(known)
        }
        // The k3s config copy lands by temp file + mv, never by truncating the live config.
        assertThat(Kube.K3S_COPY_CONFIG).contains("> ~/.kube/.config.omniterm-tmp")
        assertThat(Kube.K3S_COPY_CONFIG).contains("mv ~/.kube/.config.omniterm-tmp ~/.kube/config")
        assertThat(Kube.K3S_COPY_CONFIG).doesNotContain("> ~/.kube/config ")
        assertThat(Kube.K3S_COPY_CONFIG).doesNotContain("> ~/.kube/config &&")
    }

    @Test
    fun parseTimeMatchesCalendarForEveryDayFrom1970To2100() {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        var days = 0L
        for (year in 1970..2100) {
            for (month in 1..12) {
                val maxDay = when (month) {
                    1, 3, 5, 7, 8, 10, 12 -> 31
                    4, 6, 9, 11 -> 30
                    2 -> if ((year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)) 29 else 28
                    else -> 0
                }
                for (day in 1..maxDay) {
                    cal.clear()
                    cal.set(year, month - 1, day, 0, 0, 0)
                    val expected = cal.timeInMillis
                    val text = "%04d-%02d-%02dT00:00:00Z".format(year, month, day)
                    assertThat(Kube.parseTime(text)).isEqualTo(expected)
                    days++
                }
            }
        }
        assertThat(days).isEqualTo(47847L)
    }

    @Test
    fun timesAgesAndErrors() {
        val t = Kube.parseTime("2026-11-02T10:00:00Z")!!
        assertThat(Kube.parseTime("2026-11-02T12:00:00.123456+02:00")).isEqualTo(t)
        assertThat(Kube.parseTime("")).isNull()
        assertThat(Kube.age(t, t + 45_000)).isEqualTo("45s")
        assertThat(Kube.age(t, t + 12 * 60_000)).isEqualTo("12m")
        assertThat(Kube.age(t, t + 30 * 3_600_000L)).isEqualTo("30h")
        assertThat(Kube.age(t, t + 9 * 86_400_000L)).isEqualTo("9d")
        assertThat(Kube.age(null, t)).isEqualTo("?")

        assertThat(Kube.errorText("SSH Error: command failed (127): ${Kube.NO_KUBECTL}\n")).isEqualTo(Kube.NO_KUBECTL)
        assertThat(Kube.errorText("SSH Error: command failed (124): Command exited with status 124")).contains("20 seconds")
        val k3s = "error: error loading config file \"/etc/rancher/k3s/k3s.yaml\": open /etc/rancher/k3s/k3s.yaml: permission denied"
        assertThat(Kube.hint(Kube.errorText("SSH Error: command failed (1): $k3s"))).isEqualTo(Kube.Hint.K3sRootOnly)
        assertThat(Kube.hint("The connection to the server localhost:8080 was refused - did you specify the right host or port?"))
            .isEqualTo(Kube.Hint.NoCluster)
    }

    @Test
    fun actionsQuoteWhatTheClusterNamedAndScopeTheirNamespace() {
        val pod = KubePod("shop", "web-1", "Running", 2, 2, 0, "n", "", null, listOf("web", "sidecar"))
        val context = "arn:aws:eks:eu-west-1:1:cluster/it's"
        val logs = Kube.podLogs(context, pod, follow = true, previous = false)
        assertThat(logs).contains("--context='arn:aws:eks:eu-west-1:1:cluster/it'\\''s'")
        assertThat(logs).contains("--namespace='shop' logs 'web-1' --all-containers=true --prefix=true --tail=200 --follow")
        assertThat(Kube.list(KubeView.Pods, null, "")).contains(" get pods --all-namespaces")
        assertThat(Kube.list(KubeView.Nodes, null, "shop")).doesNotContain("--namespace")
        // kubectl reads --all-namespaces only after the command it scopes.
        assertThat(Kube.events(null, "")).contains(" get events --all-namespaces --sort-by=")
        assertThat(Kube.events(null, "shop")).contains(" get events --namespace='shop' --sort-by=")

        val deployment = KubeDeployment("shop", "web", 2, 2, 2, 2, emptyList(), null)
        assertThat(Kube.scale(null, deployment, 5)).contains("scale 'deployment/web' --replicas=5")
        assertThat(runCatching { Kube.scale(null, deployment, Kube.MAX_REPLICAS + 1) }.isFailure).isTrue()

        val setup = KubeSetup("k3s kubectl", "/home/u/.kube/config", listOf("default"), "default", null)
        assertThat(Kube.execShell(setup, null, pod, "sidecar")).isEqualTo(
            "env KUBECONFIG='/home/u/.kube/config' k3s kubectl --namespace='shop' exec -it 'web-1' --container='sidecar' -- " +
                RemoteCommands.CONTAINER_SHELL,
        )
    }

    @Test
    fun k3sCopyCommandElevatesOnlyTheRead() {
        // Only the read of k3s's root-only config runs under sudo; mkdir, the redirect, chmod
        // and mv run as the login user, so the config lands in the user's ~/.kube, not root's.
        val withPassword = Kube.k3sCopyConfigCommand("test-value")
        assertThat(withPassword).startsWith(
            "umask 077 && mkdir -p ~/.kube && sudo -S -p '' k3s kubectl config view --raw 2>&1 > ~/.kube/.config.omniterm-tmp && " +
                "chmod 600 ~/.kube/.config.omniterm-tmp && ",
        )
        assertThat(withPassword).contains("cp -p ~/.kube/config ~/.kube/\$b")
        assertThat(withPassword).endsWith("mv ~/.kube/.config.omniterm-tmp ~/.kube/config || { rm -f ~/.kube/.config.omniterm-tmp; false; }")
        assertThat(withPassword).doesNotContain("test-value")
        assertThat(withPassword).doesNotContain("sh -c")
        assertThat(Kube.k3sCopyConfigCommand("")).contains("sudo -n k3s kubectl config view --raw 2>&1 > ~/.kube/.config.omniterm-tmp")
        // The command shown to run by hand still reads with a plain interactive sudo, as the user.
        assertThat(Kube.K3S_COPY_CONFIG).startsWith("umask 077 && mkdir -p ~/.kube && sudo k3s kubectl config view --raw > ~/.kube/.config.omniterm-tmp")
    }

    /** A bin dir whose `sudo` drops its flags and execs the rest, and whose `k3s` runs [k3sBody]. */
    private fun fakeSudoBin(k3sBody: String): File {
        val bin = temp.newFolder()
        File(bin, "sudo").apply {
            writeText(
                "#!/bin/sh\n" +
                    "while [ \$# -gt 0 ]; do case \"\$1\" in -n|-S) shift ;; -p) shift 2 ;; *) break ;; esac; done\n" +
                    "exec \"\$@\"\n",
            )
            setExecutable(true)
        }
        File(bin, "k3s").apply {
            writeText("#!/bin/sh\n$k3sBody")
            setExecutable(true)
        }
        return bin
    }

    private fun runK3sCopy(bin: File, home: File) = TestShell.run(
        Kube.k3sCopyConfigCommand("test-value"),
        stdin = "test-value\n",
        env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin", "HOME" to home.absolutePath),
        clean = true,
    )

    @Test
    fun k3sCopyCommandWritesTheUsersConfigWithMode600() {
        assumeTrue("POSIX sh is required to run the generated commands", TestShell.sh != null)
        val home = temp.newFolder()
        File(home, ".kube").mkdirs()
        File(home, ".kube/config").writeText("old config\n")
        val bin = fakeSudoBin("printf 'a warning on stderr\\n' >&2; printf 'apiVersion: v1\\nkind: Config\\n'\n")

        val run = runK3sCopy(bin, home)

        check(run.exit == 0) { run.output }
        val config = File(home, ".kube/config")
        // Only k3s's stdout lands in the config; its stderr stays in the command's output.
        assertThat(config.readText()).isEqualTo("apiVersion: v1\nkind: Config\n")
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(config.toPath()))).isEqualTo("rw-------")
        assertThat(File(home, ".kube/.config.omniterm-tmp").exists()).isFalse()
    }

    @Test
    fun k3sCopyCommandCreatesTheTempConfigReadableOnlyByTheUser() {
        assumeTrue("POSIX sh is required to run the generated commands", TestShell.sh != null)
        val home = temp.newFolder()
        // The login shell's umask must not decide the mode of the file k3s's credentials land in.
        val bin = fakeSudoBin("ls -l \"\$HOME/.kube/.config.omniterm-tmp\" >&2; printf 'apiVersion: v1\\n'\n")

        val run = TestShell.run(
            "umask 022; " + Kube.k3sCopyConfigCommand("test-value"),
            stdin = "test-value\n",
            env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin", "HOME" to home.absolutePath),
            clean = true,
        )

        check(run.exit == 0) { run.output }
        assertThat(run.output).contains("-rw-------")
    }

    private fun backups(home: File) = File(home, ".kube").listFiles { f -> f.name.startsWith("config.omniterm-") }.orEmpty().toList()

    @Test
    fun k3sCopyCommandKeepsTheExistingConfigAsAPrivateBackupBeforeReplacingIt() {
        assumeTrue("POSIX sh is required to run the generated commands", TestShell.sh != null)
        val home = temp.newFolder()
        File(home, ".kube").mkdirs()
        File(home, ".kube/config").apply { writeText("old config\n"); setReadable(true, false) }
        val bin = fakeSudoBin("printf 'apiVersion: v1\\n'\n")

        val run = runK3sCopy(bin, home)

        check(run.exit == 0) { run.output }
        val kept = backups(home).single()
        assertThat(kept.name).matches("config\\.omniterm-[0-9]{8}-[0-9]{6}\\.bak")
        assertThat(kept.readText()).isEqualTo("old config\n")
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(kept.toPath()))).isEqualTo("rw-------")
        assertThat(File(home, ".kube/config").readText()).isEqualTo("apiVersion: v1\n")
        assertThat(run.output).contains("OMNITERM_BACKUP=${kept.name}")
    }

    @Test
    fun k3sCopyCommandMakesNoBackupWhenThereWasNoConfig() {
        assumeTrue("POSIX sh is required to run the generated commands", TestShell.sh != null)
        val home = temp.newFolder()
        val bin = fakeSudoBin("printf 'apiVersion: v1\\n'\n")

        val run = runK3sCopy(bin, home)

        check(run.exit == 0) { run.output }
        assertThat(backups(home)).isEmpty()
        assertThat(run.output).doesNotContain("OMNITERM_BACKUP")
        assertThat(File(home, ".kube/config").readText()).isEqualTo("apiVersion: v1\n")
    }

    @Test
    fun k3sCopyCommandLeavesTheOldConfigWhenTheBackupFails() {
        assumeTrue("POSIX sh is required to run the generated commands", TestShell.sh != null)
        val home = temp.newFolder()
        File(home, ".kube").mkdirs()
        File(home, ".kube/config").writeText("old config\n")
        val bin = fakeSudoBin("printf 'apiVersion: v1\\n'\n")
        File(bin, "cp").apply { writeText("#!/bin/sh\necho 'cp: disk full' >&2\nexit 1\n"); setExecutable(true) }

        val run = runK3sCopy(bin, home)

        assertThat(run.exit).isNotEqualTo(0)
        assertThat(run.output).contains("Could not keep the previous")
        assertThat(File(home, ".kube/config").readText()).isEqualTo("old config\n")
        assertThat(File(home, ".kube/.config.omniterm-tmp").exists()).isFalse()
        assertThat(run.output).doesNotContain("OMNITERM_BACKUP")
    }

    @Test
    fun k3sCopyCommandFailureLeavesTheExistingConfigAlone() {
        assumeTrue("POSIX sh is required to run the generated commands", TestShell.sh != null)
        val home = temp.newFolder()
        File(home, ".kube").mkdirs()
        File(home, ".kube/config").writeText("old config\n")
        val bin = fakeSudoBin("printf 'k3s is not available\\n' >&2; exit 1\n")

        val run = runK3sCopy(bin, home)

        assertThat(run.exit).isNotEqualTo(0)
        assertThat(File(home, ".kube/config").readText()).isEqualTo("old config\n")
    }

    /** Runs [script] in sh with a kubectl that prints each argument it gets, and KUBECONFIG, a line each. */
    private fun runWithFakeKubectl(script: String, home: File): List<String> {
        val bin = temp.newFolder()
        File(bin, "kubectl").apply {
            writeText("#!/bin/sh\nprintf 'KUBECONFIG=%s\\n' \"\${KUBECONFIG:-}\"\nfor a in \"\$@\"; do printf '%s\\n' \"\$a\"; done\n")
            setExecutable(true)
        }
        val run = TestShell.run(script, env = mapOf("PATH" to "${bin.absolutePath}:/usr/bin:/bin", "HOME" to home.absolutePath), clean = true)
        check(run.exit == 0) { run.output }
        return run.output.lines().filter { it.isNotEmpty() }
    }

    @Test
    fun generatedCommandsReachKubectlWithEveryArgumentIntact() {
        assumeTrue("POSIX sh is required to run the generated commands", TestShell.sh != null)
        val home = temp.newFolder()
        val pod = KubePod("shop", "web-1", "Running", 1, 1, 0, "n", "", null, listOf("web"))

        val args = runWithFakeKubectl(Kube.podLogs("it's a context", pod, follow = false, previous = true), home)
        assertThat(args).containsExactly(
            "KUBECONFIG=", "--context=it's a context", "--request-timeout=15s", "--namespace=shop",
            "logs", "web-1", "--tail=200", "--previous",
        ).inOrder()

        // With ~/.kube/config present it is named outright, for k3s's kubectl's sake.
        File(home, ".kube").mkdirs()
        File(home, ".kube/config").writeText("")
        val listed = runWithFakeKubectl(Kube.list(KubeView.Nodes, null, ""), home)
        assertThat(listed.first()).isEqualTo("KUBECONFIG=${home.absolutePath}/.kube/config")
        assertThat(listed.drop(1).take(3)).containsExactly("--request-timeout=15s", "get", "nodes").inOrder()
        assertThat(listed.last()).startsWith("jsonpath={range .items[*]}{.metadata.name}{\"\\t\"}")

        // Every command parses as sh, including the setup script.
        runWithFakeKubectl(Kube.SETUP, home)
        runWithFakeKubectl(Kube.events(null, "shop"), home)
        runWithFakeKubectl(Kube.cordon("c", com.jetsetslow.omniterm.data.KubeNode("n1", true, true, emptyList(), "", "", "", "", "", null), cordon = true), home)
    }
}
