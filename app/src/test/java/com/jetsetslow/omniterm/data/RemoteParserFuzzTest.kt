package com.jetsetslow.omniterm.data

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.random.Random

/**
 * Everything that reads what a host, a device or a file sends back must survive anything: an
 * exception escaping a reader ends the app (or, with CrashGuard, an unfinished screen), and a reader
 * that takes seconds on one line freezes it. Each reader below gets the same deterministic diet:
 * empty, blank, truncated, garbage, huge, unicode, lone surrogates, numbers that overflow, and
 * random lines built from the string literals in the readers' own sources (so section markers,
 * separators and field names show up the way a real reply has them), plus, for readers of JSON
 * answers, random JSON trees using those literals as keys with the wrong types under them.
 *
 * A reader the list names but the build no longer has fails the test, so a rename cannot quietly
 * drop one; a new `parse…` function in [RemoteParsers] or [Kube] is picked up on its own.
 */
class RemoteParserFuzzTest {

    /** [rejects]: the exception a reader throws by contract for input it refuses, which its caller catches. */
    private class Reader(val label: String, val method: Method, val instance: () -> Any?, val rejects: Class<*>? = null)

    private val dictionary: List<String> by lazy { harvestLiterals() }

    @Test
    fun everyReaderSurvivesHostileInput() {
        val readers = readers()
        val failures = mutableListOf<String>()
        readers.forEachIndexed { index, reader ->
            val random = Random(SEED + index)
            val seen = mutableSetOf<String>()
            for (round in 0 until ROUNDS + EDGE_CASES.size + HUGE.size) {
                val args = mutableListOf<Any?>()
                reader.method.parameterTypes.forEachIndexed { i, type ->
                    // A packet's length and offsets lie within the packet, as a socket hands them over.
                    val packet = args.lastOrNull { it is ByteArray } as ByteArray?
                    args += if (packet != null && type == Int::class.javaPrimitiveType) random.nextInt(0, packet.size + 1)
                    else argument(type, i, round, random)
                }
                val started = System.nanoTime()
                try {
                    reader.method.invoke(reader.instance(), *args.toTypedArray())
                } catch (e: InvocationTargetException) {
                    val cause = e.cause ?: e
                    if (reader.rejects?.isInstance(cause) == true) continue
                    val key = "${cause.javaClass.name} at ${cause.stackTrace.firstOrNull()}"
                    if (seen.add(key)) failures += "${reader.label}: $cause\n    input: ${describe(args)}\n    at ${cause.stackTrace.take(4).joinToString("\n    at ")}"
                }
                val ms = (System.nanoTime() - started) / 1_000_000
                if (ms > SLOW_MS && seen.add("slow")) failures += "${reader.label}: took $ms ms on ${describe(args)}"
            }
        }
        assertTrue("Readers that broke on hostile input:\n" + failures.joinToString("\n"), failures.isEmpty())
        assertTrue("only ${readers.size} readers were found", readers.size >= MIN_READERS)
    }

    // ---- the readers -------------------------------------------------------------------------

    private fun readers(): List<Reader> {
        val readers = mutableListOf<Reader>()
        fun add(className: String, names: Set<String>?, prefix: String? = null, rejects: Class<*>? = null) {
            val cls = Class.forName(className)
            val instance: Any? = runCatching { cls.getField("INSTANCE").get(null) }.getOrNull()
                ?: runCatching { cls.declaringClass?.getField("Companion")?.get(null) }.getOrNull()
            val found = cls.declaredMethods.filter { m ->
                val name = m.name.substringBefore('$')
                !m.isSynthetic && !m.name.contains("\$default") && Modifier.isPublic(m.modifiers) &&
                    ((names != null && name in names) || (prefix != null && name.startsWith(prefix)))
            }
            val missing = names.orEmpty() - found.map { it.name.substringBefore('$') }.toSet()
            check(missing.isEmpty()) { "$className no longer has $missing" }
            found.forEach { m ->
                val target = if (Modifier.isStatic(m.modifiers)) null else instance
                readers += Reader("${cls.simpleName}.${m.name.substringBefore('$')}", m, { target }, rejects)
            }
        }
        val data = "com.jetsetslow.omniterm.data"
        add("$data.RemoteParsers", null, prefix = "parse")
        // The row readers get whole rows, as their callers build them (Kube's parse… functions with
        // text, KubeApiRows below with JSON), never a row of the wrong length.
        add("$data.Kube", setOf("podStatus", "podHealth"), prefix = "parse")
        add("$data.ImageUpdates", setOf("parse", "parseListing", "parseCheck", "skipReason"))
        add("$data.SystemSpecsParser", setOf("parse", "dmidecodeMemory", "smartctl", "ifconfig"))
        add("$data.SshConfigParser", setOf("parse"))
        // A file that is no kubeconfig is refused with Invalid, whose message the import shows.
        add("$data.KubeConfigFile", setOf("parse"), rejects = KubeConfigFile.Invalid::class.java)
        add("$data.HostTags", setOf("parse"))
        add("$data.ScriptParams", setOf("parse", "preview"))
        add("$data.BackupChecks", setOf("decode", "epochOf", "parse"))
        add("$data.Proxmox", setOf("nodes", "guests", "snapshots", "tasks", "logLines", "backupLog", "refusal"))
        add("$data.KubeApi\$Companion", setOf("podRow", "deploymentRow", "serviceRow", "nodeRow"))
        add(KubeApiRows::class.java.name, setOf("pod", "deployment", "service", "node"))
        add("$data.KubeExecSession\$Companion", setOf("exitReason"))
        add("$data.EndpointChecks", setOf("tlsEndpoint", "tcpEndpoint", "dnsTarget", "hostAndPort", "checkUrl"))
        add("$data.PingEngineKt", setOf("normalizePingHost"))
        add("$data.FleetScheduleTiming", setOf("parseTime"))
        add("$data.Automation", setOf("parseServerIds"))
        add("com.jetsetslow.omniterm.ui.SessionNotificationPayloadKt", setOf("decodeSessionNotificationPayload"))
        add(
            "com.jetsetslow.omniterm.ui.AppViewModelKt",
            setOf(
                "parseSerialSettings", "parseRemoteTmuxSessionPresence", "decodeBackupSelection",
                // Network tools: a DNS server's answer and a WHOIS server's reply.
                // Not readName: it throws on a broken name by design, and parseDnsResponse catches it.
                "parseDnsResponse", "extractReferralServer", "cleanWhoisServerUri",
            ),
        )
        add("com.jetsetslow.omniterm.ui.NotificationLinks", setOf("parseRunbook", "parseFleetRun"))
        add("com.jetsetslow.omniterm.ui.ComposeBuilderKt", setOf("parseDockerComposeYaml"))
        // The phone's own ping output: one reader per run, as SystemPingEngine makes them.
        val ping = Class.forName("$data.PingOutput")
        val read = ping.getDeclaredMethod("read", String::class.java).apply { isAccessible = true }
        val make = ping.getDeclaredConstructor().apply { isAccessible = true }
        readers += Reader("PingOutput.read", read, { make.newInstance() })
        return readers
    }

    // ---- inputs ------------------------------------------------------------------------------

    private fun argument(type: Class<*>, position: Int, round: Int, random: Random): Any? = when {
        type == String::class.java || type == CharSequence::class.java -> text(position, round, random)
        type == Int::class.javaPrimitiveType || type == Int::class.javaObjectType -> NUMBERS_INT.random(random)
        type == Long::class.javaPrimitiveType || type == Long::class.javaObjectType -> NUMBERS_LONG.random(random)
        type == Boolean::class.javaPrimitiveType || type == Boolean::class.javaObjectType -> random.nextBoolean()
        type == Float::class.javaPrimitiveType -> listOf(0f, -1f, Float.NaN, 1e30f).random(random)
        type == Double::class.javaPrimitiveType -> listOf(0.0, -1.0, Double.NaN, 1e300).random(random)
        List::class.java.isAssignableFrom(type) -> text(position, round, random).split('\n', '\t', '/')
        Map::class.java.isAssignableFrom(type) ->
            dictionary.shuffled(random).take(random.nextInt(0, 8)).associateWith { text(position, round, random) }
        type == BackupChecks.Target::class.java ->
            BackupChecks.Target(BackupChecks.Tool.entries.random(random), text(position, round, random).take(200))
        type == Any::class.java -> if (random.nextInt(4) == 0) text(position, round, random) else json(random, 0)
        type == ByteArray::class.java -> packet(round, random)
        else -> error("no input for $type")
    }

    /** Fixed edge cases first, then the huge ones, then random soups; the first argument gets them. */
    private fun text(position: Int, round: Int, random: Random): String = when {
        position > 0 && random.nextInt(3) == 0 -> dictionary.random(random)
        round < EDGE_CASES.size -> EDGE_CASES[round]
        round < EDGE_CASES.size + HUGE.size -> HUGE[round - EDGE_CASES.size]()
        else -> soup(random)
    }

    private fun soup(random: Random): String {
        val lines = random.nextInt(0, 24)
        val text = buildString {
            repeat(lines) {
                val separator = SEPARATORS.random(random)
                val tokens = random.nextInt(0, 12)
                append((0 until tokens).joinToString(separator) { token(random) })
                append(if (random.nextInt(10) == 0) "\r\n" else "\n")
            }
        }
        // A reply cut off anywhere, as a dropped connection leaves it.
        return if (text.isNotEmpty() && random.nextInt(4) == 0) text.take(random.nextInt(text.length)) else text
    }

    /**
     * A DNS-shaped packet: a header claiming random record counts, then names whose labels and
     * compression pointers point anywhere (past the end, at themselves), then random bytes; cut
     * anywhere. The first rounds are the empty packet and lone header bytes.
     */
    private fun packet(round: Int, random: Random): ByteArray {
        if (round < 12) return ByteArray(round) { 0xC0.toByte() }
        val out = java.io.ByteArrayOutputStream()
        out.write(random.nextBytes(4))
        repeat(4) { out.write(0); out.write(random.nextInt(0, 256)) } // qd, an, ns, ar counts
        repeat(random.nextInt(0, 40)) {
            when (random.nextInt(5)) {
                0 -> { out.write(0xC0 or random.nextInt(0, 64)); out.write(random.nextInt(0, 256)) } // pointer
                1 -> out.write(0) // end of a name
                2 -> { val n = random.nextInt(0, 64); out.write(n); out.write(random.nextBytes(random.nextInt(0, n + 1))) } // label
                3 -> out.write(random.nextBytes(random.nextInt(0, 12)))
                else -> { out.write(0); out.write(random.nextInt(0, 256)); out.write(0); out.write(1); out.write(random.nextBytes(4)); out.write(0xFF); out.write(0xFF) } // type, class, ttl, huge rdlength
            }
        }
        val bytes = out.toByteArray()
        return if (random.nextInt(3) == 0) bytes.copyOf(random.nextInt(0, bytes.size + 1)) else bytes
    }

    private fun token(random: Random): String = when (random.nextInt(10)) {
        in 0..4 -> dictionary.random(random)
        5, 6 -> NUMBER_TOKENS.random(random)
        7 -> UNICODE.random(random)
        else -> random.nextLong().toString(16 + random.nextInt(20)).take(random.nextInt(1, 12))
    }

    private fun json(random: Random, depth: Int): Any? = when (random.nextInt(if (depth > 3) 6 else 9)) {
        0 -> null
        1 -> dictionary.random(random)
        2 -> listOf(0.0, -1.0, 1.5, 1e300, -1e300, 9.223372036854776E18, 4.2e9).random(random)
        3 -> random.nextBoolean()
        4 -> NUMBER_TOKENS.random(random)
        5 -> ""
        6, 7 -> (0 until random.nextInt(0, 6)).associate { keyword(random) to json(random, depth + 1) }
        else -> (0 until random.nextInt(0, 5)).map { json(random, depth + 1) }
    }

    private fun keyword(random: Random): String =
        dictionary.filter { WORD.matches(it) }.ifEmpty { listOf("data") }.random(random)

    private fun describe(args: List<Any?>): String = args.joinToString(", ") { arg ->
        val shown = if (arg is ByteArray) arg.joinToString(" ", "bytes[") { "%02x".format(it) } + "]" else arg.toString()
        "\"" + (if (shown.length > 160) shown.take(160) + "…(${shown.length} chars)" else shown)
            .replace("\n", "\\n").replace("\t", "\\t") + "\""
    }

    /** String literals from the readers' sources: the markers, separators and keys real replies carry. */
    private fun harvestLiterals(): List<String> {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/java/com/jetsetslow/omniterm") }
            .firstOrNull { it.isDirectory } ?: error("the app's sources were not found")
        val files = listOf(
            "data/RemoteParsers.kt", "data/Kube.kt", "data/KubeApi.kt", "data/ImageUpdates.kt", "data/SystemSpecs.kt",
            "data/SshConfig.kt", "data/KubeConfigFile.kt", "data/BackupChecks.kt", "data/ProxmoxApi.kt",
            "data/EndpointChecks.kt", "data/SystemPingEngine.kt", "ui/ComposeBuilder.kt", "data/FleetScheduleTiming.kt",
        )
        val literal = Regex("\"((?:[^\"\\\\\\n$]|\\\\.){1,60})\"")
        // SshConfig moved to the shared KMP module; every other harvested file stayed in app.
        val sharedRoot = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "shared/src/commonMain/kotlin/com/jetsetslow/omniterm") }
            .firstOrNull { it.isDirectory }
        return files.flatMap { name ->
            val file = File(root, name).takeIf { it.exists() } ?: sharedRoot?.let { File(it, name) } ?: File(root, name)
            literal.findAll(file.readText()).flatMap { m ->
                val value = m.groupValues[1].replace("\\t", "\t").replace("\\n", "\n").replace("\\\"", "\"").replace("\\\\", "\\")
                listOf(value) + value.split(' ', '\t', '\n', ',', ':', '=').filter { it.isNotEmpty() }
            }.toList()
        }.distinct().sorted()
    }

    private companion object {
        const val SEED = 20261201
        const val ROUNDS = 1500
        const val SLOW_MS = 1500L
        const val MIN_READERS = 60
        val WORD = Regex("[A-Za-z_][A-Za-z0-9_.-]{0,30}")
        val SEPARATORS = listOf(" ", "\t", "|", ",", ":", "=", ";", "  ", "", "\u0000", "\t\t")
        val NUMBER_TOKENS = listOf(
            "0", "-1", "1", "65535", "2147483648", "-2147483649", "9223372036854775808", "99999999999999999999999",
            "1.5", "1,5", "-0", "NaN", "Infinity", "1e400", "0x1F", "12%", "100%", "-5%", "1.2.3", "1G", "512M",
            "3.4GiB", "10kB", "N/A", "--", "?", "+", "00:00:00", "25:61:99", "2026-13-45T99:99:99Z", "1970-01-01",
        )
        val NUMBERS_INT = listOf(0, 1, -1, 2, 65535, Int.MAX_VALUE, Int.MIN_VALUE)
        val NUMBERS_LONG = listOf(0L, 1L, -1L, 1024L, Long.MAX_VALUE, Long.MIN_VALUE)
        val UNICODE = listOf("héllo", "日本語", "🚀🔥", "\u202Eevil", "e\u0301", "\uD800", "\uDC00x", "\uFEFF", "\u00A0", "ß", "İ")
        val EDGE_CASES = listOf(
            "", " ", "\n", "\r\n", "\t", "\u0000", "\n\n\n", "-", ":", "=", "|", ",", "{", "}", "[", "]", "{}", "[]",
            "null", "\"", "'", "\\", "{\"a\":", "[{\"x\":1}", "\uD800", "🚀", "a\tb", "a|b", "a b c d e f g h i j k l",
            "\t\t\t\t\t\t\t\t", "||||||||", "::::::::", "NaN", "-1", "99999999999999999999",
            // Lines in the shape a reader matches, with numbers no host should send.
            "64 bytes from 192.0.2.1: icmp_seq=99999999999 ttl=64 time=1.2 ms",
            "64 bytes from 192.0.2.1: icmp_seq=1 ttl=99999999999 time=1.2.3 ms",
            "no answer yet for icmp_seq=99999999999",
            "From 192.0.2.1 icmp_seq=99999999999 Destination Host Unreachable",
            "99999999999 packets transmitted, 0 received",
            "INFO: Starting Backup of VM 99999999999 (qemu)",
            "INFO: Finished Backup of VM 99999999999 (00:00:01)",
            "ERROR: Backup of VM 99999999999 failed - no space left",
        )
        val HUGE: List<() -> String> = listOf(
            { "a".repeat(1 shl 20) },
            { "x\ty|z,1:2=3\n".repeat(20_000) },
            { "9".repeat(5_000) },
            { "\t".repeat(100_000) },
            { "( [ {".repeat(10_000) },
        )
    }
}

/** The API path of the Kubernetes tab: a row built from a JSON answer, then read, as KubeApi does. */
object KubeApiRows {
    fun pod(json: Any?) = Kube.podFromRow(KubeApi.podRow(json))
    fun deployment(json: Any?) = Kube.deploymentFromRow(KubeApi.deploymentRow(json))
    fun service(json: Any?) = Kube.serviceFromRow(KubeApi.serviceRow(json))
    fun node(json: Any?) = Kube.nodeFromRow(KubeApi.nodeRow(json))
}
