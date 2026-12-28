package com.jetsetslow.omniterm.data.tunnel

/**
 * Whose connection goes through a tunnel: a host's ([HOST]) or a network share's ([share]). A
 * tunnel that no longer exists is named as that one's, with where to pick another.
 */
class TunnelOwner private constructor(val gone: String) {
    override fun equals(other: Any?) = other is TunnelOwner && other.gone == gone
    override fun hashCode() = gone.hashCode()
    override fun toString() = gone

    companion object {
        val HOST = TunnelOwner("This host's tunnel no longer exists. Pick another in the host's settings.")

        fun share(name: String) =
            TunnelOwner("The VPN tunnel picked for share \"$name\" no longer exists. Pick another in the share's settings, or None.")

        /** Either message above, so a share or host behind a deleted tunnel is down because of it. */
        val GONE = Regex("""This host's tunnel no longer exists\.|The VPN tunnel picked for share ".*" no longer exists\.""")
    }
}
