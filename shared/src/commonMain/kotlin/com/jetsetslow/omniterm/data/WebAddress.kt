package com.jetsetslow.omniterm.data

/** What a web address names. [host] keeps an IPv6 address's brackets; [port] is -1 when none is written. */
internal data class UriParts(val scheme: String?, val host: String?, val port: Int, val authority: String?)

/** The parts of [text] as `java.net.URI` reads them, or null where it refuses the text. */
internal expect fun uriParts(text: String): UriParts?

/**
 * [uriParts] for platforms without `java.net.URI`, written from the grammar in that class's
 * documentation (RFC 2396 with its listed deviations). A test compares the two.
 *
 * An authority that is legal but not `user@host:port`, such as a name with an underscore, is kept
 * as [UriParts.authority] with no host and no port.
 */
internal fun plainUriParts(text: String): UriParts? {
    val hash = text.indexOf('#')
    if (hash >= 0 && !isLegal(text.substring(hash + 1), URI_MARKS)) return null
    val beforeFragment = if (hash >= 0) text.substring(0, hash) else text

    // A colon ahead of any slash or question mark ends the scheme.
    val end = beforeFragment.indexOfAny(charArrayOf(':', '/', '?'))
    val scheme = if (end >= 0 && beforeFragment[end] == ':') beforeFragment.substring(0, end) else null
    if (scheme != null && !isScheme(scheme)) return null
    val rest = if (scheme != null) beforeFragment.substring(scheme.length + 1) else beforeFragment
    if (scheme != null && !rest.startsWith("/")) {
        // "mailto:a@b": nothing in it is a host.
        return if (rest.isNotEmpty() && isLegal(rest, URI_MARKS)) UriParts(scheme, null, -1, null) else null
    }

    val question = rest.indexOf('?')
    if (question >= 0 && !isLegal(rest.substring(question + 1), URI_MARKS)) return null
    val hierarchy = if (question >= 0) rest.substring(0, question) else rest
    if (!hierarchy.startsWith("//")) {
        return if (isLegal(hierarchy, PATH_MARKS)) UriParts(scheme, null, -1, null) else null
    }
    val slash = hierarchy.indexOf('/', startIndex = 2)
    val authority = if (slash >= 0) hierarchy.substring(2, slash) else hierarchy.substring(2)
    if (slash >= 0 && !isLegal(hierarchy.substring(slash), PATH_MARKS)) return null
    if (authority.isEmpty()) {
        // "file:///x" is fine; "http://" with nothing at all behind it is not.
        val somethingFollows = slash >= 0 || question >= 0 || hash >= 0
        return if (somethingFollows) UriParts(scheme, null, -1, null) else null
    }
    val server = hostAndPortOf(authority)
    // Only an IPv6 host may hold a bracket, so with one the authority has no other reading.
    val bracketed = '[' in authority || ']' in authority
    if (server == null && (bracketed || !isLegal(authority, NAME_MARKS))) return null
    return UriParts(scheme, server?.first, server?.second ?: -1, decodedAuthority(authority))
}

private const val USER_MARKS = ";:&=+$,"
private const val NAME_MARKS = "$USER_MARKS@"
private const val PATH_MARKS = "$NAME_MARKS/"
private const val URI_MARKS = "$PATH_MARKS?[]"
private const val ALWAYS_LEGAL_MARKS = "_-!.~'()*"

private fun Char.isAsciiLetter() = this in 'a'..'z' || this in 'A'..'Z'
private fun Char.isAsciiDigit() = this in '0'..'9'
internal fun Char.isAsciiLetterOrDigit() = isAsciiLetter() || isAsciiDigit()
private fun Char.isHexDigit() = isAsciiDigit() || this in 'a'..'f' || this in 'A'..'F'

/** True when [text] holds only letters, digits, the marks legal everywhere, [marks], `%hh` and visible non-ASCII characters. */
private fun isLegal(text: String, marks: String): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '%') {
            if (i + 2 >= text.length || !text[i + 1].isHexDigit() || !text[i + 2].isHexDigit()) return false
            i += 3
            continue
        }
        val legal = if (c.code < 0x80) {
            c.isAsciiLetterOrDigit() || c in ALWAYS_LEGAL_MARKS || c in marks
        } else {
            c.category !in NOT_IN_AN_ADDRESS
        }
        if (!legal) return false
        i++
    }
    return true
}

private val NOT_IN_AN_ADDRESS = setOf(
    CharCategory.CONTROL,
    CharCategory.SPACE_SEPARATOR,
    CharCategory.LINE_SEPARATOR,
    CharCategory.PARAGRAPH_SEPARATOR,
)

private fun isScheme(text: String) =
    text.isNotEmpty() && text[0].isAsciiLetter() && text.all { it.isAsciiLetterOrDigit() || it in "+-." }

/** The host and port of a `user@host:port` [authority] (-1 without a port), or null when it is not one. */
private fun hostAndPortOf(authority: String): Pair<String, Int>? {
    val at = authority.indexOf('@')
    if (at >= 0 && !isLegal(authority.substring(0, at), USER_MARKS)) return null
    val hostPort = authority.substring(at + 1)
    val hostEnd = if (hostPort.startsWith("[")) {
        hostPort.indexOf(']') + 1
    } else {
        hostPort.indexOf(':').let { if (it < 0) hostPort.length else it }
    }
    val host = hostPort.substring(0, hostEnd)
    val known = if (host.startsWith("[")) isBracketedIpv6(host) else isIpv4(host) || isHostName(host)
    if (!known) return null
    val portText = hostPort.substring(hostEnd)
    if (portText.isEmpty() || portText == ":") return host to -1
    if (portText[0] != ':' || !portText.drop(1).all { it.isAsciiDigit() }) return null
    return portText.drop(1).toIntOrNull()?.let { host to it }
}

/** Dotted labels of letters, digits and inner dashes; the last of several starts with a letter, and a dot may end the name. */
private fun isHostName(host: String): Boolean {
    val labels = host.removeSuffix(".").split('.')
    val wellFormed = labels.all { label ->
        label.isNotEmpty() && label.first() != '-' && label.last() != '-' &&
            label.all { it.isAsciiLetterOrDigit() || it == '-' }
    }
    return wellFormed && (labels.size == 1 || labels.last().first().isAsciiLetter())
}

private fun isIpv4(host: String): Boolean {
    val bytes = host.split('.')
    return bytes.size == 4 && bytes.all { byte ->
        byte.isNotEmpty() && byte.all { it.isAsciiDigit() } && byte.toIntOrNull().let { it != null && it <= 255 }
    }
}

/** `[address]` or `[address%scope]`. */
private fun isBracketedIpv6(host: String): Boolean {
    val inside = host.substring(1, host.length - 1)
    val percent = inside.indexOf('%')
    if (percent < 0) return isIpv6(inside)
    val scope = inside.substring(percent + 1)
    return isIpv6(inside.substring(0, percent)) &&
        scope.isNotEmpty() && scope.all { it.isAsciiLetterOrDigit() || it in "_." }
}

/** Eight groups, or fewer around one `::`; an IPv4 address may stand for the last two. */
private fun isIpv6(address: String): Boolean {
    val gap = address.indexOf("::")
    val beforeGap = if (gap >= 0) address.substring(0, gap) else ""
    val tail = if (gap >= 0) address.substring(gap + 2) else address
    val head = if (beforeGap.isEmpty()) emptyList() else beforeGap.split(':')
    val last = if (tail.isEmpty()) emptyList() else tail.split(':')
    val endsInIpv4 = last.isNotEmpty() && isIpv4(last.last())
    val groups = head + if (endsInIpv4) last.dropLast(1) else last
    if (!groups.all { group -> group.length in 1..4 && group.all { it.isHexDigit() } }) return false
    val count = groups.size + if (endsInIpv4) 2 else 0
    return if (gap >= 0) count < 8 else count == 8
}

/** [authority] with its `%hh` decoded as UTF-8, except in an IPv6 host, where `%` starts the scope. */
private fun decodedAuthority(authority: String): String {
    val bracket = authority.indexOf('[').let { if (it < 0) authority.length else it }
    return ESCAPES.replace(authority.substring(0, bracket)) { run ->
        run.value.split('%').drop(1).map { it.toInt(16).toByte() }.toByteArray().decodeToString()
    } + authority.substring(bracket)
}

private val ESCAPES = Regex("(?:%[0-9a-fA-F]{2})+")
