package com.jetsetslow.omniterm.ui

import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FindReplace
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jetsetslow.omniterm.ui.theme.OmniTheme
import com.jetsetslow.omniterm.ui.theme.OmniFonts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.res.stringResource
import com.jetsetslow.omniterm.R
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** How opaque the gutter's line numbers are over the editor surface: dimmer than the text, still readable. */
internal const val CODE_GUTTER_ALPHA = 0.85f

/**
 * Reusable monospace code editor with a line-number gutter and a collapsible find / find-and-replace
 * bar (next/prev with match count, replace, replace all, case-sensitive + regex toggles, and go to
 * line). Used by the SFTP remote file editor and the Compose Builder's Raw YAML editor so both share
 * one implementation.
 *
 * Works on a plain [String] [value] so call sites don't have to manage [TextFieldValue]; the cursor
 * position is tracked internally only as far as find/go-to-line need it.
 */
@Composable
fun CodeEditor(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Read-only: text can be scrolled, searched, and selected/copied, but not modified. */
    readOnly: Boolean = false,
    fontSize: androidx.compose.ui.unit.TextUnit = 13.sp,
    language: CodeLanguage = CodeLanguage.NONE,
    /** Max chars to highlight before falling back to plain text (user-configurable; 0 disables). */
    highlightMaxChars: Int = HIGHLIGHT_MAX_CHARS_DEFAULT,
    /**
     * Covered by something else, such as a Markdown preview: the editor lets go of the focus and the
     * keyboard, and when it shows again its cursor, selection and scroll position are as they were,
     * and so is the focus if it had it.
     */
    hidden: Boolean = false,
) {
    // Internal TextFieldValue keeps the selection/cursor in sync so find and go-to-line can move it.
    // Kept aligned to the external [value] string whenever the parent changes it out from under us.
    var field by remember { mutableStateOf(TextFieldValue(value)) }
    if (field.text != value) {
        val newSelection = if (value.length < field.selection.start) TextRange(value.length) else field.selection
        field = field.copy(text = value, selection = newSelection)
    }

    // A field that loses the focus collapses its selection, which would also scroll to the collapsed
    // cursor. While hidden, a change that leaves the text as it is (that collapse) is ignored.
    val hiddenNow by rememberUpdatedState(hidden)
    val currentValue by rememberUpdatedState(value)
    val inputFocus = remember { FocusRequester() }
    var inputFocused by remember { mutableStateOf(false) }
    var refocus by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    SafeLaunchedEffect(hidden) {
        if (hidden) {
            refocus = inputFocused
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        } else if (refocus) {
            refocus = false
            runCatching { inputFocus.requestFocus() }
        }
    }
    val change: (TextFieldValue) -> Unit = { next ->
        if (!hiddenNow || next.text != field.text) {
            field = next
            onValueChange(next.text)
        }
    }

    var showFind by remember { mutableStateOf(false) }
    var wrap by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var caseSensitive by remember { mutableStateOf(false) }
    var useRegex by remember { mutableStateOf(false) }
    var regexError by remember { mutableStateOf<String?>(null) }
    var scrollToCursorTrigger by remember { mutableStateOf(0) }

    var matches by remember { mutableStateOf(emptyList<Pair<Int, Int>>()) }
    var matchGeneration by remember { mutableIntStateOf(0) }
    // What [matches] were computed from (text + query + flags). While the current editor
    // state differs from it a computation for the CURRENT text/query is still pending, so
    // Next/Prev/Replace stay disabled and the bar says it is searching — never silently
    // acting on the previous query's matches (which spliced at stale offsets).
    var matchesKey by remember { mutableStateOf<CodeFindKey?>(null) }
    var searchTimedOut by remember { mutableStateOf(false) }
    var replaceAllRunning by remember { mutableStateOf(false) }
    val editorScope = rememberSafeCoroutineScope("CodeEditor")
    val findTimedOutText = stringResource(R.string.code_find_timed_out)
    val findKey = CodeFindKey(value, query, caseSensitive, useRegex)
    val searching = matchesKey != findKey
    val invalidPatternText = stringResource(R.string.invalid_pattern)
    // Debounced find off Main, as terminal find does: searching the whole buffer on every
    // keystroke — with a pattern the user typed as a regex — must not run during composition.
    // A result is published only while its generation is still the latest, and the search
    // itself is time-bounded (see computeCodeFindMatches), so neither a stale answer nor a
    // catastrophic pattern can land. A timeout clears the matches and says so, instead of
    // silently keeping the previous query's. No state is written inside remember any more.
    SafeLaunchedEffect(value, query, caseSensitive, useRegex) {
        val generation = ++matchGeneration
        val key = CodeFindKey(value, query, caseSensitive, useRegex)
        delay(150)
        val result = computeCodeFindMatches(generation, value, query, caseSensitive, useRegex)
        codeFindPublication(generation, matchGeneration, result, key)?.let { publication ->
            matches = publication.matches
            matchesKey = publication.key
            searchTimedOut = publication.timedOut
            regexError = if (publication.invalid) invalidPatternText else null
        }
    }
    // Which match the cursor is on (or the next one after it).
    val currentMatchIndex = remember(field.selection, matches) {
        if (matches.isEmpty()) -1
        else matches.indexOfFirst { it.first >= field.selection.min }.let { if (it < 0) 0 else it }
    }

    fun selectMatch(index: Int) {
        if (searching || matches.isEmpty()) return
        val m = matches[(index % matches.size + matches.size) % matches.size]
        field = field.copy(selection = TextRange(m.first, m.second))
        scrollToCursorTrigger++
    }

    fun replaceCurrent() {
        if (readOnly) return
        // Generation-checked splice: matches computed from older text/a query never splice.
        val (start, _) = matches.getOrNull(currentMatchIndex) ?: return
        val next = spliceCodeReplacement(value, matchesKey, findKey, matches, currentMatchIndex, replacement) ?: return
        onValueChange(next)
        field = field.copy(selection = TextRange(start + replacement.length))
        scrollToCursorTrigger++
    }

    fun replaceAll() {
        if (readOnly || query.isEmpty() || searching || replaceAllRunning) return
        // Off Main on the bounded find worker: the same regex that can catastrophically
        // backtrack in find must not run unbounded (or on Main) here either. A timeout
        // splices nothing and says so; a result computed from text the user has since
        // edited is dropped rather than clobbering that edit.
        val textAtStart = value
        val queryAtStart = query
        val caseAtStart = caseSensitive
        val regexAtStart = useRegex
        val replacementAtStart = replacement
        replaceAllRunning = true
        editorScope.launch {
            try {
                val next = computeCodeReplaceAll(
                    textAtStart, queryAtStart, replacementAtStart, caseAtStart, regexAtStart,
                )
                when {
                    next == null -> regexError = findTimedOutText
                    currentValue == textAtStart -> onValueChange(next)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                regexError = invalidPatternText
            } finally {
                replaceAllRunning = false
            }
        }
    }

    Column(modifier = modifier) {
        if (!showFind) {
            EditorToolbar(
                onOpenFind = { showFind = true },
                wrap = wrap,
                onToggleWrap = { wrap = !wrap },
                onGoToLine = { line ->
                    field = goToLine(field, value, line)
                    scrollToCursorTrigger++
                },
                enabled = enabled,
            )
        }
        if (showFind) {
            FindReplaceBar(
                query = query, onQuery = { query = it },
                replacement = replacement, onReplacement = { replacement = it },
                caseSensitive = caseSensitive, onCase = { caseSensitive = it },
                useRegex = useRegex, onRegex = { useRegex = it },
                matchCount = matches.size,
                currentIndex = currentMatchIndex,
                searching = searching,
                timedOut = searchTimedOut && !searching,
                replaceAllRunning = replaceAllRunning,
                error = regexError,
                readOnly = readOnly,
                onNext = { selectMatch(currentMatchIndex + 1) },
                onPrev = { selectMatch(currentMatchIndex - 1) },
                onReplace = { replaceCurrent() },
                onReplaceAll = { replaceAll() },
                onClose = { showFind = false },
            )
        }
        if (field.text.length > NATIVE_LARGE_EDITOR_THRESHOLD) {
            Text(stringResource(R.string.large_file_mode_syntax_colors_and),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 3.dp),
            )
            NativeLargeEditorBody(
                modifier = Modifier.weight(1f),
                field = field,
                onChange = change,
                enabled = enabled,
                readOnly = readOnly,
                fontSize = fontSize,
                wrap = wrap,
                scrollToCursorTrigger = scrollToCursorTrigger,
            )
        } else {
            EditorBody(
                modifier = Modifier.weight(1f),
                scrollToCursorTrigger = scrollToCursorTrigger,
                field = field,
                onChange = change,
                enabled = enabled,
                readOnly = readOnly,
                fontSize = fontSize,
                language = language,
                highlightMaxChars = highlightMaxChars,
                wrap = wrap,
                inputFocus = inputFocus,
                onInputFocus = { inputFocused = it },
            )
        }
    }
}

private class NativeEditorController {
    var applying = false
    var displayedText = ""
    var windowStart = 0
    var windowEnd = 0
    var lastScrollTrigger = 0
    var lastWrap: Boolean? = null
    /** The EditText's original key listener, parked here while read-only mode nulls it out. */
    var savedKeyListener: android.text.method.KeyListener? = null
}

/**
 * Native, paged EditText fallback. Android's EditText still creates a Layout for its entire text,
 * even though only a viewport is visible; a several-hundred-KB compose file can therefore monopolise
 * the main thread. Keep the complete value in [field], but render/edit only one lossless window.
 */
@Composable
private fun NativeLargeEditorBody(
    modifier: Modifier,
    field: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    enabled: Boolean,
    readOnly: Boolean = false,
    fontSize: androidx.compose.ui.unit.TextUnit,
    wrap: Boolean,
    scrollToCursorTrigger: Int,
) {
    val controller = remember { NativeEditorController() }
    var requestedWindowStart by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val currentOnChange by androidx.compose.runtime.rememberUpdatedState(onChange)
    val currentField by androidx.compose.runtime.rememberUpdatedState(field)
    val backgroundColor = MaterialTheme.colorScheme.surface.toArgb()
    val textColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val windowStart = requestedWindowStart.coerceIn(0, field.text.length)
    val windowEnd = largeEditorWindowEnd(field.text, windowStart)
    // A selection moved by anything other than the Previous/Next buttons (find, go-to-line,
    // replace, typing at a page end) brings its window with it; paging alone leaves the
    // selection where it is, so the buttons still page freely.
    SafeLaunchedEffect(field.selection, scrollToCursorTrigger) {
        requestedWindowStart = largeEditorWindowStartForSelection(
            field.text.length, requestedWindowStart, field.selection.start,
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                enabled = windowStart > 0,
                onClick = { requestedWindowStart = (windowStart - LARGE_EDITOR_WINDOW_CHARS).coerceAtLeast(0) },
            ) { Text(stringResource(R.string.previous)) }
            Text(
                stringResource(R.string.chars_of, windowStart + 1, windowEnd, field.text.length),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
            )
            TextButton(
                enabled = windowEnd < field.text.length,
                onClick = { requestedWindowStart = windowEnd },
            ) { Text(stringResource(R.string.next)) }
        }
        AndroidView(
        modifier = Modifier.fillMaxWidth().weight(1f),
        factory = { context ->
            EditText(context).apply {
                tag = "code-editor-native"
                gravity = Gravity.TOP or Gravity.START
                typeface = Typeface.MONOSPACE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.value)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                isSingleLine = false
                isVerticalScrollBarEnabled = true
                isHorizontalScrollBarEnabled = true
                setHorizontallyScrolling(!wrap)
                controller.lastWrap = wrap
                setPadding(12, 12, 12, 12)
                setBackgroundColor(backgroundColor)
                setTextColor(textColor)
                setTextIsSelectable(true)
                controller.savedKeyListener = keyListener
                controller.applying = true
                val visibleText = field.text.substring(windowStart, windowEnd)
                setText(visibleText)
                controller.displayedText = visibleText
                controller.windowStart = windowStart
                controller.windowEnd = windowEnd
                setSelection(
                    (field.selection.start - windowStart).coerceIn(0, visibleText.length),
                    (field.selection.end - windowStart).coerceIn(0, visibleText.length),
                )
                controller.applying = false
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        if (controller.applying || s == null) return
                        val nextWindow = s.toString()
                        val base = currentField.text
                        val start = controller.windowStart.coerceIn(0, base.length)
                        val end = controller.windowEnd.coerceIn(start, base.length)
                        val next = base.substring(0, start) + nextWindow + base.substring(end)
                        controller.displayedText = nextWindow
                        controller.windowEnd = start + nextWindow.length
                        val selectionStartGlobal = start + selectionStart.coerceIn(0, nextWindow.length)
                        val selectionEndGlobal = start + selectionEnd.coerceIn(0, nextWindow.length)
                        currentOnChange(TextFieldValue(next, TextRange(selectionStartGlobal, selectionEndGlobal)))
                    }
                })
            }
        },
        update = { editor ->
            controller.applying = true
            val visibleText = field.text.substring(windowStart, windowEnd)
            if (controller.displayedText != visibleText || controller.windowStart != windowStart) {
                editor.setText(visibleText)
                controller.displayedText = visibleText
            }
            controller.windowStart = windowStart
            controller.windowEnd = windowEnd
            val start = (field.selection.start - windowStart).coerceIn(0, visibleText.length)
            val end = (field.selection.end - windowStart).coerceIn(0, visibleText.length)
            if (editor.selectionStart != start || editor.selectionEnd != end) editor.setSelection(start, end)
            editor.isEnabled = enabled
            // Read-only keeps scrolling/selection/copy alive (unlike isEnabled=false) by removing
            // only the key listener; the original is parked on the controller for edit mode.
            if (readOnly && editor.keyListener != null) {
                controller.savedKeyListener = editor.keyListener
                editor.keyListener = null
            } else if (!readOnly && editor.keyListener == null) {
                editor.keyListener = controller.savedKeyListener
                    ?: android.text.method.TextKeyListener.getInstance()
            }
            editor.setTextSize(TypedValue.COMPLEX_UNIT_SP, fontSize.value)
            if (controller.lastWrap != wrap) {
                editor.setHorizontallyScrolling(!wrap)
                controller.lastWrap = wrap
            }
            editor.setBackgroundColor(backgroundColor)
            editor.setTextColor(textColor)
            if (scrollToCursorTrigger > 0 && scrollToCursorTrigger != controller.lastScrollTrigger) {
                controller.lastScrollTrigger = scrollToCursorTrigger
                editor.requestFocus()
                editor.post { editor.bringPointIntoView(editor.selectionStart) }
            }
            controller.applying = false
        },
        )
    }
}

private const val NATIVE_LARGE_EDITOR_THRESHOLD = 200_000
// Kept deliberately small for older physical devices: even the platform EditText lays out every
// character in its assigned page, and 32K-char pages still caused multi-second frames on API 35.
private const val LARGE_EDITOR_WINDOW_CHARS = 4_096

internal fun largeEditorWindowEnd(text: String, start: Int): Int =
    (start.coerceIn(0, text.length) + LARGE_EDITOR_WINDOW_CHARS).coerceAtMost(text.length)

/**
 * The window start that shows [selectionStart]: [requestedStart] unchanged while the selection
 * sits inside its page (a cursor at the very end of the text counts as inside the last page),
 * otherwise a page with the selection mid-page.
 */
internal fun largeEditorWindowStartForSelection(textLength: Int, requestedStart: Int, selectionStart: Int): Int {
    val requested = requestedStart.coerceIn(0, textLength)
    val selection = selectionStart.coerceIn(0, textLength)
    val end = (requested + LARGE_EDITOR_WINDOW_CHARS).coerceAtMost(textLength)
    if (selection in requested until end || (selection == textLength && end == textLength)) return requested
    val latestStart = (textLength - LARGE_EDITOR_WINDOW_CHARS).coerceAtLeast(0)
    return (selection - LARGE_EDITOR_WINDOW_CHARS / 2).coerceIn(0, latestStart)
}

/**
 * Full-screen editor chrome around [CodeEditor]: a top bar (close + title/subtitle + dirty dot +
 * optional trailing action), an optional error strip, and a Discard / Save bottom bar — pinned above
 * the IME by its own safeDrawing insets. Shared by the SFTP remote-file editor and the
 * Compose Builder Raw YAML editor so both have an identical look, feel, and operations.
 *
 * Rendered as a full-screen [Surface] overlay (NOT a Compose Dialog, whose IME insets are unreliable
 * across OEMs). The host must place this above any inset-consuming app Scaffold.
 *
 * The buffer is owned by the caller via [value]/[onValueChange] so the host controls dirty-tracking
 * and what "save" means. [onClose] should itself prompt-on-dirty if desired; both the close button
 * and hardware back invoke it.
 */
@Composable
fun FullScreenCodeEditor(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    onClose: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleColor: androidx.compose.ui.graphics.Color? = null,
    dirty: Boolean = false,
    saving: Boolean = false,
    canSave: Boolean = dirty,
    error: String? = null,
    saveLabel: String = "Save",
    /** Read-only: browse/search/copy without the risk of accidental edits; Save stays disabled. */
    readOnly: Boolean = false,
    fontSize: androidx.compose.ui.unit.TextUnit = 14.sp,
    language: CodeLanguage = CodeLanguage.NONE,
    highlightMaxChars: Int = HIGHLIGHT_MAX_CHARS_DEFAULT,
    topBarAction: @Composable (() -> Unit)? = null,
    /**
     * Shown in place of the text while not null, such as a Markdown preview. The editor stays as it
     * was underneath, hidden, so its text, cursor, selection and scroll position are all still there
     * when the preview goes away.
     */
    preview: (@Composable () -> Unit)? = null,
    /** Shown under [error]: what can be done about it. */
    errorAction: @Composable () -> Unit = {},
) {
    // While a save is in flight Back is consumed but ignored (leaving would strand the save's
    // outcome); the top-bar close is disabled the same way below.
    androidx.activity.compose.BackHandler(enabled = true) { if (!saving) onClose() }

    androidx.compose.material3.Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
    ) {
        androidx.compose.material3.Scaffold(
            topBar = {
                Column {
                    FullScreenTopBar(
                        title = title + if (dirty) " •" else "",
                        closeDescription = stringResource(R.string.close_editor),
                        onClose = onClose,
                        closeEnabled = !saving,
                        subtitle = subtitle,
                        subtitleColor = subtitleColor,
                        action = topBarAction,
                    )
                    androidx.compose.material3.HorizontalDivider()
                }
            },
            bottomBar = {
                // Scaffold applies its insets to the content only; a custom bottom bar takes its own,
                // or it stays behind the keyboard and Save cannot be reached while typing.
                Column(
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
                ) {
                    androidx.compose.material3.HorizontalDivider()
                    if (error != null && !saving) {
                        Text(
                            error,
                            color = OmniTheme.status.error,
                            fontSize = 11.sp,
                            fontFamily = OmniFonts.mono,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                        errorAction()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .horizontalScrollWithIndicators(rememberScrollState(), arrowStrip = true)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onClose, enabled = !saving) { Text(stringResource(R.string.discard)) }
                        Spacer(modifier = Modifier.width(8.dp))
                        androidx.compose.material3.Button(onClick = onSave, enabled = !saving && canSave) {
                            if (saving) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.saving))
                            } else {
                                Icon(Icons.Filled.Save, null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(saveLabel)
                            }
                        }
                    }
                }
            },
            contentWindowInsets = androidx.compose.foundation.layout.WindowInsets.safeDrawing,
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                // Hidden rather than removed while the preview shows: removing it would lose the
                // cursor and scroll position. Out of sight it is out of reach of touch and of
                // accessibility services too, as the preview covers it and its semantics are cleared.
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(if (preview != null) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier),
                ) {
                    CodeEditor(
                        value = value,
                        onValueChange = onValueChange,
                        enabled = !saving,
                        readOnly = readOnly,
                        fontSize = fontSize,
                        language = language,
                        highlightMaxChars = highlightMaxChars,
                        hidden = preview != null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (preview != null) preview()
            }
        }
    }
}

@Composable
private fun EditorToolbar(
    onOpenFind: () -> Unit,
    wrap: Boolean,
    onToggleWrap: () -> Unit,
    onGoToLine: (Int) -> Unit,
    enabled: Boolean,
) {
    var gotoText by remember { mutableStateOf("") }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onOpenFind, enabled = enabled) {
            Icon(
                Icons.Filled.Search,
                contentDescription = stringResource(R.string.find_replace),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onToggleWrap, enabled = enabled) {
            Icon(
                Icons.AutoMirrored.Filled.WrapText,
                contentDescription = if (wrap) stringResource(R.string.word_wrap_on) else stringResource(R.string.word_wrap_off),
                tint = if (wrap) OmniTheme.status.info else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(stringResource(R.string.line), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        ValueBasicTextField(
            value = gotoText,
            onValueChange = { gotoText = it },
            filter = { s -> s.filter { it.isDigit() }.take(7) },
            enabled = enabled,
            textStyle = TextStyle(fontFamily = OmniFonts.mono, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(OmniTheme.status.warn),
            keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            modifier = Modifier
                .width(56.dp)
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 6.dp, vertical = 4.dp),
        )
        TextButton(onClick = { gotoText.toIntOrNull()?.let(onGoToLine) }, enabled = enabled && gotoText.isNotEmpty()) {
            Text(stringResource(R.string.go), fontSize = 12.sp)
        }
    }
}

@Composable
private fun FindReplaceBar(
    query: String, onQuery: (String) -> Unit,
    replacement: String, onReplacement: (String) -> Unit,
    caseSensitive: Boolean, onCase: (Boolean) -> Unit,
    useRegex: Boolean, onRegex: (Boolean) -> Unit,
    matchCount: Int,
    currentIndex: Int,
    searching: Boolean,
    timedOut: Boolean,
    replaceAllRunning: Boolean,
    error: String?,
    readOnly: Boolean,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onReplace: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FindFieldRow(query, onQuery, matchCount, currentIndex, onPrev = onPrev, onNext = onNext, onClose = onClose, searching = searching)
        Row(verticalAlignment = Alignment.CenterVertically) {
            FindBarInput(replacement, onReplacement, stringResource(R.string.replace_with), Modifier.weight(1f))
            Spacer(Modifier.width(6.dp))
            // Shown in a read-only editor too, but disabled there: these do nothing when the text
            // cannot change, and an enabled button that does nothing reads as broken. Disabled
            // while a search for the current text/query is pending, too: the matches on show
            // may belong to the previous query.
            TextButton(onClick = onReplace, enabled = !readOnly && !searching && matchCount > 0) { Text(stringResource(R.string.replace), fontSize = 12.sp) }
            TextButton(onClick = onReplaceAll, enabled = !readOnly && !searching && !replaceAllRunning && matchCount > 0) { Text(stringResource(R.string.all), fontSize = 12.sp) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = caseSensitive, onClick = { onCase(!caseSensitive) }, label = { Text(stringResource(R.string.aa), fontSize = 11.sp) })
            FilterChip(selected = useRegex, onClick = { onRegex(!useRegex) }, label = { Text(".*", fontSize = 11.sp) })
            when {
                error != null -> Text(error, color = OmniTheme.status.error, fontSize = 11.sp)
                searching && query.isNotEmpty() -> Text(stringResource(R.string.code_find_searching), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                timedOut -> Text(stringResource(R.string.code_find_timed_out), color = OmniTheme.status.error, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun EditorBody(
    modifier: Modifier = Modifier,
    scrollToCursorTrigger: Int,
    field: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
    enabled: Boolean,
    readOnly: Boolean = false,
    fontSize: androidx.compose.ui.unit.TextUnit,
    language: CodeLanguage,
    highlightMaxChars: Int,
    wrap: Boolean,
    inputFocus: FocusRequester,
    onInputFocus: (Boolean) -> Unit,
) {
    val palette = rememberHighlightPalette()
    val limit = remember(highlightMaxChars) { clampHighlightLimit(highlightMaxChars) }
    val highlight = remember(language, palette, limit) { CodeHighlightTransformation(language, palette, limit) }
    val verticalScroll = rememberScrollState()
    val horizontalScroll = rememberScrollState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val lineCount = remember(field.text) { field.text.count { it == '\n' } + 1 }
    var textLayoutResult by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }

    SafeLaunchedEffect(scrollToCursorTrigger) {
        if (scrollToCursorTrigger > 0) {
            textLayoutResult?.let { layout ->
                val startRect = layout.getCursorRect(field.selection.min)
                val endRect = layout.getCursorRect(field.selection.max)
                val y = minOf(startRect.top, endRect.top).toInt()
                val x = minOf(startRect.left, endRect.left).toInt()
                verticalScroll.animateScrollTo((y - 200).coerceAtLeast(0))
                // No horizontal scroll state is in use when wrapping, so only move it otherwise.
                if (!wrap) horizontalScroll.animateScrollTo((x - 120).coerceAtLeast(0))
            }
        }
    }

    // Follow the cursor while typing. The field fills the whole scroll content, so Compose's own
    // bring-into-view targets the field's (full-content) bounds and never moves these ancestor
    // scroll states — leaving the cursor free to walk off-screen mid-edit. Re-keying on the
    // viewport size also re-runs this when the IME opens/closes, so a freshly focused cursor that
    // ends up behind the keyboard is scrolled back into view. Collapsed selections only: range
    // selections come from find/replace (handled above) or user drags that manage their own view.
    val fieldPadTopPx = with(density) { 12.dp.toPx() }
    val fieldPadStartPx = with(density) { 8.dp.toPx() }
    SafeLaunchedEffect(field.selection, textLayoutResult, wrap, verticalScroll.viewportSize) {
        val layout = textLayoutResult ?: return@SafeLaunchedEffect
        if (!field.selection.collapsed) return@SafeLaunchedEffect
        val offset = field.selection.start.coerceIn(0, layout.layoutInput.text.length)
        val rect = layout.getCursorRect(offset)
        val margin = rect.height
        val viewport = verticalScroll.viewportSize
        if (viewport > 0) {
            val top = rect.top + fieldPadTopPx
            val bottom = rect.bottom + fieldPadTopPx
            val visibleTop = verticalScroll.value.toFloat()
            val visibleBottom = visibleTop + viewport
            when {
                bottom + margin > visibleBottom ->
                    verticalScroll.scrollTo((bottom + margin - viewport).toInt().coerceAtLeast(0))
                top - margin < visibleTop ->
                    verticalScroll.scrollTo((top - margin).toInt().coerceAtLeast(0))
            }
        }
        if (!wrap) {
            val hViewport = horizontalScroll.viewportSize
            if (hViewport > 0) {
                val left = rect.left + fieldPadStartPx
                val visibleLeft = horizontalScroll.value.toFloat()
                val visibleRight = visibleLeft + hViewport
                when {
                    left + margin > visibleRight ->
                        horizontalScroll.scrollTo((left + margin - hViewport).toInt().coerceAtLeast(0))
                    left - margin < visibleLeft ->
                        horizontalScroll.scrollTo((left - margin).toInt().coerceAtLeast(0))
                }
            }
        }
    }

    // The text sits in a vertical scroll, so it is only as tall as its lines: an empty or short file
    // left the rest of the editor untappable. It is at least as tall as the editor instead.
    var viewportHeight by remember { mutableIntStateOf(0) }
    Row(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportHeight = it.height }
            .verticalScrollWithIndicators(verticalScroll),
    ) {
        // Line-number gutter, scrolling in lockstep with the text (shared verticalScroll on the Row).
        // Each number is drawn at the top of its line's first row in the field's own layout, so it
        // stays beside its line whatever the line's height: a wrapped line, an emoji or CJK line
        // drawn in a taller fallback font. Numbers laid out as separate text drifted several lines
        // per screen, because the text style they inherited had a taller line height than the
        // field's. Only the numbers in view are drawn.
        val numberStyle = TextStyle(
            fontFamily = OmniFonts.mono,
            fontSize = fontSize,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = CODE_GUTTER_ALPHA),
        )
        val measurer = androidx.compose.ui.text.rememberTextMeasurer(cacheSize = 256)
        val digits = lineCount.toString().length
        val gutterWidthPx = remember(digits, numberStyle) { measurer.measure("0".repeat(digits), numberStyle).size.width }
        val layout = textLayoutResult
        val layoutLineStarts = remember(layout) { layout?.let { logicalLineStartOffsets(it.layoutInput.text.text) } }
        val contentHeightPx = maxOf(viewportHeight, (layout?.size?.height ?: 0) + (fieldPadTopPx * 2).toInt())
        androidx.compose.foundation.Canvas(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = 6.dp)
                .width(with(density) { gutterWidthPx.toDp() })
                .height(with(density) { contentHeightPx.toDp() })
                .testTag("code-editor-gutter"),
        ) {
            val shown = layout ?: return@Canvas
            val starts = layoutLineStarts ?: return@Canvas
            val visibleTop = verticalScroll.value - fieldPadTopPx
            val visibleBottom = visibleTop + verticalScroll.viewportSize.coerceAtLeast(1)
            for (row in gutterRows(starts, shown, visibleTop, visibleBottom)) {
                val label = measurer.measure(row.number.toString(), numberStyle)
                drawText(
                    label,
                    topLeft = androidx.compose.ui.geometry.Offset(
                        size.width - label.size.width,
                        fieldPadTopPx + row.baseline - label.firstBaseline,
                    ),
                )
            }
        }
        BasicTextField(
            value = field,
            onValueChange = onChange,
            enabled = enabled,
            readOnly = readOnly,
            visualTransformation = highlight,
            onTextLayout = { textLayoutResult = it },
            textStyle = TextStyle(fontFamily = OmniFonts.mono, fontSize = fontSize, color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(OmniTheme.status.warn),
            modifier = Modifier
                .fillMaxSize()
                .heightIn(min = with(density) { viewportHeight.toDp() })
                .testTag("code-editor-input")
                .focusRequester(inputFocus)
                .onFocusChanged { onInputFocus(it.isFocused) }
                // Wrap mode: soft-wrap and no horizontal scroll. Otherwise: scroll horizontally so
                // long lines extend off-screen instead of wrapping.
                .then(if (wrap) Modifier else Modifier.horizontalScrollWithIndicators(horizontalScroll))
                .padding(start = 8.dp, top = 12.dp, end = 12.dp, bottom = 12.dp),
        )
    }
}

/** A line number in the gutter: the logical line and the baseline of its first row. */
internal data class GutterRow(val number: Int, val baseline: Float)

/**
 * The line numbers to draw for the rows between [visibleTop] and [visibleBottom] (in the field's
 * layout coordinates), each at the baseline of its line's first visual row in [layout]. [lineStarts]
 * are the offsets the layout's own text starts its logical lines at.
 */
internal fun gutterRows(
    lineStarts: List<Int>,
    layout: androidx.compose.ui.text.TextLayoutResult,
    visibleTop: Float,
    visibleBottom: Float,
): List<GutterRow> {
    val length = layout.layoutInput.text.length
    return gutterRows(
        lineStarts,
        visualLineOf = { offset -> layout.getLineForOffset(offset.coerceIn(0, length)) },
        lineTop = layout::getLineTop,
        lineBottom = layout::getLineBottom,
        lineBaseline = layout::getLineBaseline,
        visibleTop = visibleTop,
        visibleBottom = visibleBottom,
    )
}

/** [gutterRows] over any layout, for unit tests. */
internal fun gutterRows(
    lineStarts: List<Int>,
    visualLineOf: (Int) -> Int,
    lineTop: (Int) -> Float,
    lineBottom: (Int) -> Float,
    lineBaseline: (Int) -> Float,
    visibleTop: Float,
    visibleBottom: Float,
): List<GutterRow> {
    if (lineStarts.isEmpty()) return emptyList()
    // The first logical line whose first row ends below the top of the view (rows only grow down).
    var low = 0
    var high = lineStarts.lastIndex
    while (low < high) {
        val mid = (low + high) ushr 1
        val nextTop = lineStarts.getOrNull(mid + 1)?.let { lineTop(visualLineOf(it)) } ?: Float.MAX_VALUE
        if (nextTop <= visibleTop) low = mid + 1 else high = mid
    }
    val rows = ArrayList<GutterRow>()
    var line = low
    while (line < lineStarts.size) {
        val visual = visualLineOf(lineStarts[line])
        if (lineTop(visual) > visibleBottom) break
        if (lineBottom(visual) >= visibleTop) rows += GutterRow(line + 1, lineBaseline(visual))
        line++
    }
    return rows
}

/**
 * Character offset of the first char of each logical (newline-delimited) line in [text]. The gutter
 * uses these to map a line number onto its starting position in the wrapped text layout. Pure for
 * unit-testing. Always returns at least one entry (offset 0) so an empty buffer still has line 1.
 */
internal fun logicalLineStartOffsets(text: String): List<Int> = buildList {
    add(0)
    var i = text.indexOf('\n')
    while (i >= 0) {
        add(i + 1)
        i = text.indexOf('\n', i + 1)
    }
}

/** All [start, end) match ranges of [query] in [text]. Pure for unit-testing. */
internal fun findMatches(text: String, query: String, caseSensitive: Boolean, useRegex: Boolean): List<Pair<Int, Int>> {
    if (query.isEmpty()) return emptyList()
    return if (useRegex) {
        val opts = if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
        query.toRegex(opts).findAll(text)
            .filter { it.range.first <= it.range.last } // skip zero-width matches
            .map { it.range.first to it.range.last + 1 }
            .toList()
    } else {
        buildList {
            var i = text.indexOf(query, 0, ignoreCase = !caseSensitive)
            while (i >= 0) {
                add(i to i + query.length)
                i = text.indexOf(query, i + query.length, ignoreCase = !caseSensitive)
            }
        }
    }
}

/** One find computation's outcome, tagged with the generation that asked for it. */
internal data class CodeFindResult(
    val generation: Int,
    val matches: List<Pair<Int, Int>>,
    val invalid: Boolean,
)

/** Whether [result] may still be published: it must exist and carry the latest [generation]. */
internal fun acceptCodeFindResult(latestGeneration: Int, result: CodeFindResult?): Boolean =
    result != null && result.generation == latestGeneration

/** The text + query + flags one set of matches was computed from. Pure for unit-testing. */
internal data class CodeFindKey(
    val text: String,
    val query: String,
    val caseSensitive: Boolean,
    val useRegex: Boolean,
)

/** What publishing one find computation does to the editor's match state. */
internal data class CodeFindPublication(
    val matches: List<Pair<Int, Int>>,
    val key: CodeFindKey,
    val invalid: Boolean,
    val timedOut: Boolean,
)

/**
 * The publication for a finished computation, or null when a newer generation has taken
 * over. A timeout (null [result] for the latest generation) clears the matches and marks
 * the timeout, instead of silently keeping the previous query's. Pure for unit-testing.
 */
internal fun codeFindPublication(
    generation: Int,
    latestGeneration: Int,
    result: CodeFindResult?,
    key: CodeFindKey,
): CodeFindPublication? {
    if (generation != latestGeneration) return null
    return if (result == null) {
        CodeFindPublication(emptyList(), key, invalid = false, timedOut = true)
    } else {
        CodeFindPublication(result.matches, key, invalid = result.invalid, timedOut = false)
    }
}

/**
 * The text after replacing match [index] in [value] with [replacement], or null when the
 * splice must not happen: [matches] were computed from a different text/query than the
 * current one ([matchesKey] != [currentKey]), the index is out of range, or the span no
 * longer fits. Pure for unit-testing; the edit-then-Replace-inside-the-debounce case.
 */
internal fun spliceCodeReplacement(
    value: String,
    matchesKey: CodeFindKey?,
    currentKey: CodeFindKey,
    matches: List<Pair<Int, Int>>,
    index: Int,
    replacement: String,
): String? {
    if (matchesKey != currentKey) return null
    val (start, end) = matches.getOrNull(index) ?: return null
    if (start < 0 || end < start || end > value.length) return null
    return value.substring(0, start) + replacement + value.substring(end)
}

/** How long one find may run before its result is discarded as too slow. */
internal const val CODE_FIND_TIMEOUT_MS = 800L

/** How long a Replace-all may run before it is refused as too slow (nothing is spliced). */
internal const val CODE_REPLACE_ALL_TIMEOUT_MS = 2_000L

/**
 * The find and replace-all workers: dedicated daemon threads, never the shared
 * [Dispatchers.Default] pool. A timeout cannot interrupt a catastrophic regex running
 * there — `withTimeoutOrNull` only stops waiting — so on the shared pool every debounced
 * keystroke could strand a Default worker forever, starving PIN verify, terminal find and
 * everything else on that pool. Here the expendable threads are the only casualties.
 *
 * Find and replace-all are separate [GatedWorker] lanes, so a computation abandoned in one
 * lane cannot starve the other (a stuck find must not refuse a user's Replace-all, and a
 * stuck Replace-all must not refuse the next find). Within a lane the gate admits one
 * computation at a time and its permit is released exactly once — when the callable exits,
 * when an abandoned lane thread is replaced (below), or, for a task cancelled before it ever
 * starts, from `FutureTask.done()`.
 *
 * Abandonment: when a waiter's bound passes on a *started* task, the lane thread is written
 * off and replaced with a fresh executor, and the permit is handed to the next computation —
 * so normal work resumes at once instead of waiting for an exponential regex to end (which
 * may be never). Replacement is budgeted: at most [GatedWorker.MAX_ABANDONED] written-off
 * threads per lane may still be spinning; beyond that the lane keeps the permit held by the
 * stuck computation (new work is skipped, reported as a timed-out search/replace) until one
 * of them actually exits, at which point the budget — and the lane — recovers. This bounds
 * the damage a debounced catastrophic pattern can do to a couple of spinning daemon threads
 * while still letting the corrected query/replace through after a single abandonment.
 */
internal object CodeFindWorker {
    val find = GatedWorker("omniterm-code-find")
    val replace = GatedWorker("omniterm-code-replace")

    /**
     * One lane: a single-thread executor behind a one-permit gate, with budgeted thread
     * replacement on abandonment (see [CodeFindWorker]).
     */
    class GatedWorker(private val threadName: String) {
        val gate = Semaphore(1)

        @Volatile
        var executor: ExecutorService = newWorkerExecutor()
            private set

        /** Written-off threads still spinning in a catastrophic computation. */
        private val abandoned = AtomicInteger(0)

        private fun newWorkerExecutor(): ExecutorService =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, threadName).apply { isDaemon = true }
            }

        /**
         * Submits [work] without ever queueing behind a computation that still holds the gate:
         * returns null at once when the gate is taken. The permit is released exactly once. A
         * task cancelled while it is still queued never runs its callable, so a release in the
         * callable's `finally` would lose the permit forever; [GatedFutureTask.done] covers
         * that case. A task cancelled while running is different: `FutureTask` transitions
         * state and fires `done()` from the cancelling thread while an interrupt-ignoring
         * regex is still occupying the worker, so `done()` must not release then — the lane's
         * budgeted replacement ([abandon]) or the callable's own exit releases it instead.
         */
        fun <T> submitGated(work: Callable<T>): GatedFutureTask<T>? {
            if (!gate.tryAcquire()) return null
            val task = GatedFutureTask(work, this)
            return try {
                executor.execute(task)
                task
            } catch (e: RejectedExecutionException) {
                // The volatile executor was read just before a concurrent abandon()
                // swapped and shut it down. The task never ran, so it can be submitted
                // once more on the fresh executor; a second rejection is busy-null for
                // the caller (its timeout result), never a throw escaping into the
                // find/replace effect. The permit goes back exactly once either way.
                try {
                    executor.execute(task)
                    task
                } catch (second: RejectedExecutionException) {
                    task.cancel(false)
                    task.releaseOnce()
                    null
                }
            } catch (e: RuntimeException) {
                task.cancel(false)
                task.releaseOnce()
                throw e
            }
        }

        /**
         * Gives up on [task] (its waiter's bound passed): cancels it with interrupt and, if it
         * had started and this lane still has replacement budget, writes its thread off —
         * swapping in a fresh executor and releasing the permit so the next computation runs
         * on the new thread while the abandoned regex spins on its own. If the budget is
         * spent, the permit stays with the stuck computation until it exits.
         */
        fun abandon(task: GatedFutureTask<*>) {
            task.cancel(true)
            if (!task.started.get()) {
                // Never ran (still queued): done() already handed the permit back.
                task.releaseOnce()
                return
            }
            // No isDone check here: cancel(true) above has already made a still-running
            // task "done" as a FutureTask, so it would disable replacement entirely.
            // [GatedFutureTask.finished] — set only when the callable actually exits —
            // is the truth for "this thread is gone". Counting is symmetric and locked:
            // the countedAbandoned flag is claimed and the counter incremented first,
            // under the same lock [abandonedThreadExited] decrements under, so every
            // decrement pairs with an increment and the counter can never go negative
            // (the old finished-branch decremented a slot never taken, enlarging the
            // budget, and could retire a healthy executor after a check-then-increment
            // race). Only a task still running at the decision retires its executor.
            synchronized(this) {
                if (!task.countedAbandoned.compareAndSet(false, true)) return
                val slots = abandoned.incrementAndGet()
                if (task.finished.get()) {
                    // Exited just as the waiter gave up: un-count the slot just taken
                    // and keep the current thread.
                    if (task.countedAbandoned.compareAndSet(true, false)) abandoned.decrementAndGet()
                    task.releaseOnce()
                    return
                }
                if (slots > MAX_ABANDONED) {
                    // No budget: un-count this task and leave the permit with it until it exits
                    // (its run() finally releases it), as an unreplaced lane always behaved.
                    abandoned.decrementAndGet()
                    task.countedAbandoned.compareAndSet(true, false)
                    return
                }
                val retired = executor
                executor = newWorkerExecutor()
                retired.shutdownNow()
                task.releaseOnce()
            }
        }

        /** A written-off thread finally exited: its budget slot is free again. */
        internal fun abandonedThreadExited(task: GatedFutureTask<*>) {
            // Same lock as abandon()'s count claim: the CAS-to-decrement pairing is
            // serialized with the increment, so it can never decrement an untaken slot.
            synchronized(this) {
                if (task.countedAbandoned.compareAndSet(true, false)) abandoned.decrementAndGet()
            }
        }

        /** Written-off threads still spinning. Test seam; never negative (see [abandon]). */
        internal fun abandonedCount(): Int = abandoned.get()

        companion object {
            /** Max written-off threads still spinning per lane (plus the live worker). */
            const val MAX_ABANDONED = 1
        }
    }

    /** A [FutureTask] that hands its lane permit back exactly once, queued or running. */
    class GatedFutureTask<T>(
        work: Callable<T>,
        private val lane: GatedWorker,
    ) : FutureTask<T>(work) {
        val started = AtomicBoolean(false)
        val finished = AtomicBoolean(false)
        val countedAbandoned = AtomicBoolean(false)
        private val released = AtomicBoolean(false)

        override fun run() {
            started.set(true)
            try {
                super.run()
            } finally {
                finished.set(true)
                releaseOnce()
                lane.abandonedThreadExited(this)
            }
        }

        // The permit goes back before the result is published. Released only in run()'s
        // finally, it came back after get() had returned: a caller that read one result and
        // submitted the next computation at once could find the lane still taken and be
        // skipped (seen on a 1-CPU repeat). run()'s finally stays the backstop.
        override fun set(v: T) {
            releaseOnce()
            super.set(v)
        }

        override fun setException(t: Throwable) {
            releaseOnce()
            super.setException(t)
        }

        override fun done() {
            // Cancelled before run(): the callable (and its finally) will never execute.
            if (!started.get()) releaseOnce()
        }

        fun releaseOnce() {
            if (released.compareAndSet(false, true)) lane.gate.release()
        }
    }
}

/**
 * Runs [findMatches] on the find lane's dedicated thread bounded by [timeoutMs], for the
 * async find above. Returns null when the bound passes (or when a previous computation
 * still occupies the lane: skipped, never queued), an invalid-result for a pattern that
 * does not compile. On timeout the lane abandons the task (see [CodeFindWorker]): a regex
 * that ignores interrupts keeps only its written-off thread, and the next find runs on the
 * replacement thread — unless the lane's abandonment budget is spent, in which case finds
 * are skipped until the stuck computation ends. Cancellation of the caller propagates the
 * same way.
 */
internal suspend fun computeCodeFindMatches(
    generation: Int,
    text: String,
    query: String,
    caseSensitive: Boolean,
    useRegex: Boolean,
    timeoutMs: Long = CODE_FIND_TIMEOUT_MS,
): CodeFindResult? {
    if (query.isEmpty()) return CodeFindResult(generation, emptyList(), invalid = false)
    val future = CodeFindWorker.find.submitGated(Callable {
        findMatches(text, query, caseSensitive, useRegex)
    }) ?: return null
    try {
        // runInterruptible, not withContext: future.get() blocks its thread, and a coroutine's
        // timeout or cancellation cannot end a blocking call on its own. Under withContext the
        // wait lasted until the regex finished (a catastrophic pattern's whole run), so neither
        // this bound nor a cancelled find took effect; interrupting the waiting thread ends it.
        val matches = withTimeoutOrNull(timeoutMs) {
            runInterruptible(Dispatchers.IO) { future.get() }
        }
        if (matches == null) {
            CodeFindWorker.find.abandon(future)
            return null
        }
        return CodeFindResult(generation, matches, invalid = false)
    } catch (e: CancellationException) {
        CodeFindWorker.find.abandon(future)
        throw e
    } catch (e: ExecutionException) {
        return CodeFindResult(generation, emptyList(), invalid = true)
    } catch (e: Exception) {
        return CodeFindResult(generation, emptyList(), invalid = true)
    }
}

/** Replace-all's pure text transform. Throws on a pattern that does not compile. */
internal fun replaceAllMatches(
    text: String,
    query: String,
    replacement: String,
    caseSensitive: Boolean,
    useRegex: Boolean,
): String =
    if (useRegex) {
        val opts = if (caseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
        query.toRegex(opts).replace(text, Regex.escapeReplacement(replacement))
    } else {
        text.replace(query, replacement, ignoreCase = !caseSensitive)
    }

/**
 * [replaceAllMatches] on the replace lane's dedicated thread, bounded by [timeoutMs]: null
 * when the bound passes or the lane gate is already held (the caller splices nothing and
 * says so; never queued behind a catastrophic find, which runs on its own lane), the
 * pattern's own throw when it does not compile. On timeout the lane abandons the task (see
 * [CodeFindWorker]), so a corrected pattern's Replace-all runs on the replacement thread
 * instead of waiting for the catastrophic regex to end. A catastrophic pattern therefore
 * cannot hang Replace-all on Main — or anywhere else — forever.
 */
internal suspend fun computeCodeReplaceAll(
    text: String,
    query: String,
    replacement: String,
    caseSensitive: Boolean,
    useRegex: Boolean,
    timeoutMs: Long = CODE_REPLACE_ALL_TIMEOUT_MS,
): String? {
    val future = CodeFindWorker.replace.submitGated(Callable {
        replaceAllMatches(text, query, replacement, caseSensitive, useRegex)
    }) ?: return null
    try {
        // Interruptible for the same reason as computeCodeFindMatches' wait.
        val replaced = withTimeoutOrNull(timeoutMs) {
            runInterruptible(Dispatchers.IO) { future.get() }
        }
        if (replaced == null) CodeFindWorker.replace.abandon(future)
        return replaced
    } catch (e: CancellationException) {
        CodeFindWorker.replace.abandon(future)
        throw e
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    }
}

/**
 * Move the cursor to the start of 1-based [line]. A line beyond the end clamps to the START of the
 * last line (more useful than jumping to end-of-buffer). Pure for unit-testing.
 */
internal fun goToLine(field: TextFieldValue, text: String, line: Int): TextFieldValue {
    val target = line.coerceAtLeast(1)
    var offset = 0
    var current = 1
    while (current < target) {
        val nl = text.indexOf('\n', offset)
        if (nl < 0) break // no more lines: leave offset at the start of the last line
        offset = nl + 1
        current++
    }
    return field.copy(selection = TextRange(offset.coerceIn(0, text.length)))
}
/**
 * Hoists editor overlays above [AppCoreScaffold]. Screens inside the scaffold are constrained by
 * its bars and consume its window insets, so rendering a "full-screen" editor locally both clips
 * it to the screen's content slot and loses the real IME inset.
 */
class FullScreenEditorHost {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
        private set

    fun show(content: @Composable () -> Unit) {
        this.content = content
    }

    fun dismiss() {
        content = null
    }
}

val LocalFullScreenEditorHost = staticCompositionLocalOf<FullScreenEditorHost> {
    error("FullScreenEditorHost is not installed")
}

/** The top bar of a full-screen editor or viewer: close, a one-line title, an optional subtitle and action. */
@Composable
internal fun FullScreenTopBar(
    title: String,
    closeDescription: String,
    onClose: () -> Unit,
    subtitle: String? = null,
    subtitleColor: androidx.compose.ui.graphics.Color? = null,
    action: @Composable (() -> Unit)? = null,
    closeEnabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onClose, enabled = closeEnabled) {
            Icon(Icons.Filled.Close, contentDescription = closeDescription)
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                fontFamily = OmniFonts.mono,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    fontSize = 10.sp,
                    color = subtitleColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        action?.invoke()
    }
}
