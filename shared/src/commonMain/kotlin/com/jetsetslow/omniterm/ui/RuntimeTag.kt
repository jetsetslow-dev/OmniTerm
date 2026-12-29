package com.jetsetslow.omniterm.ui

import androidx.compose.runtime.Composable
import com.jetsetslow.omniterm.text.TextIds as R
import com.jetsetslow.omniterm.text.stringResource
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/**
 * DOCKER/PODMAN badge. A host running both lists each runtime's resources side by side — the same
 * `repo:tag` pulled into each, a `bridge` network per runtime — and nothing else on those rows says
 * which one owns the entry. Stacks already carried this badge; images, volumes and networks now
 * render the identical one.
 */
@Composable
fun RuntimeTag(runtime: String) {
    if (runtime.isBlank()) return
    OmniBadge(
        runtime.uppercase(),
        color = if (runtime == "podman") OmniTheme.status.accent else OmniTheme.status.info,
    )
}

/** [name] without its registry and folder, short enough for a stack's card: `ghcr.io/immich-app/immich-server:v2` is `immich-server:v2`. */
internal fun shortImageName(name: String): String = name.substringBefore('@').substringAfterLast('/').ifEmpty { name }

/** The first [max] of [names], then how many more there are. */
@Composable
fun someNames(names: List<String>, max: Int = MAX_NAMES): String {
    val shown = names.take(max).joinToString(", ")
    val more = names.size - max
    return if (more > 0) stringResource(R.string.image_updates_names_more, shown, more) else shown
}

private const val MAX_NAMES = 3
