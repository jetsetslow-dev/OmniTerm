package com.jetsetslow.omniterm.data

/**
 * Checks that show what they could read plus why the rest is missing.
 *
 * One part of a host that hangs (a network mount that went away, a container runtime or a drive
 * that stopped answering) must not hide the parts that work, and must not go unmentioned either.
 * A script prints its rows and then `!PARTIAL <reason>`; `!UNAVAILABLE <reason>` stays the marker
 * for a section with no rows at all.
 *
 * All of it is POSIX sh on one line (dash, BusyBox and FreeBSD's sh run it), and needs
 * [RemoteCommands.OT_HELPER] in front.
 */
object PartialReads {
    const val MARKER = "!PARTIAL"

    /** The reasons [output] gives for what it left out, in order. */
    fun reasons(output: String): List<String> =
        output.lineSequence().map { it.trim() }
            .filter { it.startsWith("$MARKER ") }
            .map { it.removePrefix(MARKER).trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()

    /** [reasons] as one text for the screen, or null when nothing was left out. */
    fun reason(output: String): String? = reasons(output).takeIf { it.isNotEmpty() }?.joinToString("\n")

    /** `ot_late <status>`: whether `ot` ended the command (timeout, BusyBox, perl's alarm). */
    const val LATE = "ot_late(){ case \$1 in 124|137|142|143) return 0;; esac; return 1; }; "

    /**
     * `ot_try <seconds> <command…>`: its output in `OT_O`, or why there is none as an
     * `!UNAVAILABLE` line. A tool that hangs or fails has not said "nothing wrong".
     */
    val TRY = LATE + script(
        """
        ot_try(){ OT_O=${'$'}(ot "${'$'}@" 2>/dev/null); OT_C=${'$'}?;
        [ ${'$'}OT_C = 0 ] && return 0;
        if ot_late ${'$'}OT_C; then echo "!UNAVAILABLE ${'$'}2 did not answer within ${'$'}{1}s";
        else echo "!UNAVAILABLE ${'$'}2 failed (exit ${'$'}OT_C)"; fi; return 1; };
        """,
    )

    /**
     * Storage that survives a dead network mount. `df` asks every mount, and one NFS or SMB share
     * whose server is gone blocks it for good. When it does not answer, each local filesystem is
     * asked by itself, so the network ones are never touched, and the reason names them.
     *
     * - `ot_disks -PB1|-Pk`: the rows of every mount, without df's header.
     * - `ot_root -PB1|-Pk`: the row of `/`.
     * - `ot_space`: `df -h` for a person to read, with the same fallback.
     *
     * Rows in 1024-byte blocks start with `KB1024`; [RemoteParsers.parseDisks] reads both.
     */
    val STORAGE = LATE + script(
        """
        ot_row(){ OT_V=${'$'}(ot 2 stat -f -c '%S %b %f %a' "${'$'}2" 2>/dev/null </dev/null); ot_late ${'$'}? && return 1;
        if [ -n "${'$'}OT_V" ]; then
        OT_V=${'$'}(printf '%s\n' "${'$'}OT_V" | awk '{printf "%.0f %.0f %.0f", ${'$'}1*${'$'}2, ${'$'}1*(${'$'}2-${'$'}3), ${'$'}1*${'$'}4}');
        printf '%s %s - %s\n' "${'$'}1" "${'$'}OT_V" "${'$'}2"; return 0; fi;
        OT_V=${'$'}(ot 2 df -Pk "${'$'}2" 2>/dev/null </dev/null); ot_late ${'$'}? && return 1;
        [ -n "${'$'}OT_V" ] || return 1; printf '%s\n' "${'$'}OT_V" | tail -n 1 | sed 's/^/KB1024 /'; };

        ot_left(){ OT_N=${'$'}((OT_N+1)); if [ ${'$'}OT_N -le 5 ]; then OT_L="${'$'}OT_L${'$'}{OT_L:+, }${'$'}1"; fi; };

        ot_local(){ OT_N=0; OT_L=; OT_G=0; OT_B=0; OT_S=' ';
        if [ -r /proc/mounts ]; then
        while read -r s m t o; do
        case ${'$'}m in *\\*) m=${'$'}(printf '%b' "${'$'}(printf '%s' "${'$'}m" | sed 's/\\/\\0/g')" | tr '\n\r\t' '   ');; esac;
        case ${'$'}m in /proc|/proc/*|/sys|/sys/*|/dev|/dev/*|/run|/run/*) continue;; esac;
        case ${'$'}t in
        rootfs|autofs|squashfs|fuse.lxcfs|fuse.portal|fuse.gvfsd-fuse|fuse.snapfuse) continue;;
        zfs|btrfs|bcachefs|virtiofs|fuse.mergerfs|fuse.shfs) ;;
        nfs|nfs4|cifs|smb3|smbfs|ncpfs|9p|afs|ceph|davfs|glusterfs|lustre|fuse.*) ot_left "${'$'}m"; continue;;
        *) case ${'$'}s in /dev/*) ;; *) [ "${'$'}m" = / ] || continue;; esac;; esac;
        case ${'$'}t in zfs|btrfs) ;; *) case ${'$'}OT_S in *" ${'$'}s "*) continue;; esac; OT_S="${'$'}OT_S${'$'}s ";; esac;
        if [ ${'$'}OT_B -lt 3 ] && ot_row "${'$'}s" "${'$'}m"; then OT_G=1; else OT_B=${'$'}((OT_B+1)); ot_left "${'$'}m"; fi;
        done < /proc/mounts;
        else OT_V=${'$'}(ot 5 df -lPk 2>/dev/null | tail -n +2 | sed 's/^/KB1024 /');
        if [ -n "${'$'}OT_V" ]; then OT_G=1; printf '%s\n' "${'$'}OT_V"; fi;
        OT_L=${'$'}(ot 2 mount 2>/dev/null | sed -nE 's/^.* on (.*) (type )?\(?(nfs|smbfs|cifs|afpfs|webdav|fusefs|macfuse|osxfuse)[,) ].*/\1/p' |
        awk 'NR<6{printf "%s%s", NR>1 ? ", " : "", ${'$'}0} NR==6{printf ", ..."}'); fi;
        if [ ${'$'}OT_N -gt 5 ]; then OT_L="${'$'}OT_L and ${'$'}((OT_N-5)) more"; fi;
        if [ ${'$'}OT_G = 0 ]; then echo '!UNAVAILABLE $DF_BLOCKED';
        else echo "$MARKER $DF_BLOCKED. Only local storage is shown${'$'}{OT_L:+, without ${'$'}OT_L}."; fi; };

        ot_disks(){ OT_E=${'$'}(ot 5 df "${'$'}1" 2>&1); OT_C=${'$'}?;
        OT_D=${'$'}(printf '%s\n' "${'$'}OT_E" | grep -v '^df: ' | tail -n +2);
        if ot_late ${'$'}OT_C; then ot_local;
        elif [ -n "${'$'}OT_D" ] && [ "${'$'}1" = -Pk ]; then printf '%s\n' "${'$'}OT_D" | sed 's/^/KB1024 /';
        elif [ -n "${'$'}OT_D" ]; then printf '%s\n' "${'$'}OT_D";
        elif [ "${'$'}1" != -Pk ]; then ot_disks -Pk;
        else echo '!UNAVAILABLE df could not list the storage'; return; fi;
        ot_late ${'$'}OT_C || printf '%s\n' "${'$'}OT_E" | ot_dead; };

        ot_dead(){ sed -nE 's/^df: (.*): (Stale (NFS )?file handle|Input\/output error|Transport endpoint is not connected|Host is down|No such device)${'$'}/\1 (\2)/p' |
        awk 'NR<6{s = s (NR>1 ? ", " : "") ${'$'}0} END {if (NR) print "$MARKER df could not read " s (NR>5 ? " and " (NR-5) " more" : "") "."}'; };

        ot_root(){ OT_D=${'$'}(ot 5 df "${'$'}1" / 2>/dev/null); OT_C=${'$'}?; OT_D=${'$'}(printf '%s\n' "${'$'}OT_D" | tail -n +2 | tail -n 1);
        if ot_late ${'$'}OT_C; then ot_row / / || echo '!UNAVAILABLE df / did not answer within 5s';
        elif [ -n "${'$'}OT_D" ] && [ "${'$'}1" = -Pk ]; then printf '%s\n' "${'$'}OT_D" | sed 's/^/KB1024 /';
        elif [ -n "${'$'}OT_D" ]; then printf '%s\n' "${'$'}OT_D";
        elif [ "${'$'}1" != -Pk ]; then ot_root -Pk;
        else echo '!UNAVAILABLE df could not read /'; fi; };

        ot_space(){ OT_D=${'$'}(ot 5 df -h 2>&1); OT_C=${'$'}?;
        if ot_late ${'$'}OT_C; then ot_local | awk '
        function h(b, i) { i = 1; while (b >= 1024 && i < 6) { b /= 1024; i++ } return sprintf((i > 1 && b < 10) ? "%.1f%s" : "%.0f%s", b, substr("BKMGTP", i, 1)) }
        /^!/ { sub(/^![A-Z]+ /, ""); why = ${'$'}0; next }
        { k = 1; at = 1; if (${'$'}1 == "KB1024") { k = 1024; at = 2 } if (${'$'}(at + 1) + 0 <= 0) next;
        m = ${'$'}(at + 5); for (i = at + 6; i <= NF; i++) m = m " " ${'$'}i;
        if (!head++) printf "%-24s %7s %7s %7s %5s %s\n", "Filesystem", "Size", "Used", "Avail", "Use%", "Mounted on";
        u = ${'$'}(at + 2); a = ${'$'}(at + 3);
        printf "%-24s %7s %7s %7s %4d%% %s\n", ${'$'}at, h(${'$'}(at + 1) * k), h(u * k), h(a * k), (u + a > 0 ? 100 * u / (u + a) + 0.5 : 0), m }
        END { if (head) print ""; print why }';
        else printf '%s\n' "${'$'}OT_D"; case ${'$'}OT_D in *%*) ;; *) return ${'$'}OT_C;; esac; fi; };
        """,
    )

    private const val DF_BLOCKED = "df did not answer within 5s - an unreachable network mount (NFS/SMB) blocks it"

    /** One line of shell, whose statements already end in `;`: a csh login shell takes no newlines in quotes. */
    private fun script(text: String): String =
        text.trimIndent().lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ", postfix = " ")
}
