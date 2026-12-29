package com.jetsetslow.omniterm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowCircleUp
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.R
import com.jetsetslow.omniterm.data.ImageUpdates
import com.jetsetslow.omniterm.data.SimContainer
import com.jetsetslow.omniterm.data.SimDockerImage
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import com.jetsetslow.omniterm.ui.theme.OmniTheme

/** The services of [stack] that run an image. */
internal data class ImageUse(val stack: StackSummary, val services: List<String>)

/** An image with an update, by its [name], and what runs it: Compose stacks, and containers of none. */
internal data class UpdatableImage(val name: String, val stacks: List<ImageUse>, val containers: List<String>) {
    val isUsed = stacks.isNotEmpty() || containers.isNotEmpty()
}

/** The update [container]'s image has, or null: the one test every mark on the Stacks screen uses. */
internal fun ImageUpdates.Report.updateFor(container: SimContainer): ImageUpdates.Status? =
    statusOf(container.runtime, container.image)?.takeIf { it.state == ImageUpdates.State.UPDATE }

/** The names of the images of [containers] that have an update, each once. */
internal fun ImageUpdates.Report.updateNames(containers: List<SimContainer>): List<String> =
    containers.mapNotNull { updateFor(it)?.display }.distinct()

/** Every image [report] counts, by name, with who uses it. One no container uses any more is still listed. */
internal fun updatableImages(report: ImageUpdates.Report, stacks: List<StackSummary>): List<UpdatableImage> =
    ImageUpdates.names(report).map { name ->
        fun StackSummary.using() = services.filter { service -> name in report.updateNames(service.containers) }.map { it.name }
        val users = stacks.map { ImageUse(it, it.using()) }.filter { it.services.isNotEmpty() }
        val (standalone, compose) = users.partition { it.stack.isStandalone }
        UpdatableImage(name, compose, standalone.flatMap { it.services })
    }

/** The images list with the updates first. [unlisted] are counted images the host's list does not name (any more). */
internal class ImageSections(val updates: List<SimDockerImage>, val unlisted: List<String>, val others: List<SimDockerImage>)

internal fun imageSections(images: List<SimDockerImage>, report: ImageUpdates.Report?): ImageSections {
    fun update(image: SimDockerImage) = report?.statusOfRow(image)?.takeIf { it.state == ImageUpdates.State.UPDATE }
    val (updates, others) = images.partition { update(it) != null }
    val shown = updates.mapNotNullTo(mutableSetOf()) { update(it)?.display }
    return ImageSections(updates, report?.let(ImageUpdates::names).orEmpty().filter { it !in shown }, others)
}

/** [name] without its registry and folder, short enough for a stack's card: `ghcr.io/immich-app/immich-server:v2` is `immich-server:v2`. */
internal fun shortImageName(name: String): String = name.substringBefore('@').substringAfterLast('/').ifEmpty { name }

/** The first [max] of [names], then how many more there are. */
@Composable
internal fun someNames(names: List<String>, max: Int = MAX_NAMES): String {
    val shown = names.take(max).joinToString(", ")
    val more = names.size - max
    return if (more > 0) stringResource(R.string.image_updates_names_more, shown, more) else shown
}

private const val MAX_NAMES = 3

/** Stacks: how many images have an update and which, leading to the list of them. Nothing while none has. */
@Composable
internal fun ImageUpdatesBanner(report: ImageUpdates.Report, onClick: () -> Unit) {
    val names = ImageUpdates.names(report)
    if (names.isEmpty()) return
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(OmniTheme.status.info.copy(alpha = 0.12f))
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("stacks.imageUpdates"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.ArrowCircleUp, contentDescription = null, tint = OmniTheme.status.info, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(pluralStringResource(R.plurals.image_updates_found, names.size, names.size), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(someNames(names), fontSize = 12.sp, lineHeight = 16.sp, fontFamily = OmniFonts.mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

/** "Update available" as a filled mark, which no other badge here is. */
@Composable
internal fun UpdateBadge(modifier: Modifier = Modifier) {
    Surface(modifier.semantics(mergeDescendants = true) {}, shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primary) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Filled.ArrowCircleUp, contentDescription = null, modifier = Modifier.size(14.dp))
            Text(stringResource(R.string.image_update_available), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** How the last check went in words: running, no answer, not run yet, why it could not, or how many updates there are. */
@Composable
private fun checkSummary(report: ImageUpdates.Report?, checking: Boolean, unreachable: Boolean): String {
    val updates = report?.let(ImageUpdates::count)?.toInt() ?: 0
    val problem = report?.problem
    return when {
        checking -> stringResource(R.string.image_updates_checking)
        unreachable -> stringResource(R.string.image_updates_unreachable)
        report == null -> stringResource(R.string.image_updates_not_checked_yet)
        problem != null -> stringResource(R.string.image_not_checked, problem)
        else -> pluralStringResource(R.plurals.image_updates_found, updates, updates)
    }
}

/**
 * When the host's images were last checked against their registries, how many have an update, what
 * the check left out, and the button that checks again now. A tap always checks afresh; the button
 * is busy while a check runs and enabled otherwise.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImageUpdatesHeader(report: ImageUpdates.Report?, checking: Boolean, unreachable: Boolean = false, tag: String = "images.updates", onCheck: () -> Unit) {
    OmniCard(modifier = Modifier.fillMaxWidth().testTag(tag)) {
        // The button goes under the text when both do not fit side by side.
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(checkSummary(report, checking, unreachable), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                if (report != null && !checking) {
                    Note(ageText(R.string.image_updates_checked_ago, R.string.image_updates_checked_just_now, report.checkedAt))
                    report.partial?.let { PartialNote(it, "$tag.partial") }
                    if (report.overLimit > 0) Note(stringResource(R.string.image_updates_over_limit, ImageUpdates.MAX_IMAGES, report.overLimit))
                    if (report.outdated) Note(stringResource(R.string.image_updates_outdated))
                }
            }
            OmniActionButton(
                label = stringResource(R.string.image_updates_check),
                onClick = onCheck,
                enabled = !checking,
                small = true,
                modifier = Modifier.testTag("$tag.check"),
            )
        }
    }
}

@Composable
private fun Note(text: String, modifier: Modifier = Modifier) =
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)

/** What the last check found for one row of the images list: an update, up to date, or why it was not checked. */
@Composable
internal fun ImageUpdateLine(report: ImageUpdates.Report, image: SimDockerImage) {
    val tag = Modifier.testTag("images.update.${image.runtime}.${image.repository}:${image.tag}")
    val status = report.statusOfRow(image)
    when (status?.state) {
        ImageUpdates.State.UPDATE -> UpdateBadge(tag)
        ImageUpdates.State.CURRENT -> Text(stringResource(R.string.image_up_to_date), fontSize = 12.sp, color = OmniTheme.status.ok, modifier = tag)
        ImageUpdates.State.NOT_CHECKED -> Note(stringResource(R.string.image_not_checked, status.reason), tag)
        // The check asks only about images containers use. When it could not run at all, the header says why.
        null -> if (report.problem == null) Note(
            stringResource(R.string.image_not_checked, stringResource(if (image.inUse) R.string.image_not_in_last_check else R.string.image_no_container_uses_it)), tag,
        )
    }
}

/** A counted image the host's list does not name: its tag moved on, or it was removed, since the check. */
@Composable
internal fun UnlistedImageCard(name: String) {
    OmniCard(Modifier.fillMaxWidth().testTag("images.unlisted.$name")) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            UpdateBadge()
            Note(stringResource(R.string.image_unlisted))
        }
    }
}

/**
 * The images with an update on the selected host, what runs each, and Update for each stack: the
 * stack's own Update action behind its own question. Opened over the screen it is asked from.
 */
@Composable
internal fun ImageUpdateListPopup(viewModel: AppViewModel) {
    val host = viewModel.imageUpdateListHostId ?: return
    if (viewModel.selectedServerId != host) {
        // Another host was selected: coming back to this one does not open the list again.
        SafeLaunchedEffect(host) { viewModel.imageUpdateListHostId = null }
        return
    }
    val confirm = rememberVmConfirm(viewModel, "infra.imageUpdates")
    val containers = viewModel.dockerContainers
    val stacks = remember(containers) { stackSummaries(containers, emptyList()) }
    ImageUpdateList(
        report = viewModel.imageUpdateReports[host],
        stacks = stacks.takeUnless { containers.isEmpty() && (viewModel.dockerLoading || viewModel.dockerError != null) },
        checking = host in viewModel.imageUpdatesChecking,
        unreachable = host in viewModel.imageUpdatesUnreachable,
        actionsEnabled = !viewModel.actionStreamRunning && !viewModel.composeDeployRunning && !viewModel.stackProfilesResolving,
        onCheck = viewModel::checkImageUpdates,
        onUpdate = { runStackAction(viewModel, confirm, it, "update", host) },
        onDismiss = { viewModel.imageUpdateListHostId = null },
    )
    ConfirmHost(confirm)
}

@Composable
internal fun ImageUpdateList(
    report: ImageUpdates.Report?,
    /** Null while the containers are not known, so that nothing is said about who uses an image. */
    stacks: List<StackSummary>?,
    checking: Boolean,
    unreachable: Boolean,
    actionsEnabled: Boolean,
    onCheck: () -> Unit,
    onUpdate: (StackSummary) -> Unit,
    onDismiss: () -> Unit,
) = ToolPopup(stringResource(R.string.image_updates_title), "imageUpdates", onDismiss) {
    val images = remember(report, stacks) { report?.let { updatableImages(it, stacks.orEmpty()) }.orEmpty() }
    OverflowLazyColumn(
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "check") { ImageUpdatesHeader(report, checking, unreachable, "imageUpdates.header", onCheck) }
        if (!actionsEnabled && images.any { it.stacks.isNotEmpty() }) item(key = "busy") { StacksBusyNotice() }
        uniqueItems(images, key = { it.name }) { image ->
            UpdatableImageCard(image, usersKnown = stacks != null, actionsEnabled, onUpdate)
        }
    }
}

@Composable
private fun UpdatableImageCard(image: UpdatableImage, usersKnown: Boolean, actionsEnabled: Boolean, onUpdate: (StackSummary) -> Unit) {
    OmniCard(Modifier.fillMaxWidth().testTag("imageUpdates.${image.name}")) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(image.name, fontSize = 14.sp, fontWeight = FontWeight.Bold, fontFamily = OmniFonts.mono)
            image.stacks.forEach { (stack, services) ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stack.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Note(pluralStringResource(R.plurals.image_used_by_services, services.size, services.joinToString(", ")))
                        if (!stack.canCompose) Note(stringResource(R.string.image_stack_no_folder))
                    }
                    if (stack.canCompose) OmniActionButton(
                        label = stringResource(R.string.stack_action_update),
                        onClick = { onUpdate(stack) },
                        enabled = actionsEnabled,
                        role = OmniButtonRole.Tonal,
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentDescription = stringResource(R.string.image_update_stack, stack.name),
                        modifier = Modifier.testTag("imageUpdates.update.${stack.runtime}.${stack.name}.${image.name}"),
                    )
                }
            }
            if (image.containers.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column {
                    Text(image.containers.joinToString(", "), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Note(stringResource(R.string.image_used_outside_compose))
                }
            }
            if (usersKnown && !image.isUsed) Note(stringResource(R.string.image_unused_since_check))
        }
    }
}
