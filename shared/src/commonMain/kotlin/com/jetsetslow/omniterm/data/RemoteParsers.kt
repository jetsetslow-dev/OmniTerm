package com.jetsetslow.omniterm.data

/** The exact remote commands we run, kept next to the parsers that consume their output. */
object RemoteCommands {
    /** Emitted only after a conflict scan script reaches its end successfully. */
    const val CONFLICT_SCAN_OK = "@OMNITERM_CONFLICT_SCAN_OK"

    // Container runtime resolved at run time: prefer a usable Docker, then a usable Podman. If
    // neither can run `ps` (for example Docker exists but the user lacks socket access), fall back
    // to a present binary so the command still returns the runtime's real permission/install error.
    private const val CR =
        "\"\$(if command -v docker >/dev/null 2>&1 && ot 10 docker ps >/dev/null 2>&1; then command -v docker; " +
        "elif command -v podman >/dev/null 2>&1 && ot 10 podman ps >/dev/null 2>&1; then command -v podman; " +
        "elif command -v docker >/dev/null 2>&1; then command -v docker; else command -v podman; fi)\""

    // Compose entrypoint resolved at run time. Docker prefers its plugin. Podman's `compose`
    // subcommand is only a dispatcher to an external provider and may select Docker Compose even
    // when native podman-compose is installed; prefer the explicit Podman provider to avoid a
    // Docker-socket or missing-rootless-socket cross-runtime failure.
    // Direct `docker-compose` is intentionally never used for a pinned Podman action: on hosts with
    // both engines it can talk to Docker's socket and deploy the stack into the wrong runtime.
    // The chosen invocation is exported as $OT_COMPOSE so a single resolution is reused across a
    // chained command. Emits an error to stderr and exits 1 if no compose tooling is present,
    // instead of failing later with a confusing message.
    private const val COMPOSE_RESOLVE =
        "OT_CR=$CR; " +
        "if [ -n \"\$OT_CR\" ] && \"\$OT_CR\" --version 2>/dev/null | grep -qi podman; then " +
            "if command -v podman-compose >/dev/null 2>&1; then OT_COMPOSE=\"podman-compose\"; " +
            "elif \"\$OT_CR\" compose version >/dev/null 2>&1; then OT_COMPOSE=\"\$OT_CR compose\"; " +
            "else echo 'No Podman Compose provider found on host' >&2; exit 1; fi; " +
        "elif [ -n \"\$OT_CR\" ]; then " +
            "if \"\$OT_CR\" compose version >/dev/null 2>&1; then OT_COMPOSE=\"\$OT_CR compose\"; " +
            "elif command -v docker-compose >/dev/null 2>&1; then OT_COMPOSE=\"docker-compose\"; " +
            "else echo 'No Docker Compose found on host' >&2; exit 1; fi; " +
        "elif command -v docker-compose >/dev/null 2>&1; then OT_COMPOSE=\"docker-compose\"; " +
        "elif command -v podman-compose >/dev/null 2>&1; then OT_COMPOSE=\"podman-compose\"; " +
        "else echo 'No docker/podman compose found on host' >&2; exit 1; fi"

    private fun runtimeCommand(runtime: String): String = when (runtime.lowercase()) {
        "docker" -> "docker"
        "podman" -> "podman"
        else -> CR
    }

    private fun composeResolve(runtime: String): String = when (runtime.lowercase()) {
        "docker" ->
            "OT_CR=docker; " +
                "if command -v docker >/dev/null 2>&1 && docker compose version >/dev/null 2>&1; then OT_COMPOSE=\"docker compose\"; " +
                "elif command -v docker-compose >/dev/null 2>&1; then OT_COMPOSE=\"docker-compose\"; " +
                "else echo 'No Docker Compose found on host' >&2; exit 1; fi"
        "podman" ->
            "OT_CR=podman; " +
                "if command -v podman-compose >/dev/null 2>&1; then OT_COMPOSE=\"podman-compose\"; " +
                "elif command -v podman >/dev/null 2>&1 && podman compose version >/dev/null 2>&1; then OT_COMPOSE=\"podman compose\"; " +
                "else echo 'No Podman Compose provider found on host' >&2; exit 1; fi"
        else -> COMPOSE_RESOLVE
    }

    // Tab-separated, no-trunc so parsing is unambiguous. Docker and Podman expose compose labels
    // through incompatible template syntaxes, so we branch on the runtime:
    //   • Docker's psReporter has a `.Label "key"` METHOD; its `.Labels` is a comma-joined string,
    //     so `index .Labels "key"` errors there ("cannot index slice/array with type string").
    //   • Podman's containers.psReporter has NO `.Label` method (the user-reported error
    //     `can't evaluate field Label in type containers.psReporter`); its `.Labels` IS a
    //     map[string]string, reachable via `index .Labels "key"`.
    private const val PS_FIELDS_DOCKER =
        "{{.ID}}\\t{{.Names}}\\t{{.Image}}\\t{{.Status}}\\t{{.Ports}}\\t{{.Label \"com.docker.compose.project\"}}\\t{{.Label \"com.docker.compose.service\"}}\\t{{.Label \"com.docker.compose.project.working_dir\"}}\\t{{.Label \"com.docker.compose.project.config_files\"}}\\t{{.CreatedAt}}"
    private const val PS_FIELDS_PODMAN =
        "{{.ID}}\\t{{.Names}}\\t{{.Image}}\\t{{.Status}}\\t{{.Ports}}\\t{{index .Labels \"com.docker.compose.project\"}}\\t{{index .Labels \"com.docker.compose.service\"}}\\t{{index .Labels \"com.docker.compose.project.working_dir\"}}\\t{{index .Labels \"com.docker.compose.project.config_files\"}}\\t{{.CreatedAt}}"
    /**
     * POSIX `sh` snippet defining `ot <seconds> <cmd...>`: run a command with a hard deadline.
     *
     * Remote hosts are not vanilla. A stale NFS/CIFS mount makes `df`/`du` block forever rather than
     * error, because the mount is unreachable rather than absent. A Docker or Podman socket that
     * accepts connections but never answers hangs `docker ps` the same way, as does a degraded
     * systemd for `systemctl`. None of these return, so a probe that runs them unbounded never
     * finishes and the app sits on a spinner with nothing to report.
     *
     * `timeout` is in coreutils and BusyBox, so it is present almost everywhere; macOS ships
     * `gtimeout` from coreutils instead, and a perl alarm covers hosts with neither. Only a host
     * with none of the three runs the command unbounded, which is the old behaviour rather than a
     * new failure.
     * POSIX only: no arrays, no `${@:2}`, so dash/ash/BusyBox all accept it.
     */
    const val OT_HELPER =
        "ot(){ n=\$1; shift; if command -v timeout >/dev/null 2>&1; then timeout \"\$n\" \"\$@\"; " +
        "elif command -v gtimeout >/dev/null 2>&1; then gtimeout \"\$n\" \"\$@\"; " +
        "elif command -v perl >/dev/null 2>&1; then perl -e 'alarm shift; exec @ARGV' -- \"\$n\" \"\$@\"; " +
        "else \"\$@\"; fi; }; "

    /** What the container lists say on a host with neither Docker nor Podman installed. */
    const val NO_CONTAINER_RUNTIME = "Neither Docker nor Podman is installed on this host."

    // Starts each container list. Without it a host with neither runtime fell through to the last
    // resort below and ran `"" ps` (CR came out empty), so the user read "sh: : Permission denied".
    private const val REQUIRE_RUNTIME =
        "command -v docker >/dev/null 2>&1 || command -v podman >/dev/null 2>&1 || " +
            "{ echo '$NO_CONTAINER_RUNTIME' >&2; exit 127; }; "

    /**
     * Asks each runtime by itself, so one that hangs or refuses does not hide the other's rows:
     * - `rt_ok docker|podman`: whether it answers; if not, why goes into `OT_W`.
     * - `rt_list <runtime> <arguments…>`: a bounded listing, which also notes why it failed.
     * - `rt_end`: with rows from one runtime, says what is missing as a `!PARTIAL` line. With none
     *   and a runtime that hangs, ends with that reason: asking it again would only hang as well.
     */
    private const val EACH_RUNTIME =
        OT_HELPER + PartialReads.LATE + REQUIRE_RUNTIME +
        "rt_why(){ if ot_late \$2; then OT_E=\"\$1 did not answer within \${3}s\"; OT_T=1; else OT_E=\"\$1: \${OT_E:-failed (exit \$2)}\"; fi; " +
        "OT_W=\"\$OT_W\${OT_W:+; }\$OT_E\"; }; " +
        "rt_ok(){ command -v \"\$1\" >/dev/null 2>&1 || return 1; OT_E=\$( { ot 10 \"\$1\" ps >/dev/null; } 2>&1 ); OT_C=\$?; " +
        "[ \$OT_C = 0 ] && { found=1; return 0; }; " +
        "OT_E=\$(printf '%s\\n' \"\$OT_E\" | grep . | tail -n 1 | cut -c1-200); rt_why \"\$1\" \$OT_C 10; return 1; }; " +
        "rt_list(){ ot 15 \"\$@\"; OT_C=\$?; [ \$OT_C = 0 ] || { OT_E=; rt_why \"\$1\" \$OT_C 15; }; }; " +
        "rt_end(){ if [ \"\$found\" = 1 ]; then [ -z \"\$OT_W\" ] || printf '%s\\n' \"${PartialReads.MARKER} \$OT_W\"; " +
        "elif [ \$OT_T = 1 ]; then printf '%s\\n' \"\$OT_W\" >&2; exit 1; fi; }; found=0; OT_T=0; OT_W=; "

    const val DOCKER_PS =
        EACH_RUNTIME +
        "if rt_ok docker; then rt_list docker ps -a --no-trunc --format 'docker\\t$PS_FIELDS_DOCKER'; fi; " +
        "if rt_ok podman; then rt_list podman ps -a --no-trunc --format 'podman\\t$PS_FIELDS_PODMAN'; fi; rt_end; " +
        "if [ \"\$found\" = 0 ]; then if $CR --version | grep -qi podman; then $CR ps -a --no-trunc --format 'podman\\t$PS_FIELDS_PODMAN'; else $CR ps -a --no-trunc --format 'docker\\t$PS_FIELDS_DOCKER'; fi; fi"

    // One line per usable container runtime on the host ("docker" / "podman"). Gated on `ps`
    // actually answering — a binary whose daemon/socket the user can't reach doesn't count —
    // matching how DOCKER_PS decides which runtimes to query. Drives the compose-builder runtime
    // picker when a host has both.
    const val DOCKER_RUNTIMES =
        OT_HELPER +
        "if command -v docker >/dev/null 2>&1 && ot 10 docker ps >/dev/null 2>&1; then echo docker; fi; " +
        "if command -v podman >/dev/null 2>&1 && ot 10 podman ps >/dev/null 2>&1; then echo podman; fi"

    /**
     * A tab in the template of Docker's `inspect`. Every listing command turns a written `\t` into a
     * tab, and so does Podman's inspect; Docker's inspect prints it as it stands.
     */
    private const val INSPECT_TAB = "{{\"\\t\"}}"

    // Per-container restart counts, keyed by container ID. Docker and Podman name the inspect ID
    // placeholder differently: Docker's template field is `.Id`, Podman's is `.ID` (its inspect
    // JSON prints "Id" but the Go-template struct field is `ID`, so `.Id` errors with
    // `can't evaluate field Id`). `.RestartCount` is identical on both. Branch like DOCKER_PS.
    const val DOCKER_RESTARTS =
        OT_HELPER +
        "if command -v docker >/dev/null 2>&1 && ot 10 docker ps >/dev/null 2>&1; then ids=\$(ot 15 docker ps -aq); [ -n \"\$ids\" ] && ot 15 docker inspect --format 'docker$INSPECT_TAB{{.Id}}$INSPECT_TAB{{.RestartCount}}' \$ids 2>/dev/null || true; fi; " +
        "if command -v podman >/dev/null 2>&1 && ot 10 podman ps >/dev/null 2>&1; then ids=\$(ot 15 podman ps -aq); [ -n \"\$ids\" ] && ot 15 podman inspect --format 'podman\\t{{.ID}}\\t{{.RestartCount}}' \$ids 2>/dev/null || true; fi"

    const val DOCKER_IMAGES =
        EACH_RUNTIME +
        "if rt_ok docker; then rt_list docker images --no-trunc --format 'docker\\t{{.ID}}\\t{{.Repository}}\\t{{.Tag}}\\t{{.Size}}\\t{{.CreatedSince}}'; fi; " +
        "if rt_ok podman; then rt_list podman images --no-trunc --format 'podman\\t{{.ID}}\\t{{.Repository}}\\t{{.Tag}}\\t{{.Size}}\\t{{.CreatedSince}}'; fi; " +
        "rt_end; if [ \"\$found\" = 0 ]; then if $CR --version | grep -qi podman; then $CR images --no-trunc --format 'podman\\t{{.ID}}\\t{{.Repository}}\\t{{.Tag}}\\t{{.Size}}\\t{{.CreatedSince}}'; else $CR images --no-trunc --format 'docker\\t{{.ID}}\\t{{.Repository}}\\t{{.Tag}}\\t{{.Size}}\\t{{.CreatedSince}}'; fi; fi"

    // Tab-separated: name \t driver \t mountpoint \t size \t links. Three layered fallbacks so we
    // get sizes where the runtime supports them and still list volumes where it doesn't:
    //   1. `system df -v --format` Go template — works on Docker and recent Podman (size + links).
    //   2. Podman text `system df -v` — column-parse the "Local Volumes" section, whose rows are
    //      "VOLUME NAME / LINKS / SIZE". A tiny state machine pins the section: enter on the
    //      "Local Volumes ..." heading, arm on the "VOLUME NAME ..." column header, then read data
    //      rows until a blank line or the next "<Header>:" line. Arming on the column header is what
    //      stops the blank line that sits *between* the heading and the header from ending us early.
    //      Podman prints sizes as a single token (e.g. "1.234GB", "0B"), so $1=name, $2=links,
    //      $3=size maps cleanly. Volume names with spaces are out of scope (extremely rare).
    //      It fails when it read no row, so a runtime whose text differs still reaches step 3.
    //   3. `volume ls` template — always available; no size/links, but the list is still correct.
    //
    // Working out the sizes can take a daemon with many volumes minutes, so it is bounded: past
    // that the volumes are listed without sizes, and the reason says so.
    const val DOCKER_VOLUMES =
        EACH_RUNTIME +
        "ot_vols() { V=\$(ot 45 \"\$1\" system df -v --format '{{range .Volumes}}{{.Name}}\\t{{.Driver}}\\t{{.Mountpoint}}\\t{{.Size}}\\t{{.Links}}\\n{{end}}' 2>/dev/null); OT_C=\$?; " +
        "if ot_late \$OT_C; then OT_W=\"\$OT_W\${OT_W:+; }\$2 did not work out the volume sizes within 45s\"; " +
        "elif [ \$OT_C != 0 ]; then V=\$(ot 45 \"\$1\" system df -v 2>/dev/null | awk '" +
            "/^Local Volumes/ { f=1; seen=0; next } " +                       // enter the section
            "f && \$1==\"VOLUME\" && \$2==\"NAME\" { seen=1; next } " +        // arm on column header
            "f && seen && /^[[:space:]]*$/ { f=0; next } " +                  // blank line ends it
            "f && seen && /^[A-Za-z].*:/ { f=0 } " +                          // next \"Header:\" ends it
            "f && seen && NF>=3 { print \$1 \"\\tlocal\\t\\t\" \$3 \"\\t\" \$2; n++ } " +
            "END { exit n ? 0 : 1 }'); OT_C=\$?; fi; " +                      // none read: try `volume ls`
        "if [ \$OT_C != 0 ]; then V=\$(ot 15 \"\$1\" volume ls --format '{{.Name}}\\t{{.Driver}}\\t{{.Mountpoint}}\\t\\t'); OT_C=\$?; fi; " +
        "[ -z \"\$V\" ] || printf '%s\\n' \"\$V\" | sed \"s/^/\$2\\t/\"; [ \$OT_C = 0 ] || { OT_E=; rt_why \"\$2\" \$OT_C 15; return 1; }; }; " +
        "if rt_ok docker; then ot_vols docker docker; fi; if rt_ok podman; then ot_vols podman podman; fi; rt_end; " +
        "if [ \"\$found\" = 0 ]; then if $CR --version | grep -qi podman; then ot_vols $CR podman; else ot_vols $CR docker; fi; fi"

    const val DOCKER_NETWORKS =
        EACH_RUNTIME +
        "if rt_ok docker; then rt_list docker network ls --format 'docker\\t{{.ID}}\\t{{.Name}}\\t{{.Driver}}' 2>/dev/null; fi; " +
        "if rt_ok podman; then rt_list podman network ls --format 'podman\\t{{.ID}}\\t{{.Name}}\\t{{.Driver}}' 2>/dev/null; fi; " +
        "rt_end; if [ \"\$found\" = 0 ]; then if $CR --version | grep -qi podman; then $CR network ls --format 'podman\\t{{.ID}}\\t{{.Name}}\\t{{.Driver}}'; else $CR network ls --format 'docker\\t{{.ID}}\\t{{.Name}}\\t{{.Driver}}'; fi; fi"

    /** The row [dockerNetworkInspect] prints, read back by [RemoteParsers.parseDockerNetworks]. */
    const val NETWORK_INSPECT_ROW = "netinspect"

    /**
     * One bounded, read-only `network inspect` per runtime for [networks], each network named by
     * its shell-quoted name (a name comes from the host). Docker keeps a network's addresses in
     * `.IPAM.Config` and Podman in `.Subnets`, so each runtime gets its own template; each row is
     * [NETWORK_INSPECT_ROW], the runtime, the name, the container count, then every subnet and
     * gateway. A runtime that fails prints nothing and the list stays as it was.
     */
    fun dockerNetworkInspect(networks: List<SimDockerNetwork>): String {
        if (networks.isEmpty()) return ""
        return OT_HELPER + networks.groupBy { it.runtime }.entries.joinToString("; ") { (runtime, rows) ->
            val names = rows.joinToString(" ") { shellQuote(it.name) }
            val format = if (runtime == "podman") {
                "$NETWORK_INSPECT_ROW\\tpodman\\t{{.Name}}\\t{{len .Containers}}\\t{{range .Subnets}}{{.Subnet}}\\t{{.Gateway}}\\t{{end}}"
            } else {
                "$NETWORK_INSPECT_ROW\\tdocker\\t{{.Name}}\\t{{len .Containers}}\\t{{range .IPAM.Config}}{{.Subnet}}\\t{{.Gateway}}\\t{{end}}"
                    .replace("\\t", INSPECT_TAB)
            }
            "ot 15 ${runtimeCommand(runtime)} network inspect --format '$format' $names 2>/dev/null"
        }
    }

    // ── Remote OS detection ──
    // Cheap one-shot probe run once per host (result cached in AppViewModel), before anything
    // else, so it goes to the login shell as written and every login shell has to read it alike.
    // sh, csh, fish and cmd all accept `||`; Windows PowerShell rejects it, and [normaliseOs] reads
    // that parse error. No `2>/dev/null`: tcsh takes the `2` as an argument to uname, so the old
    // probe answered "Windows" for a FreeBSD user who kept csh. The second line names the login
    // shell ([RemoteParsers.parseLoginShell]); cmd just echoes it all on the first.
    const val OS_PROBE = "uname -s || echo Windows; echo \$SHELL"

    /** See [HostShell.EXTRA_PATH]. */
    private const val EXTRA_PATH = HostShell.EXTRA_PATH

    /** Bytes that reach the login shell as themselves in [inPosixShell]; every other byte is escaped. */
    private const val SHELL_NEUTRAL = " _./:=,@+-"

    /**
     * [command] run by `sh`, whatever the user's login shell is.
     *
     * sshd hands each command to the login shell, and every command here is POSIX sh. tcsh rejects
     * `2>/dev/null` and shell functions; fish rejects `VAR=value` and `$(…)`; zsh keeps `$ids`
     * as one word and stops at a glob that matches nothing. So on a FreeBSD host whose user kept
     * csh nothing worked at all, on fish no service, cron, tmux or container list loaded, and on a
     * Mac (zsh) container restart counts never arrived.
     *
     * The script travels as printf escapes inside single quotes, so the login shell sees letters,
     * digits, [SHELL_NEUTRAL] and backslash-digit runs only: no quote, newline, `!` or doubled
     * backslash that csh or fish would read specially. Exported variables (PATH from ~/.zshenv,
     * DOCKER_HOST from ~/.bashrc) carry over because the login shell still starts first.
     */
    fun inPosixShell(command: String): String = "exec " + posixScript(command)

    private fun posixScript(command: String): String {
        val script = "PATH=\"\$PATH:$EXTRA_PATH\"; export PATH; $command"
        val escaped = StringBuilder(script.length * 2)
        for (byte in script.encodeToByteArray()) {
            val c = byte.toInt() and 0xff
            if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in SHELL_NEUTRAL)) {
                escaped.append(c.toChar())
            } else {
                escaped.append('\\').append(c.toString(8).padStart(3, '0'))
            }
        }
        return "sh -c 'eval \"\$(printf \"$escaped\")\"'"
    }

    private val POSIX_LOGIN_SHELLS =
        setOf("sh", "bash", "rbash", "dash", "ash", "busybox", "ksh", "ksh93", "mksh", "lksh", "oksh", "pdksh", "yash", "posh", "zsh")

    /**
     * A line the app types into the interactive terminal, as [loginShell] can run it. sh-like
     * shells take [line] as written. csh, tcsh and fish cannot parse it, so it goes to sh. The
     * login shell stays underneath: when the line fails (no tmux) the user still has a prompt, as
     * on sh, and when it succeeds the shell then exits as the line's own `exec` would have made it.
     */
    fun forInteractiveShell(line: String, loginShell: String?): String {
        val name = loginShell?.trim()?.substringAfterLast('/').orEmpty()
        if (name.isEmpty() || name in POSIX_LOGIN_SHELLS) return line
        return posixScript(line.trimEnd('\n', '\r')) + " && exit\n"
    }

    /** Longest command cmd.exe runs (8191 characters, less a margin); a test holds every script to it. */
    const val WINDOWS_COMMAND_MAX = 8000

    /**
     * Runs a PowerShell [script] the same under every shell Windows' OpenSSH can be set to.
     *
     * Written as `powershell -Command "…"`, cmd passes the script through untouched, but a
     * PowerShell login shell (OpenSSH's DefaultShell setting) first expands `$_` and `$p` inside
     * the double quotes, so every Windows list came back as errors. -EncodedCommand carries the
     * script as base64, which no shell alters. Progress records are off: over a pipe PowerShell
     * writes them out as CLIXML. Never pack a long script into a self-unpacking one instead:
     * Defender stops compressed, encoded PowerShell as a malware stager.
     *
     * Output is UTF-8. Left alone, PowerShell writes the console's OEM code page (437, 850, 936 …),
     * which the app reads as UTF-8, so every accented or non-Latin service name, path or event
     * message came back garbled. Setting it throws on a session without a console, hence the try.
     * Credit: Termix (Termix-SSH/Termix#1725) and ssh-mcp-server (classfang/ssh-mcp-server#71).
     */
    fun powershell(script: String): String =
        "powershell -NoProfile -NonInteractive -EncodedCommand " +
            kotlin.io.encoding.Base64.Default.encode(
                (POWERSHELL_PRELUDE + script).encodeToUtf16Le(),
            )

    fun String.encodeToUtf16Le(): ByteArray {
        val out = ByteArray(length * 2)
        var i = 0
        for (c in this) {
            val code = c.code
            out[i++] = code.toByte()
            out[i++] = (code shr 8).toByte()
        }
        return out
    }

    /** Starts every [powershell] script. Uses New-Object so PowerShell 2 to 4 run it as well. */
    const val POWERSHELL_PRELUDE =
        "\$ProgressPreference='SilentlyContinue'; " +
            "try { [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding \$false } catch {}; " +
            "\$OutputEncoding = New-Object System.Text.UTF8Encoding \$false; "

    /** Marks the end of `crontab -l` output so its exit status can be read alongside it. */
    const val CRON_EXIT_MARKER = "---OMNITERM-CRON-EXIT---"

    /**
     * Reads the login user's crontab, keeping stderr *and* the exit status.
     *
     * `crontab -l 2>/dev/null || true` collapses three different answers into one empty string:
     * this user has no crontab, this user is not allowed one, and this host has no cron at all.
     * The CRON tab then offers Add, and a save rewrites the whole file -- so a crontab the user was
     * never allowed to read would be replaced by a single line.
     */
    const val CRON_READ_COMMAND = "crontab -l 2>&1; printf '%s%s\n' '$CRON_EXIT_MARKER' \"\$?\""

    /** Marks where a sudo-elevated read's real content begins, after sudo's own chatter. */
    const val SUDO_OUTPUT_MARKER = "---OMNITERM-BEGIN---"

    /**
     * Printed (after [SUDO_OUTPUT_MARKER]) by the sudo editor read when the host has no
     * `base64` tool: without it the file's bytes cannot cross the exec channel byte-exactly,
     * so the open is refused loudly instead of falling back to a lossy text read.
     */
    const val SUDO_BASE64_MISSING_MARKER = "__OT_SUDO_BASE64_MISSING__"

    /**
     * Printed alone by the recursive-find script when the host has neither python3 reader:
     * the search refuses loudly with it instead of returning an empty success from a shell
     * loop (`read -d ''`) the host's `/bin/sh` never ran.
     */
    const val FIND_READER_MISSING_MARKER = "__OT_FIND_READER_MISSING__"

    // ── tmux persistent-session support ───────────────────────────────────────────────────────
    // A shell launched inside tmux survives an SSH drop: the remote process group stays attached to
    // the tmux server, so reconnecting re-attaches the *same* session (and any long-running command
    // keeps running). These helpers detect tmux and (with user confirmation) install it.

    /** Starts every tmux command; see [HostShell.TMUX_PATH]. */
    const val TMUX_PATH = HostShell.TMUX_PATH

    /** Prints "yes" if tmux is on PATH, else "no". */
    const val TMUX_CHECK = TMUX_PATH + "command -v tmux >/dev/null 2>&1 && echo yes || echo no"

    /**
     * The command run inside the interactive shell to enter a persistent session: attach to the
     * existing session [name] or create it if absent (`new-session -A`). `exec` replaces the login
     * shell so exiting tmux ends the shell cleanly. Guarded so a missing tmux doesn't strand the
     * user in a half-broken prompt — it just stays a normal shell. Each app shell uses a distinct
     * [name] so multiple persistent sessions to one host re-attach their own session on reconnect.
     */
    private fun tmuxSafeName(name: String) =
        name.filter { it.isTmuxNameChar() }.ifBlank { "omniterm" }

    private fun Char.isTmuxNameChar() = isLetterOrDigit() || this == '-' || this == '_'

    /**
     * Whether a session found on the host can be attached by its own name. Names go into shell
     * commands unquoted, so it must pass [tmuxSafeName] unchanged, and it must not start with `-`,
     * which tmux would read as an option. tmux's default names (0, 1, …) qualify.
     */
    fun isAttachableTmuxName(name: String): Boolean =
        name.isNotEmpty() && name.first() != '-' && name.all { it.isTmuxNameChar() }

    /** Why a typed tmux session name was refused; see [validateTmuxSessionName]. */
    enum class TmuxSessionNameProblem { Blank, LeadingDash, InvalidCharacter, Reserved }

    /** The outcome of [validateTmuxSessionName]: the trimmed name, or why it was refused. */
    sealed interface TmuxSessionNameValidation {
        data class Valid(val name: String) : TmuxSessionNameValidation
        data class Invalid(val problem: TmuxSessionNameProblem) : TmuxSessionNameValidation
    }

    /**
     * Validates a name the user TYPED for a new or renamed session. Unlike [tmuxSafeName], which
     * silently rewrites the names the app itself generates, a typed name is never sanitised: it is
     * valid only when, trimmed, it is non-blank, does not start with `-` (tmux would read it as an
     * option), is not the reserved keepalive name, and consists solely of characters
     * [tmuxSafeName] passes through unchanged — letters,
     * digits, `-` and `_`. That refuses every tmux target separator and shell hazard (`.`, `:`,
     * `/`, `\`, whitespace, control characters) besides, since a name carrying `.` or `:` breaks
     * session:window.pane addressing and any other character would be altered by [tmuxSafeName].
     */
    fun validateTmuxSessionName(raw: String): TmuxSessionNameValidation {
        val name = raw.trim()
        return when {
            name.isEmpty() -> TmuxSessionNameValidation.Invalid(TmuxSessionNameProblem.Blank)
            name.first() == '-' -> TmuxSessionNameValidation.Invalid(TmuxSessionNameProblem.LeadingDash)
            // parseTmuxSessions drops the keepalive from every listing, so a user
            // session under this name would disappear from the pickers for good.
            name == TMUX_KEEPALIVE_SESSION -> TmuxSessionNameValidation.Invalid(TmuxSessionNameProblem.Reserved)
            name.any { !it.isTmuxNameChar() } ->
                TmuxSessionNameValidation.Invalid(TmuxSessionNameProblem.InvalidCharacter)
            else -> TmuxSessionNameValidation.Valid(name)
        }
    }

    /**
     * Succeeds only when a session is called exactly [name]. `-t name` also accepts a session whose
     * name merely starts with it, so once a session called "0" has ended, `has-session -t 0` finds
     * "01", and an attach or kill would act on a session the user never picked. The name is the
     * raw host name, shell-quoted: never sanitised first, or `my session` would be looked up as
     * the different session `mysession` (U1-3). Generated names pass through [shellQuote]
     * unchanged in meaning.
     */
    private fun tmuxExactSession(name: String) =
        "tmux list-sessions -F '#{session_name}' 2>/dev/null | grep -qxF -- ${shellQuote(name)}"

    /** tmux's exact-match session target (`=name`) for a host's existing session [name], quoted raw. */
    private fun tmuxExactTarget(name: String) = "=${shellQuote(name)}"

    /**
     * The active pane of session [safe]. A bare name is tried as a pane and then a window before a
     * session, so a session called "0" would reach pane 0 of whichever session tmux took as current.
     */
    private fun tmuxPane(safe: String) = "$safe:"

    /**
     * The throwaway session that keeps a host's tmux server alive. tmux exits silently when its
     * last session closes — taking every other saved session's server with it — so each OmniTerm
     * bootstrap ensures this one-session server anchor exists and is never the last to leave. It
     * is filtered out of [RemoteParsers.parseTmuxSessions] everywhere a user picks a session, and
     * plain letters/dashes only, so [tmuxSafeName] passes it through unchanged. The ensure segment
     * runs in the connecting shell before attach (server-side tmux commands), never as a child of
     * the user session's pane, so a pane-scope death cannot take the keepalive creation with it.
     */
    const val TMUX_KEEPALIVE_SESSION = "omniterm-keepalive"

    /**
     * Best-effort ensure of [TMUX_KEEPALIVE_SESSION]: creates it (default shell, detached) only
     * when absent, leaves an existing one — ours from an earlier bootstrap, or the user's own —
     * untouched, and can never fail the compound command it sits in (`|| true`, always true).
     */
    private fun tmuxKeepaliveSegment() =
        "(tmux has-session -t $TMUX_KEEPALIVE_SESSION 2>/dev/null || " +
            "tmux new-session -d -s $TMUX_KEEPALIVE_SESSION >/dev/null 2>&1 || true)"

    /**
     * Per-session `remain-on-exit`, never -g, in this same command (no extra round trip): try
     * `failed` (tmux >= 3.2), so a clean `exit` (status 0) ends the pane and its session exactly
     * as before and only a non-zero exit leaves a dead pane visible; where tmux rejects that value
     * ("bad value" before 3.2), fall back to an explicit `off`, so a session an older bootstrap set
     * to `on` does not keep it. No version parsing: this is typed into the login shell as written,
     * and zsh (macOS's default) does not split an unquoted variable into words, which made a
     * `set -- $v` check take the `off` branch on every zsh host. Plain `||` works the same in sh,
     * bash and zsh. Always succeeds (`|| true`), like every other configure segment.
     */
    private fun tmuxRemainOnExitSegment(safe: String): String =
        "(tmux set-window-option -t $safe remain-on-exit failed >/dev/null 2>&1 || " +
            "tmux set-window-option -t $safe remain-on-exit off >/dev/null 2>&1 || true) && "

    /**
     * Configure an existing session before the regular/control client attaches to it. A session
     * the user attached from the host's own list is left as it is ([configure] false): their other
     * tmux clients share its options, so adopted reconnects skip the configure segments below —
     * but the keepalive ensure runs regardless, before that branch, because resuming (or adopting
     * a reconnect of) a pre-keepalive session is exactly when the server can be left empty.
     */
    private fun tmuxExistingBootstrap(safe: String, historyLimit: Int, configure: Boolean = true): String {
        val limit = historyLimit.coerceIn(1_000, 50_000)
        val bootstrap = TMUX_PATH + "command -v tmux >/dev/null 2>&1 && " + tmuxExactSession(safe) + " && " +
            tmuxKeepaliveSegment() + " && "
        if (!configure) return bootstrap
        return bootstrap +
            "(tmux set-option -t $safe history-limit $limit >/dev/null 2>&1 || true) && " +
            // Touch scrolling is handled locally by the app. Keep tmux mouse mode off so normal
            // drags don't get captured by tmux copy-mode or terminal apps in surprising ways.
            "(tmux set-option -t $safe mouse off >/dev/null 2>&1 || true) && " +
            tmuxRemainOnExitSegment(safe)
    }

    /** Printed by [tmuxCreateSessionCommand] only when `new-session` actually created the session. */
    const val TMUX_SESSION_CREATED_MARKER = "__OMNITERM_TMUX_CREATED__"

    /**
     * Creates a brand-new detached session named [safe] (history-limit applied to its first pane,
     * mouse off, remain-on-exit failed where tmux accepts it else off, keepalive ensured), stopping at the creation: an existing
     * same-name session is an error, never an attach. One tmux invocation starts the server, sets
     * the global default, and creates the session; `new-session` fails rather than attaching if
     * another client already owns the name.
     * Shared by [tmuxCreateBootstrap] (create-then-attach in one shell) and
     * [tmuxCreateSessionCommand] (create by side exec, caller attaches afterwards).
     */
    private fun tmuxCreateCore(safe: String, historyLimit: Int): String {
        val limit = historyLimit.coerceIn(1_000, 50_000)
        return TMUX_PATH + "command -v tmux >/dev/null 2>&1 && " +
            // history-limit applies only to newly created panes. One tmux invocation starts the
            // server, sets the global default, and creates the unique session. new-session fails
            // rather than attaching if another client somehow already owns this high-entropy name.
            "tmux start-server \\; set-option -g history-limit $limit \\; new-session -d -s $safe && " +
            "(tmux set-option -t $safe mouse off >/dev/null 2>&1 || true) && " +
            // Per-session remain-on-exit (never -g), failed else off: only a failed pane stays
            // visible (see tmuxRemainOnExitSegment). The keepalive pane deliberately gets no
            // such option — its shell exiting should end it, and the next bootstrap recreates it.
            tmuxRemainOnExitSegment(safe) +
            tmuxKeepaliveSegment()
    }

    private fun tmuxCreateBootstrap(safe: String, historyLimit: Int): String =
        tmuxCreateCore(safe, historyLimit) + " && "

    /**
     * Creates the session detached and prints [TMUX_SESSION_CREATED_MARKER] only when the creation
     * landed, so a side-exec caller can tell "created" from "another client took the name in
     * between" (the marker is then absent) instead of attaching to a shell whose `new-session`
     * silently failed inside a compound command.
     */
    fun tmuxCreateSessionCommand(name: String, historyLimit: Int = 10_000): String {
        val safe = tmuxSafeName(name)
        return tmuxCreateCore(safe, historyLimit) + " && echo $TMUX_SESSION_CREATED_MARKER"
    }

    fun tmuxCreateAttachCommand(name: String, historyLimit: Int = 10_000): String {
        val safe = tmuxSafeName(name)
        return tmuxCreateBootstrap(safe, historyLimit) + "exec tmux attach-session -t $safe\n"
    }

    fun tmuxControlCreateAttachCommand(name: String, historyLimit: Int = 10_000): String {
        val safe = tmuxSafeName(name)
        return tmuxCreateBootstrap(safe, historyLimit) + "exec tmux -C attach-session -t $safe\n"
    }

    fun tmuxAttachCommand(name: String, historyLimit: Int = 10_000, adopted: Boolean = false): String {
        // Defensive: only allow [A-Za-z0-9_-] names through into the shell command.
        val safe = tmuxSafeName(name)
        return tmuxExistingBootstrap(safe, historyLimit, configure = !adopted) + "exec tmux attach-session -t $safe\n"
    }

    /**
     * Attach in CONTROL MODE (`tmux -C`): tmux emits structured `%output` events carrying every
     * pane byte instead of rendering a client UI, so unseen output can never be collapsed into a
     * repaint (see [com.jetsetslow.omniterm.data.term.TmuxControlParser]). Single `-C`, not `-CC`
     * — the double form wraps the conversation in a DCS envelope for terminal-embedded clients.
     */
    fun tmuxControlAttachCommand(name: String, historyLimit: Int = 10_000, adopted: Boolean = false): String {
        val safe = tmuxSafeName(name)
        return tmuxExistingBootstrap(safe, historyLimit, configure = !adopted) + "exec tmux -C attach-session -t $safe\n"
    }

    /** Marks a host without tmux in [TMUX_LIST_SESSIONS]'s output. */
    const val TMUX_MISSING_MARKER = "##OMNI-NO-TMUX"

    /**
     * The host's tmux sessions, one per line: when each was created (epoch seconds), how many
     * clients are attached, how many windows it has, and its name last, since a name the user chose
     * may contain spaces. See [RemoteParsers.parseTmuxSessions].
     */
    const val TMUX_LIST_SESSIONS = TMUX_PATH +
        "if command -v tmux >/dev/null 2>&1; then " +
        "tmux list-sessions -F '#{session_created} #{session_attached} #{session_windows} #{session_name}' 2>/dev/null; true; " +
        "else echo '$TMUX_MISSING_MARKER'; fi"

    /** Active pane id of [name]'s current window, e.g. `%0` (side channel; control mode needs it to route %output). */
    fun tmuxActivePaneQuery(name: String): String =
        TMUX_PATH + "tmux display-message -p -t ${tmuxPane(tmuxSafeName(name))} '#{pane_id}' 2>/dev/null || true"

    /** Cursor position as `x y` (0-based) for the control-mode repaint seed. */
    fun tmuxCursorQuery(name: String): String =
        TMUX_PATH + "tmux display-message -p -t ${tmuxPane(tmuxSafeName(name))} '#{cursor_x} #{cursor_y}' 2>/dev/null || true"

    /**
     * Prints `1` when a full-screen TUI owns the pane's alternate screen, else `0`, then the
     * pane's foreground command ([PaneAltState.parse] reads both). Drives touch-scroll routing:
     * TUIs get PageUp/PageDown (they own their scrolling; the terminal side has no history for
     * them), plain shells keep the local-buffer scroll, and a nested multiplexer gets nothing.
     */
    fun tmuxAlternateOnQuery(name: String): String =
        TMUX_PATH + "tmux display-message -p -t ${tmuxPane(tmuxSafeName(name))} '#{alternate_on} #{pane_current_command}' 2>/dev/null || true"

    /**
     * `#{pane_dead} #{pane_dead_status}` for every pane of session [name], one line each, e.g.
     * `1 3` for a pane whose shell exited non-zero (kept visible by `remain-on-exit failed`) and
     * `0 ` for one that lives; see [RemoteParsers.parseTmuxPaneDead]. All panes (`-s`, every
     * window), not only the active one: a split or second window may still run. The exact
     * `=name` target keeps a same-prefix session out of the answer, and the raw name is quoted,
     * never sanitised.
     */
    fun tmuxPaneDeadQuery(name: String): String =
        TMUX_PATH + "tmux list-panes -s -t ${tmuxExactTarget(name)} -F '#{pane_dead} #{pane_dead_status}' 2>/dev/null || true"

    /** Cursor position for an exact pane id, avoiding an active-pane change between side queries. */
    fun tmuxPaneCursorQuery(paneId: String): String {
        val safe = paneId.takeIf { it.matches(Regex("%\\d+")) } ?: "%0"
        return TMUX_PATH + "tmux display-message -p -t $safe '#{cursor_x} #{cursor_y}' 2>/dev/null || true"
    }

    /**
     * The VISIBLE screen with colours (no history, no -J join — literal rows). Control mode never
     * repaints on attach, so the client must paint the current pane content itself.
     */
    fun tmuxCaptureScreenCommand(name: String): String =
        TMUX_PATH + "tmux capture-pane -p -e -t ${tmuxPane(tmuxSafeName(name))} 2>/dev/null || true"

    /**
     * [tmuxCaptureScreenCommand] guarded on `#{alternate_on}`, for the REGULAR-attach pre-paint.
     *
     * While a full-screen TUI (Claude Code, vim, htop) owns the pane's alternate screen,
     * capture-pane returns that TUI's frame. Painting it into our NORMAL screen leaves the frame
     * sitting underneath once the TUI exits: tmux restores the shell screen with per-row `ESC[K`,
     * which erases only from the cursor column rightward, so every row longer than the new content
     * keeps a tail of TUI text. That is the "screen doesn't clear after exiting Claude" artifact.
     *
     * Empty output means "don't paint" — a regular attach makes tmux repaint the pane anyway, so
     * skipping costs nothing while the TUI is up. Same guard as [tmuxCaptureHistoryCommand].
     */
    fun tmuxCaptureScreenIfNoTuiCommand(name: String): String {
        val safe = tmuxPane(tmuxSafeName(name))
        return TMUX_PATH + "if [ \"\$(tmux display-message -p -t $safe '#{alternate_on}' 2>/dev/null)\" = 1 ]; " +
            "then :; else tmux capture-pane -p -e -t $safe 2>/dev/null; fi || true"
    }

    /** Visible screen for an exact pane id (control-mode atomic repaint). */
    fun tmuxCapturePaneScreenCommand(paneId: String): String {
        val safe = paneId.takeIf { it.matches(Regex("%\\d+")) } ?: "%0"
        return TMUX_PATH + "tmux capture-pane -p -e -t $safe 2>/dev/null || true"
    }

    fun tmuxHasSessionCommand(name: String): String =
        TMUX_PATH + tmuxExactSession(name) + " && echo yes || echo no"

    fun tmuxKillCommand(name: String): String =
        TMUX_PATH + tmuxExactSession(name) + " && tmux kill-session -t ${tmuxExactTarget(name)} 2>/dev/null"

    /**
     * Renames the session called exactly [oldName] to [newName]. The exact-name guard comes first,
     * as in [tmuxKillCommand], so a session that merely starts with [oldName] is never renamed by
     * mistake; when it is absent (killed elsewhere) the chain stops and nothing is renamed.
     * Both names are the raw host names, shell-quoted and targeted as `=<oldName>`: never put
     * through [tmuxSafeName], which stripped `my session` to the different session `mysession`
     * and renamed that one instead (U1-3). Callers confirm the rename landed by asking for
     * [newName] afterwards ([tmuxHasSessionCommand]).
     */
    fun tmuxRenameSessionCommand(oldName: String, newName: String): String =
        TMUX_PATH + tmuxExactSession(oldName) +
            " && tmux rename-session -t ${tmuxExactTarget(oldName)} ${shellQuote(newName)}"

    /** Printed by [broadcastTmuxStart] when the host has no tmux. */
    const val BROADCAST_NO_TMUX = "__OMNITERM_NO_TMUX__"
    private const val BROADCAST_STARTED = "__OMNITERM_STARTED__"
    /** The last line of [broadcastTmuxFollow] when the session ended without the command finishing. */
    const val BROADCAST_TMUX_GONE = "__OMNITERM_TMUX_GONE__"

    /** The tmux session a Fleet broadcast run [runId] uses on each host. */
    fun broadcastTmuxSession(runId: String) = "omniterm-bc-" + tmuxSafeName(runId)

    private fun broadcastFiles(runId: String) =
        "D=\"\$HOME/.cache/omniterm\"; F=\"\$D/broadcast-${tmuxSafeName(runId)}\"; "

    /**
     * Fleet broadcast's "Run in tmux": starts the script from [broadcastTmuxRunner], given on
     * stdin, in its own tmux session, so a dropped connection doesn't stop the command. Prints
     * [BROADCAST_NO_TMUX] when tmux is missing. Files that a run the app never came back for left
     * in ~/.cache/omniterm are removed after a day.
     */
    fun broadcastTmuxStart(runId: String): String =
        TMUX_PATH + "command -v tmux >/dev/null 2>&1 || { echo $BROADCAST_NO_TMUX; exit 0; }; " +
            "umask 077; " + broadcastFiles(runId) + "mkdir -p \"\$D\" || exit 1; " +
            "find \"\$D\" -name 'broadcast-*' -mtime +0 -exec rm -f {} + 2>/dev/null; " +
            "cat > \"\$F.sh\" && : > \"\$F.log\" && " +
            "tmux new-session -d -s ${broadcastTmuxSession(runId)} \"sh '\$F.sh'\" && echo $BROADCAST_STARTED"

    /** Whether [broadcastTmuxStart] printed that its session started. */
    fun broadcastTmuxStarted(output: String): Boolean = output.lineSequence().any { it.trim() == BROADCAST_STARTED }

    /**
     * What the run's tmux session executes: [command] in the user's shell, as a plain broadcast runs
     * it, shown in the pane and written to the log; in sh when it is the app's own ([userShell]
     * false). The exit status is published only once the log has every byte, and the session closes
     * when the command ends, so nothing lingers.
     */
    fun broadcastTmuxRunner(runId: String, command: String, userShell: Boolean = true): String =
        broadcastFiles(runId) + "\n" +
            "{ ${if (userShell) "\"\${SHELL:-/bin/sh}\"" else "sh"} -c ${shellQuote(command)}; echo \$? > \"\$F.code\"; } 2>&1 | tee -a \"\$F.log\"\n" +
            "mv -f \"\$F.code\" \"\$F.exit\"\n" +
            "tmux kill-session -t ${broadcastTmuxSession(runId)} 2>/dev/null\n"

    /**
     * Streams the run's log from the start until the command finishes, then exits with the
     * command's own status. Ends with [BROADCAST_TMUX_GONE] when the session is gone without the
     * command having finished (killed, or the host restarted) or there is nothing to follow.
     */
    fun broadcastTmuxFollow(runId: String): String {
        val safe = broadcastTmuxSession(runId)
        return TMUX_PATH + broadcastFiles(runId) +
            "[ -f \"\$F.log\" ] || { echo $BROADCAST_TMUX_GONE; exit 0; }; off=0; fin=; " +
            "while :; do [ -f \"\$F.exit\" ] && fin=1; " +
            "size=\$(wc -c < \"\$F.log\" | tr -d ' '); " +
            "if [ \"\$size\" -gt \"\$off\" ]; then tail -c +\$((off + 1)) \"\$F.log\" | head -c \$((size - off)); off=\$size; fi; " +
            "[ -n \"\$fin\" ] && exit \"\$(cat \"\$F.exit\")\"; " +
            tmuxExactSession(safe) + " || [ -f \"\$F.exit\" ] || { echo; echo $BROADCAST_TMUX_GONE; exit 0; }; " +
            "sleep 1; done"
    }

    /** Removes the run's files once the app has its result. */
    fun broadcastTmuxCleanup(runId: String): String =
        broadcastFiles(runId) + "rm -f \"\$F.sh\" \"\$F.log\" \"\$F.code\" \"\$F.exit\""

    /** Stop: ends the run's session, and the command in it, then removes its files. */
    fun broadcastTmuxStop(runId: String): String {
        val safe = broadcastTmuxSession(runId)
        return TMUX_PATH + "{ " + tmuxExactSession(safe) + " && tmux kill-session -t $safe 2>/dev/null; }; " +
            broadcastTmuxCleanup(runId)
    }

    /** Clear only the active pane's server-side history; the visible screen remains intact. */
    fun tmuxClearHistoryCommand(name: String): String =
        TMUX_PATH + "tmux clear-history -t ${tmuxPane(tmuxSafeName(name))} 2>/dev/null || true"

    /**
     * Dump the pane's scrollback history (colours preserved via -e, wrapped lines re-joined via
     * -J) so a re-attaching client can seed its local buffer with the real tmux history. `-E -1`
     * stops at the last history line ABOVE the visible screen — the attach repaint provides the
     * screen itself, so including it here would duplicate a screenful at the boundary. Fails
     * silently (empty output) when the session or history doesn't exist.
     *
     * Guarded on `#{alternate_on}`: while a full-screen TUI owns the pane's alternate screen,
     * capture-pane returns TUI frames instead of the primary screen's history (verified on tmux
     * 3.3a), which would seed/replace local scrollback with stale TUI junk. Empty output makes
     * callers keep their dirty flag armed and retry after the TUI exits.
     */
    fun tmuxCaptureHistoryCommand(name: String, maxLines: Int): String {
        val safe = tmuxPane(tmuxSafeName(name))
        val lines = maxLines.coerceIn(1_000, 50_000)
        return TMUX_PATH + "if [ \"\$(tmux display-message -p -t $safe '#{alternate_on}' 2>/dev/null)\" = 1 ]; " +
            "then :; else tmux capture-pane -p -e -J -S -$lines -E -1 -t $safe 2>/dev/null; fi || true"
    }

    /**
     * Exit copy-mode in [name]'s active pane (snaps it back to the live tail). Sent over a side
     * exec channel rather than typing the copy-mode cancel key into the PTY: if the pane already
     * left copy-mode (tmux exits it itself when wheel-scrolled back to the bottom), a typed `q`
     * would land at the shell prompt as a literal letter. Harmless no-op outside copy-mode.
     */
    fun tmuxExitCopyModeCommand(name: String): String {
        val safe = tmuxPane(tmuxSafeName(name))
        return TMUX_PATH + "tmux send-keys -X -t $safe cancel 2>/dev/null || true"
    }

    // ── tmux buffer / host clipboard ──────────────────────────────────────────────────────────
    // The buffer is server-global (the most recently added automatically named buffer), so
    // show-buffer and load-buffer take no pane target — `tmux show-buffer -t` is not a flag
    // (verified on tmux 3.6). The session name only gates the read/write on that exact session
    // still existing, like [tmuxKillCommand]; paste-buffer does take the pane target below.
    // Reads are framed with begin/end markers and capped one byte past the caller's 900_000-byte
    // clipboard limit (so an over-limit read is told apart from one that fit exactly), because the
    // exec transport itself caps its output too: a truncated reply loses the begin marker, and the
    // parser then refuses it instead of handing truncated text to the phone clipboard as success.

    /** Starts [tmuxShowBufferCommand]'s framed payload. */
    const val TMUX_BUFFER_BEGIN_MARKER = "__OMNITERM_TMUX_BUFFER_BEGIN__"
    /** Ends [tmuxShowBufferCommand]'s framed payload. */
    const val TMUX_BUFFER_END_MARKER = "__OMNITERM_TMUX_BUFFER_END__"
    /** Starts [hostClipboardReadCommand]'s framed payload. */
    const val HOST_CLIPBOARD_BEGIN_MARKER = "__OMNITERM_HOST_CLIPBOARD_BEGIN__"
    /** Ends [hostClipboardReadCommand]'s framed payload. */
    const val HOST_CLIPBOARD_END_MARKER = "__OMNITERM_HOST_CLIPBOARD_END__"
    /** Printed instead of a payload when no host clipboard tool answered. */
    const val HOST_CLIPBOARD_NONE_MARKER = "__OMNITERM_HOST_CLIPBOARD_NONE__"

    /** Bytes a remote clipboard read may return: the caller's 900_000-byte limit plus one. */
    const val REMOTE_CLIPBOARD_READ_CAP_BYTES = 900_001

    /**
     * The default tmux buffer of session [name], framed by [TMUX_BUFFER_BEGIN_MARKER] /
     * [TMUX_BUFFER_END_MARKER] and capped at [REMOTE_CLIPBOARD_READ_CAP_BYTES]. A missing session
     * or buffer frames an empty payload, which the caller treats as "empty", never as a copy.
     */
    fun tmuxShowBufferCommand(name: String): String {
        val safe = tmuxSafeName(name)
        return TMUX_PATH +
            "printf '%s\\n' '$TMUX_BUFFER_BEGIN_MARKER'; " +
            tmuxExactSession(safe) +
            " && tmux show-buffer 2>/dev/null | head -c $REMOTE_CLIPBOARD_READ_CAP_BYTES; " +
            "printf '\\n%s\\n' '$TMUX_BUFFER_END_MARKER'"
    }

    /**
     * Load stdin into the private named buffer [buffer]. The caller loads the exact text it
     * checked or previewed, so what is later pasted cannot be swapped by another client
     * setting the server-global default buffer in between. [tmuxPasteNamedBufferCommand]
     * pastes from it with `-d`, deleting it after use. Both are exact-session gated like
     * [tmuxKillCommand], and `-p` brackets the paste when the pane application asked for
     * bracketed paste, mirroring the phone-clipboard paste path. Deliberately not `|| true`
     * and stderr is kept: these are user actions, so a failure must reach the caller.
     */
    fun tmuxLoadNamedBufferCommand(name: String, buffer: String): String {
        val safe = tmuxSafeName(name)
        return TMUX_PATH + tmuxExactSession(safe) + " && tmux load-buffer -b ${tmuxSafeName(buffer)} -"
    }

    fun tmuxPasteNamedBufferCommand(name: String, buffer: String): String {
        val safe = tmuxSafeName(name)
        return TMUX_PATH + tmuxExactSession(safe) +
            " && tmux paste-buffer -d -p -b ${tmuxSafeName(buffer)} -t '=$safe:'"
    }

    /**
     * Set the default tmux buffer from stdin: the caller passes the text as the exec channel's
     * stdin (the `stdin` argument of the SSH transport's exec), never inside this command string.
     *
     * Stdin is the transport of choice because the SSH exec transport already supports it and
     * uses it for secrets: `SshTransport.exec` documents stdin as never appearing in the command
     * string, and JSch sets it on the exec channel in both the pooled and jump-host paths
     * (`JschSshTransport.execOnce` / `execOnceJumped`). That keeps up to 900_000 bytes of
     * clipboard text out of argv, shell audit logs and the `posixScript` octal escaping, and
     * needs no `base64` binary on the host. [tmuxSetBufferFromBase64Command] remains as the
     * fallback for a transport without stdin. With no [name] the buffer is set unconditionally
     * (buffers are server-global); with one, only while that exact session exists.
     */
    fun tmuxSetBufferCommand(name: String? = null): String {
        val gate = name?.let { tmuxExactSession(tmuxSafeName(it)) + " && " }.orEmpty()
        return TMUX_PATH + gate + "tmux load-buffer -"
    }

    /**
     * Fallback for [tmuxSetBufferCommand] on a transport without stdin: [base64] (built by the
     * caller from the text's UTF-8 bytes) is decoded straight into `tmux load-buffer -`, so the
     * text itself never appears in the command string. See [tmuxSetBufferCommand] for why the
     * stdin form is preferred where the transport offers it.
     */
    fun tmuxSetBufferFromBase64Command(base64: String, name: String? = null): String {
        val gate = name?.let { tmuxExactSession(tmuxSafeName(it)) + " && " }.orEmpty()
        return TMUX_PATH + gate + "printf %s ${shellQuote(base64)} | base64 -d | tmux load-buffer -"
    }

    /**
     * The host's own clipboard (not tmux's), framed like [tmuxShowBufferCommand]. Tools are
     * tried in order — `wl-paste --no-newline` (Wayland), `xclip -selection clipboard -o` (X11),
     * `xsel --clipboard --output` (X11), `pbpaste` (macOS) — and the first success wins; each
     * tool writes a temp file whose exit status decides, because a pipeline's status is `head`'s
     * and would hide a failing tool behind a successful cap. The winner's file is capped at
     * [REMOTE_CLIPBOARD_READ_CAP_BYTES]. An empty clipboard from a working tool frames an empty
     * payload (a valid, reportable result); only when every tool is missing or fails is
     * [HOST_CLIPBOARD_NONE_MARKER] printed instead, so "no tool" never reads as "empty".
     */
    fun hostClipboardReadCommand(): String =
        "PATH=\"\$PATH:$EXTRA_PATH\"; export PATH; " +
            "F=\$(mktemp 2>/dev/null) || F=\$(mktemp \"\${TMPDIR:-/tmp}/omniterm-clip.XXXXXX\" 2>/dev/null) || " +
            "F=\"\${TMPDIR:-/tmp}/omniterm-clip-\$\$\"; ok=0; " +
            "if command -v wl-paste >/dev/null 2>&1 && wl-paste --no-newline > \"\$F\" 2>/dev/null; then ok=1; " +
            "elif command -v xclip >/dev/null 2>&1 && xclip -selection clipboard -o > \"\$F\" 2>/dev/null; then ok=1; " +
            "elif command -v xsel >/dev/null 2>&1 && xsel --clipboard --output > \"\$F\" 2>/dev/null; then ok=1; " +
            "elif command -v pbpaste >/dev/null 2>&1 && pbpaste > \"\$F\" 2>/dev/null; then ok=1; fi; " +
            "printf '%s\\n' '$HOST_CLIPBOARD_BEGIN_MARKER'; " +
            "if [ \"\$ok\" = 1 ]; then head -c $REMOTE_CLIPBOARD_READ_CAP_BYTES \"\$F\"; " +
            "printf '\\n%s\\n' '$HOST_CLIPBOARD_END_MARKER'; " +
            "else printf '%s\\n' '$HOST_CLIPBOARD_NONE_MARKER'; fi; " +
            "rm -f \"\$F\""

    /** See [HostShell.PM_UPDATE_SECONDS]. */
    const val PM_UPDATE_SECONDS = HostShell.PM_UPDATE_SECONDS

    /** See [HostShell.PM_INSTALL_SECONDS]. */
    const val PM_INSTALL_SECONDS = HostShell.PM_INSTALL_SECONDS

    /**
     * Best-effort, distro-agnostic tmux install; see [HostTool.installCommand]. The sudo password,
     * when there is one, is fed via stdin to `sudo -S` by the caller (never interpolated into the
     * command string).
     */
    fun tmuxInstallCommand(withSudoPassword: Boolean = true): String = HostTool.Tmux.installCommand(withSudoPassword)

    private val WINDOWS_SHELL_ERRORS =
        listOf("not recognized", "CommandNotFound", "is not a valid statement separator", "ParserError")

    /** Normalise raw [OS_PROBE] output to a family token used to pick command/parse variants. */
    fun normaliseOs(raw: String): String {
        // cmd.exe answers `uname` with "not recognized"; Windows PowerShell 5.1 as the SSH shell
        // rejects the probe's `||` before running anything, so its first line is only "At line:1".
        // With Git's or MSYS2's tools on PATH, uname answers MINGW64_NT-10.0-26100 and the like,
        // but the shell is still cmd or PowerShell.
        if (raw.contains("Microsoft Windows", ignoreCase = true) ||
            WINDOWS_SHELL_ERRORS.any { raw.contains(it, ignoreCase = true) }
        ) return "Windows"
        // Scan every line, not only the first: a login banner, motd or shell error can precede the
        // token on some hosts/shells, and line 1 alone then picked the wrong command family.
        for (line in raw.lineSequence()) {
            val s = line.trim()
            if (s.isEmpty()) continue
            when {
                s.startsWith("FreeBSD", true) || s.startsWith("OpenBSD", true) ||
                    s.startsWith("NetBSD", true) || s.startsWith("DragonFly", true) -> return "FreeBSD"
                s.startsWith("Darwin", true) -> return "Darwin"
                s.startsWith("Linux", true) -> return "Linux"
                s.startsWith("Windows", true) || s.contains("_NT-", true) -> return "Windows"
            }
        }
        // Empty (missing @OS section) or unknown Unix-like → Linux, the safest superset.
        return "Linux"
    }

    /** Per-OS host-metrics probe. */
    fun metricsFor(os: String): String = when (normaliseOs(os)) {
        "FreeBSD" -> METRICS_BSD
        "Darwin" -> METRICS_DARWIN
        "Windows" -> METRICS_WINDOWS
        else -> METRICS
    }

    /** Per-OS process list (top by CPU). */
    fun processesFor(os: String): String = when (normaliseOs(os)) {
        "Windows" -> PROCESSES_WINDOWS
        "FreeBSD", "Darwin" -> PROCESSES_BSD
        else -> PROCESSES
    }

    /** Starts every section the process commands append after the list itself. */
    const val PROCESS_SECTION_PREFIX = "##OMNI-"
    const val PROCESS_SAMPLE_MARKER = "${PROCESS_SECTION_PREFIX}SAMPLE"
    /** Then the host's core count on its own line: `ps` counts one core as 100%, so the parser divides by it. */
    const val PROCESS_CORES_MARKER = "${PROCESS_SECTION_PREFIX}CORES"
    const val PROCESS_NVIDIA_MARKER = "${PROCESS_SECTION_PREFIX}NVIDIA"
    /**
     * NVIDIA's driver is loaded but nvidia-smi, the only source of its per-process use, is not
     * installed. Named apart from [PROCESS_NVIDIA_MARKER], which the parser finds by prefix.
     */
    const val PROCESS_NVIDIA_SMI_MISSING_MARKER = "${PROCESS_SECTION_PREFIX}SMI-MISSING"
    /** Rates a host has already worked out: "pid readBytesPerSecond writeBytesPerSecond". */
    const val PROCESS_RATES_MARKER = "${PROCESS_SECTION_PREFIX}RATES"
    /** Present when the host reports GPU use; then "pid busiestEnginePercent" lines. */
    const val PROCESS_GPU_MARKER = "${PROCESS_SECTION_PREFIX}GPU"

    // Linux: pid,user,%cpu,%mem,vsz,etime,stat,comm (etime adds per-process uptime). The `ps`
    // header line is dropped by the parser (non-numeric pid). BusyBox ps has no -eo, so fall back
    // to its plain 4-column output (PID USER TIME COMMAND), which the parser also understands.
    //
    // Then two samples, a second apart, of what the listed processes did meanwhile: disk bytes
    // from /proc/<pid>/io, and GPU use from the DRM fdinfo that the open drivers publish (engine
    // time from amdgpu, i915 and most others; engine cycles from Intel's xe). NVIDIA's own driver
    // publishes none, so `nvidia-smi pmon` answers for it, and where the driver is loaded without
    // nvidia-smi a marker says so, to offer installing it. A container sees the host's
    // /proc/driver/nvidia whether or not it was given the GPU, so the device node must be there too.
    // Another user's counters are unreadable
    // without root; grep skips those quietly and the parser reports them as unknown, not zero.
    // xargs keeps a process with thousands of descriptors under the argument limit.
    // See [RemoteParsers.parseProcessUsage].
    const val PROCESSES =
        OT_HELPER + PartialReads.LATE +
        "P=\$(LANG=C ps -eo pid,user,%cpu,%mem,vsz,etime,stat,comm 2>/dev/null | sort -k3 -rn | head -n 80); " +
        "[ -n \"\$P\" ] || P=\$(LANG=C ps w 2>/dev/null | head -n 80); printf '%s\\n' \"\$P\"; " +
        "echo '$PROCESS_CORES_MARKER'; { nproc || getconf _NPROCESSORS_ONLN; } 2>/dev/null; " +
        "D=''; for p in \$(printf '%s\\n' \"\$P\" | awk '{print \$1}'); do [ -d /proc/\$p ] && D=\"\$D /proc/\$p\"; done; " +
        "s(){ echo \"$PROCESS_SAMPLE_MARKER \$(date +%s%N 2>/dev/null)\"; [ -n \"\$D\" ] && " +
        "for d in \$D; do echo \$d/io; ls -d \$d/fdinfo/* 2>/dev/null; done | " +
        "xargs grep -H -E '^(read_bytes|write_bytes|drm-client-id|drm-pdev|drm-engine-[a-z0-9-]+|drm-(total-)?cycles-[a-z0-9-]+):' 2>/dev/null; }; " +
        "s; sleep 1; s; " +
        "if command -v nvidia-smi >/dev/null 2>&1; then echo '$PROCESS_NVIDIA_MARKER'; ot 10 nvidia-smi pmon -c 1 -s u 2>/dev/null; " +
        "if ot_late \$?; then echo '${PartialReads.MARKER} nvidia-smi did not answer within 10s, so GPU use is not shown.'; fi; " +
        "elif [ -e /proc/driver/nvidia/version ] && [ -e /dev/nvidiactl ]; then echo '$PROCESS_NVIDIA_SMI_MISSING_MARKER'; fi; true"

    // FreeBSD/macOS BSD ps: same 8 columns via -axo (keywords differ slightly).
    const val PROCESSES_BSD =
        "LANG=C ps -axo pid,user,pcpu,pmem,vsz,etime,state,comm 2>/dev/null | sort -k3 -rn | head -n 80; " +
        "echo '$PROCESS_CORES_MARKER'; { sysctl -n hw.ncpu || getconf _NPROCESSORS_ONLN; } 2>/dev/null"

    // Windows: emulate the same 8 space-separated columns (pid user %cpu %mem vsz etime stat comm),
    // sorted by CPU. ProcessName has no spaces so the simple split holds.
    //
    // Then the listed processes' I/O rates, which the performance counters already give per
    // second. Windows has no per-process disk-only counter short of a kernel trace, so these
    // count all of a process's I/O, as Task Manager's "I/O read/write bytes" columns do. Last,
    // when the GPU counters exist (Windows 10 1709 and later), each process's busiest engine, as
    // Task Manager's GPU column shows it. The counter classes are not translated, unlike
    // Get-Counter's paths, so this works on any display language.
    // See [RemoteParsers.parseProcessUsage].
    val PROCESSES_WINDOWS = powershell(
        "\$p = Get-CimInstance Win32_PerfFormattedData_PerfProc_Process | " +
            "Where-Object { \$_.IDProcess -ne 0 } | Sort-Object PercentProcessorTime -Descending | " +
            "Select-Object -First 80; \$p | ForEach-Object { \$_.IDProcess.ToString() + ' NA ' + " +
            "\$_.PercentProcessorTime + ' 0 ' + [int](\$_.WorkingSetPrivate/1024) + ' 00:00:00 R ' + \$_.Name }; " +
            "'$PROCESS_CORES_MARKER'; \$env:NUMBER_OF_PROCESSORS; " +
            "'$PROCESS_RATES_MARKER'; \$p | ForEach-Object { \$_.IDProcess.ToString() + ' ' + " +
            "\$_.IOReadBytesPersec + ' ' + \$_.IOWriteBytesPersec }; " +
            "try { \$g = Get-CimInstance Win32_PerfFormattedData_GPUPerformanceCounters_GPUEngine -ErrorAction Stop; " +
            "'$PROCESS_GPU_MARKER'; \$g | Group-Object { (\$_.Name -split '_')[1] } | ForEach-Object { " +
            "\$_.Name + ' ' + (\$_.Group | Measure-Object UtilizationPercentage -Maximum).Maximum } } catch { }",
    )

    // Detect the init system instead of assuming systemd: OpenRC hosts (Alpine, Gentoo) get
    // rc-status output (marked so the parser switches format); other inits return a marker the
    // UI can turn into an explanation instead of a silently blank tab.
    //
    // systemd's units and which of them start at boot are two questions: a wrong answer to either
    // is said beside the rows of the other.
    const val SERVICES =
        OT_HELPER + PartialReads.LATE +
        "if [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1; then " +
        "ot 15 systemctl list-units --type=service --all --no-pager --no-legend --plain; OT_C=\$?; " +
        "if ot_late \$OT_C; then echo '${PartialReads.MARKER} systemctl did not answer within 15s'; " +
        "else [ \$OT_C = 0 ] || echo \"${PartialReads.MARKER} systemctl could not list the services (exit \$OT_C)\"; " +
        "echo '---ENABLED---'; ot 15 systemctl list-unit-files --type=service --no-pager --no-legend --plain 2>/dev/null || " +
        "echo '${PartialReads.MARKER} systemctl did not say which services start at boot'; fi; " +
        "elif command -v rc-status >/dev/null 2>&1; then echo '---OPENRC---'; ot 15 rc-status -a 2>/dev/null; " +
        "if ot_late \$?; then echo '${PartialReads.MARKER} rc-status did not answer within 15s'; fi; " +
        "else echo '---NOSYSTEMD---'; fi"

    /**
     * Heads the service list of every host that is neither systemd nor OpenRC: one tab-separated
     * line per service of name, state (running/stopped/failed, or Windows' own), start-at-boot
     * (enabled/disabled, or Windows' start type) and description.
     */
    const val SERVICE_TABLE_MARKER = "---SERVICE-TABLE---"

    /**
     * OpenBSD's rcctl or the rc.d `service` of FreeBSD/NetBSD. Each `onestatus` is bounded: an rc
     * script is arbitrary shell, and one that hangs must not take the whole list with it.
     */
    const val SERVICES_BSD =
        OT_HELPER + PartialReads.LATE +
        "if command -v rcctl >/dev/null 2>&1; then echo '$SERVICE_TABLE_MARKER'; " +
        "on=\" \$(rcctl ls on 2>/dev/null | tr '\\n' ' ') \"; up=\" \$(rcctl ls started 2>/dev/null | tr '\\n' ' ') \"; " +
        "for svc in \$(rcctl ls all 2>/dev/null); do " +
        "case \"\$up\" in *\" \$svc \"*) s=running;; *) s=stopped;; esac; " +
        "case \"\$on\" in *\" \$svc \"*) e=enabled;; *) e=disabled;; esac; " +
        "printf '%s\\t%s\\t%s\\t\\n' \"\$svc\" \"\$s\" \"\$e\"; done; " +
        "elif command -v service >/dev/null 2>&1; then echo '$SERVICE_TABLE_MARKER'; " +
        "on=\" \$(service -e 2>/dev/null | sed 's|.*/||' | tr '\\n' ' ') \"; " +
        // Upper-case entries (FILESYSTEMS, LOGIN, …) are rcorder checkpoints, not services.
        "OT_L=; for svc in \$(service -l 2>/dev/null | grep -v '^[A-Z_]*\$'); do " +
        // Without root, a pidfile only root may read (cron's, syslogd's) makes a running service
        // answer "Permission denied … is not running"; its process says otherwise.
        "o=\$(ot 5 service \"\$svc\" onestatus 2>&1); OT_C=\$?; if [ \$OT_C = 0 ]; then s=running; " +
        "elif ot_late \$OT_C; then s=unknown; OT_L=\"\$OT_L\${OT_L:+, }\$svc\"; " +
        "elif [ \"\${o#*Permission denied}\" != \"\$o\" ] && pgrep -x \"\$svc\" >/dev/null 2>&1; then s=running; " +
        "else s=stopped; fi; " +
        "case \"\$on\" in *\" \$svc \"*) e=enabled;; *) e=disabled;; esac; " +
        "printf '%s\\t%s\\t%s\\t\\n' \"\$svc\" \"\$s\" \"\$e\"; done; " +
        "[ -z \"\$OT_L\" ] || echo \"${PartialReads.MARKER} did not answer within 5s: \$OT_L\"; " +
        "else echo '---NOSYSTEMD---'; fi"

    /**
     * launchd jobs in the domain the SSH user can manage without sudo: the system domain as root,
     * otherwise the user's GUI session (or the background `user/` domain when nobody is logged in
     * at the screen). [serviceAction] computes the same domain, so a listed job can be acted on.
     */
    private const val LAUNCHD_DOMAIN =
        "u=\$(id -u); if [ \"\$u\" = 0 ]; then d=system; else d=gui/\$u; launchctl print \"\$d\" >/dev/null 2>&1 || d=user/\$u; fi; "

    const val SERVICES_DARWIN =
        OT_HELPER + PartialReads.LATE + LAUNCHD_DOMAIN +
        "off=\" \$(launchctl print-disabled \"\$d\" 2>/dev/null | awk -F'\"' '/=> (true|disabled)/{print \$2}' | tr '\\n' ' ') \"; " +
        "echo '$SERVICE_TABLE_MARKER'; " +
        "OT_O=\$(ot 15 launchctl list 2>/dev/null); if ot_late \$?; then echo '${PartialReads.MARKER} launchctl did not answer within 15s'; fi; " +
        "[ -z \"\$OT_O\" ] || printf '%s\\n' \"\$OT_O\" | awk 'NR>1' | while IFS=\"\$(printf '\\t')\" read -r pid st label; do " +
        "if [ \"\$pid\" != - ]; then s=running; elif [ \"\$st\" = 0 ]; then s=stopped; else s=failed; fi; " +
        "case \"\$off\" in *\" \$label \"*) e=disabled;; *) e=enabled;; esac; " +
        "printf '%s\\t%s\\t%s\\t\\n' \"\$label\" \"\$s\" \"\$e\"; done"

    val SERVICES_WINDOWS = powershell(
        "'$SERVICE_TABLE_MARKER'; Get-Service | ForEach-Object { " +
            "\$_.Name + [char]9 + \$_.Status + [char]9 + \$_.StartType + [char]9 + \$_.DisplayName }",
    )

    /** Per-OS service list; [RemoteParsers.parseServices] reads every variant. */
    fun servicesFor(os: String): String = when (normaliseOs(os)) {
        "FreeBSD" -> SERVICES_BSD
        "Darwin" -> SERVICES_DARWIN
        "Windows" -> SERVICES_WINDOWS
        else -> SERVICES
    }

    /** How many of the newest log lines one Logs read asks for. */
    const val JOURNAL_LINES = 300

    /**
     * Host logs. `journalctl` only exists on systemd hosts, so fall through the same way [SERVICES]
     * does rather than returning silently-empty output on Alpine/OpenWrt/BSD/macOS: syslog-style
     * files, then OpenWrt's `logread`, then a marker the UI turns into an explanation.
     */
    fun journal(lines: Int = JOURNAL_LINES, os: String = "", unit: String? = null): String = if (!unit.isNullOrBlank()) {
        // One unit's entries: only journalctl can answer that (logread and a syslog file have no
        // unit concept), so no whole-host source is consulted under a unit filter.
        OT_HELPER +
            "if command -v journalctl >/dev/null 2>&1; then " +
            "ot 20 journalctl -u ${shellQuote(unit)} -n $lines --no-pager -o short-iso 2>/dev/null; " +
            "else echo '---NOJOURNAL---'; fi"
    } else when (normaliseOs(os)) {
        "Windows" -> journalWindows(lines)
        "Darwin" ->
            "log show --last 1h --style syslog 2>/dev/null | tail -n $lines || " +
                "echo '---NOLOGS---'"
        else ->
            // Each source is tried until one actually PRODUCES output, rather than stopping at the
            // first one that merely exists. A BusyBox host ships `logread` whether or not syslogd is
            // running, and when it is not, `logread` fails to stderr -- swallowed by 2>/dev/null --
            // and exits. The old `elif` chain stopped there, printed nothing, and never reached the
            // ---NOLOGS--- marker, so the Logs tab showed an empty pane with no explanation on most
            // containers. Found by running the Flutter port against a real Alpine host.
            OT_HELPER +
                "L=\"\"; " +
                "if command -v journalctl >/dev/null 2>&1; then " +
                "L=\$(ot 20 journalctl -n $lines --no-pager -o short-iso 2>/dev/null); fi; " +
                "if [ -z \"\$L\" ] && command -v logread >/dev/null 2>&1; then " +
                "L=\$(logread 2>/dev/null | tail -n $lines); fi; " +
                "if [ -z \"\$L\" ] && [ -r /var/log/messages ]; then " +
                "L=\$(tail -n $lines /var/log/messages 2>/dev/null); fi; " +
                "if [ -z \"\$L\" ] && [ -r /var/log/syslog ]; then " +
                "L=\$(tail -n $lines /var/log/syslog 2>/dev/null); fi; " +
                "if [ -z \"\$L\" ]; then echo '---NOLOGS---'; else printf '%s\\n' \"\$L\"; fi"
    }

    private fun journalWindows(lines: Int) = powershell(
        "Get-WinEvent -LogName System -MaxEvents $lines | " +
            "ForEach-Object { \$_.TimeCreated.ToString('yyyy-MM-ddTHH:mm:ssK') + ' ' + " +
            "\$_.ProviderName + ': ' + \$_.Message }",
    )

    /**
     * Wrap a command so it runs under sudo. When [sudoPassword] is non-blank we use `sudo -S`,
     * which reads the password from the exec channel's stdin — the caller must pass
     * [sudoStdin] of the same password to the transport so the password NEVER appears in the
     * command string (and therefore never in `ps`, auditd execve records, or sshd debug logs).
     * Otherwise we fall back to the non-interactive `sudo -n` behaviour. The password is never
     * echoed back: `-p ''` suppresses the prompt. Caller passes the command WITHOUT a leading
     * `sudo`.
     */
    fun sudoWrap(cmd: String, sudoPassword: String): String =
        if (sudoPassword.isNotBlank()) {
            "sudo -S -p '' $cmd 2>&1"
        } else {
            "sudo -n $cmd 2>&1"
        }

    /**
     * Run a whole shell [script] under sudo. Unlike [sudoWrap] (which only elevates the first
     * command — `sudo a && b` runs `b` as the normal user), this elevates the entire script via
     * `sudo sh -c '<script>'`, so chained operations (`cp … && rm …`) all run as root. Used by the
     * SFTP "sudo mode" for copy/move/delete/mkdir/rename and for reading/writing protected files.
     * As with [sudoWrap], the password travels via [sudoStdin], not the command string.
     */
    fun sudoShWrap(script: String, sudoPassword: String): String =
        if (sudoPassword.isNotBlank()) {
            "sudo -S -p '' sh -c ${shellQuote(script)} 2>&1"
        } else {
            "sudo -n sh -c ${shellQuote(script)} 2>&1"
        }

    /**
     * The stdin payload that pairs with [sudoWrap]/[sudoShWrap]: the sudo password plus the
     * newline `sudo -S` waits for, or null when no password is configured (NOPASSWD hosts).
     * None of the wrapped scripts read stdin themselves, so the line is consumed only by sudo.
     */
    /**
     * Reads a file as root, with a marker separating sudo's own output from the file's.
     *
     * On sudo's first use in a session it prints its lecture, and `sudoShWrap` merges stderr into
     * stdout -- so without this the lecture is prepended to the file, lands in the editor, and is
     * written back on save. The marker also distinguishes an empty file from a refusal: no marker
     * means sudo said no, and the raw output is the explanation.
     */
    fun sudoReadCommand(path: String, sudoPassword: String): String =
        sudoShWrap("printf '%s\\n' '$SUDO_OUTPUT_MARKER'; cat -- ${shellQuote(path)}", sudoPassword)

    fun sudoStdin(sudoPassword: String): String? =
        if (sudoPassword.isNotBlank()) sudoPassword + "\n" else null

    fun serviceAction(name: String, action: String, sudoPassword: String = "", os: String = ""): String {
        val quotedName = shellQuote(name)
        when (normaliseOs(os)) {
            "Windows" -> return windowsServiceAction(name, action)
            "Darwin" -> return darwinServiceAction(quotedName, action)
            "FreeBSD" -> return sudoShWrap(bsdServiceScript(quotedName, action), sudoPassword)
        }
        val openRc = when (action) {
            "start", "stop", "restart", "status" -> "rc-service $quotedName $action"
            "enable" -> "rc-update add $quotedName default"
            "disable" -> "rc-update delete $quotedName -a"
            else -> "rc-service $quotedName $action"
        }
        val script =
            "if [ -d /run/systemd/system ] && command -v systemctl >/dev/null 2>&1; then systemctl $action $quotedName; " +
            "elif command -v rc-service >/dev/null 2>&1; then $openRc; " +
            "else echo 'No supported service manager found' >&2; exit 1; fi"
        return sudoShWrap(script, sudoPassword)
    }

    /** False where [serviceAction] runs without sudo, so no password is sent along with it. */
    fun serviceActionUsesSudo(os: String): Boolean = normaliseOs(os) !in setOf("Windows", "Darwin")

    private fun bsdServiceScript(quotedName: String, action: String): String {
        // `onestart` and friends work whether or not rc.conf enables the service, as the Start
        // button must; `service X enable` (FreeBSD 12+) finds the service's own rcvar.
        val rc = if (action in setOf("start", "stop", "restart", "status")) "one$action" else action
        val rcctl = if (action == "status") "check" else action
        return "if command -v rcctl >/dev/null 2>&1; then rcctl $rcctl $quotedName; " +
            "elif command -v service >/dev/null 2>&1; then service $quotedName $rc; " +
            "else echo 'No supported service manager found' >&2; exit 1; fi"
    }

    /** Acts in the same launchd domain [SERVICES_DARWIN] listed, which is why it needs no sudo. */
    private fun darwinServiceAction(quotedName: String, action: String): String {
        val verb = when (action) {
            "start" -> "kickstart"
            "restart" -> "kickstart -k"
            "stop" -> "kill TERM"
            "enable", "disable" -> action
            else -> "print"
        }
        return LAUNCHD_DOMAIN + "launchctl $verb \"\$d\"/$quotedName 2>&1"
    }

    private fun windowsServiceAction(name: String, action: String): String {
        // A single-quoted PowerShell string, whose only special character is the quote itself.
        val n = "'" + name.replace("'", "''") + "'"
        val ps = when (action) {
            "start" -> "Start-Service -Name $n"
            "stop" -> "Stop-Service -Name $n -Force"
            "restart" -> "Restart-Service -Name $n -Force"
            "enable" -> "Set-Service -Name $n -StartupType Automatic"
            "disable" -> "Set-Service -Name $n -StartupType Disabled"
            else -> "Get-Service -Name $n"
        }
        return powershell(ps)
    }

    /**
     * Reboot the host: try sudo first, then the bare command (already root / NOPASSWD wrappers).
     * BSD and macOS use `shutdown -r now`, because their `reboot` skips the shutdown scripts.
     */
    fun reboot(sudoPassword: String = "", os: String = ""): String = hostPower(HostPowerAction.Reboot, sudoPassword, os)

    /** Shut the host down, in the same sudo-then-bare form as [reboot]. */
    fun powerOff(sudoPassword: String = "", os: String = ""): String = hostPower(HostPowerAction.ShutDown, sudoPassword, os)

    /** What [reboot] runs, as the confirmation names it. */
    fun rebootLabel(os: String): String = hostPowerLabel(HostPowerAction.Reboot, os)

    /** What [powerOff] runs, as the confirmation names it. */
    fun powerOffLabel(os: String): String = hostPowerLabel(HostPowerAction.ShutDown, os)

    fun rebootUsesSudo(os: String): Boolean = hasSudo(os)

    /** Whether a host with this [os] has sudo at all: Windows does not. */
    fun hasSudo(os: String): Boolean = normaliseOs(os) != "Windows"

    /**
     * What sudo itself said when it refused to run a command, or null when it ran it: no password
     * where one is needed, a wrong one, or a login that may not use sudo. Anything sudo has to say
     * comes before the command's own output, so only the first lines are read, and a command that
     * prints "permission denied" of its own is not taken for a refusal. The lecture sudo gives a
     * login until its first right password is not counted: it is longer than those lines.
     */
    fun sudoRefusal(output: String): String? =
        output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && SUDO_LECTURE.none(it::startsWith) }.take(4).firstOrNull { line ->
            line.startsWith("sudo:") || line.startsWith("Sorry, try again") || SUDO_REFUSALS.any { line.contains(it, ignoreCase = true) }
        }

    private val SUDO_LECTURE = listOf(
        "We trust you have received the usual lecture", "Administrator. It usually boils down",
        "#1) Respect the privacy", "#2) Think before you type", "#3) With great power",
        "For security reasons, the password you type",
    )

    private val SUDO_REFUSALS = listOf("a password is required", "incorrect password", "is not in the sudoers", "not allowed to run sudo")

    /** Starts the line a [sudoInstallFile] script prints once the file is in place, before its path. */
    const val SUDO_PUSHED_MARKER = "omniterm_pushed"
    private const val SUDO_PUSH_NO_FOLDER = "omniterm_push_no_folder"
    private const val SUDO_PUSH_UNRESOLVED_LINK = "omniterm_push_unresolved_link"

    /**
     * The script, for [sudoShWrap], that puts a file the login uploaded to [stage] at [dest] as
     * root: a Fleet push to a folder the login may not write to. A [dest] that is a folder gets the
     * file inside it as [fileName]. A [dest] that is a symlink is resolved to its target first,
     * so the target is replaced and the link stays; a link the host cannot resolve (readlink -f
     * missing or failing) is refused with [sudoPushUnresolvedLink]'s marker and exit 5, never
     * replaced by a regular file. The file is completed beside its destination
     * and moved over it in one step, so a failure never leaves half a file, and it takes the
     * owner and permissions of the file it replaces. [stage] is removed either way. The
     * beside-destination temp carries the
     * ".omniterm-part-" staging marker, so if the app or host dies mid-install the listing janitor
     * (which sweeps only marked staging files) can reclaim it on a later visit instead of it
     * sitting beside the destination forever.
     */
    fun sudoInstallFile(stage: String, dest: String, fileName: String): String =
        "s=${shellQuote(stage)}; d=${shellQuote(dest)}; trap 'rm -f -- \"\$s\"' EXIT; " +
            "if [ -d \"\$d\" ]; then d=\"\${d%/}/\"${shellQuote(fileName)}; fi; " +
            "if [ -L \"\$d\" ]; then r=\$(readlink -f -- \"\$d\" 2>/dev/null); " +
            "[ -n \"\$r\" ] || { echo \"$SUDO_PUSH_UNRESOLVED_LINK \$d\"; exit 5; }; d=\"\$r\"; fi; " +
            "p=\$(dirname \"\$d\"); " +
            "[ -d \"\$p\" ] || { echo \"$SUDO_PUSH_NO_FOLDER \$p\"; exit 3; }; " +
            "t=\"\$p/.omniterm-push-\$\$.omniterm-part-\$\$.part\"; " +
            "if [ -f \"\$d\" ]; then cp -p -- \"\$d\" \"\$t\" || { rm -f -- \"\$t\"; exit 4; }; fi; " +
            "{ cat -- \"\$s\" > \"\$t\" && mv -f -- \"\$t\" \"\$d\"; } || { rm -f -- \"\$t\"; exit 4; }; " +
            "printf '%s %s\\n' '$SUDO_PUSHED_MARKER' \"\$d\""

    /** Where a [sudoInstallFile] script put the file, from its [output]; null when it did not. */
    fun sudoPushedPath(output: String): String? =
        output.lineSequence().firstOrNull { it.startsWith("$SUDO_PUSHED_MARKER ") }?.removePrefix("$SUDO_PUSHED_MARKER ")?.trim()?.takeIf { it.isNotEmpty() }

    /** The symlink a [sudoInstallFile] script could not resolve and so left alone, from its [output]. */
    fun sudoPushUnresolvedLink(output: String): String? =
        output.lineSequence().firstOrNull { it.startsWith("$SUDO_PUSH_UNRESOLVED_LINK ") }?.removePrefix("$SUDO_PUSH_UNRESOLVED_LINK ")?.trim()

    /** The folder a [sudoInstallFile] script found missing, from its [output]; null when it was there. */
    fun sudoPushMissingFolder(output: String): String? =
        output.lineSequence().firstOrNull { it.startsWith("$SUDO_PUSH_NO_FOLDER ") }?.removePrefix("$SUDO_PUSH_NO_FOLDER ")?.trim()

    private enum class HostPowerAction { Reboot, ShutDown }

    private fun hostPower(action: HostPowerAction, sudoPassword: String, os: String): String {
        val command = hostPowerCommand(action, os)
        if (normaliseOs(os) == "Windows") return "$command 2>&1"
        return "${sudoWrap(command, sudoPassword)} || $command 2>&1"
    }

    private fun hostPowerLabel(action: HostPowerAction, os: String): String {
        val command = hostPowerCommand(action, os)
        return if (normaliseOs(os) == "Windows") command else "sudo $command"
    }

    private fun hostPowerCommand(action: HostPowerAction, os: String): String = when (normaliseOs(os)) {
        "Windows" -> if (action == HostPowerAction.Reboot) "shutdown /r /t 0" else "shutdown /s /t 0"
        "FreeBSD" -> if (action == HostPowerAction.Reboot) "shutdown -r now" else "shutdown -p now"
        "Darwin" -> if (action == HostPowerAction.Reboot) "shutdown -r now" else "shutdown -h now"
        else -> if (action == HostPowerAction.Reboot) "reboot" else "poweroff"
    }

    /**
     * End process [pid]: [signal] 15 asks it to exit and 9 forces it. Windows has no signals, so
     * those become taskkill and taskkill /F.
     */
    fun killProcess(pid: Int, signal: Int, os: String): String =
        if (normaliseOs(os) == "Windows") "taskkill /PID $pid" + (if (signal == 9) " /F" else "")
        else "kill -$signal $pid"

    /**
     * False for Windows: cron, tmux, sudo, the container commands and Files' search, archives,
     * folder sizes and same-host paste are all Unix shell scripts it cannot run.
     */
    fun hasUnixShell(os: String): Boolean = normaliseOs(os) != "Windows"

    /** The Fleet screen's one-tap checks. */
    enum class QuickCheck(val label: String) { Uptime("Uptime"), Disk("DF"), Processes("PS") }

    fun quickCheck(check: QuickCheck, os: String): String = if (normaliseOs(os) == "Windows") {
        val ps = when (check) {
            QuickCheck.Uptime ->
                "(Get-Date) - (Get-CimInstance Win32_OperatingSystem).LastBootUpTime | Format-Table Days,Hours,Minutes -AutoSize"
            QuickCheck.Disk ->
                "Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=3' | Format-Table DeviceID," +
                    "@{n='Size GB';e={[math]::Round(\$_.Size/1GB,1)}},@{n='Free GB';e={[math]::Round(\$_.FreeSpace/1GB,1)}} -AutoSize"
            QuickCheck.Processes ->
                "Get-Process | Sort-Object CPU -Descending | Select-Object -First 5 | Format-Table Id,ProcessName,CPU,WS -AutoSize"
        }
        powershell(ps)
    } else {
        when (check) {
            QuickCheck.Uptime -> "uptime"
            // Bounded, with only local storage when a dead network mount blocks `df`.
            QuickCheck.Disk -> OT_HELPER + PartialReads.STORAGE + "ot_space"
            QuickCheck.Processes -> "ps aux | head -5"
        }
    }

    fun dockerAction(id: String, action: String, runtime: String = ""): String {
        val cr = runtimeCommand(runtime)
        val verb = when (action) {
            "remove" -> "rm -f"
            else -> action // start | stop | restart | pause | unpause
        }
        return "$cr $verb ${shellQuote(id)} 2>&1"
    }

    /** Existing replicas can be managed even after the Compose definition has been deleted. */
    fun dockerContainersAction(ids: List<String>, action: String, runtime: String): String {
        require(action in setOf("start", "stop", "restart", "pause", "unpause", "remove")) { "Unsupported container action" }
        val targets = ids.filter(String::isNotBlank).distinct()
        require(targets.isNotEmpty()) { "No container IDs" }
        val verb = if (action == "remove") "rm -f" else action
        return "${runtimeCommand(runtime)} $verb ${targets.joinToString(" ", transform = ::shellQuote)} 2>&1"
    }

    /**
     * What Remove on one Containers → Images row removes: that row's `repository:tag` only, so an
     * image goes only with its last tag. A row with no tag (`<none>`) names its image by ID.
     */
    fun dockerImageRemoveTarget(image: SimDockerImage): String =
        if (image.repository == "<none>" || image.tag == "<none>") image.id else "${image.repository}:${image.tag}"

    /**
     * Removes [images] (Images rows, Docker or Podman) as [dockerImageRemoveTarget] names each, in
     * one command. Not forced: Docker and Podman refuse to remove an image a container uses, and the
     * app then names those containers ([dockerImageUsers]) and asks again before [force].
     */
    fun dockerImagesRemove(images: List<SimDockerImage>, force: Boolean = false): String {
        val rows = images.distinctBy { it.runtime to dockerImageRemoveTarget(it) }
        require(rows.isNotEmpty()) { "No images" }
        val verb = if (force) "rmi -f" else "rmi"
        return rows.joinToString("; ") { "${runtimeCommand(it.runtime)} $verb ${shellQuote(dockerImageRemoveTarget(it))} 2>&1" }
    }

    /**
     * For each of [volumes], [IMAGE_LEFT_MARK] with its index, then each container that uses it, as
     * `name (status)`; read by [RemoteParsers.parseImageUsers]. No mark: the runtime could not say.
     * Status, not State: Docker before 20.10 has no State column and would answer nothing.
     */
    fun dockerVolumeUsers(volumes: List<SimDockerVolume>): String = volumes.mapIndexed { index, volume ->
        "if ot_users=\$(${runtimeCommand(volume.runtime)} ps -a --filter ${shellQuote("volume=${volume.name}")} " +
            "--format '{{.Names}} ({{.Status}})' 2>/dev/null); then " +
            "printf '%s\\n' '$IMAGE_LEFT_MARK$index' \"\$ot_users\"; fi"
    }.joinToString("; ")

    /** Marks each of [dockerImageUsers]'s rows still on the host; see [RemoteParsers.parseImageUsers]. */
    const val IMAGE_LEFT_MARK = "---OMNITERM-IMAGE-LEFT---"

    /**
     * After a removal, for each of [images] whose target is still on the host: [IMAGE_LEFT_MARK]
     * with the row's index, then each container made from its image, as `name (state)`.
     */
    fun dockerImageUsers(images: List<SimDockerImage>): String = images.mapIndexed { index, image ->
        val cr = runtimeCommand(image.runtime)
        // By the image's full ID, without `sha256:`: the list holds 12 characters of it, which
        // Docker's `ancestor` filter resolves and Podman's compares whole.
        "if ot_id=\$($cr image inspect --format '{{.Id}}' ${shellQuote(dockerImageRemoveTarget(image))} 2>/dev/null); then " +
            "printf '%s\\n' '$IMAGE_LEFT_MARK$index'; " +
            "$cr ps -a --filter \"ancestor=\${ot_id#sha256:}\" --format '{{.Names}} ({{.State}})' 2>/dev/null; fi"
    }.joinToString("; ")

    /**
     * Removes the volume [name]. Never forced: `podman volume rm --force` first removes the containers
     * that use the volume, while without it Docker and Podman both refuse a volume in use. A volume
     * that is already gone is reported as that, not as an error of the runtime.
     */
    fun dockerVolumeRemove(name: String, runtime: String = ""): String =
        "if ot_out=\$(${runtimeCommand(runtime)} volume rm ${shellQuote(name)} 2>&1); then printf '%s\\n' \"\$ot_out\"; " +
            "else case \"\$ot_out\" in *[Nn]'o such volume'*) " +
            "printf '%s\\n' ${shellQuote("Volume $name is already gone. Nothing was removed.")} ;; " +
            "*) printf '%s\\n' \"\$ot_out\"; false ;; esac; fi"

    fun dockerNetworkAction(id: String, action: String, runtime: String = ""): String {
        val cr = runtimeCommand(runtime)
        val verb = when (action) {
            "remove" -> "network rm"
            else -> action
        }
        return "$cr $verb ${shellQuote(id)} 2>&1"
    }

    /**
     * [runtime] prune for each usable runtime, like [DOCKER_PS]'s found flag: with neither Docker
     * nor Podman answering `ps`, say so and fail instead of an empty success the user reads as
     * "pruned".
     */
    private fun pruneCommand(runtime: String, args: String) =
        OT_HELPER +
        "found=0; " +
        "{ command -v docker >/dev/null 2>&1 && ot 10 docker ps >/dev/null 2>&1 && { found=1; docker $runtime $args; }; true; } 2>&1; " +
        "{ command -v podman >/dev/null 2>&1 && ot 10 podman ps >/dev/null 2>&1 && { found=1; podman $runtime $args; }; true; } 2>&1; " +
        "if [ \"\$found\" = 0 ]; then echo '$NO_CONTAINER_RUNTIME' >&2; exit 1; fi"

    fun dockerPruneImages() = pruneCommand("image", "prune -a -f")

    // `volume prune -f` removes only anonymous unused volumes on current Docker and Podman.
    // `-a/--all` prunes unused named volumes too, matching the UI's "unused volumes" wording.
    fun dockerPruneVolumes() = pruneCommand("volume", "prune -a -f")

    fun dockerPruneNetworks() = pruneCommand("network", "prune -f")

    fun dockerLogs(id: String, runtime: String = "") = "${runtimeCommand(runtime)} logs --tail 200 ${shellQuote(id)} 2>&1"

    /**
     * One-shot resource stats for a single container. `--no-stream` prints one sample and exits;
     * the tab-separated format keeps parsing trivial (CPU%, mem usage/limit, mem%, net I/O, block I/O, PIDs).
     */
    fun dockerFollowLogs(id: String, runtime: String = "") = "${runtimeCommand(runtime)} logs -f --tail 200 ${shellQuote(id)} 2>&1"

    fun dockerStats(id: String, runtime: String = ""): String =
        "${runtimeCommand(runtime)} stats --no-stream --format " +
            "'{{.CPUPerc}}\\t{{.MemUsage}}\\t{{.MemPerc}}\\t{{.NetIO}}\\t{{.BlockIO}}\\t{{.PIDs}}' ${shellQuote(id)} 2>&1; " +
            // The runtime counts one core as 100%; the host's core count turns it into a machine share
            // ([RemoteParsers.formatContainerStats]).
            "echo '$PROCESS_CORES_MARKER'; { nproc || getconf _NPROCESSORS_ONLN; } 2>/dev/null"

    /**
     * The shell to start inside a container: bash where the image has it, sh where it does not.
     * `exec bash || exec sh` never reached sh, because a shell exits when exec cannot find its
     * program, so no shell opened in a container without bash (Alpine images among them).
     */
    const val CONTAINER_SHELL_SCRIPT = "command -v bash >/dev/null 2>&1 && exec bash || exec sh"
    const val CONTAINER_SHELL = "sh -c '$CONTAINER_SHELL_SCRIPT'"

    /**
     * The command to run inside the terminal to exec an interactive shell in a container. Runs as
     * the container's default user; the terminal PTY drives it interactively.
     */
    fun dockerExecShell(id: String, runtime: String = ""): String =
        "${runtimeCommand(runtime)} exec -it ${shellQuote(id)} $CONTAINER_SHELL"

    // ── Archive create / extract over the SFTP host's shell ──

    /**
     * Create [archiveName] inside [dir] from [entries] (names relative to [dir]). [format] is one of
     * "zip", "tar.gz", "tar", "7z". `cd` into the dir first so stored paths stay relative. For zip we
     * recurse (-r); tar handles dirs natively. 7z needs a 7-Zip binary on the host (7z/7zz/7za are
     * tried in turn); its stdout chatter is suppressed so success stays quiet like zip/tar. RAR
     * creation is deliberately absent — the `rar` compressor is proprietary and almost never
     * installed. Combined stderr is returned.
     */
    fun archiveCreate(dir: String, archiveName: String, entries: List<String>, format: String): String {
        val names = entries.joinToString(" ") { shellQuote(asPath(it)) }
        val out = shellQuote(asPath(archiveName, isArchive = true))
        val body = when (format) {
            "zip" -> "zip -r -q $out $names"
            "tar" -> "tar -cf $out $names"
            "7z" -> sevenZipInvocation("a -y $out $names")
            else -> "tar -czf $out $names"   // tar.gz default
        }
        return "cd ${shellQuote(dir)} && $body 2>&1"
    }

    /**
     * [name] as archive tools can only read it: as a file. A file may be called
     * `--checkpoint-action=exec=…` (tar runs that) or `@list` (7-Zip reads names from it), and tar
     * takes an [isArchive] name with a colon for a file on another host. `./` in front stops all three.
     */
    private fun asPath(name: String, isArchive: Boolean = false): String =
        if (name.startsWith("-") || name.startsWith("@") || (isArchive && ':' in name && !name.startsWith("/"))) "./$name" else name

    /** Run the first available 7-Zip binary with [args], or fail with a clear stderr message. */
    private fun sevenZipInvocation(args: String, quiet: Boolean = true): String {
        val redirect = if (quiet) " >/dev/null" else ""
        return "if command -v 7z >/dev/null 2>&1; then 7z $args$redirect; " +
            "elif command -v 7zz >/dev/null 2>&1; then 7zz $args$redirect; " +
            "elif command -v 7za >/dev/null 2>&1; then 7za $args$redirect; " +
            "else echo '7-Zip is not installed on the host' >&2; false; fi"
    }

    /** Starts each line of [folderSizes]: this, then `<index> <KiB, or nothing> <du's exit code>`. */
    const val FOLDER_SIZE_MARKER = "omniterm_size "

    // One command line holds only so much, and these names are quoted again on the way to the host.
    private const val FOLDER_SIZE_SCRIPT_CHARS = 16_000

    /**
     * Scripts that measure [paths] on disk one after the other, printing each size as soon as it is
     * known (see [FolderSizeReader]). More than one script only for a very long list.
     *
     * Disks and shares mounted inside a folder count: they are part of what it holds, and leaving them
     * out would report a media folder as empty. [seconds] bounds each folder, so a mount that hangs
     * costs one size only.
     */
    fun folderSizes(paths: List<String>, seconds: Int): List<String> {
        val scripts = mutableListOf<StringBuilder>()
        paths.forEachIndexed { index, path ->
            if (scripts.isEmpty() || scripts.last().length > FOLDER_SIZE_SCRIPT_CHARS) {
                scripts += StringBuilder(OT_HELPER).append(
                    "sz(){ k=\$(ot $seconds du -sk -- \"\$2\" 2>/dev/null); r=\$?; " +
                        "printf '$FOLDER_SIZE_MARKER%s %s %s\\n' \"\$1\" \"\${k%%[!0-9]*}\" \"\$r\"; }",
                )
            }
            scripts.last().append("; sz $index ${shellQuote(path)}")
        }
        return scripts.map { it.toString() }
    }

    /**
     * Extract [archiveName] (in [dir]) into a subfolder of the same name (minus extension) so a
     * messy archive can't scatter files across the current folder. Auto-detects by extension.
     * zip/tar variants use tools present on virtually every host; .7z and .rar depend on optional
     * tools (7z/7zz/7za, unrar with a bsdtar fallback) and fail with a clear message when absent.
     */
    fun archiveExtract(dir: String, archiveName: String): String {
        val base = archiveName
            .removeSuffix(".zip").removeSuffix(".tar.gz").removeSuffix(".tgz")
            .removeSuffix(".tar.bz2").removeSuffix(".tbz2")
            .removeSuffix(".tar.xz").removeSuffix(".txz")
            .removeSuffix(".7z").removeSuffix(".rar").removeSuffix(".tar")
            // "...zip" would leave "..", the folder above, and "A.ZIP" the archive's own name.
            .let { if (it in setOf("", ".", "..", archiveName)) "${archiveName}_extracted" else it }
        val a = shellQuote(asPath(archiveName, isArchive = true))
        val destQuoted = shellQuote(asPath(base))
        val lower = archiveName.lowercase()
        val extract = when {
            lower.endsWith(".zip") -> "unzip -o -q $a -d $destQuoted"
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "tar -xzf $a -C $destQuoted"
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") -> "tar -xjf $a -C $destQuoted"
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> "tar -xJf $a -C $destQuoted"
            lower.endsWith(".tar") -> "tar -xf $a -C $destQuoted"
            lower.endsWith(".7z") -> sevenZipInvocation("x -y -o$destQuoted $a")
            lower.endsWith(".rar") ->
                "if command -v unrar >/dev/null 2>&1; then unrar x -o+ $a $destQuoted/ >/dev/null; " +
                    "elif command -v bsdtar >/dev/null 2>&1; then bsdtar -xf $a -C $destQuoted; " +
                    "else echo 'unrar (or bsdtar) is not installed on the host' >&2; false; fi"
            else -> "echo 'Unsupported archive type' >&2; false"
        }
        // Fail closed on a pre-planted symlink at the destination: `mkdir -p` accepts an
        // existing symlink-to-directory and every extraction tool would then write THROUGH it,
        // outside [dir]. A real pre-existing folder still extracts into (merge/overwrite), as
        // before; answering with the refusal names the hazard instead of following it.
        val destGuard = "if [ -L $destQuoted ]; then " +
            "echo 'Extraction destination is a symbolic link — refusing to extract through it' >&2; exit 1; fi"
        return "cd ${shellQuote(dir)} && $destGuard && mkdir -p $destQuoted && $extract 2>&1"
    }

    /** One entry of an archive listing ([archiveListCommand] output, parsed by [parseArchiveList]). */
    data class ArchiveEntry(val name: String, val isLink: Boolean = false)

    /** Sentinels framing an [archiveListCommand]'s listing, so a failed listing is never read as an empty archive. */
    const val ARCHIVE_LIST_BEGIN = "__OT_ARCHIVE_LIST_BEGIN__"
    const val ARCHIVE_LIST_END = "__OT_ARCHIVE_LIST_END__"
    const val ARCHIVE_LIST_FAILED = "__OT_ARCHIVE_LIST_FAILED__"

    /** Prefix a listing line with this when the entry it came from is a symbolic/hard link. */
    private const val ARCHIVE_LINK_PREFIX = "__OT_LINK__\t"

    /**
     * List [archiveName]'s entries (in [dir]) without extracting anything: names one per line,
     * with any link entries also emitted as [ARCHIVE_LINK_PREFIX] lines. Framed by the
     * [ARCHIVE_LIST_BEGIN]/[ARCHIVE_LIST_END] sentinels (or [ARCHIVE_LIST_FAILED] when no listing
     * tool succeeds), so the caller can tell "empty archive" from "could not check this archive".
     * Refusing to extract an unchecked archive is the point: an entry named `/etc/cron.d/x` or
     * `../../x`, or a symlink entry a later entry writes through, must be seen here, before any
     * bytes land — the extraction tools' own path handling varies by build.
     */
    fun archiveListCommand(dir: String, archiveName: String): String {
        val a = shellQuote(asPath(archiveName, isArchive = true))
        val lower = archiveName.lowercase()
        val links = "true"
        // The link scan is a pipeline (`tool | awk`), whose exit status is awk's: a missing
        // or failing scan tool (no zipinfo/bsdtar) would otherwise emit nothing, exit 0, and
        // let a symlink entry through unchecked. Each link step therefore first runs its tool
        // for status alone (`tool >/dev/null`, twice-run: a listing is cheap next to an
        // unchecked extraction) and only then the emitting pipeline, `&&`-chained so any
        // scan failure fails the whole step and the caller refuses the extraction. Fallbacks
        // count only when they can actually show permissions (U2-12): zipinfo's -l and
        // unzip's -Z -l detail listing, plus unrar's technical listing for .rar when
        // bsdtar is absent. Plain `unzip -l` is not a fallback: it has no trustworthy
        // permissions column, and a crafted filename line can pose as a link row.
        val (names, linkLines) = when {
            lower.endsWith(".zip") -> (
                "(unzip -Z1 -- $a 2>/dev/null || unzip -l -- $a 2>/dev/null)" to
                    "((command -v zipinfo >/dev/null 2>&1 && zipinfo -l -- $a >/dev/null 2>&1) && " +
                    "(zipinfo -l -- $a 2>/dev/null | awk '/^l[rwx-]/ {print \"$ARCHIVE_LINK_PREFIX\" \$0}')) || " +
                    "((unzip -Z -l -- $a >/dev/null 2>&1) && " +
                    "(unzip -Z -l -- $a 2>/dev/null | awk '/^l[rwx-]/ {print \"$ARCHIVE_LINK_PREFIX\" \$0}'))"
                )
            // No `--` after tar's -f: the next token is taken as the archive file itself.
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") || lower.endsWith(".tar.bz2") ||
                lower.endsWith(".tbz2") || lower.endsWith(".tar.xz") || lower.endsWith(".txz") ||
                lower.endsWith(".tar") -> (
                "tar -tf $a 2>/dev/null" to
                    "(tar -tvf $a >/dev/null 2>&1) && " +
                    "(tar -tvf $a 2>/dev/null | awk '/^[lh]/ {print \"$ARCHIVE_LINK_PREFIX\" \$0}')"
                )
            lower.endsWith(".7z") -> sevenZipInvocation("l -slt $a", quiet = false) to links
            lower.endsWith(".rar") -> (
                "(unrar lb $a 2>/dev/null || bsdtar -tf $a 2>/dev/null)" to
                    "((command -v bsdtar >/dev/null 2>&1 && bsdtar -tvf $a >/dev/null 2>&1) && " +
                    "(bsdtar -tvf $a 2>/dev/null | awk '/^[lh]/ {print \"$ARCHIVE_LINK_PREFIX\" \$0}')) || " +
                    "((command -v unrar >/dev/null 2>&1 && unrar lt $a >/dev/null 2>&1) && " +
                    "(unrar lt $a 2>/dev/null | awk '/(^|[ =:])[lh][rwx-]{9}|^ *Target:|^ *Type:.*([Ll]ink|[Jj]unction)/ {print \"$ARCHIVE_LINK_PREFIX\" \$0}'))"
                )
            else -> "false" to links
        }
        val script = "printf '%s\\n' '$ARCHIVE_LIST_BEGIN'; " +
            "{ $names; } || { printf '%s\\n' '$ARCHIVE_LIST_FAILED'; exit 1; }; " +
            "{ $linkLines; } || { printf '%s\\n' '$ARCHIVE_LIST_FAILED'; exit 1; }; " +
            "printf '%s\\n' '$ARCHIVE_LIST_END'"
        return "cd ${shellQuote(dir)} && $script"
    }

    /**
     * The entries in an [archiveListCommand] run's [output], or null when the listing failed (no
     * end sentinel, or the failure sentinel): the caller must refuse extraction then, because an
     * unchecked archive is exactly what this gate exists to stop.
     */
    fun parseArchiveList(archiveName: String, output: String): List<ArchiveEntry>? {
        val lines = output.lineSequence().map { it.removeSuffix("\r") }.toList()
        val begin = lines.indexOf(ARCHIVE_LIST_BEGIN)
        // The LAST end sentinel, with nothing but blanks after it: an archive entry may itself
        // be named [ARCHIVE_LIST_END] (crafted first, `../../evil` second), and taking the
        // first occurrence truncated validation to "empty archive" before the evil entry was
        // ever seen. The real sentinel is the script's last word, so it is the last occurrence
        // in a complete run; anything non-blank after it is not this script's output at all.
        val end = lines.indexOfLast { it == ARCHIVE_LIST_END }
        if (begin < 0 || end < 0 || end < begin) return null
        if (lines.subList(end + 1, lines.size).any { it.isNotBlank() }) return null
        if (ARCHIVE_LIST_FAILED in lines.subList(begin + 1, end)) return null
        val body = lines.subList(begin + 1, end)
        val lower = archiveName.lowercase()
        return when {
            lower.endsWith(".zip") -> parseZipListing(body)
            lower.endsWith(".7z") -> parseSevenZipTechnicalListing(body)
            else -> body.map { line ->
                if (line.startsWith(ARCHIVE_LINK_PREFIX)) {
                    ArchiveEntry(line.removePrefix(ARCHIVE_LINK_PREFIX).trim(), isLink = true)
                } else {
                    ArchiveEntry(line)
                }
            }
        }
    }

    /**
     * Zip listings: raw names from `unzip -Z1`, or the columnar `unzip -l` table when that is all
     * the host's unzip prints. Both readings are taken and unioned, never chosen between by
     * content: with `-Z1` output a crafted filename that merely looks like a table row made the
     * table reading non-empty, and every other raw name — `../../evil` included — vanished from
     * validation. The union costs only the table's chrome lines (`Archive:` header, separators,
     * the `N files` footer) as harmless extra pseudo-entries, which [archiveEntryRefusal] passes
     * (none of them escapes) while any real entry from either reading is still judged.
     */
    private fun parseZipListing(lines: List<String>): List<ArchiveEntry> {
        val tableEntry = Regex("""^\s*\d+\s+\S+\s+\d+(?:\s+\d+%)?\s+\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}(?:\s+[0-9a-fA-F]+)?\s+(.+)$""")
        // The plainer `unzip -l` table (Length, Date, Time, Name — no Method/Size columns).
        val plainTableEntry = Regex("""^\s*\d+\s+\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}\s+(.+)$""")
        val fromTable = lines.mapNotNull { line ->
            tableEntry.matchEntire(line)?.groupValues?.get(1)
                ?: plainTableEntry.matchEntire(line)?.groupValues?.get(1)
        }
        val rawNames = lines.filterNot { it.startsWith(ARCHIVE_LINK_PREFIX) || it.isEmpty() }
        val names = (rawNames + fromTable).distinct()
        val links = lines.filter { it.startsWith(ARCHIVE_LINK_PREFIX) }
            .map { ArchiveEntry(it.removePrefix(ARCHIVE_LINK_PREFIX).trim(), isLink = true) }
        return names.map { ArchiveEntry(it) } + links
    }

    /**
     * `7z l -slt` blocks: `Path = <name>` opens a block and `Folder = ` marks a real entry (the
     * leading archive block — Path/Type/Physical Size — has no Folder line and is not an entry).
     */
    private fun parseSevenZipTechnicalListing(lines: List<String>): List<ArchiveEntry> {
        val entries = mutableListOf<ArchiveEntry>()
        var current: ArchiveEntry? = null
        var sawFolder = false
        fun flush() {
            if (sawFolder) current?.let(entries::add)
            current = null
            sawFolder = false
        }
        for (line in lines) {
            when {
                line.startsWith("Path = ") -> {
                    flush()
                    current = ArchiveEntry(line.removePrefix("Path = "))
                }
                current == null -> Unit
                line.startsWith("Folder = ") -> sawFolder = true
                line.startsWith("Symbolic Link = ") -> {
                    val value = line.removePrefix("Symbolic Link = ").trim()
                    if (value.isNotEmpty() && value != "-" && !value.equals("No", ignoreCase = true)) {
                        current = current?.copy(isLink = true)
                    }
                }
                line.startsWith("Hard Link = ") -> {
                    val value = line.removePrefix("Hard Link = ").trim()
                    if (value.isNotEmpty() && value != "-") current = current?.copy(isLink = true)
                }
                line.startsWith("Attributes = ") -> {
                    val value = line.removePrefix("Attributes = ").trim()
                    if (value.any { it == 'l' || it == 'L' }) current = current?.copy(isLink = true)
                }
            }
        }
        flush()
        return entries
    }

    /**
     * Why [entries] must not be extracted, or null when every entry stays inside the destination
     * folder: an entry that is a symbolic/hard link (a later entry could be written through it,
     * outside the folder), an absolute entry (leading `/`, `\`, or a drive prefix), or an entry
     * with a `..` segment. Entry names are judged on both separators: a backslash is a separator
     * on every host this app drives over SSH/Windows-flavoured tools, and refusing it costs only
     * exotic archives whose names contain literal backslashes next to dot segments.
     */
    fun archiveEntryRefusal(entries: List<ArchiveEntry>): String? {
        // `C:\...` / `C:/...` / bare `C:` drive forms; compared on the raw name.
        val drivePrefix = Regex("^[A-Za-z]:")
        for (entry in entries) {
            if (entry.isLink) {
                return "contains a symbolic or hard link entry \"${entry.name}\""
            }
            val name = entry.name.trimEnd('\r')
            if (name.isEmpty()) continue
            if (name.startsWith("/") || name.startsWith("\\") || drivePrefix.containsMatchIn(name)) {
                return "contains an absolute-path entry \"$name\""
            }
            if (name.split('/', '\\').any { it == ".." }) {
                return "contains an entry that escapes the destination folder: \"$name\""
            }
        }
        return null
    }

    /** True on the host when the resolved compose provider is podman-compose. */
    private const val IS_PODMAN_COMPOSE = "[ \"\$OT_COMPOSE\" = podman-compose ]"

    /**
     * `up -d` whose exit status means what it means with Docker Compose.
     *
     * podman-compose creates every container of the stack on each `up`. On a stack that already
     * exists each one fails with "the container name … is already in use", is started anyway, and
     * the run exits 125, so Up, Update, Scale and redeploying a running Podman stack all read as
     * failed. Those lines are dropped and alone do not fail the run when the container belongs to
     * [project]; any other error still does. Other providers run `up` unchanged.
     */
    private fun composeUp(flags: String, project: String, extra: String = ""): String {
        val up = "\$OT_COMPOSE $flags up -d$extra"
        val owner = "\$(podman inspect -f '{{index .Config.Labels \"io.podman.compose.project\"}}' \"\$n\" 2>/dev/null)"
        return "if $IS_PODMAN_COMPOSE; then { $up 2>&1; echo \"__OT_RC=\$?\"; } | ( rc=1; used=0; other=0; " +
            "while IFS= read -r line; do case \$line in " +
            "__OT_RC=*) rc=\${line#__OT_RC=} ;; " +
            "*'is already in use'*) n=\${line#*container name \\\"}; n=\${n%%\\\"*}; " +
            "if [ \"$owner\" = ${shellQuote(project)} ]; then used=1; else other=1; printf '%s\\n' \"\$line\"; fi ;; " +
            "*) case \$line in Error*) other=1 ;; esac; printf '%s\\n' \"\$line\" ;; esac; done; " +
            "[ \"\$rc\" = 0 ] || { [ \"\$used\" = 1 ] && [ \"\$other\" = 0 ]; } || exit \"\$rc\" ); " +
            "else $up; fi"
    }

    /**
     * Removes the podman-compose containers of [project] (narrowed by [filter]) for which [keep]
     * fails; [keep] sees each container's name as `$n` and the label in [label] as `$v`.
     */
    private fun removePodmanComposeContainers(project: String, filter: String, label: String, keep: String): String =
        "podman ps -a --filter label=io.podman.compose.project=${shellQuote(project)}$filter " +
            "--format '{{.Names}} {{index .Labels \"$label\"}}' | ( failed=0; while read -r n v; do " +
            "$keep && continue; if podman rm -f \"\$n\" >/dev/null; then echo \"Removed \$n\"; else failed=1; fi; " +
            "done; exit \$failed )"

    /**
     * Removes the podman-compose containers of [project] whose service the config ([c] is the
     * compose command with its -f flags) no longer defines. podman-compose's `up` accepts
     * --remove-orphans but ignores it.
     */
    private fun removePodmanComposeOrphans(c: String, project: String): String =
        "services=\$($c config --services) && " + removePodmanComposeContainers(
            project, "", "com.docker.compose.service", "printf '%s\\n' \"\$services\" | grep -qxF -- \"\$v\"",
        )

    fun dockerComposeAction(project: String, workingDir: String, configFiles: String, action: String, service: String? = null, replicas: Int? = null, removeOrphans: Boolean = false, runtime: String = "", profiles: List<String> = emptyList()): String {
        val flags = composeFlags(project, configFiles, profiles)
        val orphansFlag = if (removeOrphans) " --remove-orphans" else ""
        val resolver = composeResolve(runtime)
        val c = "\$OT_COMPOSE $flags"

        // "update" is multi-step and must stay guarded by the `cd`, so it builds its own tail rather
        // than plugging a single verb into the shared `$OT_COMPOSE $flags <verb>` template below.
        // Steps: pull registry images (skipping buildable services; non-fatal so a login hiccup can't
        // block the build), then `build --pull` to (re)build Dockerfile images + refresh their bases,
        // then `up -d` to recreate, then `ps`. build/up/ps are `&&`-chained so a real failure exits
        // non-zero; the whole tail runs only after `cd` succeeds. podman-compose skips buildable
        // services on its own and has no --ignore-buildable, and its `up` recreates a container only
        // when the compose file changed, never for a newer image, so it recreates them all.
        if (action == "update") {
            val tail = "printf '[1/4] Pulling images\\n'; " +
                "if $IS_PODMAN_COMPOSE; then $c pull || printf 'Warning: image pull failed; continuing with build/local images. Review the errors above.\\n'; " +
                "elif ! $c pull --ignore-buildable; then " +
                "printf 'Warning: selective pull failed; retrying a full pull.\\n'; " +
                "$c pull || printf 'Warning: image pull failed; continuing with build/local images. Review the errors above.\\n'; fi; " +
                "printf '[2/4] Building images\\n' && BUILDKIT_PROGRESS=plain $c build --pull && " +
                "printf '[3/4] Recreating services\\n' && " +
                "if $IS_PODMAN_COMPOSE; then ${composeUp(flags, project, " --force-recreate --remove-orphans")}; " +
                "else $c up -d$orphansFlag; fi && " +
                "printf '[4/4] Checking services\\n' && $c ps"
            return "$resolver && cd ${shellQuote(workingDir)} && { $tail; } 2>&1"
        }

        val svc = shellQuote(service.orEmpty())
        // The service as a positional argument, for the verbs that name one: nothing for a stack.
        val svcArg = if (service.isNullOrBlank()) "" else " $svc"
        val count = replicas?.coerceAtLeast(0) ?: 1
        // podman-compose knows only what the compose file declares: `up --scale` (1.4 and later)
        // never removes a replica, `up` ignores --remove-orphans, `down` leaves extra replicas
        // behind and then cannot remove the stack's pod or network, and there is no `rm`. Those
        // actions work on the project's labelled containers directly instead.
        val serviceFilter = " --filter label=com.docker.compose.service=$svc"
        val podmanBody: String? = when (action) {
            "down" -> "if $c down --help 2>/dev/null | grep -q -- --remove-orphans; then $c down --remove-orphans; " +
                "else $c down$orphansFlag; fi"
            "forceRecreate" -> composeUp(flags, project, " --force-recreate --remove-orphans")
            "serviceRemove" -> removePodmanComposeContainers(project, serviceFilter, "com.docker.compose.service", "false")
            "scale" -> composeUp(flags, project, " --scale $svc=$count $svc") + " && " +
                removePodmanComposeContainers(
                    project, serviceFilter, "com.docker.compose.container-number",
                    "! [ \"\${v:-0}\" -gt $count ] 2>/dev/null",
                ) + " && made=\$((\$(podman ps -aq --filter label=io.podman.compose.project=${shellQuote(project)}$serviceFilter | wc -l))) && " +
                "{ [ \"\$made\" -eq $count ] || { printf 'podman-compose made %s of %s containers for %s. " +
                "Scaling a service needs podman-compose 1.4 or later.\\n' \"\$made\" $count $svc >&2; false; }; }"
            "removeOrphans" -> removePodmanComposeOrphans(c, project) + " && " + composeUp(flags, project)
            else -> null
        }
        val body = when (action) {
            // Build (and refresh base images) without pulling registry images or recreating.
            "build" -> "$c build --pull"
            "pull" -> "$c pull"
            "down" -> "$c down$orphansFlag"
            "up" -> composeUp(flags, project, orphansFlag)
            "forceRecreate" -> "$c up -d --force-recreate$orphansFlag"
            "restart" -> "$c restart"
            "logs" -> "$c logs --tail 200"
            "followLogs" -> "$c logs -f --tail 100$svcArg"
            "config" -> "$c config"
            "ps" -> "$c ps"
            "serviceLogs" -> "$c logs --tail 200 $svc"
            "serviceRestart" -> "$c restart $svc"
            "serviceStop" -> "$c stop $svc"
            "serviceRemove" -> "$c rm -sf $svc"
            "scale" -> "$c up -d --scale $svc=$count$svcArg"
            "removeOrphans" -> "$c up -d --remove-orphans"
            else -> "$c ps"
        }
        val run = if (podmanBody == null) body else "if $IS_PODMAN_COMPOSE; then $podmanBody; else $body; fi"
        // Resolve the compose entrypoint (docker/podman, builtin or standalone) before running.
        return "$resolver && cd ${shellQuote(workingDir)} && { $run; } 2>&1"
    }

    /**
     * Atomically deploy a compose file the visual builder produced. The flow is deliberately
     * fail-safe so a broken YAML can never replace a working stack:
     *   1. Resolve the compose entrypoint (docker/podman).
     *   2. Write the new YAML to a temp file (never the live file yet).
     *   3. Validate it with `compose config`. If it doesn't parse, abort — the live file and the
     *      running stack are untouched.
     *   4. Back up the current live file (if any) to `<name>.omniterm.bak`, move the temp file into
     *      place, and `up -d`.
     *   5. If `up -d` fails, restore the backup over the live file so the on-disk config matches the
     *      still-running (old) stack, and exit non-zero so the UI reports failure. If it succeeds,
     *      the backup is removed (a failed deploy's restore/move already consumed it).
     *
     * The new file's contents go to the command's stdin, byte for byte. Written into the command,
     * a large stack outgrew the longest argument a host accepts, and needed a `base64` the host
     * might not have.
     */
    /**
     * [composeFilePath] is the ABSOLUTE path to the compose file to edit (e.g.
     * `/srv/example/docker-compose.yml`) — exactly the file Docker reported as the running
     * stack's config (`com.docker.compose.project.config_files`). We always operate on this exact
     * path and pass it with `-f`; we never `cd` into a directory and guess a relative file name,
     * because that can silently write to the wrong copy of a stack that exists in two places. The
     * temp/backup files are kept alongside it in the same directory.
     */
    fun composeDeploy(
        composeFilePath: String,
        project: String,
        workingDir: String = "",
        configFiles: String = "",
        runtime: String = "",
        removeOrphans: Boolean = false,
        profiles: List<String> = emptyList(),
    ): String {
        // Expand a leading ~ at runtime on the remote host; shell won't expand it inside single quotes.
        fun expandPath(p: String) = if (p.startsWith("~/")) "\$HOME/${shellQuote(p.removePrefix("~/"))}" else shellQuote(p)
        fun resolveConfigPath(p: String): String = when {
            p.startsWith("/") || p.startsWith("~/") -> p
            workingDir.isNotBlank() -> "${workingDir.trimEnd('/')}/$p"
            else -> p
        }
        // [profiles] is an explicit user choice only: a deploy enables no profile by default,
        // so a profiled service stays down (as Compose intends) unless its profile was named.
        val profileFlags = composeProfileFlags(profiles)
        fun flagsWithReplacement(replacement: String): String {
            val rawFiles = configFiles.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (rawFiles.isEmpty()) return "-f $replacement -p ${shellQuote(project)}$profileFlags"
            var matched = false
            val flags = rawFiles.joinToString(" ") { raw ->
                val resolved = resolveConfigPath(raw)
                val flagPath = if (resolved == composeFilePath) {
                    matched = true
                    replacement
                } else {
                    expandPath(resolved)
                }
                "-f $flagPath"
            }
            val finalFlags = if (matched) flags else "-f $replacement $flags"
            return "$finalFlags -p ${shellQuote(project)}$profileFlags"
        }
        val file = expandPath(composeFilePath)
        val bak = expandPath("$composeFilePath.omniterm.bak")
        // Directory of the compose file, so `compose` runs with the right relative-path context
        // (build contexts, ./ volume mounts, env_file) exactly as the file intends.
        val rawDir = composeFilePath.substringBeforeLast('/').ifEmpty { "." }
        val dir = if (rawDir.startsWith("~/")) "\$HOME/${shellQuote(rawDir.removePrefix("~/"))}" else shellQuote(rawDir)
        val stagedFlags = flagsWithReplacement("\"\$tmp\"")
        val liveFlags = flagsWithReplacement(file)
        val resolver = composeResolve(runtime)
        return buildString {
            // Nothing before the staging step may read stdin: it holds the new file.
            append("{ $resolver; } </dev/null")
            append(" && umask 077")
            append(" && mkdir -p $dir")
            append(" && tmp=\$(mktemp ${dir}/.omniterm-compose.omniterm-part-XXXXXX)")
            append(" && err=\$(mktemp ${dir}/.omniterm-compose-err.omniterm-part-XXXXXX)")
            append(" && trap 'rm -f \"\$tmp\" \"\$err\"' EXIT")
            append(" && { existed=0; [ -f $file ] && existed=1; true; }")
            // 2. stage the new contents next to the real file
            append(" && cat > \"\$tmp\"")
            // 3. validate the staged file with -f (abs path); abort untouched on parse error.
            //    On failure: emit the compose error and bail. On success: still emit any warnings
            //    (missing env vars, duplicate networks, etc.) so they're visible in the deploy banner.
            append(" && { if ! \$OT_COMPOSE $stagedFlags config > /dev/null 2>\"\$err\"; then ")
            append("echo 'VALIDATION FAILED — stack unchanged:' >&2; cat \"\$err\" >&2; exit 1; fi; }")
            append(" && cat \"\$err\" 2>/dev/null || true")
            // 4. back up the live file, swap the validated one into its exact path
            append(" && { if [ -f $file ]; then cp $file $bak; fi; }")
            append(" && mv \"\$tmp\" $file")
            // 5. bring it up via the exact file path; on failure restore the backup and report non-zero
            //    With [removeOrphans] the containers of services the new file dropped go too.
            append(" && { if ! { ${composeUp(liveFlags, project, if (removeOrphans) " --remove-orphans" else "")}; } 2>&1; then ")
            append("if [ \"\$existed\" = 1 ] && [ -f $bak ]; then echo 'DEPLOY FAILED — restoring previous compose file' >&2; mv $bak $file; ")
            append("else echo 'DEPLOY FAILED — removing new compose file' >&2; rm -f $file; fi; exit 1; fi; }")
            // The stack already runs the new file by now, so a container that will not go is
            // reported without failing the deploy.
            if (removeOrphans) {
                append(" && { if $IS_PODMAN_COMPOSE; then { ${removePodmanComposeOrphans("\$OT_COMPOSE $liveFlags", project)}; } 2>&1 ")
                append("|| echo 'Some containers of removed services could not be removed.' >&2; fi; }")
            }
            // Reached only when up succeeded (a failure above restores or removes and exits 1):
            // the backup has done its job, so remove it — keeping it would leave stale configs,
            // which may carry secrets, beside every stack ever redeployed.
            append(" && rm -f $bak")
            append(" && echo 'OMNITERM_DEPLOY_OK'")
        }
    }

    /**
     * Read a compose file for the builder by its ABSOLUTE path; prints a sentinel when absent so
     * the UI can tell. Always reads the exact file Docker reported, never a guessed relative path.
     */
    fun composeRead(composeFilePath: String): String {
        val path = if (composeFilePath.startsWith("~/")) "\$HOME/${shellQuote(composeFilePath.removePrefix("~/"))}" else shellQuote(composeFilePath)
        return "cat $path 2>/dev/null || echo OMNITERM_NO_FILE"
    }

    fun dockerComposeExecShellCommand(containerId: String, runtime: String = "") = "${runtimeCommand(runtime)} exec -it ${shellQuote(containerId)} sh"

    /**
     * Probe whether a registered (currently-down) stack's compose config still exists before
     * running `up` — the file can be deleted or moved behind the app's back, and compose's own
     * error for that is confusing. Prints OMNITERM_COMPOSE_OK when the recorded config chain is
     * intact. ALL recorded config files must exist (the `-f` chain fails if any is missing);
     * with no recorded files, ANY conventional compose file name in [workingDir] suffices,
     * matching what compose itself would pick up there.
     */
    fun composeConfigPresent(workingDir: String, configFiles: String): String {
        fun expand(p: String) = if (p.startsWith("~/")) "\"\$HOME\"/${shellQuote(p.removePrefix("~/"))}" else shellQuote(p)
        val dir = workingDir.trimEnd('/')
        val recorded = configFiles.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .map { if (it.startsWith("/") || it.startsWith("~/")) it else "$dir/$it" }
        val test = if (recorded.isNotEmpty()) {
            recorded.joinToString(" && ") { "[ -f ${expand(it)} ]" }
        } else {
            listOf("compose.yaml", "compose.yml", "docker-compose.yml", "docker-compose.yaml")
                .joinToString(" || ") { "[ -f ${expand("$dir/$it")} ]" }
        }
        return "if { $test; } 2>/dev/null; then echo OMNITERM_COMPOSE_OK; else echo OMNITERM_COMPOSE_MISSING; fi"
    }

    /**
     * Asks the host which profiles a stack's compose files declare (`compose config --profiles`,
     * one per line), under the same flags the existing-container verbs run with. A service under
     * `profiles:` is listed, logged, restarted or taken down only when its profile is named, so
     * those verbs resolve the stack's profiles first and pass them through [dockerComposeAction].
     * Verbs that can start something (up/update/pull/build/scale) pass none by default: profiles
     * are opt-in, and enabling every declared one would start services meant to stay off.
     */
    fun composeProfiles(project: String, workingDir: String, configFiles: String, runtime: String = ""): String {
        val flags = composeFlags(project, configFiles)
        val c = "\$OT_COMPOSE $flags"
        return "${composeResolve(runtime)} && cd ${shellQuote(workingDir)} && { $c config --profiles; } 2>&1"
    }

    /**
     * [composeProfiles] output: one profile name per line. Only single-token lines matching
     * `^[A-Za-z0-9_.-]+$` survive — warnings, `level=` chatter, quoted or spaced lines are
     * not profiles and must never become `--profile` flags.
     */
    fun parseComposeProfiles(output: String): List<String> =
        output.lineSequence()
            .map { it.trim() }
            .filter { PROFILE_NAME.matches(it) }
            .distinct()
            .take(64)
            .toList()

    private val PROFILE_NAME = Regex("^[A-Za-z0-9._-]+$")

    /**
     * `--profile <name>` for each distinct non-blank profile, quoted: profile names come from a
     * compose file, so they are data, never shell. Empty when the stack declares no profiles —
     * the command is then byte-identical to one built without them.
     */
    private fun composeProfileFlags(profiles: List<String>): String =
        profiles.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .joinToString("") { " --profile ${shellQuote(it)}" }

    private fun composeFlags(project: String, configFiles: String, profiles: List<String> = emptyList()): String {
        val configFlags = configFiles
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ") { "-f ${shellQuote(it)}" }
        return listOf(configFlags, "-p ${shellQuote(project)}", composeProfileFlags(profiles).trim())
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    /** Single round-trip host metrics probe (Linux). Sections delimited by @MARKER lines. */
    val METRICS = buildString {
        // Bound the commands that can block forever on a wedged filesystem.
        //
        // `df` walks every mount, and a stale NFS/CIFS mount makes it hang indefinitely rather than
        // error -- the mount is unreachable, not absent, so the kernel keeps waiting. `smartctl` can
        // stall the same way on a device that will not answer. Because this probe is one round trip,
        // a single wedged mount used to hang the *whole* metrics read, so the host sat on
        // "Checking host..." forever with no error until the remote machine was rebooted. Observed
        // on a host with two unreachable NFS4 mounts, where plain `df` never returned.
        //
        // `ot` is POSIX sh: no arrays, no `${@:2}`, works under dash/BusyBox. Hosts without
        // `timeout` (rare; it is in coreutils and BusyBox) simply run the command unbounded, which
        // is the old behaviour rather than a regression.
        append(OT_HELPER + PartialReads.STORAGE)
        append("echo '@OS'; uname -s 2>/dev/null || echo Linux; ")
        // Distro pretty-name so homelab OSes (Raspberry Pi OS, Ubuntu, Debian, Proxmox, OpenWrt,
        // Alpine, …) show by name instead of a bare "Linux".
        append("echo '@DISTRO'; (. /etc/os-release 2>/dev/null && printf '%s\\n' \"\$PRETTY_NAME\") || true; ")
        // Platform capabilities so platform-specific quick scripts only show on relevant hosts.
        append("echo '@PLATFORM'; ")
        append("command -v pveversion >/dev/null 2>&1 && echo proxmox; ")
        append("{ [ -d /etc/casaos ] || command -v casaos >/dev/null 2>&1; } && echo casaos; ")
        append("command -v ha >/dev/null 2>&1 && echo homeassistant; ")
        append("{ command -v vcgencmd >/dev/null 2>&1 || grep -qi raspberry /proc/cpuinfo 2>/dev/null; } && echo raspberry; ")
        append("command -v docker >/dev/null 2>&1 && echo docker; ")
        append("command -v podman >/dev/null 2>&1 && echo podman; ")
        append("{ command -v kubectl || command -v k3s || command -v microk8s; } >/dev/null 2>&1 && echo kubernetes; ")
        append("[ -f /etc/synoinfo.conf ] && echo synology; ")
        // midclt is TrueNAS's middleware client, on SCALE (Linux) and CORE (FreeBSD) alike.
        append("command -v midclt >/dev/null 2>&1 && echo truenas; ")
        append("[ -f /etc/unraid-version ] && echo unraid; ")
        append("[ -f /etc/openwrt_release ] && echo openwrt; ")
        append("true; ")
        // CPU: grep the first line mentioning "cpu" so we catch GNU top ("%Cpu(s): ... 95.6 id")
        // and BusyBox top ("CPU: ... 98% idle") alike.
        append("echo '@CPU'; LANG=C top -bn1 2>/dev/null | grep -i 'cpu' | head -1 || true; ")
        append("echo '@MEM'; LANG=C free -b 2>/dev/null | grep -i '^Mem' || true; ")
        // /proc/meminfo fallback (kB) for BusyBox/Alpine where `free -b`/columns differ or are absent.
        append("echo '@MEMINFO'; grep -iE '^(MemTotal|MemFree|MemAvailable):' /proc/meminfo 2>/dev/null || true; ")
        // A section that cannot be collected emits `!UNAVAILABLE <reason>` instead of nothing, so
        // the UI can say *why* a metric is missing rather than implying the host has no disks. The
        // reason is written for a person reading a host card, not for a log.
        append("echo '@DISK'; ot_root -PB1; ")
        // All real filesystem mounts (capacity per partition); pseudo-fs are filtered when parsed.
        append("echo '@DISKS'; ot_disks -PB1; ")
        append("echo '@LOAD'; cat /proc/loadavg 2>/dev/null || true; ")
        append("echo '@UP'; cat /proc/uptime 2>/dev/null || true; ")
        // Per-core CPU jiffies (rates computed from the delta between polls).
        append("echo '@STAT'; grep -E '^cpu[0-9]* ' /proc/stat 2>/dev/null || true; ")
        // CPU temperature (millidegrees); take the hottest thermal zone.
        append("echo '@TEMP'; t=\$(cat /sys/class/thermal/thermal_zone*/temp 2>/dev/null); ")
        append("if [ -n \"\$t\" ]; then printf '%s\\n' \"\$t\"; ")
        append("else echo '!UNAVAILABLE this host exposes no thermal sensors'; fi; ")
        // Per-interface cumulative RX/TX bytes (rates computed from the delta between polls).
        append("echo '@NETDEV'; cat /proc/net/dev 2>/dev/null || true; ")
        // Per-device cumulative read/write sectors (rates computed from the delta between polls).
        append("echo '@DISKIO'; cat /proc/diskstats 2>/dev/null || true; ")
        // Best-effort SMART health per whole disk (needs smartctl + root; silently empty otherwise).
        append("echo '@SMART'; late=; if command -v smartctl >/dev/null 2>&1; then ")
        append("for d in /sys/block/sd? /sys/block/nvme?n? /sys/block/vd?; do ")
        append("[ -e \"\$d\" ] || continue; n=\$(basename \"\$d\"); ")
        append("s=\$(ot 5 smartctl -H /dev/\$n 2>/dev/null); c=\$?; h=\$(printf '%s\\n' \"\$s\" | grep -iE 'overall-health|test result' | sed 's/.*: *//'); ")
        // smartctl's own exit status is a bit mask that can look like a timeout, so its answer counts first.
        append("[ -n \"\$h\" ] || ! ot_late \$c || { late=\"\$late \$n\"; continue; }; ")
        // A USB drive is read through its enclosure, and most pass SMART through only as SAT.
        append("[ -n \"\$h\" ] || h=\$(ot 5 smartctl -d sat -H /dev/\$n 2>/dev/null | grep -iE 'overall-health|test result' | sed 's/.*: *//'); ")
        append("[ -n \"\$h\" ] && printf '%s\\t%s\\n' \"\$n\" \"\$h\"; done; ")
        append("[ -z \"\$late\" ] || echo \"${PartialReads.MARKER} smartctl did not answer within 5s for\$late, so the health of that drive is not shown.\"; ")
        append("else echo '!UNAVAILABLE smartctl is not installed, so drive health cannot be read'; fi; ")
        // Active TCP connection count (ss preferred, /proc fallback). `ss | wc -l` always exits 0
        // (wc's status), so the count itself must be tested or the fallback can never run.
        append("echo '@TCP'; c=\$(ss -taH 2>/dev/null | wc -l); c=\$(printf '%s' \"\$c\" | tr -d ' '); ")
        append("[ \"\$c\" -gt 0 ] 2>/dev/null || c=\$(cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | grep -c ':'); printf '%s\\n' \"\$c\"; ")
        append("echo '@PROC'; ps -e --no-headers 2>/dev/null | wc -l || true")
    }

    /** FreeBSD/OpenBSD host metrics via sysctl/df/netstat (no /proc). Per-core/disk-I/O/SMART skipped. */
    val METRICS_BSD = buildString {
        append(OT_HELPER + PartialReads.STORAGE)
        append("echo '@OS'; uname -s; ")
        append("echo '@CPU'; LANG=C top -b -d1 2>/dev/null | grep -i 'CPU:' | head -1 || true; ")
        append("echo '@SYSMEM'; echo phys \$(sysctl -n hw.physmem 2>/dev/null); ")
        append("echo pagesize \$(sysctl -n hw.pagesize 2>/dev/null); ")
        append("echo free \$(sysctl -n vm.stats.vm.v_free_count 2>/dev/null); ")
        append("echo inactive \$(sysctl -n vm.stats.vm.v_inactive_count 2>/dev/null); ")
        append("echo cache \$(sysctl -n vm.stats.vm.v_cache_count 2>/dev/null); ")
        append("echo '@DISK'; ot_root -Pk; ")
        // Appliances built on FreeBSD, so their scripts reach only them.
        append("echo '@PLATFORM'; command -v midclt >/dev/null 2>&1 && echo truenas; ")
        append("grep -qi pfsense /etc/platform 2>/dev/null && echo pfsense; ")
        append("command -v opnsense-version >/dev/null 2>&1 && echo opnsense; true; ")
        append("echo '@DISKS'; ot_disks -Pk; ")
        append("echo '@LOADAVG'; sysctl -n vm.loadavg 2>/dev/null || true; ")
        append("echo '@BOOT'; sysctl -n kern.boottime 2>/dev/null || true; ")
        append("echo '@NOW'; date +%s 2>/dev/null || true; ")
        append("echo '@NETSTAT'; netstat -ibn 2>/dev/null || true; ")
        append("echo '@TCP'; netstat -an 2>/dev/null | grep -c ESTABLISHED || true; ")
        append("echo '@PROC'; ps -ax 2>/dev/null | tail -n +2 | wc -l || true")
    }

    /** macOS host metrics: like BSD but memory from `vm_stat` + `hw.memsize`. */
    val METRICS_DARWIN = buildString {
        append(OT_HELPER + PartialReads.STORAGE)
        append("echo '@OS'; uname -s; ")
        append("echo '@CPU'; LANG=C top -l1 -n0 2>/dev/null | grep -i 'CPU usage' | head -1 || true; ")
        append("echo '@MEMSIZE'; sysctl -n hw.memsize 2>/dev/null || true; ")
        append("echo '@VMSTAT'; vm_stat 2>/dev/null || true; ")
        // -P: without it macOS adds inode columns, which would end up in the mount point.
        append("echo '@DISK'; ot_root -Pk; ")
        append("echo '@DISKS'; ot_disks -Pk; ")
        append("echo '@LOADAVG'; sysctl -n vm.loadavg 2>/dev/null || true; ")
        append("echo '@BOOT'; sysctl -n kern.boottime 2>/dev/null || true; ")
        append("echo '@NOW'; date +%s 2>/dev/null || true; ")
        append("echo '@NETSTAT'; netstat -ibn 2>/dev/null || true; ")
        append("echo '@TCP'; netstat -an 2>/dev/null | grep -c ESTABLISHED || true; ")
        append("echo '@PROC'; ps -ax 2>/dev/null | tail -n +2 | wc -l || true")
    }

    /** Windows (PowerShell) best-effort metrics: CPU load %, memory, logical disks, uptime, procs. */
    val METRICS_WINDOWS = powershell(
        "Write-Output '@OS'; Write-Output 'Windows'; " +
            "Write-Output '@WINCPU'; (Get-CimInstance Win32_Processor | Measure-Object -Property LoadPercentage -Average).Average; " +
            "Write-Output '@WINMEM'; \$o=Get-CimInstance Win32_OperatingSystem; " +
            "Write-Output (([int64]\$o.TotalVisibleMemorySize*1024).ToString()+' '+([int64]\$o.FreePhysicalMemory*1024).ToString()); " +
            "Write-Output '@WINDISK'; Get-CimInstance Win32_LogicalDisk -Filter 'DriveType=3' | ForEach-Object { " +
            "\$_.DeviceID+' '+\$_.Size+' '+\$_.FreeSpace }; " +
            "Write-Output '@WINUP'; [int64]((Get-Date)-(Get-CimInstance Win32_OperatingSystem).LastBootUpTime).TotalSeconds; " +
            "Write-Output '@WINPROC'; (Get-Process).Count",
    )

    /**
     * Output that means a privileged command was refused rather than run.
     *
     * One list rather than a copy per call site: a marker added to one and not the other is a
     * failure that quietly stops being reported on exactly one screen.
     */
    val sudoFailureMarkers = listOf(
        "permission denied", "no such file", "sudo:", "a password is required",
        "incorrect password", "not in the sudoers", "operation not permitted",
        "command not found", "not installed", "unsupported archive",
        // Missing here but present in the Flutter port: an extract or compress into a read-only
        // mount failed silently, because nothing in this list matched what the host said.
        "read-only file system",
    )

    /**
     * The refusal a privileged SFTP search met, or null when it ran.
     *
     * Needed because the search sends `find`'s own errors to `/dev/null`: without it, a search of a
     * tree the login cannot read comes back empty and reads as "nothing matched" — a wrong answer
     * wearing the clothes of a right one.
     *
     * **A type-tagged line is a result, never a complaint.** Matching on the text alone lets a file
     * legitimately named `no such thing.txt` blank out the entire result set it appears in, and the
     * first hit is exactly where that bites. Anything sudo has to say arrives ahead of the
     * command's output, so the first line settles it either way.
     */
    fun searchSudoFailure(output: String): String? {
        for (line in output.lineSequence()) {
            if (line.isBlank()) continue
            if (line.startsWith("d\t") || line.startsWith("f\t")) return null
            val trimmed = line.trim()
            return if (sudoFailureMarkers.any { trimmed.contains(it, ignoreCase = true) }) trimmed else null
        }
        return null
    }

    /** Quote a string for safe single-quoted shell use. */
    fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    /**
     * Best-effort sweep of orphaned Ansible run dirs directly under [parentDir]
     * (`<home>/.omniterm-ansible`): a run whose app process died before its in-process
     * cleanup would otherwise leave credential-bearing dirs there forever. Bounds, all
     * required at once: directly under [parentDir] (no recursion into anything else),
     * a real directory (not a symlink) named `run-<digits>-<digits>-<digits>` (the
     * runner's own naming), permission exactly 700 (what the runner creates), owned by
     * the user the command runs as, and untouched for over an hour. Each candidate is
     * re-checked against [parentDir] before removal, the command always ends in `true`,
     * and a missing [parentDir] is silent — it must never fail the run that sweeps.
     */
    fun staleAnsibleRunDirs(parentDir: String): String {
        val parent = shellQuote(parentDir)
        return "find $parent -maxdepth 1 -type d -name 'run-[0-9]*-[0-9]*-[0-9]*' -mmin +60 -perm 700 " +
            "-user \"\$(id -un)\" 2>/dev/null | " +
            "while IFS= read -r ot_d; do " +
            "case \"\$ot_d\" in $parent/run-[0-9]*-[0-9]*-[0-9]*) " +
            "[ -d \"\$ot_d\" ] && [ ! -L \"\$ot_d\" ] && rm -rf -- \"\$ot_d\" ;; esac; done; true"
    }

    /**
     * Where a path typed into the SFTP address box should navigate to, or null when there is
     * nothing to go to.
     *
     * Blank is null rather than the root: clearing the box and pressing Go is a change of mind, and
     * jumping to `/` from a folder deep in the tree is a surprising way to lose your place.
     *
     * A **relative** entry resolves against [current], because the box is prefilled with the
     * directory you are in — so typing `docs` means what it would in a shell. Sent unresolved it
     * would list whatever the SFTP session's working directory happens to be, which is not
     * something the user can see.
     */
    fun resolveTypedPath(current: String, typed: String): String? {
        val trimmed = typed.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("/")) return normalizeSlashes(trimmed)
        val base = if (current.isBlank()) "/" else current
        return normalizeSlashes("$base/$trimmed")
    }

    /** Collapse duplicate separators and strip a trailing one, so one directory has one spelling. */
    private fun normalizeSlashes(path: String): String {
        val collapsed = path.replace(Regex("/+"), "/")
        return if (collapsed.length > 1 && collapsed.endsWith("/")) collapsed.dropLast(1) else collapsed
    }

    /**
     * Compare each clipboard source against the same-named entry in [destDir], one round trip.
     *
     * Emits `sourceIndex<TAB>verdict<TAB>srcSize<TAB>dstSize<TAB>srcMtime<TAB>dstMtime` per
     * conflict, where verdict is IDENTICAL / DIFFERENT / DIR / UNKNOWN. The index is deliberately
     * used instead of the basename: tabs and newlines are legal filename characters and must not
     * corrupt this line protocol.
     *
     * Name+size+mtime alone is only a heuristic — an rsync-style copy reproduces mtime exactly, and
     * two different files can share a size. So when sizes match we hash both sides and compare the
     * digests; only then can "identical" be asserted. Sizes that differ are decisive on their own,
     * so the (potentially expensive) hash is skipped. Directories are reported as DIR because they
     * merge rather than replace. UNKNOWN means no hash tool was available — the UI must then treat
     * the pair as possibly-different rather than claiming a match.
     */
    fun compareForConflicts(destDir: String, sources: List<String>): String {
        if (sources.isEmpty()) return ""
        val quotedDest = shellQuote(destDir)
        return buildString {
            // Pick a digest tool once; empty OT_H means "cannot hash" -> UNKNOWN, never a false match.
            append("OT_H=; for c in sha256sum shasum md5sum cksum; do ")
            append("command -v \"\$c\" >/dev/null 2>&1 && { OT_H=\"\$c\"; break; }; done; ")
            append("OT_STAT() { stat -c '%s %Y' \"\$1\" 2>/dev/null || stat -f '%z %m' \"\$1\" 2>/dev/null; }; ")
            sources.forEachIndexed { index, source ->
                append("OT_S=${shellQuote(source)}; ")
                append("OT_N=\$(basename \"\$OT_S\"); OT_D=$quotedDest/\"\$OT_N\"; ")
                append("if [ -e \"\$OT_D\" ]; then ")
                append("if [ -d \"\$OT_S\" ] || [ -d \"\$OT_D\" ]; then ")
                append("printf '$index\\tDIR\\t0\\t0\\t0\\t0\\n'; else ")
                append("set -- \$(OT_STAT \"\$OT_S\"); OT_SS=\${1:-0}; OT_SM=\${2:-0}; ")
                append("set -- \$(OT_STAT \"\$OT_D\"); OT_DS=\${1:-0}; OT_DM=\${2:-0}; ")
                append("if [ \"\$OT_SS\" != \"\$OT_DS\" ]; then OT_V=DIFFERENT; ")
                append("elif [ -z \"\$OT_H\" ]; then OT_V=UNKNOWN; ")
                append("else OT_A=\$(\"\$OT_H\" \"\$OT_S\" 2>/dev/null | awk '{print \$1}'); ")
                append("OT_B=\$(\"\$OT_H\" \"\$OT_D\" 2>/dev/null | awk '{print \$1}'); ")
                append("if [ -z \"\$OT_A\" ] || [ -z \"\$OT_B\" ]; then OT_V=UNKNOWN; ")
                append("elif [ \"\$OT_A\" = \"\$OT_B\" ]; then OT_V=IDENTICAL; else OT_V=DIFFERENT; fi; fi; ")
                append("printf '$index\\t%s\\t%s\\t%s\\t%s\\t%s\\n' \"\$OT_V\" \"\$OT_SS\" \"\$OT_DS\" \"\$OT_SM\" \"\$OT_DM\"; ")
                append("fi; fi; ")
            }
            append("printf '%s\\n' '$CONFLICT_SCAN_OK'")
        }
    }

    /**
     * Copy/move [sources] into [destDir] honouring a per-name resolution.
     *
     * [skip] names are left untouched (`cp`/`mv` is simply not issued for them); [keepBoth] names are
     * written under a free `name (n).ext` variant found server-side, so nothing is destroyed; every
     * other source overwrites. Runs under `set -e` semantics per item but continues across items so
     * one failure doesn't abandon the rest.
     */
    fun pasteResolved(
        destDir: String,
        sources: List<String>,
        isMove: Boolean,
        skip: Set<String>,
        keepBoth: Set<String>,
    ): String {
        val op = if (isMove) "mv -f --" else "cp -a --"
        val dest = shellQuote(destDir)
        val body = sources.mapNotNull { src ->
            val name = src.substringAfterLast('/')
            when {
                name in skip -> null
                name in keepBoth -> {
                    // Find "name (n).ext" that does not exist yet, then copy/move onto that path.
                    "OT_B=${shellQuote(name.substringBeforeLast('.', name))}; " +
                        "OT_E=${shellQuote(name.substringAfterLast('.', ""))}; " +
                        "OT_I=1; while :; do " +
                        "if [ -n \"\$OT_E\" ]; then OT_T=\"\$OT_B (\$OT_I).\$OT_E\"; else OT_T=\"\$OT_B (\$OT_I)\"; fi; " +
                        "[ -e $dest/\"\$OT_T\" ] || break; OT_I=\$((OT_I+1)); done; " +
                        "$op ${shellQuote(src)} $dest/\"\$OT_T\""
                }
                else -> "$op ${shellQuote(src)} $dest/"
            }
        }
        if (body.isEmpty()) return "true"
        // Keep attempting independent items, but preserve an aggregate failure exit/output instead
        // of letting a later successful command hide an earlier cp/mv failure.
        return "OT_FAIL=0; " +
            body.joinToString("; ") { "$it || OT_FAIL=1" } +
            "; [ \"\$OT_FAIL\" -eq 0 ] || { echo 'OMNITERM_PASTE_FAILED'; exit 1; }"
    }
}

/** Pure parsers — deterministic, no I/O — so they can be unit-tested with captured output. */
object RemoteParsers {
    /**
     * [RemoteCommands.dockerImageUsers]'s output: the index of each row whose removal left it on
     * the host, with the containers made from its image (none when something else stopped it).
     */
    fun parseImageUsers(output: String): Map<Int, List<String>> {
        val left = linkedMapOf<Int, MutableList<String>>()
        var current: MutableList<String>? = null
        for (raw in output.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith(RemoteCommands.IMAGE_LEFT_MARK) ->
                    current = line.removePrefix(RemoteCommands.IMAGE_LEFT_MARK).toIntOrNull()?.let { left.getOrPut(it) { mutableListOf() } }
                line.isNotEmpty() -> current?.add(line)
            }
        }
        return left
    }


    /** The login shell [RemoteCommands.OS_PROBE] named on a Unix host, e.g. /usr/local/bin/fish; else blank. */
    fun parseLoginShell(osProbe: String): String =
        osProbe.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.drop(1).firstOrNull { it.startsWith("/") }.orEmpty()

    /** Output of [RemoteCommands.DOCKER_RUNTIMES]: one runtime name per line, anything else ignored. */
    fun parseRuntimeList(output: String): Set<String> =
        output.lineSequence().map { it.trim() }.filter { it == "docker" || it == "podman" }.toSet()

    /**
     * The directory compose actions `cd` into for a stack. Prefers the working_dir label; when a
     * runtime sets config_files but not working_dir (podman-compose, notably), falls back to the
     * parent directory of the first absolute config file — the directory compose would use anyway.
     * Blank when neither yields a usable absolute directory.
     */
    fun composeStackWorkingDir(workingDirLabel: String, configFiles: String): String {
        if (workingDirLabel.isNotBlank()) return workingDirLabel
        val firstConfig = configFiles.split(',').map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        return if (firstConfig.startsWith("/")) firstConfig.substringBeforeLast('/').ifEmpty { "/" } else ""
    }

    // Columns: pid user %cpu %mem vsz etime stat comm (Linux/BSD/macOS and the Windows emulation),
    // or BusyBox's plain `ps w` 4-column form (PID USER TIME COMMAND) from the fallback path.
    // The `ps` header line is skipped because its first column ("PID") isn't an integer.
    fun parseProcesses(output: String): List<SimProcess> = parseProcesses(output, parseProcessCores(output))

    /** The core count the process command appended after the list (see [RemoteCommands.PROCESS_CORES_MARKER]). */
    fun parseProcessCores(output: String): Int? =
        if (!output.contains(RemoteCommands.PROCESS_CORES_MARKER)) null
        else UsageShare.parseCores(
            output.substringAfter(RemoteCommands.PROCESS_CORES_MARKER)
                .substringBefore(RemoteCommands.PROCESS_SECTION_PREFIX),
        )

    // ELAPSED as the 8-column producers print it: [days-]hh:mm:ss, with the hours (or the days)
    // dropped when zero: "01:00", "01:02:03", "10-00:00", "1-12:58:48".
    private val PROCESS_ETIME_RE = Regex("""(\d+-)?\d+:\d{2}(:\d{2})?""")
    // First letter of a STAT value: running, sleeping, disk wait, zombie, stopped, traced,
    // swapping, dead, kernel idle, parked; macOS adds U (uninterruptible), FreeBSD L (lock wait).
    private const val PROCESS_STAT_FIRST = "RSDZTtWXKIPUL"

    /**
     * The processes in [output] with CPU as a share of the whole machine. `ps` and Windows' counters
     * count one core as 100%, so a process on four threads reads 350%: it is divided by [cores]
     * (see [UsageShare.cpuShare]). With no core count the raw per-core figure stays, marked
     * [SimProcess.cpuNormalised] = false.
     */
    fun parseProcesses(output: String, cores: Int?): List<SimProcess> =
        output.substringBefore(RemoteCommands.PROCESS_SECTION_PREFIX)
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val t = line.split(Regex("\\s+"), limit = 8)
                val pid = t.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
                val cpu = t.getOrNull(2)?.toFloatOrNull()
                val mem = t.getOrNull(3)?.toFloatOrNull()
                val vsz = t.getOrNull(4)?.toLongOrNull()
                val etime = t.getOrNull(5)
                val stat = t.getOrNull(6)
                when {
                    // The 8-column producers (procps, BSD/macOS, Windows' emulation) put numbers
                    // in both %CPU and %MEM, a size in VSZ, a clock in ELAPSED and a state in
                    // STAT; BusyBox puts TIME, or VSZ and STAT, in those columns, and a BusyBox
                    // command beginning with numbers can fill the first two without the rest.
                    t.size >= 8 && cpu != null && mem != null && vsz != null &&
                        etime != null && PROCESS_ETIME_RE.matches(etime) &&
                        stat != null && stat[0] in PROCESS_STAT_FIRST -> UsageShare.cpuShare(cpu, cores).let { share -> SimProcess(
                        pid = pid,
                        owner = t[1],
                        cpu = share.percent,
                        cpuCores = share.cores,
                        cpuNormalised = share.normalised,
                        mem = UsageShare.clamp(mem),
                        vms = humanBytes(vsz * 1024L),
                        uptime = t[5],
                        state = t[6].take(1),
                        name = t[7],
                    ) }
                    // BusyBox: no per-process cpu/mem/vsz; TIME stands in for uptime and the
                    // command may itself contain spaces (re-join the split tail). NaN, not 0:
                    // the host reported no CPU, so the row shows "—" and sorts as unread.
                    t.size >= 4 -> SimProcess(
                        pid = pid,
                        owner = t[1],
                        cpu = Float.NaN,
                        mem = 0f,
                        vms = "—",
                        uptime = t[2],
                        state = "",
                        name = t.drop(3).joinToString(" "),
                    )
                    else -> null
                }
            }
            .toList()

    /**
     * `docker stats` / `podman stats` output ([RemoteCommands.dockerStats]) made readable, with CPU as a
     * share of the whole machine like every other CPU figure. The runtime reports one core as 100%,
     * so a container on three of four cores reads 300% there. Memory is held to 0-100. Anything that is
     * not a stats line (an error from the runtime) is returned as it came, minus the core-count trailer.
     */
    fun formatContainerStats(output: String): String {
        val cores = parseProcessCores(output)
        val body = output.substringBefore(RemoteCommands.PROCESS_CORES_MARKER).trim()
        val t = body.lineSequence().map { it.trim('\r') }.firstOrNull { it.count { c -> c == '\t' } >= 5 }?.split('\t')
            ?: return body
        fun percent(text: String) = text.trim().removeSuffix("%").toFloatOrNull()
        val cpu = percent(t[0])?.let { UsageShare.cpuShare(it, cores) }
        return buildString {
            append("CPU: ")
            when {
                cpu == null -> append(t[0].trim())
                cpu.normalised -> append("${UsageShare.formatTenths(cpu.percent)}% of the machine (${UsageShare.formatTenths(cpu.cores)} of $cores cores)")
                else -> append("${UsageShare.formatTenths(cpu.percent)}% of one core")
            }
            append("\nMemory: ${t[1].trim()}")
            percent(t[2])?.let { append(" (${UsageShare.formatTenths(UsageShare.clamp(it))}%)") }
            append("\nNetwork I/O: ${t[3].trim()}")
            append("\nBlock I/O: ${t[4].trim()}")
            append("\nProcesses: ${t[5].trim()}")
        }
    }

    /** OpenRC `rc-status -a` line: "  sshd  [  started  ]" (runlevel headers don't match). */
    private val OPENRC_SERVICE_RE = Regex("""^(\S+)\s*\[\s*(\w+)\s*\]""")

    fun parseServices(output: String): List<SimService> {
        if (output.contains(RemoteCommands.SERVICE_TABLE_MARKER)) {
            return output.substringAfter(RemoteCommands.SERVICE_TABLE_MARKER).lineSequence()
                .mapNotNull { line ->
                    val t = line.trimEnd('\r').split('\t')
                    val name = t[0].trim()
                    if (name.isEmpty() || t.size < 3) return@mapNotNull null
                    // Windows reports Running/Stopped/Paused/…Pending; the rest already say running/stopped/failed.
                    val state = t[1].trim().lowercase()
                    // Windows says when a service starts (Automatic, AutomaticDelayedStart, Manual, Disabled).
                    val boot = t[2].trim().lowercase()
                    SimService(
                        name = name,
                        desc = t.getOrNull(3)?.trim().orEmpty(),
                        status = when (state) {
                            "running" -> "running"
                            "failed" -> "failed"
                            else -> "dead"
                        },
                        subState = state,
                        enabled = boot == "enabled" || boot.startsWith("automatic") || boot == "boot" || boot == "system",
                    )
                }
                .toList()
        }
        if (output.contains("---OPENRC---")) {
            return output.substringAfter("---OPENRC---").lineSequence()
                .map { it.trim() }
                .mapNotNull { line ->
                    val m = OPENRC_SERVICE_RE.find(line) ?: return@mapNotNull null
                    val state = m.groupValues[2].lowercase()
                    SimService(
                        name = m.groupValues[1],
                        desc = "OpenRC service",
                        status = when (state) {
                            "started" -> "running"
                            "crashed" -> "failed"
                            else -> "dead"
                        },
                        subState = state,
                        // rc-status -a lists services attached to runlevels, which is OpenRC's
                        // closest notion of "enabled".
                        enabled = true,
                    )
                }
                .toList()
        }
        val sections = output.split("---ENABLED---")
        val unitsSection = sections[0]
        val enabledSection = sections.getOrNull(1) ?: ""

        // Build enabled-state map from unit-files section: unit.service -> state
        val enabledMap = enabledSection.lineSequence()
            .map { it.trim() }.filter { it.isNotEmpty() }
            .mapNotNull { line ->
                val t = line.split(Regex("\\s+"), limit = 2)
                if (t.size < 2) null else t[0] to t[1].trim()
            }
            .toMap()

        return unitsSection.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line0 ->
                // Some systemd builds prefix a "●"/"*" status bullet even with --plain; strip it
                val line = line0.removePrefix("●").removePrefix("*").trim()
                val t = line.split(Regex("\\s+"), limit = 5)
                if (t.size < 4) return@mapNotNull null
                val unit = t[0]
                if (!unit.endsWith(".service")) return@mapNotNull null
                val active = t[2]
                val sub = t[3]
                val enableState = enabledMap[unit] ?: ""
                SimService(
                    name = unit.removeSuffix(".service"),
                    desc = t.getOrNull(4)?.trim().orEmpty(),
                    status = when (active) {
                        "active" -> "running"
                        "failed" -> "failed"
                        else -> "dead"
                    },
                    subState = when {
                        active == "failed" || sub == "failed" -> "failed"
                        active == "active" -> "active"
                        else -> sub
                    },
                    enabled = enableState.startsWith("enabled"),
                )
            }
            .toList()
    }

    private val JOURNAL_RE = Regex("""^(\S+)\s+(\S+)\s+([^:]+?):\s?(.*)$""")

    // RFC 3164 syslog: "May 30 10:41:22 host sshd[123]: message" (day padded with a space).
    private val JOURNAL_RFC3164_RE =
        Regex("""^[A-Z][a-z]{2}\s+\d{1,2}\s+(\d{2}:\d{2}:\d{2})\s+\S+\s+([^:\s]+):\s?(.*)$""")

    // logread/ctime: "Wed May 30 10:41:22 2026 daemon.info sshd[123]: message".
    private val JOURNAL_CTIME_RE =
        Regex("""^(?:[A-Z][a-z]{2}\s+)?[A-Z][a-z]{2}\s+\d{1,2}\s+(\d{2}:\d{2}:\d{2})\s+\d{4}\s+\S+\s+([^:\s]+):\s?(.*)$""")

    // Windows event form: "<timestamp> Provider: Message" (two tokens before the colon).
    private val JOURNAL_WINDOWS_RE = Regex("""^(\S*T\S*)\s+([^:\s]+):\s?(.*)$""")

    /** True when the host exposes no readable log source, so the UI can explain rather than show empty. */
    fun journalUnsupported(output: String): Boolean =
        output.contains("---NOLOGS---") || output.contains("---NOJOURNAL---")

    /**
     * Parse [RemoteCommands.compareForConflicts] output.
     *
     * Anything unrecognised maps to [ConflictVerdict.UNKNOWN] rather than being dropped or assumed
     * benign: a clash we failed to classify must still be shown to the user as unverified, never
     * silently treated as identical.
     */
    fun parseTransferConflicts(output: String): List<TransferConflict> =
        output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains('\t') }
            .mapNotNull { line ->
                val f = line.split('\t')
                if (f.size < 6) return@mapNotNull null
                val name = f[0].ifBlank { return@mapNotNull null }
                val verdict = when (f[1].uppercase()) {
                    "IDENTICAL" -> ConflictVerdict.IDENTICAL
                    "DIFFERENT" -> ConflictVerdict.DIFFERENT
                    "DIR" -> ConflictVerdict.DIRECTORY
                    else -> ConflictVerdict.UNKNOWN
                }
                TransferConflict(
                    name = name,
                    verdict = verdict,
                    sourceSize = f[2].toLongOrNull() ?: 0L,
                    destSize = f[3].toLongOrNull() ?: 0L,
                    sourceMtimeSeconds = f[4].toLongOrNull() ?: 0L,
                    destMtimeSeconds = f[5].toLongOrNull() ?: 0L,
                    // Default the safe way round: only a proven-identical pair is pre-set to
                    // overwrite (it destroys nothing). Everything else defaults to Keep both.
                    action = if (verdict == ConflictVerdict.IDENTICAL) ConflictAction.OVERWRITE
                    else ConflictAction.KEEP_BOTH,
                )
            }
            .toList()

    /** What a crontab read found: the body, whether it could be read at all, and why not. */
    data class CrontabRead(val text: String, val readable: Boolean, val error: String = "")

    /** BusyBox's answer for a user with no crontab yet: `crontab: can't open 'NAME': No such file or directory`, exit 1. */
    private val BUSYBOX_NO_CRONTAB_RE = Regex("""^crontab: can't open '[^\s'/]+': No such file or directory$""")

    /**
     * Splits [RemoteCommands.CRON_READ_COMMAND]'s output into the crontab and the command's fate.
     *
     * "no crontab for <user>" is cron's own way of saying the file is empty -- every implementation
     * prints it on stderr and exits non-zero -- so it has to be recognised, or a first-time user
     * could never add their first entry. BusyBox says the same with "can't open ... No such file or
     * directory" and exit 1, but only that exact line: a permission error names the same file and
     * is a refusal. Everything else non-zero is unreadable, and an unreadable crontab must not be
     * writable: a save rewrites the whole file.
     */
    fun parseCrontabRead(output: String): CrontabRead {
        val marker = output.lastIndexOf(RemoteCommands.CRON_EXIT_MARKER)
        if (marker < 0) {
            // The command never ran to completion -- a dropped connection, or a shell that died.
            val text = output.trim()
            return CrontabRead("", false, text.ifBlank { "No response" })
        }
        val body = output.substring(0, marker)
        val status = output.substring(marker + RemoteCommands.CRON_EXIT_MARKER.length).trim().toIntOrNull() ?: -1
        if (status == 0) return CrontabRead(body.trimEnd('\n'), true)
        if (body.contains("no crontab for", ignoreCase = true)) return CrontabRead("", true)
        if (status == 1 && BUSYBOX_NO_CRONTAB_RE.matches(body.trim())) return CrontabRead("", true)
        return CrontabRead("", false, body.trim().ifBlank { "crontab exited $status" })
    }

    /**
     * The file content from a [RemoteCommands.sudoReadCommand] reply, or null when sudo refused.
     *
     * Null and "" are deliberately different: an unreadable file that looked empty would be saved
     * back as a truncation of the original.
     */
    fun parseSudoRead(output: String): String? {
        val marker = output.indexOf(RemoteCommands.SUDO_OUTPUT_MARKER)
        if (marker < 0) return null
        val after = marker + RemoteCommands.SUDO_OUTPUT_MARKER.length
        return output.substring(after).removePrefix("\n")
    }

    /**
     * The payload framed by [begin] / [end] in [output], or null when either marker is missing.
     * The framing adds exactly one newline after [begin] and one before [end]; both are removed,
     * so a payload that itself starts or ends with newlines survives byte-exact. The end marker is
     * matched at its last occurrence, so a payload containing the marker text is not cut short. A
     * missing begin marker (the exec transport truncated the reply from the front) is a refusal,
     * not an empty payload: truncated clipboard text must never pass as a successful copy.
     */
    private fun framedClipboardPayload(output: String, begin: String, end: String): String? {
        val beginAt = output.indexOf(begin)
        if (beginAt < 0) return null
        val payloadStart = beginAt + begin.length
        val endAt = output.lastIndexOf(end)
        if (endAt < payloadStart) return null
        var payload = output.substring(payloadStart, endAt)
        if (payload.startsWith("\n")) payload = payload.removePrefix("\n")
        if (payload.endsWith("\n")) payload = payload.dropLast(1)
        return payload
    }

    /**
     * [RemoteCommands.tmuxShowBufferCommand]'s output: the tmux buffer's text (empty when the
     * session or buffer is missing), or null when the framing never arrived intact.
     */
    fun parseTmuxShowBuffer(output: String): String? =
        framedClipboardPayload(output, RemoteCommands.TMUX_BUFFER_BEGIN_MARKER, RemoteCommands.TMUX_BUFFER_END_MARKER)

    /** What a host-clipboard read found: whether a tool answered, and its text when one did. */
    data class HostClipboardRead(val available: Boolean, val text: String)

    /**
     * [RemoteCommands.hostClipboardReadCommand]'s output. [HostClipboardRead.available] is false
     * when no tool answered (the none marker, or framing lost outright) — deliberately distinct
     * from an available-but-empty clipboard, which is a valid result to report as empty.
     */
    fun parseHostClipboard(output: String): HostClipboardRead {
        val payload = framedClipboardPayload(
            output,
            RemoteCommands.HOST_CLIPBOARD_BEGIN_MARKER,
            RemoteCommands.HOST_CLIPBOARD_END_MARKER,
        )
        return if (payload != null) HostClipboardRead(true, payload) else HostClipboardRead(false, "")
    }

    fun parseJournal(output: String): List<SimLog> =
        output.lineSequence()
            .map { it.trim() }
            // skip "-- Logs begin --" banners and the no-log-source marker
            .filter { it.isNotEmpty() && !it.startsWith("--") && it != "---NOLOGS---" }
            .mapNotNull { line ->
                // ctime and RFC 3164 first: a month/day/time line would otherwise be read by
                // JOURNAL_RE as time="May", host="30", ident="10". Then ISO short-iso, then the
                // Windows two-token form, then the whole line as the message.
                val ctime = JOURNAL_CTIME_RE.find(line)
                val rfc3164 = if (ctime == null) JOURNAL_RFC3164_RE.find(line) else null
                val iso = when {
                    ctime != null || rfc3164 != null -> null
                    else -> JOURNAL_RE.find(line)?.takeIf {
                        it.groupValues[1].contains('T') ||
                            Regex("""\d{4}-\d{2}-\d{2}.*""").matches(it.groupValues[1])
                    }
                }
                val windows = when {
                    ctime != null || rfc3164 != null || iso != null -> null
                    else -> JOURNAL_WINDOWS_RE.find(line)
                }
                val (timeRaw, ident, msg) = when {
                    ctime != null -> Triple(ctime.groupValues[1], ctime.groupValues[2], ctime.groupValues[3])
                    rfc3164 != null -> Triple(rfc3164.groupValues[1], rfc3164.groupValues[2], rfc3164.groupValues[3])
                    iso != null -> Triple(iso.groupValues[1], iso.groupValues[3], iso.groupValues[4])
                    windows != null -> Triple(windows.groupValues[1], windows.groupValues[2], windows.groupValues[3])
                    else -> Triple("", "", line)
                }
                val source = ident.substringBefore('[').trim().ifEmpty { "system" }
                SimLog(
                    time = extractTime(timeRaw),
                    level = inferLevel("$ident $msg"),
                    source = source,
                    message = msg,
                )
            }
            .toList()

    /**
     * A container listing's rows, each as its runtime and its fields. Every listing command starts
     * its rows with "docker" or "podman"; any other line is the host talking (an error, a banner, a
     * tool's complaint) and no row at all. Read as rows, such lines put an awk error into Volumes as
     * a volume with no name, and a row cut short threw instead of being skipped.
     */
    private fun runtimeRows(output: String, fields: Int): Sequence<Pair<String, List<String>>> =
        output.lineSequence().mapNotNull { line ->
            val raw = line.trimEnd().split('\t')
            val runtime = raw.first()
            if ((runtime == "docker" || runtime == "podman") && raw.size > fields) runtime to raw.drop(1) else null
        }

    fun parseDockerPs(output: String): List<SimContainer> =
        runtimeRows(output, fields = 4)
            .map { (runtime, t) ->
                val statusRaw = t[3].trim()
                val healthRaw = Regex("""\((healthy|unhealthy|starting)\)""", RegexOption.IGNORE_CASE)
                    .find(statusRaw)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.lowercase()
                    ?: "none"
                SimContainer(
                    id = t[0].take(12),
                    name = t.getOrElse(1) { "" }.trim().removePrefix("/"),
                    image = t.getOrElse(2) { "" },
                    status = when {
                        // A paused container reports e.g. "Up 3 hours (Paused)".
                        statusRaw.contains("Paused", ignoreCase = true) -> "paused"
                        statusRaw == "running" || statusRaw.startsWith("Up", ignoreCase = true) -> "running"
                        statusRaw.startsWith("Restarting", ignoreCase = true) -> "restarting"
                        statusRaw.startsWith("Exited", ignoreCase = true) -> "exited"
                        else -> statusRaw.ifBlank { "exited" }
                    },
                    health = healthRaw,
                    ports = t.getOrElse(4) { "" }.ifBlank { "—" },
                    group = t.getOrElse(5) { "" }.trim().takeUnless { it == "<no value>" }.orEmpty().ifEmpty { "standalone" },
                    serverId = 0,
                    composeService = t.getOrElse(6) { "" }.trim().takeUnless { it == "<no value>" }.orEmpty(),
                    composeWorkingDir = t.getOrElse(7) { "" }.trim().takeUnless { it == "<no value>" }.orEmpty(),
                    composeConfigFiles = t.getOrElse(8) { "" }.trim().takeUnless { it == "<no value>" }.orEmpty(),
                    restartCount = 0,
                    createdAt = t.getOrElse(9) { "" }.trim(),
                    runtime = runtime,
                    exitCode = Regex("""^Exited \((-?\d+)\)""", RegexOption.IGNORE_CASE)
                        .find(statusRaw)?.groupValues?.get(1)?.toIntOrNull(),
                )
            }
            .toList()

    fun parseDockerRestartCounts(output: String): Map<String, Int> =
        output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.contains('\t') }
            .mapNotNull { line ->
                val t = line.split('\t')
                if (t.size >= 3 && (t[0] == "docker" || t[0] == "podman")) {
                    val id = t[1].take(12)
                    "${t[0]}:$id" to (t[2].toIntOrNull() ?: 0)
                } else {
                    val id = t.getOrNull(0)?.take(12) ?: return@mapNotNull null
                    id to (t.getOrNull(1)?.toIntOrNull() ?: 0)
                }
            }
            .toMap()

    fun parseDockerImages(output: String): List<SimDockerImage> =
        runtimeRows(output, fields = 5)
            .map { (runtime, t) ->
                SimDockerImage(
                    id = t[0].removePrefix("sha256:").take(12),
                    repository = t[1],
                    tag = t[2],
                    size = t[3],
                    created = t[4],
                    runtime = runtime,
                )
            }
            .toList()

    fun parseDockerVolumes(output: String): List<SimDockerVolume> =
        runtimeRows(output, fields = 2)
            .filter { (_, t) -> t[0].isNotBlank() }
            .map { (runtime, t) ->
                val linksStr = t.getOrElse(4) { "0" }
                val links = linksStr.toIntOrNull() ?: 0

                SimDockerVolume(
                    name = t[0],
                    driver = t[1],
                    mountpoint = t.getOrElse(2) { "" },
                    size = t.getOrElse(3) { "" },
                    inUse = links > 0,
                    runtime = runtime,
                )
            }
            .toList()

    fun parseDockerNetworks(output: String): List<SimDockerNetwork> {
        // Detail rows come from the separate inspect, keyed by runtime and name: a network it
        // does not name keeps the listing's own fields, and an inspect that failed printed none.
        val details = output.lineSequence()
            .map { it.trimEnd().split('\t') }
            .filter { it.size > 3 && it[0] == RemoteCommands.NETWORK_INSPECT_ROW }
            .associate { t ->
                (t[1] to t[2]) to Triple(
                    t.getOrElse(4) { "" }.trim(),
                    t.getOrElse(5) { "" }.trim(),
                    t[3].trim().toIntOrNull(),
                )
            }
        return runtimeRows(output, fields = 3)
            .map { (runtime, t) ->
                val (subnet, gateway, containers) = details[runtime to t[1]] ?: Triple("", "", null)
                SimDockerNetwork(
                    id = t[0].take(12),
                    name = t[1],
                    driver = t[2],
                    subnet = subnet,
                    gateway = gateway,
                    containerCount = containers,
                    runtime = runtime,
                )
            }
            .toList()
    }

    /** Dispatch host-metrics parsing by the detected remote OS (from the @OS section). */
    fun parseMetrics(output: String, host: String = ""): HostMetrics {
        val sections = splitSections(output)
        return when (RemoteCommands.normaliseOs(sections["OS"].orEmpty())) {
            "FreeBSD" -> parseMetricsBsd(sections, "FreeBSD")
            "Darwin" -> parseMetricsDarwin(sections)
            "Windows" -> parseMetricsWindows(sections)
            else -> parseMetricsLinux(sections)
        }
    }

    /** A parser's zero defaults must never turn missing CPU/RAM/disk readings into healthy data. */
    fun hasReliableHealthMetrics(output: String, parsed: HostMetrics = parseMetrics(output)): Boolean {
        val sections = splitSections(output)
        val cpuReading = when (RemoteCommands.normaliseOs(sections["OS"].orEmpty())) {
            "Windows" -> sections["WINCPU"]?.trim()?.lineSequence()?.firstOrNull()?.trim()?.let(::decimalOrNull)
            "Darwin", "FreeBSD" -> Regex("""([+-]?[\d.]+)%\s*idle""", RegexOption.IGNORE_CASE)
                .find(sections["CPU"].orEmpty())?.groupValues?.get(1)?.toFloatOrNull()
            else -> Regex("""([+-]?[\d.]+)\s*%?\s*id""")
                .find(sections["CPU"].orEmpty())?.groupValues?.get(1)?.toFloatOrNull()
        }
        fun numericPair(text: String, totalAt: Int, usedAt: Int): Boolean {
            val cells = text.trim().split(Regex("""\s+"""))
            val total = cells.getOrNull(totalAt)?.toLongOrNull() ?: return false
            val used = cells.getOrNull(usedAt)?.toLongOrNull() ?: return false
            return total > 0 && used in 0..total
        }
        fun hasNumber(text: String, pattern: String) = Regex(pattern, RegexOption.MULTILINE).containsMatchIn(text)
        val os = RemoteCommands.normaliseOs(sections["OS"].orEmpty())
        val memoryValid = when (os) {
            "Windows" -> numericPair(sections["WINMEM"].orEmpty(), 0, 1)
            "FreeBSD" -> hasNumber(sections["SYSMEM"].orEmpty(), """^phys\s+[1-9]\d*""") &&
                hasNumber(sections["SYSMEM"].orEmpty(), """^free\s+\d+""")
            "Darwin" -> (sections["MEMSIZE"]?.trim()?.toLongOrNull() ?: 0L) > 0 &&
                hasNumber(sections["VMSTAT"].orEmpty(), """Pages free:\s+\d+""")
            else -> (numericPair(sections["MEM"].orEmpty(), 1, 2) &&
                (sections["MEM"].orEmpty().trim().split(Regex("""\s+""")).size < 7 ||
                 numericPair(sections["MEM"].orEmpty(), 1, 6))) ||
                (hasNumber(sections["MEMINFO"].orEmpty(), """MemTotal:\s+[1-9]\d*\s*kB""") &&
                 hasNumber(sections["MEMINFO"].orEmpty(), """Mem(?:Available|Free):\s+\d+\s*kB"""))
        }
        val diskSection = when (os) { "Windows" -> "WINDISK"; "Linux" -> "DISK"; else -> "DISKS" }
        val diskValid = sections[diskSection].orEmpty().lineSequence().map { it.trim().removePrefix("KB1024").trim() }.any {
            numericPair(it, 1, 2) && (os == "Windows" || it.split(Regex("""\s+""")).lastOrNull() == "/")
        }
        return cpuReading != null && cpuReading.isFinite() && cpuReading in 0f..100f && memoryValid && diskValid &&
            parsed.memTotalBytes > 0 && parsed.diskTotalBytes > 0 &&
            parsed.memUsedBytes in 0..parsed.memTotalBytes && parsed.diskUsedBytes in 0..parsed.diskTotalBytes &&
            parsed.cpuPercent.isFinite() && parsed.memPercent.isFinite() && parsed.diskPercent.isFinite()
    }

    private fun parseMetricsLinux(sections: Map<String, String>): HostMetrics {
        // CPU idle: GNU top "95.6 id" or BusyBox top "98% idle" → 100 - idle.
        val cpu = sections["CPU"]?.let { line ->
            Regex("""([+-]?[\d.]+)\s*%?\s*id""").find(line)?.groupValues?.get(1)?.toFloatOrNull()
                ?.let { (100f - it).coerceIn(0f, 100f) }
        } ?: 0f
        // MEM (free -b): "Mem:  total used free shared buff/cache available"
        var memTotal = 0L; var memUsed = 0L
        sections["MEM"]?.trim()?.takeIf { it.isNotEmpty() }?.split(Regex("\\s+"))?.let { t ->
            memTotal = t.getOrNull(1)?.toLongOrNull() ?: 0L
            val available = t.getOrNull(6)?.toLongOrNull()
            memUsed = if (available != null) (memTotal - available).coerceAtLeast(0L)
                      else (t.getOrNull(2)?.toLongOrNull() ?: 0L)
        }
        // Fallback to /proc/meminfo (values in kB) when `free` was unavailable/oddly-shaped
        // (common on BusyBox/Alpine), so we don't silently report 0% memory.
        if (memTotal == 0L) {
            val info = sections["MEMINFO"].orEmpty()
            fun kb(field: String): Long? =
                Regex("""$field:\s+(\d+)\s*kB""", RegexOption.IGNORE_CASE)
                    .find(info)?.groupValues?.get(1)?.toLongOrNull()
            val totalKb = kb("MemTotal")
            if (totalKb != null) {
                memTotal = totalKb * 1024
                val availKb = kb("MemAvailable") ?: kb("MemFree")
                memUsed = if (availKb != null) ((totalKb - availKb) * 1024).coerceAtLeast(0L) else 0L
            }
        }
        // DISK (df -PB1 /): "fs total used avail use% /". A leading KB1024 token marks the
        // BusyBox df -Pk fallback, whose sizes are 1024-byte blocks.
        var diskTotal = 0L; var diskUsed = 0L
        sections["DISK"]?.trim()?.split(Regex("\\s+"))?.let { raw ->
            val kb = raw.firstOrNull() == "KB1024"
            val t = if (kb) raw.drop(1) else raw
            val scale = if (kb) 1024L else 1L
            diskTotal = (t.getOrNull(1)?.toLongOrNull() ?: 0L) * scale
            diskUsed = (t.getOrNull(2)?.toLongOrNull() ?: 0L) * scale
        }
        // LOAD: "0.08 0.11 0.09 1/297 1234"
        var l1 = 0f; var l5 = 0f; var l15 = 0f; var procs = 0
        sections["LOAD"]?.trim()?.split(Regex("\\s+"))?.let { t ->
            l1 = t.getOrNull(0)?.toFloatOrNull() ?: 0f
            l5 = t.getOrNull(1)?.toFloatOrNull() ?: 0f
            l15 = t.getOrNull(2)?.toFloatOrNull() ?: 0f
            procs = t.getOrNull(3)?.substringAfter('/')?.toIntOrNull() ?: 0
        }
        val uptime = sections["UP"]?.trim()?.split(Regex("\\s+"))?.getOrNull(0)
            ?.toDoubleOrNull()?.toLong() ?: 0L
        val procCount = sections["PROC"]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: procs

        // CPU temperature: hottest thermal zone, reported in millidegrees Celsius.
        // IO-error sentinels (e.g. -100°C / -100000 millidegrees) are missing, not a reading.
        val cpuTempC = sections["TEMP"]?.lineSequence()
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?.maxOrNull()
            ?.let { if (it > 1000) it / 1000f else it.toFloat() }
            ?.takeIf { it > 0f }

        val tcpConnections = sections["TCP"]?.trim()?.lines()?.lastOrNull()?.trim()?.toIntOrNull() ?: 0

        // Attach SMART health to each mount by matching its block device (strip /dev/ and partition).
        val smart = parseSmart(sections["SMART"].orEmpty())
        val disks = parseDisks(sections["DISKS"].orEmpty()).map { d ->
            val dev = d.filesystem.removePrefix("/dev/").replace(Regex("p?\\d+$"), "")
            d.copy(health = smart[dev].orEmpty())
        }

        // Prefer the distro pretty-name (Raspberry Pi OS, Ubuntu 22.04, Alpine, …) over bare "Linux".
        val osLabel = sections["DISTRO"]?.trim()?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
            ?.takeIf { it.isNotEmpty() } ?: "Linux"

        val platforms = parsePlatforms(sections) + "linux"

        return HostMetrics(
            cpu, memUsed, memTotal, diskUsed, diskTotal, l1, l5, l15, uptime, procCount,
            cpuTempC = cpuTempC, tcpConnections = tcpConnections, disks = disks, os = osLabel,
            platforms = platforms, unavailable = parseUnavailable(sections), partial = parsePartial(sections),
        )
    }

    /** FreeBSD/OpenBSD metrics (sysctl/df -k/netstat). Per-core/temp/disk-I/O/SMART are not collected. */
    private fun parseMetricsBsd(sections: Map<String, String>, os: String): HostMetrics {
        val mem = sections["SYSMEM"].orEmpty()
        fun sm(key: String): Long = Regex("""^$key\s+(\d+)""", RegexOption.MULTILINE)
            .find(mem)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val pageSize = sm("pagesize").takeIf { it > 0 } ?: 4096L
        val freeBytes = (sm("free") + sm("inactive") + sm("cache")) * pageSize
        val metrics = bsdFamilyMetrics(sections, memTotal = sm("phys"), freeBytes = freeBytes, os = os, platform = "freebsd")
        return metrics.copy(platforms = metrics.platforms + parsePlatforms(sections))
    }

    /** The probe's `@PLATFORM` lines: one platform key ([HostMetrics.platforms]) per line. */
    private fun parsePlatforms(sections: Map<String, String>): Set<String> =
        sections["PLATFORM"].orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** macOS metrics: like BSD but memory from vm_stat + hw.memsize. */
    private fun parseMetricsDarwin(sections: Map<String, String>): HostMetrics {
        val memTotal = sections["MEMSIZE"]?.trim()?.toLongOrNull() ?: 0L
        val vmstat = sections["VMSTAT"].orEmpty()
        val pageSize = Regex("""page size of (\d+) bytes""").find(vmstat)?.groupValues?.get(1)?.toLongOrNull() ?: 4096L
        fun pages(label: String): Long = Regex("""$label:\s+(\d+)""").find(vmstat)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val freeBytes = (pages("Pages free") + pages("Pages inactive") + pages("Pages speculative")) * pageSize
        return bsdFamilyMetrics(sections, memTotal = memTotal, freeBytes = freeBytes, os = "Darwin", platform = "darwin")
    }

    /** What BSD and macOS report the same way (top, df -k, sysctl boot time, netstat); only memory differs. */
    private fun bsdFamilyMetrics(
        sections: Map<String, String>,
        memTotal: Long,
        freeBytes: Long,
        os: String,
        platform: String,
    ): HostMetrics {
        val cpu = sections["CPU"]?.let { line ->
            Regex("""([+-]?[\d.]+)%\s*idle""", RegexOption.IGNORE_CASE).find(line)?.groupValues?.get(1)
                ?.toFloatOrNull()?.let { (100f - it).coerceIn(0f, 100f) }
        } ?: 0f
        val memUsed = (memTotal - freeBytes).coerceAtLeast(0L)
        val disks = parseDisks(sections["DISKS"].orEmpty(), blockBytes = 1024L)
        val root = disks.firstOrNull { it.mount == "/" }
        val load = sections["LOADAVG"].orEmpty().let {
            Regex("""[\d.]+""").findAll(it).mapNotNull { m -> m.value.toFloatOrNull() }.toList()
        }
        val boot = Regex("""sec\s*=\s*(\d+)""").find(sections["BOOT"].orEmpty())?.groupValues?.get(1)?.toLongOrNull()
        val now = sections["NOW"]?.trim()?.toLongOrNull()
        val uptime = if (boot != null && now != null) (now - boot).coerceAtLeast(0L) else 0L
        val tcp = sections["TCP"]?.trim()?.toIntOrNull() ?: 0
        val procCount = sections["PROC"]?.trim()?.toIntOrNull() ?: 0
        return HostMetrics(
            cpu, memUsed, memTotal, root?.usedBytes ?: 0L, root?.totalBytes ?: 0L,
            load.getOrElse(0) { 0f }, load.getOrElse(1) { 0f }, load.getOrElse(2) { 0f }, uptime, procCount,
            tcpConnections = tcp, disks = disks, netInterfaces = parseBsdNetstat(sections["NETSTAT"].orEmpty()), os = os, platforms = setOf(platform),
            unavailable = parseUnavailable(sections), partial = parsePartial(sections),
        )
    }

    /** Windows (PowerShell) best-effort: CPU load %, memory, logical disks, uptime, proc count. */
    private fun parseMetricsWindows(sections: Map<String, String>): HostMetrics {
        val cpu = sections["WINCPU"]?.trim()?.lines()?.firstOrNull()?.trim()?.let(::decimalOrNull)?.coerceIn(0f, 100f) ?: 0f
        var memTotal = 0L; var memUsed = 0L
        sections["WINMEM"]?.trim()?.split(Regex("\\s+"))?.let { t ->
            memTotal = t.getOrNull(0)?.toLongOrNull() ?: 0L
            val free = t.getOrNull(1)?.toLongOrNull() ?: 0L
            memUsed = (memTotal - free).coerceAtLeast(0L)
        }
        val disks = sections["WINDISK"].orEmpty().lineSequence().mapNotNull { line ->
            val t = line.trim().split(Regex("\\s+"))
            if (t.size < 3) return@mapNotNull null
            val total = t[1].toLongOrNull() ?: return@mapNotNull null
            val free = t[2].toLongOrNull() ?: 0L
            if (total <= 0) return@mapNotNull null
            DiskUsage(mount = t[0], filesystem = t[0], totalBytes = total, usedBytes = (total - free).coerceAtLeast(0L))
        }.toList()
        val root = disks.firstOrNull()
        val uptime = sections["WINUP"]?.trim()?.lines()?.firstOrNull()?.trim()?.toDoubleOrNull()?.toLong() ?: 0L
        val procCount = sections["WINPROC"]?.trim()?.lines()?.lastOrNull()?.trim()?.toIntOrNull() ?: 0
        return HostMetrics(
            cpu, memUsed, memTotal, root?.usedBytes ?: 0L, root?.totalBytes ?: 0L,
            0f, 0f, 0f, uptime, procCount, disks = disks, os = "Windows", platforms = setOf("windows"),
        )
    }

    /** Parse `netstat -ibn` (BSD/macOS) into per-interface RX/TX byte totals (first row per iface). */
    private fun parseBsdNetstat(output: String): List<NetInterface> {
        val map = LinkedHashMap<String, NetInterface>()
        // FreeBSD puts Idrop between Ierrs and Ibytes (Ibytes 7, Obytes 10); macOS omits it
        // (Ibytes 6, Obytes 9). Read the columns from the header row instead of fixing indexes.
        var rxIndex = 7
        var txIndex = 10
        for (line in output.lineSequence()) {
            val t = line.trim().split(Regex("\\s+"))
            if (t.firstOrNull() == "Name") {
                val rx = t.indexOf("Ibytes")
                val tx = t.indexOf("Obytes")
                if (rx >= 0 && tx >= 0) {
                    rxIndex = rx
                    txIndex = tx
                }
                continue
            }
            if (t.size <= maxOf(rxIndex, txIndex)) continue
            val name = t[0]
            if (name.isEmpty() || name == "lo0" || name in map) continue
            val rx = t.getOrNull(rxIndex)?.toLongOrNull() ?: continue
            val tx = t.getOrNull(txIndex)?.toLongOrNull() ?: continue
            map[name] = NetInterface(name, rx, tx)
        }
        return map.values.toList()
    }

    /** SMART health lines "<device>\t<health>" → device -> health. */
    fun parseSmart(output: String): Map<String, String> =
        output.lineSequence()
            .mapNotNull { line ->
                val t = line.split('\t')
                if (t.size < 2) return@mapNotNull null
                val dev = t[0].trim(); val health = t[1].trim()
                if (dev.isEmpty() || health.isEmpty()) null else dev to health
            }
            .toMap()

    /** Per-whole-disk cumulative read/write bytes from /proc/diskstats (sectors are 512 bytes). */
    fun parseDiskIo(output: String): Map<String, DiskIo> {
        val whole = Regex("^(sd[a-z]+|nvme\\d+n\\d+|vd[a-z]+|xvd[a-z]+|mmcblk\\d+|hd[a-z]+)$")
        val map = LinkedHashMap<String, DiskIo>()
        for (line in output.lineSequence()) {
            val t = line.trim().split(Regex("\\s+"))
            if (t.size < 10) continue
            val name = t[2]
            if (!whole.matches(name)) continue
            val read = (t[5].toLongOrNull() ?: 0L) * 512L
            val write = (t[9].toLongOrNull() ?: 0L) * 512L
            map[name] = DiskIo(name, read, write)
        }
        return map
    }


    /** Pseudo / virtual filesystems we don't want to show as "disks". */
    private val PSEUDO_FS = setOf(
        "tmpfs", "devtmpfs", "overlay", "squashfs", "proc", "sysfs", "cgroup", "cgroup2",
        "devfs", "fdescfs", "procfs", "none", "udev", "ramfs", "efivarfs", "shm", "mqueue",
    )

    /**
     * Parse `df` (all mounts) into per-partition usage, excluding pseudo filesystems. [blockBytes]
     * scales the size columns: 1 for `df -PB1` (Linux, already bytes), 1024 for `df -Pk` (BSD/macOS).
     */
    fun parseDisks(output: String, blockBytes: Long = 1L): List<DiskUsage> =
        output.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { line ->
                // A line-leading KB1024 token marks the BusyBox df -Pk fallback (1024-byte blocks).
                val raw = line.split(Regex("\\s+"))
                val kb = raw.firstOrNull() == "KB1024"
                val t = if (kb) raw.drop(1) else raw
                val scale = if (kb) 1024L else blockBytes
                if (t.size < 6) return@mapNotNull null
                val fs = t[0]
                if (PSEUDO_FS.any { fs.equals(it, ignoreCase = true) }) return@mapNotNull null
                val total = t[1].toLongOrNull() ?: return@mapNotNull null
                if (total <= 0L) return@mapNotNull null
                val used = t[2].toLongOrNull() ?: 0L
                val mount = t.subList(5, t.size).joinToString(" ")
                if (mount.startsWith("/proc") || mount.startsWith("/sys") || mount.startsWith("/dev") || mount.startsWith("/run")) return@mapNotNull null
                DiskUsage(mount = mount, filesystem = fs, totalBytes = total * scale, usedBytes = used * scale)
            }
            .distinctBy { it.mount }
            .toList()

    /** Per-CPU jiffies from /proc/stat: name -> (idleJiffies, totalJiffies). Used to derive rates. */
    fun parseProcStat(output: String): Map<String, Pair<Long, Long>> {
        val map = LinkedHashMap<String, Pair<Long, Long>>()
        for (line in output.lineSequence()) {
            val t = line.trim().split(Regex("\\s+"))
            if (t.size < 5 || !t[0].startsWith("cpu")) continue
            val nums = t.drop(1).mapNotNull { it.toLongOrNull() }
            if (nums.size < 4) continue
            val idle = nums[3] + (nums.getOrNull(4) ?: 0L) // idle + iowait
            val total = nums.sum()
            map[t[0]] = idle to total
        }
        return map
    }

    fun computeCpuUsageDelta(
        prev: Map<String, Pair<Long, Long>>?,
        cur: Map<String, Pair<Long, Long>>,
        cpuName: String,
    ): Float? {
        if (prev == null) return null
        val p = prev[cpuName] ?: return null
        val c = cur[cpuName] ?: return null
        val idleDelta = (c.first - p.first).toFloat()
        val totalDelta = (c.second - p.second).toFloat()
        return if (totalDelta <= 0f) 0f else ((1f - idleDelta / totalDelta) * 100f).coerceIn(0f, 100f)
    }

    fun computePerCoreCpuDeltas(
        prev: Map<String, Pair<Long, Long>>?,
        cur: Map<String, Pair<Long, Long>>,
    ): List<Float> {
        if (prev == null) return emptyList()
        return cur.keys
            .filter { it != "cpu" && it.startsWith("cpu") }
            .sortedBy { it.removePrefix("cpu").toIntOrNull() ?: 0 }
            .map { computeCpuUsageDelta(prev, cur, it) ?: 0f }
    }

    /** Per-interface cumulative RX/TX bytes from /proc/net/dev. */
    fun parseNetDev(output: String): Map<String, Pair<Long, Long>> {
        val map = LinkedHashMap<String, Pair<Long, Long>>()
        for (line in output.lineSequence()) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val name = line.substring(0, colon).trim()
            if (name.isEmpty() || name == "lo") continue
            val nums = line.substring(colon + 1).trim().split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            if (nums.size < 9) continue
            map[name] = nums[0] to nums[8] // rxBytes, txBytes
        }
        return map
    }

    // ── helpers ──

    /** Section name -> reason, for sections the probe reported as `!UNAVAILABLE <reason>`. */
    fun parseUnavailable(sections: Map<String, String>): Map<String, String> =
        sections.mapNotNull { (name, body) ->
            body.lineSequence()
                .firstOrNull { it.startsWith(UNAVAILABLE_MARKER) }
                ?.removePrefix(UNAVAILABLE_MARKER)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { name to it }
        }.toMap()

    const val UNAVAILABLE_MARKER = "!UNAVAILABLE"

    /** Section name -> what that section left out and why, next to the rows it does have. */
    internal fun parsePartial(sections: Map<String, String>): Map<String, String> =
        sections.mapNotNull { (name, body) -> PartialReads.reason(body)?.let { name to it } }.toMap()

    fun splitSections(output: String): Map<String, String> {
        val map = HashMap<String, String>()
        var key: String? = null
        val sb = StringBuilder()
        fun flush() { if (key != null) map[key!!] = sb.toString().trim() }
        for (line in output.lineSequence()) {
            if (line.startsWith("@")) {
                flush(); sb.setLength(0); key = line.substring(1).trim()
            } else {
                sb.append(line).append('\n')
            }
        }
        flush()
        return map
    }

    /** A decimal that may use a single comma ("12,5" from a localized PowerShell), or null. */
    private fun decimalOrNull(text: String): Float? {
        val normalized = if (text.count { it == ',' } == 1 && '.' !in text) text.replace(',', '.') else text
        return normalized.toFloatOrNull()
    }

    private fun extractTime(ts: String): String {
        // "2026-05-30T10:41:22+0530" → "10:41:22"; fall back to raw
        val afterT = ts.substringAfter('T', ts)
        val m = Regex("""(\d{2}:\d{2}:\d{2})""").find(afterT)
        return m?.groupValues?.get(1) ?: afterT.take(8)
    }

    private fun inferLevel(text: String): String {
        val l = text.lowercase()
        return when {
            // No trailing \b: these are word *stems*, and a closing boundary disabled every one
            // of them. "fail" could not match "failure" or "failing", "error" could not match
            // "errors", and "deprecat" — plainly written as a stem — could only ever match the
            // literal string "deprecat". Real errors were being shown as INFO in Monitor → Logs and
            // in Fleet broadcast output, which is exactly backwards for triage. The leading \b is
            // kept so a stem must still start a word and cannot match mid-token ("shutdown" is
            // still INFO).
            Regex("\\b(error|fail|failed|fatal|critical|denied|refused|panic|segfault)").containsMatchIn(l) -> "ERROR"
            Regex("\\b(warn|warning|deprecat|timeout|retry)").containsMatchIn(l) -> "WARN"
            else -> "INFO"
        }
    }

    /**
     * Disk and GPU use per process from the samples [RemoteCommands.PROCESSES] appends. Rates are
     * the difference between the two samples over the time between them; Windows sends its own
     * rates instead ([RemoteCommands.PROCESSES_WINDOWS]). A process whose counters
     * could not be read is absent rather than zero. [ProcessUsage.gpuReported] is true when the
     * host reported any GPU use source at all, so the GPU column only shows where it applies.
     */
    fun parseProcessUsage(output: String): ProcessUsage {
        val nvidia = output.substringAfter(RemoteCommands.PROCESS_NVIDIA_MARKER, "")
        val samples = output.substringBefore(RemoteCommands.PROCESS_NVIDIA_MARKER)
            .split(RemoteCommands.PROCESS_SAMPLE_MARKER).drop(1).map(::parseProcessSample)
        val disk = mutableMapOf<Int, DiskRate>()
        val gpu = mutableMapOf<Int, Float>()
        var gpuReported = false
        if (samples.size >= 2) {
            val (first, second) = samples[0] to samples[1]
            val seconds = if (first.atNanos != null && second.atNanos != null && second.atNanos > first.atNanos) {
                (second.atNanos - first.atNanos) / 1e9
            } else {
                1.0
            }
            second.io.forEach { (pid, after) ->
                val before = first.io[pid] ?: return@forEach
                disk[pid] = DiskRate(
                    readBytesPerSecond = ((after.first - before.first).coerceAtLeast(0) / seconds).toLong(),
                    writeBytesPerSecond = ((after.second - before.second).coerceAtLeast(0) / seconds).toLong(),
                )
            }
            gpuReported = listOf(first, second).any { it.engineNanos.isNotEmpty() || it.cycles.isNotEmpty() }
            // Busiest engine: adding engines up (render + video + copy) can pass 100%.
            fun busy(pid: Int, engine: String, used: Long, available: Double): Double {
                val capacity = second.capacity[pid]?.get(engine) ?: 1
                return if (available > 0) used.coerceAtLeast(0) / (available * capacity) else 0.0
            }
            (second.engineNanos.keys + second.cycles.keys).forEach { pid ->
                val byTime = second.engineNanos[pid].orEmpty().mapNotNull { (engine, nanos) ->
                    val start = first.engineNanos[pid]?.get(engine) ?: return@mapNotNull null
                    busy(pid, engine, nanos - start, seconds * 1e9)
                }
                // xe counts cycles; its share of the GPU's total cycles over the same span.
                val byCycles = second.cycles[pid].orEmpty().mapNotNull { (engine, cycles) ->
                    val start = first.cycles[pid]?.get(engine) ?: return@mapNotNull null
                    val total = second.totalCycles[pid]?.get(engine) ?: return@mapNotNull null
                    val totalStart = first.totalCycles[pid]?.get(engine) ?: return@mapNotNull null
                    busy(pid, engine, cycles - start, (total - totalStart).toDouble())
                }
                val busiest = (byTime + byCycles).maxOrNull() ?: return@forEach
                gpu[pid] = (busiest * 100).coerceIn(0.0, 100.0).toFloat()
            }
        }
        // `nvidia-smi pmon` columns: gpu pid type sm mem ... command; "-" means idle.
        nvidia.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.forEach { line ->
            val t = line.split(Regex("\\s+"))
            val pid = t.getOrNull(1)?.toIntOrNull() ?: return@forEach
            gpuReported = true
            val sm = t.getOrNull(3)?.toFloatOrNull() ?: 0f
            gpu[pid] = maxOf(gpu[pid] ?: 0f, sm.coerceIn(0f, 100f))
        }
        // pmon prints its "# gpu  pid ..." header only when the driver answered.
        if (nvidia.lineSequence().any { it.trimStart().startsWith("#") }) gpuReported = true
        // Windows works the rates out itself (see [RemoteCommands.PROCESSES_WINDOWS]).
        processSection(output, RemoteCommands.PROCESS_RATES_MARKER).forEach { t ->
            val pid = t.getOrNull(0)?.toIntOrNull() ?: return@forEach
            val read = t.getOrNull(1)?.toLongOrNull() ?: return@forEach
            val write = t.getOrNull(2)?.toLongOrNull() ?: return@forEach
            disk[pid] = DiskRate(read.coerceAtLeast(0), write.coerceAtLeast(0))
        }
        if (output.contains(RemoteCommands.PROCESS_GPU_MARKER)) {
            gpuReported = true
            processSection(output, RemoteCommands.PROCESS_GPU_MARKER).forEach { t ->
                val pid = t.getOrNull(0)?.toIntOrNull() ?: return@forEach
                val busiest = t.getOrNull(1)?.toFloatOrNull() ?: return@forEach
                gpu[pid] = maxOf(gpu[pid] ?: 0f, busiest.coerceIn(0f, 100f))
            }
        }
        val missingTool = HostTool.NvidiaSmi.takeIf { output.contains(RemoteCommands.PROCESS_NVIDIA_SMI_MISSING_MARKER) }
        return ProcessUsage(disk, gpu, gpuReported, missingTool)
    }

    /**
     * The sessions [RemoteCommands.TMUX_LIST_SESSIONS] listed, oldest first, or null when the host
     * has no tmux. No running tmux server is simply no sessions. The keepalive session
     * ([RemoteCommands.TMUX_KEEPALIVE_SESSION]) is dropped centrally here, so no picker ever
     * offers it and it is never saved as a restorable entry; callers that must tell a live
     * keepalive-only server from a gone one use [hasAnyTmuxSession] on the raw reply instead.
     */
    fun parseTmuxSessions(output: String): List<RemoteTmuxSession>? {
        if (output.contains(RemoteCommands.TMUX_MISSING_MARKER)) return null
        return parseTmuxSessionLines(output, includeKeepalive = false).sortedBy { it.createdAtMs }
    }

    /**
     * Whether a raw [RemoteCommands.TMUX_LIST_SESSIONS] reply lists at least one live session,
     * counting the keepalive session [parseTmuxSessions] hides: a server whose only remaining
     * session is the keepalive is alive, not gone. The missing-tmux marker counts as none.
     */
    fun hasAnyTmuxSession(output: String): Boolean {
        if (output.contains(RemoteCommands.TMUX_MISSING_MARKER)) return false
        return parseTmuxSessionLines(output, includeKeepalive = true).isNotEmpty()
    }

    /**
     * The exit status a session ended with, from [RemoteCommands.tmuxPaneDeadQuery]'s reply (one
     * `1 3` / `0 ` line per pane): the first pane's status, only when there is at least one pane
     * and every pane is dead. Null while any pane lives, or when the reply is unreadable (empty,
     * an SSH error, a tmux too old for the format). A dead pane whose status does not parse
     * reports the generic failure status 1 rather than pretending it exited cleanly.
     */
    fun parseTmuxPaneDead(output: String): Int? {
        val panes = output.lineSequence()
            .map { line -> line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() } }
            .filter { it.isNotEmpty() }
            .toList()
        if (panes.isEmpty() || panes.any { it.first() != "1" }) return null
        return panes.first().getOrNull(1)?.toIntOrNull() ?: 1
    }

    private fun parseTmuxSessionLines(output: String, includeKeepalive: Boolean): List<RemoteTmuxSession> =
        output.lineSequence().map { it.trimEnd('\r') }.mapNotNull { line ->
            val t = line.split(' ', limit = 4)
            val created = t.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            val name = t.getOrNull(3)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (!includeKeepalive && name == RemoteCommands.TMUX_KEEPALIVE_SESSION) return@mapNotNull null
            RemoteTmuxSession(
                name = name,
                windows = t[2].toIntOrNull() ?: 0,
                attachedClients = t[1].toIntOrNull() ?: 0,
                createdAtMs = created * 1000,
            )
        }.toList()

    /** The whitespace-split lines of the section [marker] starts, up to the next one. */
    private fun processSection(output: String, marker: String): List<List<String>> =
        output.substringAfter(marker, "").substringBefore(RemoteCommands.PROCESS_SECTION_PREFIX)
            .lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .map { it.split(Regex("\\s+")) }.toList()

    private class ProcessSample(
        val atNanos: Long?,
        /** pid → (read bytes, write bytes). */
        val io: Map<Int, Pair<Long, Long>>,
        /** pid → engine key → busy nanoseconds, summed over the process's distinct DRM clients. */
        val engineNanos: Map<Int, Map<String, Long>>,
        /** pid → engine key → busy cycles, for drivers that count cycles instead of time (xe). */
        val cycles: Map<Int, Map<String, Long>>,
        /** pid → engine key → the GPU's total cycles at the moment [cycles] was read. */
        val totalCycles: Map<Int, Map<String, Long>>,
        /** pid → engine key → how many engines of that class the device has. */
        val capacity: Map<Int, Map<String, Int>>,
    )

    // Lines look like "/proc/123/io:read_bytes: 4096" and "/proc/123/fdinfo/7:drm-engine-gfx: 1234 ns".
    private fun parseProcessSample(block: String): ProcessSample {
        val lines = block.lines()
        val atNanos = lines.firstOrNull()?.trim()?.toLongOrNull()
        val read = mutableMapOf<Int, Long>()
        val written = mutableMapOf<Int, Long>()
        // One DRM client can sit behind several file descriptors; count each client once.
        val clients = mutableMapOf<Pair<Int, String>, MutableMap<String, String>>()
        lines.drop(1).forEach { line ->
            val path = line.substringBefore(':')
            val pid = path.removePrefix("/proc/").substringBefore('/').toIntOrNull() ?: return@forEach
            val key = line.substringAfter(':').substringBefore(':').trim()
            val value = line.substringAfter(':').substringAfter(':').trim()
            when {
                path.endsWith("/io") && key == "read_bytes" -> value.toLongOrNull()?.let { read[pid] = it }
                path.endsWith("/io") && key == "write_bytes" -> value.toLongOrNull()?.let { written[pid] = it }
                key.startsWith("drm-") -> clients.getOrPut(pid to path) { mutableMapOf() }[key] = value
            }
        }
        val io = read.keys.intersect(written.keys).associateWith { read.getValue(it) to written.getValue(it) }
        val engineNanos = mutableMapOf<Int, MutableMap<String, Long>>()
        val cycles = mutableMapOf<Int, MutableMap<String, Long>>()
        // A device's total is the same for each of its clients, so it is kept, not added up.
        val totalCycles = mutableMapOf<Int, MutableMap<String, Long>>()
        val capacity = mutableMapOf<Int, MutableMap<String, Int>>()
        fun add(into: MutableMap<Int, MutableMap<String, Long>>, pid: Int, engine: String, amount: Long) {
            val engines = into.getOrPut(pid) { mutableMapOf() }
            engines[engine] = (engines[engine] ?: 0L) + amount
        }
        clients.entries
            .distinctBy { (fd, fields) -> Triple(fd.first, fields["drm-pdev"], fields["drm-client-id"] ?: fd.second) }
            .forEach { (fd, fields) ->
                val device = fields["drm-pdev"].orEmpty()
                fields.forEach { (key, value) ->
                    when {
                        key.startsWith("drm-engine-capacity-") ->
                            capacity.getOrPut(fd.first) { mutableMapOf() }["$device/${key.removePrefix("drm-engine-capacity-")}"] =
                                value.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        key.startsWith("drm-engine-") -> value.substringBefore(' ').toLongOrNull()?.let { nanos ->
                            add(engineNanos, fd.first, "$device/${key.removePrefix("drm-engine-")}", nanos)
                        }
                        key.startsWith("drm-total-cycles-") -> value.toLongOrNull()?.let { total ->
                            totalCycles.getOrPut(fd.first) { mutableMapOf() }["$device/${key.removePrefix("drm-total-cycles-")}"] = total
                        }
                        key.startsWith("drm-cycles-") -> value.toLongOrNull()?.let { used ->
                            add(cycles, fd.first, "$device/${key.removePrefix("drm-cycles-")}", used)
                        }
                    }
                }
            }
        return ProcessSample(atNanos, io, engineNanos, cycles, totalCycles, capacity)
    }

    fun humanBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble(); var i = 0
        while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
        return if (i == 0) "${bytes} B" else "${formatOneDecimalUs(v)} ${units[i]}"
    }

    fun formatOneDecimalUs(value: Double): String {
        val scaled = (value * 10.0 + 0.5).toLong()
        val whole = scaled / 10
        val frac = scaled % 10
        return "$whole.$frac"
    }
}

/**
 * One answer of [RemoteCommands.tmuxAlternateOnQuery]: whether a full-screen TUI owns the pane,
 * and whether the pane's foreground program is itself a terminal multiplexer (GNU screen, tmux,
 * zellij), whose own scrolling a PageUp/PageDown cannot reach.
 */
data class PaneAltState(val tuiActive: Boolean, val nestedMultiplexer: Boolean) {
    companion object {
        private val MULTIPLEXERS = setOf("screen", "tmux", "zellij")

        fun parse(out: String?): PaneAltState {
            val parts = out?.trim()?.split(' ', limit = 2).orEmpty()
            val command = parts.getOrNull(1)?.trim()?.substringAfterLast('/')?.lowercase().orEmpty()
            return PaneAltState(
                tuiActive = parts.firstOrNull() == "1",
                nestedMultiplexer = command in MULTIPLEXERS || command.startsWith("tmux:"),
            )
        }
    }
}
