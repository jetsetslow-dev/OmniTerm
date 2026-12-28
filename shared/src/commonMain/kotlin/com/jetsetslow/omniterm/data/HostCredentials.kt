package com.jetsetslow.omniterm.data

/** The user [srv] signs in as: its credential profile's, when it uses [profile], else its own. */
fun loginName(srv: ServerEntity, profile: CredentialProfileEntity?): String =
    profile?.takeIf { srv.authType == "profile" && it.id == srv.authProfileId }?.username ?: srv.username

/**
 * Why sign-in chosen as [authType] with [keyAlias]/[profileId] (and [proxyKeyAlias] for the
 * proxy/jump hop) cannot be saved against [keys]/[profiles], naming the credential that no
 * longer exists, or null when it still does. Existence cannot be pure-checked in the form's
 * draft check, so the host editor, the ViewModel's add/update entry points and the draft
 * connection test share this one check on the rows they already have — including the selected
 * profile's own key and the jump key, which each used to be re-derived (or missed) per caller.
 */
fun missingCredentialMessage(
    authType: String,
    keyAlias: String?,
    profileId: Int?,
    keys: List<SshKeyEntity>,
    profiles: List<CredentialProfileEntity>,
    proxyKeyAlias: String? = null,
): String? {
    val direct = when (authType) {
        "key" -> {
            val alias = keyAlias?.takeIf { it.isNotBlank() }
            when {
                alias == null -> "Select a key."
                keys.none { it.alias == alias } ->
                    "The SSH key \"$alias\" no longer exists. Choose another key or import it again."
                else -> null
            }
        }
        "profile" -> when {
            profileId == null -> "Select a credential profile."
            profiles.none { it.id == profileId } ->
                "The credential profile (id $profileId) no longer exists. Choose another profile or re-create it."
            else -> {
                // The profile's own key: a key profile whose key was deleted (or never chosen)
                // signs in with nothing, so the save/test must name it here too.
                val profile = profiles.first { it.id == profileId }
                val alias = profile.keyAlias?.takeIf { it.isNotBlank() }
                when {
                    profile.authType == "password" -> null
                    alias == null -> "Credential profile \"${profile.profileName}\" has no SSH key selected."
                    keys.none { it.alias == alias } ->
                        "Credential profile \"${profile.profileName}\" uses SSH key \"$alias\", which no longer exists."
                    else -> null
                }
            }
        }
        else -> null
    }
    if (direct != null) return direct
    val jumpAlias = proxyKeyAlias?.takeIf { it.isNotBlank() }
    return if (jumpAlias != null && keys.none { it.alias == jumpAlias }) {
        "The proxy/jump SSH key \"$jumpAlias\" no longer exists."
    } else {
        null
    }
}

/** What a saved host contributes to another host's proxy/jump fields when it is picked as the jump host. */
data class JumpHostFields(val host: String, val port: Int, val username: String, val keyAlias: String)

/**
 * [candidate]'s jump fields: its address and port, the user it signs in as (its credential
 * profile's, when it uses one), and its key alias when it signs in with a key directly or through
 * its profile. A password profile contributes its user only — never its password, which must not
 * be copied into a form field — and a missing profile falls back to the candidate's own user.
 */
fun jumpHostFields(candidate: ServerEntity, profiles: List<CredentialProfileEntity>): JumpHostFields {
    val profile = if (candidate.authType == "profile") {
        profiles.firstOrNull { it.id == candidate.authProfileId }
    } else {
        null
    }
    val keyAlias = when {
        candidate.authType == "key" -> candidate.authKeyAlias.orEmpty()
        profile != null && profile.authType != "password" -> profile.keyAlias.orEmpty()
        else -> ""
    }
    return JumpHostFields(candidate.host, candidate.port, profile?.username ?: candidate.username, keyAlias)
}
