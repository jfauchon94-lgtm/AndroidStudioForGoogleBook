package com.droid.smallstudio.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.view.DragEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Dock
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.selection.toggleable
import com.droid.smallstudio.data.DefaultPrintAdapterFactory
import com.droid.smallstudio.data.PaletteDockPosition
import com.droid.smallstudio.domain.autoimport.AmbiguousSymbol
import com.droid.smallstudio.domain.autoimport.KotlinSyntaxHighlighter
import com.droid.smallstudio.domain.autoimport.SymbolEntry
import com.droid.smallstudio.domain.autoimport.TokenCategory

internal data class CursorLineInfo(
    val lineNumber: Int,
    val lineText: String
)

internal fun computeCursorLineInfo(text: String, cursorOffset: Int): CursorLineInfo {
    if (text.isEmpty()) return CursorLineInfo(1, "")
    val safeOffset = cursorOffset.coerceIn(0, text.length)
    var lineNum = 1
    var lineStart = 0
    for (i in 0 until safeOffset) {
        if (text[i] == '\n') {
            lineNum++
            lineStart = i + 1
        }
    }
    var lineEnd = text.indexOf('\n', startIndex = lineStart)
    if (lineEnd == -1) lineEnd = text.length
    return CursorLineInfo(
        lineNumber = lineNum,
        lineText = text.substring(lineStart, lineEnd)
    )
}

internal fun applySyntaxAutoPair(prev: TextFieldValue, next: TextFieldValue): TextFieldValue {
    val prevText = prev.text
    val nextText = next.text
    if (prevText == nextText) return next
    if (!prev.selection.collapsed || !next.selection.collapsed) return next

    val pairs = mapOf(
        '(' to ')',
        '[' to ']',
        '{' to '}',
        '"' to '"',
        '\'' to '\''
    )
    val closers = setOf(')', ']', '}', '"', '\'')

    val prevCursor = prev.selection.start.coerceIn(0, prevText.length)
    val nextCursor = next.selection.start.coerceIn(0, nextText.length)

    // Case 1: single character inserted
    if (nextText.length == prevText.length + 1 && nextCursor == prevCursor + 1) {
        val inserted = nextText[prevCursor]
        val charAfter = if (nextCursor < nextText.length) nextText[nextCursor] else null

        // Skip-over when user types a closing delimiter that is already right after the cursor
        if (inserted in closers && charAfter == inserted) {
            val isQuote = inserted == '"' || inserted == '\''
            val alreadyOpen = !isQuote || prevText.substring(0, prevCursor).count { it == inserted } % 2 == 1
            if (alreadyOpen) {
                return TextFieldValue(
                    text = prevText,
                    selection = TextRange(prevCursor + 1)
                )
            }
        }

        // Auto-insert matching closing delimiter after cursor
        val closing = pairs[inserted]
        if (closing != null) {
            // Avoid pairing apostrophes inside words like "l'heure" or "d'un"
            if (inserted == '\'' && prevCursor > 0 && prevText[prevCursor - 1].isLetterOrDigit()) {
                return next
            }
            val paired = buildString(nextText.length + 1) {
                append(nextText, 0, nextCursor)
                append(closing)
                append(nextText, nextCursor, nextText.length)
            }
            return TextFieldValue(
                text = paired,
                selection = TextRange(nextCursor)
            )
        }
    }

    // Case 2: single backspace removing an empty pair e.g. `(|)` -> ``
    if (nextText.length == prevText.length - 1 && nextCursor == prevCursor - 1 && prevCursor < prevText.length) {
        val deleted = prevText[prevCursor - 1]
        val expectedCloser = pairs[deleted]
        val charAfter = prevText[prevCursor]
        if (expectedCloser != null && charAfter == expectedCloser) {
            val removed = buildString(nextText.length - 1) {
                append(nextText, 0, nextCursor)
                append(nextText, nextCursor + 1, nextText.length)
            }
            return TextFieldValue(
                text = removed,
                selection = TextRange(nextCursor)
            )
        }
    }

    return next
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CodeEditorPane(
    activeFilePath: String?,
    code: String,
    fontScale: Float,
    autoImportOnTheFly: Boolean,
    dockPosition: PaletteDockPosition,
    completionSuggestions: List<SymbolEntry>,
    ambiguousImports: List<AmbiguousSymbol>,
    indexedSymbolCount: Int,
    declaredLibraryCount: Int = 0,
    isComposeMultiplatform: Boolean,
    autoHotReloadEnabled: Boolean = false,
    isHotReloading: Boolean = false,
    hotReloadCount: Int = 0,
    jumpToLineRequest: Int?,
    requestInitialEditorFocus: Boolean,
    onCodeChanged: (String, Int) -> Unit,
    onApplyCompletion: (SymbolEntry, Int) -> Pair<String, Int>,
    onResolveAmbiguousImport: (SymbolEntry) -> Unit,
    onTriggerAutoImportAndOptimize: () -> Unit,
    onCheckImportAtCursor: (Int) -> Boolean = { false },
    onOptimizeImportsOnly: () -> Unit = {},
    formattingIssueCount: Int = 0,
    onCheckFormattingNow: () -> Unit = {},
    onReformatCodeNow: () -> Unit = {},
    isRunningAiPrompt: Boolean = false,
    onSubmitAiPrompt: (String) -> Unit = {},
    onSyncGradleDependencies: () -> Unit = {},
    onOpenLibrariesManager: () -> Unit = {},
    onTriggerHotReload: () -> Unit = {},
    onRestartActivity: () -> Unit = {},
    onToggleAutoHotReload: (Boolean) -> Unit = {},
    onToggleAutoImportOnTheFly: (Boolean) -> Unit,
    onInsertSnippet: (String) -> Unit,
    onCycleDockPosition: (PaletteDockPosition) -> Unit,
    onZoomFactor: (Float) -> Unit,
    onSaveAll: () -> Unit,
    onPrintPdf: (Activity) -> Unit,
    onToggleFullscreen: () -> Unit,
    onClearJumpToLine: () -> Unit,
    onInboundDrop: (Activity?, DragEvent, String) -> Boolean,
    onTextInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = remember(context) { DefaultPrintAdapterFactory.unwrapActivity(context) }
    val editorFocusRequester = remember { FocusRequester() }
    var showAmbiguousDialog by rememberSaveable { mutableStateOf(false) }

    var textFieldValue by rememberSaveable(activeFilePath, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(text = code, selection = TextRange.Zero))
    }

    // Sync external code updates (such as auto-import insertions or file switches) into local TextFieldValue
    LaunchedEffect(code, activeFilePath) {
        if (textFieldValue.text != code) {
            val delta = code.length - textFieldValue.text.length
            val nextCursor = (textFieldValue.selection.end + delta).coerceIn(0, code.length)
            textFieldValue = TextFieldValue(
                text = code,
                selection = TextRange(nextCursor)
            )
        }
    }

    LaunchedEffect(jumpToLineRequest, activeFilePath) {
        if (jumpToLineRequest != null && jumpToLineRequest > 0) {
            val lines = textFieldValue.text.lines()
            var offset = 0
            val targetIdx = (jumpToLineRequest - 1).coerceIn(0, (lines.size - 1).coerceAtLeast(0))
            for (i in 0 until targetIdx) {
                offset += lines[i].length + 1
            }
            val clamped = offset.coerceIn(0, textFieldValue.text.length)
            textFieldValue = textFieldValue.copy(selection = TextRange(clamped))
            runCatching { editorFocusRequester.requestFocus() }
            onClearJumpToLine()
        }
    }

    LaunchedEffect(activeFilePath, requestInitialEditorFocus) {
        if (requestInitialEditorFocus && activeFilePath != null) {
            runCatching { editorFocusRequester.requestFocus() }
        }
    }

    val dropTarget = remember(activity, activeFilePath) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val folder = activeFilePath?.substringBeforeLast('/', "") ?: "app/src/main/java"
                return onInboundDrop(activity, event.toAndroidDragEvent(), folder)
            }
        }
    }

    val keywordColor = MaterialTheme.colorScheme.primary
    val annotationColor = MaterialTheme.colorScheme.tertiary
    val stringColor = MaterialTheme.colorScheme.secondary
    val commentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    val numberColor = MaterialTheme.colorScheme.tertiary
    val typeColor = MaterialTheme.colorScheme.secondary

    val syntaxTransformation = remember(
        activeFilePath,
        keywordColor,
        annotationColor,
        stringColor,
        commentColor
    ) {
        if (activeFilePath?.endsWith(".kt") == true || activeFilePath?.endsWith(".kts") == true) {
            KotlinSyntaxVisualTransformation(
                keywordColor = keywordColor,
                annotationColor = annotationColor,
                stringColor = stringColor,
                commentColor = commentColor,
                numberColor = numberColor,
                typeColor = typeColor
            )
        } else {
            VisualTransformation.None
        }
    }

    Surface(
        modifier = modifier
            .testTag("code_editor_pane")
            .dragAndDropTarget(
                shouldStartDragAndDrop = { true },
                target = dropTarget
            ),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = MaterialTheme.shapes.large
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Dockable Palette when dockPosition == TOP
            if (false && dockPosition == PaletteDockPosition.TOP) {
                DockableEditorPalette(
                    horizontal = true,
                    dockPosition = dockPosition,
                    autoImportOnTheFly = autoImportOnTheFly,
                    autoHotReloadEnabled = autoHotReloadEnabled,
                    isHotReloading = isHotReloading,
                    onTriggerAutoImport = onTriggerAutoImportAndOptimize,
                    onSyncGradle = onSyncGradleDependencies,
                    onOpenLibraries = onOpenLibrariesManager,
                    onTriggerHotReload = onTriggerHotReload,
                    onRestartActivity = onRestartActivity,
                    onToggleAutoHotReload = onToggleAutoHotReload,
                    onToggleAutoImportOnFly = onToggleAutoImportOnTheFly,
                    onInsertSnippet = onInsertSnippet,
                    onSaveAll = onSaveAll,
                    onPrintPdf = { if (activity != null) onPrintPdf(activity) },
                    onToggleFullscreen = onToggleFullscreen,
                    onCycleDock = {
                        onCycleDockPosition(PaletteDockPosition.START)
                    }
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }

            // Ambiguous Import Quick-Fix Banner
            if (ambiguousImports.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${ambiguousImports.size} symbole(s) ambigu(s) : ${ambiguousImports.joinToString { it.simpleName }}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        FilledTonalButton(
                            onClick = { showAmbiguousDialog = true },
                            shape = CircleShape,
                            modifier = Modifier
                                .desktopTouchTarget()
                                .pointerHoverIcon(PointerIcon.Hand)
                                .testTag("resolve_ambiguous_imports_button")
                        ) {
                            Text("Choisir l'import", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            // Live Auto-Import Completion Strip
            if (completionSuggestions.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auto_import_suggestions_bar")
                ) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(completionSuggestions, key = { it.fqcn }) { candidate ->
                            FilledTonalButton(
                                onClick = {
                                    val (updatedText, newCursor) = onApplyCompletion(
                                        candidate,
                                        textFieldValue.selection.end
                                    )
                                    textFieldValue = TextFieldValue(
                                        text = updatedText,
                                        selection = TextRange(newCursor)
                                    )
                                },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .desktopTouchTarget()
                                    .pointerHoverIcon(PointerIcon.Hand)
                            ) {
                                Text(
                                    text = "${candidate.simpleName}  ·  ${candidate.packageName}",
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            // Center Row: Optional START Palette + Main Code Editor + Optional END Palette
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (false && dockPosition == PaletteDockPosition.START) {
                    DockableEditorPalette(
                        horizontal = false,
                        dockPosition = dockPosition,
                        autoImportOnTheFly = autoImportOnTheFly,
                        autoHotReloadEnabled = autoHotReloadEnabled,
                        isHotReloading = isHotReloading,
                        onTriggerAutoImport = onTriggerAutoImportAndOptimize,
                        onSyncGradle = onSyncGradleDependencies,
                        onTriggerHotReload = onTriggerHotReload,
                        onRestartActivity = onRestartActivity,
                        onToggleAutoHotReload = onToggleAutoHotReload,
                        onToggleAutoImportOnFly = onToggleAutoImportOnTheFly,
                        onInsertSnippet = onInsertSnippet,
                        onSaveAll = onSaveAll,
                        onPrintPdf = { if (activity != null) onPrintPdf(activity) },
                        onToggleFullscreen = onToggleFullscreen,
                        onCycleDock = { onCycleDockPosition(PaletteDockPosition.END) }
                    )
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }

                // Editor Body with Line Gutter, Zoom Clipping, Scrollbars, Triple-Click & Ctrl+C
                val verticalScroll = rememberScrollState()
                val horizontalScroll = rememberScrollState()
                val fontSizeSp = (13.5f * fontScale).sp
                val lineHeightSp = (20f * fontScale).sp
                val lineCount = remember(textFieldValue.text) {
                    textFieldValue.text.count { it == '\n' } + 1
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clipToBounds()
                        .desktopZoomAndShiftWheel(
                            horizontalScrollState = horizontalScroll,
                            onZoomFactor = onZoomFactor
                        )
                ) {
                    if (activeFilePath == null) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = "Sélectionnez un fichier Kotlin ou Compose dans l'explorateur.",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            ) {
                                // Line number gutter ("tnum" tabular figures) — hidden from TalkBack so focus goes straight to code!
                                Column(
                                    modifier = Modifier
                                        .clearAndSetSemantics { }
                                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                        .verticalScroll(verticalScroll)
                                        .padding(horizontal = 10.dp, vertical = 12.dp)
                                        .testTag("editor_line_number_gutter"),
                                    horizontalAlignment = Alignment.End
                                ) {
                                    val numbersText = remember(lineCount) {
                                        (1..lineCount).joinToString("\n")
                                    }
                                    Text(
                                        text = numbersText,
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = fontSizeSp,
                                            lineHeight = lineHeightSp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                            fontFeatureSettings = "tnum"
                                        ),
                                        modifier = Modifier.clearAndSetSemantics { }
                                    )
                                }

                                // Editable Kotlin/Compose buffer
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .verticalScroll(verticalScroll)
                                        .horizontalScroll(horizontalScroll)
                                        .padding(12.dp)
                                ) {
                                    BasicTextField(
                                        value = textFieldValue,
                                        onValueChange = { rawNext ->
                                            val nextVal = applySyntaxAutoPair(textFieldValue, rawNext)
                                            val textChanged = nextVal.text != textFieldValue.text
                                            textFieldValue = nextVal
                                            if (textChanged) {
                                                onCodeChanged(nextVal.text, nextVal.selection.end)
                                            }
                                        },
                                        textStyle = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = fontSizeSp,
                                            lineHeight = lineHeightSp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        ),
                                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                        visualTransformation = syntaxTransformation,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .semantics {
                                                contentDescription = "Éditeur ${activeFilePath.substringAfterLast('/')}"
                                            }
                                            .focusRequester(editorFocusRequester)
                                            .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
                                            .pointerHoverIcon(PointerIcon.Text)
                                            .tripleClickParagraphSelection(
                                                currentTextProvider = { textFieldValue.text },
                                                currentCursorProvider = { textFieldValue.selection.start },
                                                onSelectParagraph = { range ->
                                                    textFieldValue = textFieldValue.copy(selection = range)
                                                }
                                            )
                                            .onPreviewKeyEvent { event ->
                                                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                                when {
                                                    // Ctrl+C / Meta+C copies selected text directly into Android ClipboardManager
                                                    (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.C -> {
                                                        val sel = textFieldValue.selection
                                                        if (!sel.collapsed) {
                                                            val selected = textFieldValue.text.substring(
                                                                sel.min.coerceIn(0, textFieldValue.text.length),
                                                                sel.max.coerceIn(0, textFieldValue.text.length)
                                                            )
                                                            val cm = context.getSystemService(ClipboardManager::class.java)
                                                            cm?.setPrimaryClip(ClipData.newPlainText("Kotlin Source", selected))
                                                            true
                                                        } else {
                                                            false
                                                        }
                                                    }
                                                    // Ctrl+Alt+O / Meta+Alt+O optimizes and sorts imports
                                                    (event.isCtrlPressed || event.isMetaPressed) && event.isAltPressed && event.key == Key.O -> {
                                                        onOptimizeImportsOnly()
                                                        true
                                                    }
                                                    // Ctrl+Alt+L / Meta+Alt+L reformats Kotlin/Compose code (standard Android Studio shortcut)
                                                    (event.isCtrlPressed || event.isMetaPressed) && event.isAltPressed && event.key == Key.L -> {
                                                        onReformatCodeNow()
                                                        true
                                                    }
                                                    // Ctrl+Shift+L / Meta+Shift+L checks formatting manually
                                                    (event.isCtrlPressed || event.isMetaPressed) && event.isShiftPressed && !event.isAltPressed && event.key == Key.L -> {
                                                        onCheckFormattingNow()
                                                        true
                                                    }
                                                    // Ctrl+S / Meta+S saves dirty buffers
                                                    (event.isCtrlPressed || event.isMetaPressed) && event.key == Key.S -> {
                                                        onSaveAll()
                                                        true
                                                    }
                                                    // Alt+Enter verifies import under cursor (component, method, property) or full file
                                                    event.isAltPressed && event.key == Key.Enter -> {
                                                        val shouldOpenChooser = onCheckImportAtCursor(textFieldValue.selection.start)
                                                        if (shouldOpenChooser || ambiguousImports.isNotEmpty()) {
                                                            showAmbiguousDialog = true
                                                        }
                                                        true
                                                    }
                                                    // Shift+Enter inserts newline cleanly at selection
                                                    event.isShiftPressed && event.key == Key.Enter -> {
                                                        val sel = textFieldValue.selection
                                                        val before = textFieldValue.text.substring(0, sel.min)
                                                        val after = textFieldValue.text.substring(sel.max)
                                                        val inserted = "$before\n$after"
                                                        val nextPos = sel.min + 1
                                                        textFieldValue = TextFieldValue(
                                                            text = inserted,
                                                            selection = TextRange(nextPos)
                                                        )
                                                        onCodeChanged(inserted, nextPos)
                                                        true
                                                    }
                                                    else -> false
                                                }
                                            }
                                            .testTag("code_editor_input")
                                    )
                                }

                                VerticalScrollStateScrollbar(scrollState = verticalScroll)
                            }
                            HorizontalScrollStateScrollbar(scrollState = horizontalScroll)
                        }
                    }
                }

                if (false && dockPosition == PaletteDockPosition.END) {
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DockableEditorPalette(
                        horizontal = false,
                        dockPosition = dockPosition,
                        autoImportOnTheFly = autoImportOnTheFly,
                        autoHotReloadEnabled = autoHotReloadEnabled,
                        isHotReloading = isHotReloading,
                        onTriggerAutoImport = onTriggerAutoImportAndOptimize,
                        onSyncGradle = onSyncGradleDependencies,
                        onTriggerHotReload = onTriggerHotReload,
                        onRestartActivity = onRestartActivity,
                        onToggleAutoHotReload = onToggleAutoHotReload,
                        onToggleAutoImportOnFly = onToggleAutoImportOnTheFly,
                        onInsertSnippet = onInsertSnippet,
                        onSaveAll = onSaveAll,
                        onPrintPdf = { if (activity != null) onPrintPdf(activity) },
                        onToggleFullscreen = onToggleFullscreen,
                        onCycleDock = { onCycleDockPosition(PaletteDockPosition.TOP) }
                    )
                }
            }

            // Contextual Google Antigravity CLI Prompt Bar (modify/create any file in project)
            var showAiPromptBar by rememberSaveable { mutableStateOf(false) }
            var aiPromptDraft by rememberSaveable { mutableStateOf("") }
            if (showAiPromptBar && activeFilePath != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    androidx.compose.material3.OutlinedTextField(
                        value = aiPromptDraft,
                        onValueChange = { aiPromptDraft = it },
                        placeholder = {
                            Text(
                                "Invite Google Antigravity (modifier ou créer des fichiers...)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        singleLine = true,
                        enabled = !isRunningAiPrompt,
                        modifier = Modifier
                            .weight(1f)
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                                    showAiPromptBar = false
                                    true
                                } else if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter && !ev.isShiftPressed && aiPromptDraft.isNotBlank() && !isRunningAiPrompt) {
                                    onSubmitAiPrompt(aiPromptDraft.trim())
                                    aiPromptDraft = ""
                                    true
                                } else {
                                    false
                                }
                            }
                            .testTag("antigravity_prompt_input")
                    )
                    FilledTonalButton(
                        enabled = aiPromptDraft.isNotBlank() && !isRunningAiPrompt,
                        onClick = {
                            val prompt = aiPromptDraft.trim()
                            if (prompt.isNotEmpty()) {
                                onSubmitAiPrompt(prompt)
                                aiPromptDraft = ""
                            }
                        },
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("antigravity_prompt_send_button")
                    ) {
                        Text(
                            text = if (isRunningAiPrompt) "..." else "Envoyer",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // Bottom IDE Status Bar (simplified & contextual)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = activeFilePath?.substringAfterLast('/') ?: "Aucun fichier ouvert",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (activeFilePath != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    FilledTonalButton(
                        onClick = { showAiPromptBar = !showAiPromptBar },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("antigravity_prompt_toggle_button")
                    ) {
                        Text(
                            text = if (isRunningAiPrompt) "Antigravity..." else "✦ Antigravity",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = buildString {
                        if (isHotReloading) append("⚡ Apply... · ")
                        if (activeFilePath?.endsWith(".kt") == true || activeFilePath?.endsWith(".kts") == true) {
                            if (formattingIssueCount > 0) {
                                append("⚠ $formattingIssueCount · ")
                            } else {
                                append("✓ · ")
                            }
                        }
                        append("${(fontScale * 100).toInt()}%")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }

    // Ambiguous Import Chooser Dialog (Immediate Esc dismissal & bounded width <= 560.dp)
    if (showAmbiguousDialog && ambiguousImports.isNotEmpty()) {
        Dialog(
            onDismissRequest = { showAmbiguousDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            ImmediateEscContainer(onDismiss = { showAmbiguousDialog = false }) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Résoudre les imports ambigus",
                            style = MaterialTheme.typography.titleLarge
                        )
                        ambiguousImports.forEach { amb ->
                            Text(
                                text = "Symbole « ${amb.simpleName} » (ligne ${amb.lineNumber}) :",
                                style = MaterialTheme.typography.titleMedium
                            )
                            amb.candidates.forEach { cand ->
                                FilledTonalButton(
                                    onClick = {
                                        onResolveAmbiguousImport(cand)
                                        if (ambiguousImports.size <= 1) {
                                            showAmbiguousDialog = false
                                        }
                                    },
                                    modifier = Modifier
                                        .desktopTouchTarget()
                                        .fillMaxWidth()
                                        .pointerHoverIcon(PointerIcon.Hand)
                                ) {
                                    Text(
                                        text = cand.fqcn,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        FilledTonalButton(
                            onClick = { showAmbiguousDialog = false },
                            modifier = Modifier
                                .desktopTouchTarget()
                                .align(Alignment.End)
                        ) {
                            Text("Fermer", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DockableEditorPalette(
    horizontal: Boolean,
    dockPosition: PaletteDockPosition,
    autoImportOnTheFly: Boolean,
    autoHotReloadEnabled: Boolean = false,
    isHotReloading: Boolean = false,
    onTriggerAutoImport: () -> Unit,
    onSyncGradle: () -> Unit,
    onOpenLibraries: () -> Unit = {},
    onTriggerHotReload: () -> Unit = {},
    onRestartActivity: () -> Unit = {},
    onToggleAutoHotReload: (Boolean) -> Unit = {},
    onToggleAutoImportOnFly: (Boolean) -> Unit,
    onInsertSnippet: (String) -> Unit,
    onSaveAll: () -> Unit,
    onPrintPdf: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onCycleDock: () -> Unit
) {
    if (horizontal) {
        val hScroll = rememberScrollState()
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(hScroll)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilledTonalButton(
                    onClick = onTriggerAutoImport,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("auto_import_now_button")
                ) {
                    Text("Auto-Import", maxLines = 1, softWrap = false)
                }

                FilledTonalButton(
                    onClick = onSyncGradle,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("sync_gradle_button")
                ) {
                    Text("Sync Gradle", maxLines = 1, softWrap = false)
                }

                FilledTonalButton(
                    onClick = onOpenLibraries,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("open_libraries_manager_button")
                ) {
                    Text("Librairies", maxLines = 1, softWrap = false)
                }

                FilledTonalButton(
                    onClick = onTriggerHotReload,
                    enabled = !isHotReloading,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .testTag("editor_hot_reload_button")
                ) {
                    Text("⚡ Apply Changes", maxLines = 1, softWrap = false)
                }

                StudioTooltipIconButton(
                    tooltip = "Redémarrer l'activité (Ctrl+F10)",
                    icon = Icons.Default.RestartAlt,
                    onClick = onRestartActivity,
                    modifier = Modifier.testTag("editor_restart_activity_button")
                )

                // Single focus stop toggleable row for Auto Hot Reload (USB / Wi-Fi)
                Surface(
                    shape = CircleShape,
                    color = if (autoHotReloadEnabled) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .toggleable(
                            value = autoHotReloadEnabled,
                            role = Role.Checkbox,
                            onValueChange = onToggleAutoHotReload
                        )
                        .testTag("editor_auto_hot_reload_toggle")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Checkbox(checked = autoHotReloadEnabled, onCheckedChange = null)
                        Text("Apply Changes auto", maxLines = 1, softWrap = false)
                    }
                }

                // Single focus stop toggleable row with onCheckedChange = null on Checkbox!
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .toggleable(
                            value = autoImportOnTheFly,
                            role = Role.Checkbox,
                            onValueChange = onToggleAutoImportOnFly
                        )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Checkbox(checked = autoImportOnTheFly, onCheckedChange = null)
                        Text("Import auto", maxLines = 1, softWrap = false)
                    }
                }

                FilledTonalButton(
                    onClick = {
                        onInsertSnippet(
                            "@Composable\nfun NouveauComposant(modifier: Modifier = Modifier) {\n    Column(modifier = modifier.padding(12.dp)) {\n        Text(\"Composant Compose\")\n    }\n}"
                        )
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Text("+ @Composable", maxLines = 1, softWrap = false)
                }

                FilledTonalButton(
                    onClick = {
                        onInsertSnippet("LaunchedEffect(Unit) {\n    // Effet Compose\n}")
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                ) {
                    Text("+ LaunchedEffect", maxLines = 1, softWrap = false)
                }

                StudioTooltipIconButton(
                    tooltip = "Enregistrer (Ctrl+S)",
                    icon = Icons.Default.Save,
                    onClick = onSaveAll
                )
                StudioTooltipIconButton(
                    tooltip = "Imprimer / Exporter PDF",
                    icon = Icons.Default.Print,
                    onClick = onPrintPdf,
                    modifier = Modifier.testTag("print_pdf_button")
                )
                StudioTooltipIconButton(
                    tooltip = "Plein écran",
                    icon = Icons.Default.Fullscreen,
                    onClick = onToggleFullscreen
                )
                StudioTooltipIconButton(
                    tooltip = "Ancrage palette (${dockPosition.name})",
                    icon = Icons.Default.Dock,
                    onClick = onCycleDock,
                    modifier = Modifier.testTag("cycle_palette_dock_button")
                )
            }
            HorizontalScrollStateScrollbar(scrollState = hScroll)
        }
    } else {
        val vScroll = rememberScrollState()
        Column(
            modifier = Modifier
                .width(64.dp)
                .fillMaxHeight()
                .verticalScroll(vScroll)
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StudioTooltipIconButton(
                tooltip = "Auto-Import & Optimiser",
                icon = Icons.Default.AutoFixHigh,
                onClick = onTriggerAutoImport,
                modifier = Modifier.testTag("auto_import_now_button")
            )
            StudioTooltipIconButton(
                tooltip = "Sync Gradle (libs.versions.toml)",
                icon = Icons.Default.Sync,
                onClick = onSyncGradle,
                modifier = Modifier.testTag("sync_gradle_button")
            )
            StudioTooltipIconButton(
                tooltip = "Apply Changes (F10) — injection en mémoire sans redémarrage",
                icon = Icons.Default.Bolt,
                onClick = onTriggerHotReload,
                modifier = Modifier.testTag("editor_hot_reload_button")
            )
            StudioTooltipIconButton(
                tooltip = "Redémarrer l'activité (Ctrl+F10)",
                icon = Icons.Default.RestartAlt,
                onClick = onRestartActivity,
                modifier = Modifier.testTag("editor_restart_activity_button")
            )
            StudioTooltipIconButton(
                tooltip = "Enregistrer (Ctrl+S)",
                icon = Icons.Default.Save,
                onClick = onSaveAll
            )
            StudioTooltipIconButton(
                tooltip = "Imprimer / Exporter PDF",
                icon = Icons.Default.Print,
                onClick = onPrintPdf,
                modifier = Modifier.testTag("print_pdf_button")
            )
            StudioTooltipIconButton(
                tooltip = "Plein écran",
                icon = Icons.Default.Fullscreen,
                onClick = onToggleFullscreen
            )
            StudioTooltipIconButton(
                tooltip = "Changer ancrage palette",
                icon = Icons.Default.Dock,
                onClick = onCycleDock,
                modifier = Modifier.testTag("cycle_palette_dock_button")
            )
        }
    }
}

private class KotlinSyntaxVisualTransformation(
    private val keywordColor: Color,
    private val annotationColor: Color,
    private val stringColor: Color,
    private val commentColor: Color,
    private val numberColor: Color,
    private val typeColor: Color
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val tokens = KotlinSyntaxHighlighter.tokenize(raw)
        val builder = AnnotatedString.Builder(raw)
        for (token in tokens) {
            val start = token.start.coerceIn(0, raw.length)
            val end = token.end.coerceIn(start, raw.length)
            if (start >= end) continue
            val style = when (token.category) {
                TokenCategory.KEYWORD -> SpanStyle(color = keywordColor, fontWeight = FontWeight.SemiBold)
                TokenCategory.ANNOTATION -> SpanStyle(color = annotationColor, fontWeight = FontWeight.SemiBold)
                TokenCategory.STRING -> SpanStyle(color = stringColor)
                TokenCategory.COMMENT -> SpanStyle(color = commentColor)
                TokenCategory.NUMBER -> SpanStyle(color = numberColor)
                TokenCategory.TYPE_IDENTIFIER -> SpanStyle(color = typeColor)
            }
            builder.addStyle(style, start, end)
        }
        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }
}
