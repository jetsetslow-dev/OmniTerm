package com.jetsetslow.omniterm.data

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-device crash history. The global uncaught-exception handler appends every crash here so users
 * can review past crashes from About → Crash history, save or share the full report as a file and
 * send it to GitHub long after the fact — not only when the app happens to crash again at startup.
 *
 * Stored as a small JSON array in private SharedPreferences (no network, no third party). Capped at
 * [MAX_ENTRIES] newest-first so it can never grow unbounded, and entries older than [TTL_MS] are
 * dropped on read. Release stack traces are obfuscated; each report is prefixed with the build
 * version/device so it can be matched to the right `mapping.txt` for deobfuscation.
 */
object CrashLog {
    private const val PREFS = "crash_history"
    private const val KEY = "entries"
    private const val MAX_ENTRIES = 20
    private const val TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 days

    data class Entry(val timeMs: Long, val report: String) {
        /** First non-blank line that isn't an environment/thread/frame line — the exception itself. */
        val headline: String
            get() = headlineOf(report)
    }

    /** [report]'s exception line: its first line that isn't the environment, the thread or a frame. */
    fun headlineOf(report: String): String = report.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("at ") && !environmentLine(it) && !it.startsWith("Thread:") }
        ?.take(200)
        ?: "Crash"

    private fun environmentLine(line: String) =
        line.startsWith("App version") || line.startsWith("Device:") || line.startsWith("ABI:")

    // record() runs on the crashing thread (any thread) while merge()/all() run on IO/main. They all
    // read-modify-write the same prefs key, so guard every mutation to avoid lost updates.
    private val lock = Any()

    fun record(context: Context, report: String) = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val entries = read(prefs).toMutableList()
        entries.add(0, Entry(System.currentTimeMillis(), redactSensitive(report)))
        // commit (not apply): the process is usually dying right after a crash, so the write must
        // flush synchronously or the very crash we're recording could be lost.
        write(prefs, entries.take(MAX_ENTRIES), durable = true)
    }

    fun all(context: Context): List<Entry> = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val stored = read(prefs)
        val fresh = stored.filter { now - it.timeMs < TTL_MS }
        // Persist the pruned list so stale entries don't linger after the first read past TTL.
        if (fresh.size != stored.size) write(prefs, fresh)
        fresh
    }

    fun clear(context: Context) = synchronized(lock) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY).apply()
    }

    /**
     * Merge [incoming] crash entries (e.g. from a restored backup) into the on-device history,
     * deduplicating by timestamp so re-importing the same backup doesn't pile up duplicates.
     *
     * On-device logs are NEVER evicted by a restore: existing entries are always kept, and restored
     * entries only fill the slots remaining up to [MAX_ENTRIES] (newest restored first). So if the
     * device is already at the cap, a restore adds nothing rather than discarding local history.
     *
     * Returns how many restored entries were actually added (i.e. fit within the remaining slots).
     */
    fun merge(context: Context, incoming: List<Entry>): Int = synchronized(lock) {
        if (incoming.isEmpty()) return@synchronized 0
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = read(prefs)
        val toAdd = mergeable(existing, incoming)
        if (toAdd.isEmpty()) return@synchronized 0
        // Keep the whole list newest-first for display; existing entries are all retained.
        val combined = (existing + toAdd).sortedByDescending { it.timeMs }
        write(prefs, combined)
        toAdd.size
    }

    /**
     * How many of [incoming] [merge] would add to a history holding [existing]: the count a caller
     * deferring the merge until after its database commit reports, computed from the snapshot it
     * took before that commit. Pure, so the preview and the merge itself cannot drift apart.
     */
    fun mergeableCount(existing: List<Entry>, incoming: List<Entry>): Int = mergeable(existing, incoming).size

    private fun mergeable(existing: List<Entry>, incoming: List<Entry>): List<Entry> {
        val existingTimes = existing.mapTo(HashSet()) { it.timeMs }
        val freeSlots = (MAX_ENTRIES - existing.size).coerceAtLeast(0)
        if (freeSlots == 0) return emptyList()
        return incoming
            .filter { it.timeMs !in existingTimes && it.report.isNotBlank() }
            .sortedByDescending { it.timeMs }
            .take(freeSlots)
            // Redacted at this storage boundary too: a restored backup's reports are not trusted
            // to have been sanitized when they were written elsewhere.
            .map { it.copy(report = redactSensitive(it.report)) }
    }

    /**
     * Merge-not-replace compensation for a failed backup-restore crash-log apply (the
     * crash-history counterpart of the known-hosts compensation): remove only the entries
     * this restore's own merge added — in [merged] but not already in [before] — and put
     * back any [before] entry now missing. Every other entry in the store stays, in
     * particular one recorded while the restore ran, which a wholesale [replace] of the
     * pre-restore snapshot would wipe. Entries compare by timestamp and redacted report,
     * exactly as [merge] stores them.
     */
    fun removeMerged(context: Context, before: List<Entry>, merged: List<Entry>) = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val beforeEntries = before.map { it.copy(report = redactSensitive(it.report)) }
        val beforeTimes = beforeEntries.mapTo(HashSet()) { it.timeMs }
        val mergedEntries = merged
            .filter { it.timeMs !in beforeTimes }
            .map { Entry(it.timeMs, redactSensitive(it.report)) }
            .toSet()
        val kept = read(prefs).filterNot { it in mergedEntries }
        val presentTimes = kept.mapTo(HashSet()) { it.timeMs }
        val restored = kept + beforeEntries.filter { it.timeMs !in presentTimes }
        write(prefs, restored.sortedByDescending { it.timeMs }.take(MAX_ENTRIES), durable = true)
    }

    /** Replace the crash-history snapshot when compensating a failed backup restore. */
    fun replace(context: Context, entries: List<Entry>) = synchronized(lock) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        write(prefs, entries.take(MAX_ENTRIES).map { it.copy(report = redactSensitive(it.report)) }, durable = true)
    }

    private const val ISSUES_URL = "https://github.com/jetsetslow-dev/OmniTerm/issues/new"

    /**
     * A prefilled GitHub "new issue" form for [report], for the browser. Nothing is submitted
     * automatically: the user lands on GitHub's editor and can review it before posting. A link
     * can't carry the whole trace, so the form names the crash and the build, and asks for the
     * saved or shared report file. Open it with `openLink` (no `resolveActivity` check: on Android
     * 11+ that answers null for browsers the app is not allowed to see, and the button then only
     * copied the link).
     */
    fun issueUrl(report: String): String {
        val headline = headlineOf(report)
        val environment = report.lineSequence().map { it.trim() }.filter(::environmentLine).toList()
        val body = buildString {
            append("**Describe what you were doing when this happened:**\n\n\n")
            append("---\n")
            environment.forEach { append(it).append("\n") }
            append("\nCrash:\n```\n").append(headline).append("\n```\n\n")
            append("_Attach the full report: \"Save as file\" or \"Share\" in About → Crash history, ")
            append("or on the crash screen. Drop the file into this box._\n")
        }
        return Uri.parse(ISSUES_URL).buildUpon()
            .appendQueryParameter("title", "Crash: ${headline.take(120)}")
            .appendQueryParameter("body", body)
            .build()
            .toString()
    }

    /** The file name a saved report is offered under: the crash's own date and time. */
    fun reportFileName(timeMs: Long): String =
        "omniterm-crash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(timeMs)) + ".txt"

    /**
     * Writes the whole [report] to [uri], a file the user picked in Android's save dialog (no
     * storage permission needed). Same text as [shareReport] sends: build, device, thread and the
     * full trace with every cause, nothing cut. Runs blocking I/O: call it off the main thread.
     */
    fun saveReport(context: Context, uri: Uri, report: String) {
        val stream = context.contentResolver.openOutputStream(uri, "wt")
            ?: throw IOException("The chosen file could not be opened for writing.")
        stream.use { it.write(sharePayload(report).toByteArray(Charsets.UTF_8)) }
    }

    /**
     * Write [report] to a private cache file and open the Android share sheet with it attached, so
     * the complete trace can go to a GitHub issue, email, or Drive without truncation. The user picks
     * the destination — nothing is sent automatically. Exposed only through the app's FileProvider.
     */
    fun shareReport(context: Context, report: String) {
        // Defense in depth: callers normally pass an already-sanitized stored report, but this is
        // the final clipboard/file/IPC boundary and must never trust that invariant.
        TextShare.share(
            context,
            sharePayload(report),
            subject = "OmniTerm crash report",
            fileName = "omniterm-crash-report.txt",
            chooserTitle = "Share crash report",
            cacheFolder = "crash-reports",
        )
    }

    internal fun sharePayload(report: String): String =
        "OmniTerm crash report\n\n${redactSensitive(report)}"

    fun formatThrowable(t: Throwable): String {
        val writer = StringWriter()
        t.printStackTrace(PrintWriter(writer))
        return writer.toString()
    }

    /** Sanitize reports before persistence, display, clipboard, backup, or share boundaries. */
    fun redactSensitive(report: String): String {
        var safe = report
        safe = safe.replace(
            Regex("-----BEGIN [^-]*(?:PRIVATE KEY|OPENSSH KEY)-----[\\s\\S]*?-----END [^-]*(?:PRIVATE KEY|OPENSSH KEY)-----", RegexOption.IGNORE_CASE),
            "<redacted-private-key>",
        )
        safe = safe.replace(
            Regex("(?i)(\\b(?:authorization|proxy-authorization)\\s*[:=]\\s*)(?:bearer|basic)?\\s*\\S+"),
            "$1<redacted>",
        )
        safe = safe.replace(
            Regex("(?i)(\\b(?:password|passwd|passphrase|secret|token|api[_-]?key|private[_-]?key)\\b\\s*[:=]\\s*)([^\\s,;]+)"),
            "$1<redacted>",
        )
        safe = safe.replace(Regex("(?i)([a-z][a-z0-9+.-]*://)[^/@\\s:]+(?::[^/@\\s]*)?@"), "$1<redacted>@")
        safe = safe.replace(Regex("(?<![A-Za-z0-9_])(?:\\d{1,3}\\.){3}\\d{1,3}(?![A-Za-z0-9_])"), "<redacted-ip>")
        safe = safe.replace(Regex("/(?:home|Users)/[^/\\s]+"), "/home/<redacted>")
        safe = safe.replace(Regex("/data/(?:user/\\d+|data)/[^/\\s]+"), "/data/user/<redacted>")
        return safe
    }

    private fun read(prefs: android.content.SharedPreferences): List<Entry> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Entry(o.optLong("t"), o.optString("r"))
            }
        }.getOrDefault(emptyList())
    }

    @android.annotation.SuppressLint("ApplySharedPref") // durable crash-path writes must finish before process death
    private fun write(prefs: android.content.SharedPreferences, entries: List<Entry>, durable: Boolean = false) {
        val arr = JSONArray()
        entries.forEach { arr.put(JSONObject().put("t", it.timeMs).put("r", it.report)) }
        val editor = prefs.edit().putString(KEY, arr.toString())
        if (durable) editor.commit() else editor.apply()
    }
}
