package com.jetsetslow.omniterm.data

/**
 * Generation and parsing for Ansible playbooks and Terraform variables: pure Kotlin with
 * no Android or platform dependencies, so the same code can run in a future iOS/shared
 * module unchanged. The generated YAML/HCL subset is deliberately narrow (the shapes the
 * Fleet visual form emits); anything outside it parses as incomplete instead of guessing.
 */

/** One task in a playbook's visual form. */
sealed interface AnsibleTask {
    val name: String

    /** Run [command] through the target's shell (`ansible.builtin.shell`). */
    data class Shell(override val name: String, val command: String) : AnsibleTask

    /** Write [content] to [dest] (`ansible.builtin.copy` with inline content). */
    data class Copy(override val name: String, val dest: String, val content: String) : AnsibleTask

    /** Manage a service (`ansible.builtin.service`); [enabled] null leaves it unchanged. */
    data class ServiceTask(
        override val name: String,
        val service: String,
        val state: String,
        val enabled: Boolean? = null,
    ) : AnsibleTask

    /** Ensure a package (`ansible.builtin.package`); [state] is present/absent/latest. */
    data class PackageTask(
        override val name: String,
        val pkg: String,
        val state: String = "present",
    ) : AnsibleTask
}

/** The visual form's fields; [generatePlaybookYaml] renders them, [parsePlaybookYaml] reads them back. */
data class PlaybookForm(
    val name: String,
    /** Inventory group the play targets; blank means every saved host ("all"). */
    val group: String,
    val become: Boolean = false,
    val becomeUser: String = "",
    val tasks: List<AnsibleTask> = emptyList(),
)

/** A parsed playbook; [complete] is false when the YAML left the visual subset (raw stays authoritative). */
data class ParsedPlaybook(val form: PlaybookForm, val complete: Boolean)

/** Double-quote a scalar YAML/HCL-style, escaping the controls either format names differently. */
internal fun quoted(value: String): String = buildString {
    append('"')
    for (c in value) {
        when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u").append(c.code.toString(16).padStart(4, '0')) else append(c)
        }
    }
    append('"')
}

/**
 * [quoted] under YAML's `!unsafe` tag. Ansible templates inventory host vars when it uses
 * them, so a password holding Jinja syntax (`{{…}}`, `{%…%}`, `{#…#}`) would otherwise be
 * evaluated or fail with a template error; `!unsafe` keeps the value literal (U4-8).
 */
internal fun unsafeQuoted(value: String): String = "!unsafe " + quoted(value)

/**
 * The escape at [index] in quoted [inner] content (no surrounding quotes): its decoded
 * text and how many chars it spans, or null when no escape starts there. An unrecognized
 * selector decodes to itself, as [unquoted] has always kept it.
 */
private fun decodedEscape(inner: String, index: Int): Pair<String, Int>? {
    if (inner[index] != '\\' || index + 1 >= inner.length) return null
    return when (val n = inner[index + 1]) {
        'n' -> "\n" to 2
        'r' -> "\r" to 2
        't' -> "\t" to 2
        '"' -> "\"" to 2
        '\\' -> "\\" to 2
        'u' -> {
            val hex = inner.substring(index + 2, minOf(index + 6, inner.length))
            (hex.toIntOrNull(16)?.toChar()?.toString().orEmpty()) to (2 + hex.length)
        }
        else -> n.toString() to 2
    }
}

/** Inverse of [quoted] for the escapes it emits; anything else is kept verbatim. */
internal fun unquoted(value: String): String {
    val text = value.trim()
    if (text.length < 2 || text.first() != '"' || text.last() != '"') return text
    val inner = text.substring(1, text.lastIndex)
    val out = StringBuilder()
    var i = 0
    while (i < inner.length) {
        val escape = decodedEscape(inner, i)
        if (escape == null) {
            out.append(inner[i]); i++
        } else {
            out.append(escape.first); i += escape.second
        }
    }
    return out.toString()
}

// A play's hosts line: under the play at two spaces, or inline on its own "- hosts:" line.
private val HOSTS_LINE = Regex("""^(?: {2}|-\s*)hosts:\s*(.*)$""")

// A YAML scalar as written: an optional pair of quotes around the value and a trailing comment.
private val YAML_SCALAR = Regex("""^(['"]?)(.*?)\1(?:\s+#.*)?$""")

/** [raw] as a YAML scalar: quotes (single or double) removed and a trailing comment dropped. */
private fun yamlScalar(raw: String): String {
    val match = YAML_SCALAR.matchEntire(raw.trim()) ?: return raw.trim()
    val (quote, value) = match.destructured
    return when (quote) {
        "'" -> value.replace("''", "'")
        "\"" -> unquoted("\"$value\"")
        else -> value
    }
}

/** Render [form] as the playbook YAML the visual form and the parser both understand. */
fun generatePlaybookYaml(form: PlaybookForm): String = buildString {
    append("---\n")
    append("- name: ").append(quoted(form.name)).append('\n')
    append("  hosts: ").append(quoted(form.group.ifBlank { "all" })).append('\n')
    if (form.become) {
        append("  become: true\n")
        if (form.becomeUser.isNotBlank()) append("  become_user: ").append(quoted(form.becomeUser)).append('\n')
    }
    if (form.tasks.isEmpty()) {
        append("  tasks: []\n")
        return@buildString
    }
    append("  tasks:\n")
    for (task in form.tasks) {
        append("    - name: ").append(quoted(task.name)).append('\n')
        when (task) {
            is AnsibleTask.Shell -> append("      shell: ").append(quoted(task.command)).append('\n')
            is AnsibleTask.Copy -> {
                append("      copy:\n")
                append("        dest: ").append(quoted(task.dest)).append('\n')
                append("        content: ").append(quoted(task.content)).append('\n')
            }
            is AnsibleTask.ServiceTask -> {
                append("      service:\n")
                append("        name: ").append(quoted(task.service)).append('\n')
                append("        state: ").append(quoted(task.state)).append('\n')
                task.enabled?.let { append("        enabled: ").append(it).append('\n') }
            }
            is AnsibleTask.PackageTask -> {
                append("      package:\n")
                append("        name: ").append(quoted(task.pkg)).append('\n')
                append("        state: ").append(quoted(task.state)).append('\n')
            }
        }
    }
}

/**
 * Read back a playbook in [generatePlaybookYaml]'s subset. Anything outside it (extra keys,
 * other modules, block scalars) flips [ParsedPlaybook.complete] to false; the fields read so
 * far are still returned so the form can show what it understood.
 */
fun parsePlaybookYaml(yaml: String): ParsedPlaybook {
    var name = ""
    var group = ""
    var become = false
    var becomeUser = ""
    val tasks = mutableListOf<AnsibleTask>()
    var complete = true
    var plays = 0
    // Scalar styles the generator never emits (single-quoted, block literals/folded): the
    // visual form would regenerate them wrongly, so they mark the parse incomplete.
    fun badStyle(raw: String): Boolean {
        val v = raw.trim()
        return v.startsWith("'") || v.startsWith("|") || v.startsWith(">")
    }
    val lines = yaml.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        i++
        val playName = line.removePrefix("- name:").takeIf { line.startsWith("- name:") }
        when {
            // Exactly one play: a second silently merged (hosts overwritten, tasks pooled)
            // and round-tripped wrong before this was guarded.
            playName != null && plays >= 1 -> {
                complete = false
                break
            }
            playName != null -> {
                plays++
                if (badStyle(playName)) complete = false
                name = unquoted(playName)
            }
            line.isBlank() || line == "---" -> Unit
            line.trimStart().startsWith("#") -> complete = false
            line.startsWith("  become_user:") -> {
                if (badStyle(line.removePrefix("  become_user:"))) complete = false
                becomeUser = unquoted(line.removePrefix("  become_user:"))
            }
            line.startsWith("  become:") -> become = line.substringAfter(":").trim() == "true"
            line.startsWith("  tasks:") -> Unit
            line.startsWith("    - name:") -> {
                val rawTaskName = line.removePrefix("    - name:")
                if (badStyle(rawTaskName)) complete = false
                val taskName = unquoted(rawTaskName)
                // The module line follows; absent or unknown means the subset was left.
                var module: String? = null
                val fields = mutableMapOf<String, String>()
                while (i < lines.size && (lines[i].startsWith("      ") || lines[i].isBlank())) {
                    val sub = lines[i]
                    i++
                    if (sub.isBlank()) continue
                    if (sub.trimStart().startsWith("#")) {
                        complete = false
                        continue
                    }
                    if (module == null) {
                        module = sub.substringBefore(":").trim()
                        // shell carries its command on the module line itself.
                        if (module == "shell") {
                            val raw = sub.substringAfter(":", "").trim()
                            if (badStyle(raw)) complete = false
                            fields["shell"] = unquoted(raw)
                        }
                    } else if (sub.startsWith("        ")) {
                        val key = sub.substringBefore(":").trim()
                        val raw = sub.substringAfter(":", "").trim()
                        if (badStyle(raw)) complete = false
                        fields[key] = unquoted(raw)
                    } else {
                        // A second six-space key (when:, become:, args: …) is outside the subset.
                        complete = false
                    }
                }
                val allowedFields = when (module) {
                    "copy" -> setOf("dest", "content")
                    "service" -> setOf("name", "state", "enabled")
                    "package" -> setOf("name", "state")
                    "shell" -> setOf("shell")
                    else -> emptySet()
                }
                if ((fields.keys - allowedFields).isNotEmpty()) complete = false
                when (module) {
                    "shell" -> tasks += AnsibleTask.Shell(taskName, fields["shell"].orEmpty())
                    "copy" -> tasks += AnsibleTask.Copy(taskName, fields["dest"].orEmpty(), fields["content"].orEmpty())
                    "service" -> tasks += AnsibleTask.ServiceTask(
                        taskName, fields["name"].orEmpty(), fields["state"].orEmpty(),
                        when (fields["enabled"]?.trim()?.lowercase()) {
                            "true", "yes" -> true
                            "false", "no" -> false
                            null -> null
                            else -> {
                                complete = false
                                null
                            }
                        },
                    )
                    "package" -> tasks += AnsibleTask.PackageTask(
                        taskName, fields["name"].orEmpty(), fields["state"]?.ifBlank { "present" } ?: "present",
                    )
                    else -> complete = false
                }
            }
            // Any other play-level key (vars:, gather_facts:, …) is outside the subset, but the
            // hosts line is read whatever its spelling: Ansible's usual inline "- hosts: web",
            // quoted names, and a trailing comment.
            else -> {
                val hosts = HOSTS_LINE.matchEntire(line)?.groupValues?.get(1)
                if (hosts == null) complete = false else {
                    if (badStyle(hosts)) complete = false
                    group = yamlScalar(hosts)
                }
            }
        }
    }
    // Generated shell commands ride on the module line ("shell: \"...\""); recover them.
    return ParsedPlaybook(
        PlaybookForm(name, group.takeIf { it != "all" } ?: "", become, becomeUser, tasks),
        complete && name.isNotEmpty(),
    )
}

/** One target host's resolved connection facts for inventory generation (never persisted). */
data class InventoryHost(
    /** Display name; sanitised into the inventory alias by [buildInventory]. */
    val name: String,
    val address: String,
    val port: Int,
    val user: String,
    val password: String? = null,
    /** PEM contents to write as this host's key file, or null for password auth. */
    val keyPem: String? = null,
    /** OpenSSH certificate line belonging to [keyPem], written beside it. */
    val certPem: String? = null,
    /** Become (sudo) password, or null for NOPASSWD/none. Sent even when it equals [password]. */
    val becomePassword: String? = null,
    /**
     * True when this host IS the control host: Ansible runs it over a local connection, so
     * no address or credentials are written (the address this phone saved for it may only be
     * reachable from the phone, e.g. an emulator's reversed port).
     */
    val local: Boolean = false,
)

/**
 * Why a target cannot be reached from the control host and must be left out of the
 * inventory, or null when it can. Ansible runs on the control host itself, so a jump host
 * or HTTP/SOCKS5 proxy this phone dials for the target does not exist there: the control
 * host would dial the saved address directly, reaching the wrong place or nothing. Such
 * targets are refused up front with this reason instead of failing obscurely mid-run.
 *
 * A VPN tunnel is not a refusal: it is this phone's way to the host away from home, and
 * whether the phone uses it right now depends on its Wi-Fi. The control host (on the LAN)
 * reaches the saved address itself, and the host key is pinned under that saved address
 * either way, so a tunnelled target stays in the inventory at its saved address.
 */
fun ansibleTargetRefusal(name: String, proxyType: String): String? = when {
    proxyType == "ssh" ->
        "Skipping $name: it is reached through a jump host. Ansible runs from the control " +
            "host, which has no such jump, so it is left out of this run."
    proxyType == "http" || proxyType == "socks5" ->
        "Skipping $name: it is reached through a ${proxyType.uppercase()} proxy. Ansible runs " +
            "from the control host, which has no such proxy, so it is left out of this run."
    proxyType.isNotBlank() && proxyType != "none" ->
        "Skipping $name: it is reached through a $proxyType proxy. Ansible runs from the " +
            "control host, which has no such proxy, so it is left out of this run."
    else -> null
}

/** The files a run syncs to its control host: [inventoryYaml] plus any key material. */
data class InventoryFiles(val inventoryYaml: String, val files: Map<String, String>)

/** Ansible alias for a host [name]: letters/digits/underscore/dash, deduped by [used]. */
internal fun inventoryAlias(name: String, used: MutableSet<String>): String {
    val base = name.replace(Regex("[^A-Za-z0-9_-]"), "_").trim('_').ifBlank { "host" }
    var alias = base
    var suffix = 2
    while (!used.add(alias)) {
        alias = "${base}_$suffix"
        suffix++
    }
    return alias
}

/**
 * Render [hosts] as an inventory YAML for [group] (blank = `all`), returning the key files
 * to sync beside it. Passwords land in host vars (the file is synced 0600 and deleted with
 * the run's temp dir); keys go to `keys/<alias>.pem` (+ `-cert.pub`) the same way.
 */
fun buildInventory(group: String, hosts: List<InventoryHost>): InventoryFiles {
    val used = mutableSetOf<String>()
    val files = linkedMapOf<String, String>()
    val entries = StringBuilder()
    for (host in hosts) {
        val alias = inventoryAlias(host.name, used)
        // Quoted: bare `true`/`yes`/`123` aliases would parse as boolean/integer keys in
        // YAML 1.1 and collide/overwrite each other in the parsed inventory.
        entries.append("        ").append(quoted(alias)).append(":\n")
        if (host.local) {
            entries.append("          ansible_connection: local\n")
            host.becomePassword?.let { entries.append("          ansible_become_password: ").append(unsafeQuoted(it)).append('\n') }
            continue
        }
        entries.append("          ansible_host: ").append(quoted(host.address)).append('\n')
        if (host.port != 22) entries.append("          ansible_port: ").append(host.port).append('\n')
        entries.append("          ansible_user: ").append(quoted(host.user)).append('\n')
        host.password?.let { entries.append("          ansible_password: ").append(unsafeQuoted(it)).append('\n') }
        host.keyPem?.let { pem ->
            val keyPath = "keys/$alias.pem"
            files[keyPath] = pem
            entries.append("          ansible_ssh_private_key_file: ").append(quoted(keyPath)).append('\n')
            // OpenSSH finds a key's certificate at "<key path>-cert.pub", suffix included.
            host.certPem?.let { files["$keyPath-cert.pub"] = it }
        }
        // Host-key verification uses only keys this phone has pinned (synced as the run's
        // known_hosts; see the caller) — never StrictHostKeyChecking=no. Key hosts also
        // restrict to the synced identity.
        val commonArgs = buildString {
            append("-o UserKnownHostsFile=known_hosts -o StrictHostKeyChecking=yes")
            if (host.keyPem != null) append(" -o IdentitiesOnly=yes")
        }
        entries.append("          ansible_ssh_common_args: ").append(quoted(commonArgs)).append('\n')
        host.becomePassword?.let { entries.append("          ansible_become_password: ").append(unsafeQuoted(it)).append('\n') }
    }
    // Ansible forbids a group named "all" under all.children ("can't add group to itself"),
    // so the blank/all case puts hosts directly under all.hosts (the entry indent then
    // follows the shallower level).
    val inventoryYaml = if (group.isBlank() || group == "all") {
        buildString {
            append("all:\n")
            append("  hosts:\n")
            append(entries.replace(Regex("(?m)^        "), "    "))
            append("  vars:\n")
            append("    ansible_python_interpreter: auto_silent\n")
        }
    } else {
        buildString {
            append("all:\n")
            append("  children:\n")
            append("    ").append(quoted(group)).append(":\n")
            append("      hosts:\n")
            append(entries)
            append("  vars:\n")
            append("    ansible_python_interpreter: auto_silent\n")
        }
    }
    return InventoryFiles(inventoryYaml, files)
}

/** One Terraform variable in the visual form. */
data class TfVariable(val name: String, val defaultValue: String, val sensitive: Boolean = false)

/**
 * Quote a scalar for HCL: like [quoted], plus HCL template sequences (`${…}`, `%{…}`) are
 * doubled so a default is a literal string, never an interpolation.
 *
 * Order matters for a literal `$${…}` (or `%%{…}`): HCL's scanner takes `$$` as one
 * template-escape token, so writing the extra dollar plainly (`$$${…}`) leaves the
 * trailing `${…}` live. The first `$`/`%` of such a sequence is therefore escaped as
 * `\u0024`/`\u0025` before the remaining `${`/`%{` is doubled — the one spelling HCL
 * (and [parseVariablesTf], which mirrors its scan) reads back as the literal typed.
 */
internal fun hclQuoted(value: String): String {
    // quoted()'s backslash escapes never introduce '$' or '%', so scanning its inner
    // content for template openers cannot mistake an escape for one.
    val inner = quoted(value).let { it.substring(1, it.lastIndex) }
    return buildString {
        append('"')
        var i = 0
        while (i < inner.length) {
            val c = inner[i]
            when {
                (c == '$' || c == '%') && i + 2 < inner.length && inner[i + 1] == c && inner[i + 2] == '{' -> {
                    append("\\u").append(if (c == '$') "0024" else "0025")
                    append(c).append(c).append('{')
                    i += 3
                }
                (c == '$' || c == '%') && i + 1 < inner.length && inner[i + 1] == '{' -> {
                    append(c).append(c).append('{')
                    i += 2
                }
                else -> {
                    append(c)
                    i++
                }
            }
        }
        append('"')
    }
}

/** Render variables as `variables.tf` content (string-typed, defaults quoted). */
fun generateVariablesTf(variables: List<TfVariable>): String {
    // Names are trimmed here, exactly as the editor validates them, so a name the
    // form accepted (" foo ") and the variable Terraform sees are the same variable.
    val blocks = variables.filter { it.name.isNotBlank() }.joinToString("\n\n") { variable ->
        buildString {
            append("variable ").append(hclQuoted(variable.name.trim())).append(" {\n")
            append("  type = string\n")
            append("  default = ").append(hclQuoted(variable.defaultValue)).append('\n')
            if (variable.sensitive) append("  sensitive = true\n")
            append('}')
        }
    }
    return if (blocks.isEmpty()) "" else "$blocks\n"
}

/**
 * Read variables back from [generateVariablesTf]'s output (the editor's form). Decoding is
 * one left-to-right pass mirroring HCL's string scan: backslash escapes resolve where they
 * stand (a backslash-n stays backslash-n, never a newline), `$${`/`%%{` undo to `${`/`%{`,
 * and a lone `$$`/`%%` is taken whole as the literal pair HCL's scanner takes it as.
 */
fun parseVariablesTf(tf: String): List<TfVariable> {
    val result = mutableListOf<TfVariable>()
    var currentName: String? = null
    var currentDefault = ""
    var currentSensitive = false
    fun flush() {
        currentName?.let { result += TfVariable(it, currentDefault, currentSensitive) }
        currentName = null
        currentDefault = ""
        currentSensitive = false
    }
    fun hclUnquote(raw: String): String {
        val text = raw.trim()
        if (text.length < 2 || text.first() != '"' || text.last() != '"') return unquoted(text)
        val inner = text.substring(1, text.lastIndex)
        val out = StringBuilder()
        var i = 0
        while (i < inner.length) {
            val c = inner[i]
            val escape = decodedEscape(inner, i)
            when {
                escape != null -> {
                    out.append(escape.first); i += escape.second
                }
                (c == '$' || c == '%') && i + 2 < inner.length && inner[i + 1] == c && inner[i + 2] == '{' -> {
                    out.append(c).append('{'); i += 3
                }
                (c == '$' || c == '%') && i + 1 < inner.length && inner[i + 1] == c -> {
                    out.append(c).append(c); i += 2
                }
                else -> {
                    out.append(c); i++
                }
            }
        }
        return out.toString()
    }
    tf.lines().forEach { line ->
        val trimmed = line.trim()
        when {
            trimmed.startsWith("variable ") -> {
                flush()
                currentName = hclUnquote(trimmed.removePrefix("variable ").substringBefore(" {"))
            }
            trimmed.startsWith("default = ") -> currentDefault = hclUnquote(trimmed.removePrefix("default = "))
            trimmed == "sensitive = true" -> currentSensitive = true
            trimmed == "}" -> flush()
        }
    }
    flush()
    return result
}
