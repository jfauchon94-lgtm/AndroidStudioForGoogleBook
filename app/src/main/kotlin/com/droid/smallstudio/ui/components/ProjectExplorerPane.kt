package com.droid.smallstudio.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.view.DragEvent
import android.view.View
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.mimeTypes
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.droid.smallstudio.data.DefaultPrintAdapterFactory
import com.droid.smallstudio.data.ExplorerViewMode
import com.droid.smallstudio.data.ProjectFileEntry
import com.droid.smallstudio.data.WorkspaceProject
import com.droid.smallstudio.ui.FileFilterChip
import java.io.File

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ProjectExplorerPane(
    projects: List<WorkspaceProject>,
    activeProject: WorkspaceProject?,
    files: List<ProjectFileEntry>,
    selectedPaths: Set<String>,
    activeFilePath: String?,
    fileFilter: FileFilterChip,
    searchQuery: String,
    viewMode: ExplorerViewMode,
    requestWorkspaceFocus: Boolean,
    resolvePhysicalFile: (String) -> File?,
    onSelectProject: (String) -> Unit,
    onCloseActiveProject: () -> Unit = {},
    onRequestNewProjectDialog: () -> Unit,
    onRequestNewFileDialog: () -> Unit,
    onRequestOpenSafFolder: () -> Unit,
    onFilterSelected: (FileFilterChip) -> Unit,
    onSearchQueryChanged: (String) -> Unit,
    onToggleViewMode: (ExplorerViewMode) -> Unit,
    onOpenFile: (path: String, ctrlHeld: Boolean, shiftHeld: Boolean) -> Unit,
    onOpenAdjacentWindow: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onInboundDrop: (Activity?, DragEvent, String) -> Boolean,
    onTextInputFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val activity = remember(context) { DefaultPrintAdapterFactory.unwrapActivity(context) }
    val paneFocusRequester = remember { FocusRequester() }
    var projectMenuExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(requestWorkspaceFocus) {
        if (requestWorkspaceFocus) {
            runCatching { paneFocusRequester.requestFocus() }
        }
    }

    val currentActiveFile by rememberUpdatedState(activeFilePath)
    val dropTarget = remember(activity, context) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val androidEvent = event.toAndroidDragEvent()
                val folder = currentActiveFile?.substringBeforeLast('/', "") ?: "app/src/main/java"
                return onInboundDrop(activity, androidEvent, folder)
            }
        }
    }

    Surface(
        modifier = modifier
            .focusRequester(paneFocusRequester)
            .focusable()
            .testTag("project_explorer_pane")
            .dragAndDropTarget(
                shouldStartDragAndDrop = { event ->
                    val types = event.mimeTypes()
                    types.isEmpty() ||
                        types.any {
                            it.startsWith("text/") ||
                                it.startsWith("image/") ||
                                it == "*/*" ||
                                it == ClipDescription.MIMETYPE_TEXT_URILIST ||
                                it == ClipDescription.MIMETYPE_TEXT_PLAIN
                        }
                },
                target = dropTarget
            ),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = MaterialTheme.shapes.large
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Row 1: Compact project switcher + Explorer actions (<= 2 header rows budget!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    FilledTonalButton(
                        onClick = { projectMenuExpanded = true },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier
                            .desktopTouchTarget()
                            .fillMaxWidth()
                            .pointerHoverIcon(PointerIcon.Hand)
                            .testTag("project_selector_button")
                    ) {
                        Text(
                            text = activeProject?.name ?: "Projet",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    DropdownMenu(
                        expanded = projectMenuExpanded,
                        onDismissRequest = { projectMenuExpanded = false }
                    ) {
                        ImmediateEscContainer(onDismiss = { projectMenuExpanded = false }) {
                            Column {
                                projects.forEach { proj ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (proj.isComposeMultiplatform) "${proj.name} (CMP)" else proj.name,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        },
                                        onClick = {
                                            projectMenuExpanded = false
                                            onSelectProject(proj.id)
                                        },
                                        modifier = Modifier.desktopTouchTarget()
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Ouvrir / Importer un dossier projet...", maxLines = 1, softWrap = false) },
                                    onClick = {
                                        projectMenuExpanded = false
                                        onRequestOpenSafFolder()
                                    },
                                    modifier = Modifier.desktopTouchTarget()
                                )
                                DropdownMenuItem(
                                    text = { Text("Nouveau projet Kotlin / Compose...", maxLines = 1, softWrap = false) },
                                    onClick = {
                                        projectMenuExpanded = false
                                        onRequestNewProjectDialog()
                                    },
                                    modifier = Modifier.desktopTouchTarget()
                                )
                                if (activeProject != null) {
                                    DropdownMenuItem(
                                        text = { Text("Fermer le projet", maxLines = 1, softWrap = false) },
                                        onClick = {
                                            projectMenuExpanded = false
                                            onCloseActiveProject()
                                        },
                                        modifier = Modifier
                                            .desktopTouchTarget()
                                            .testTag("explorer_menu_close_project")
                                    )
                                }
                            }
                        }
                    }
                }

                StudioTooltipIconButton(
                    tooltip = if (viewMode == ExplorerViewMode.LIST) "Vue Grille" else "Vue Liste",
                    icon = if (viewMode == ExplorerViewMode.LIST) Icons.Default.GridView else Icons.AutoMirrored.Filled.ViewList,
                    onClick = {
                        onToggleViewMode(
                            if (viewMode == ExplorerViewMode.LIST) ExplorerViewMode.GRID else ExplorerViewMode.LIST
                        )
                    },
                    modifier = Modifier.testTag("toggle_explorer_view_mode")
                )

                StudioTooltipIconButton(
                    tooltip = "Ouvrir / Importer un dossier projet",
                    icon = Icons.Default.FolderOpen,
                    onClick = onRequestOpenSafFolder,
                    modifier = Modifier.testTag("open_saf_folder_button")
                )

                StudioTooltipIconButton(
                    tooltip = "Nouveau fichier Kotlin",
                    icon = Icons.Default.Add,
                    onClick = onRequestNewFileDialog,
                    modifier = Modifier.testTag("new_file_button")
                )
            }

            // Compact Search Field (bounded max width 480.dp)
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChanged,
                singleLine = true,
                shape = CircleShape,
                placeholder = { Text("Filtrer les fichiers...", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                modifier = Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .onFocusChanged { onTextInputFocusChanged(it.isFocused) }
                    .testTag("file_search_input")
            )

            // Single horizontal LazyRow for compact filters (keeps >= 50% list height on w360dp!)
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(FileFilterChip.entries) { chip ->
                    FilterChip(
                        selected = fileFilter == chip,
                        onClick = { onFilterSelected(chip) },
                        label = {
                            Text(
                                text = chip.label,
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        modifier = Modifier
                            .desktopTouchTarget()
                            .pointerHoverIcon(PointerIcon.Hand)
                    )
                }
            }

            // Main file collection (List or Grid >= 2 columns at 300..320.dp)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("project_file_list")
            ) {
                if (files.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        FilledTonalButton(
                            onClick = onRequestNewFileDialog,
                            modifier = Modifier.desktopTouchTarget()
                        ) {
                            Text("Créer un fichier Kotlin", maxLines = 1, softWrap = false)
                        }
                    }
                } else if (viewMode == ExplorerViewMode.LIST) {
                    val listState = rememberLazyListState()
                    Row(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(files, key = { it.relativePath }) { entry ->
                                ProjectFileItemCard(
                                    entry = entry,
                                    isSelected = selectedPaths.contains(entry.relativePath),
                                    isActive = activeFilePath == entry.relativePath,
                                    allSelectedPaths = selectedPaths,
                                    isGridCard = false,
                                    resolvePhysicalFile = resolvePhysicalFile,
                                    onOpenFile = onOpenFile,
                                    onOpenAdjacentWindow = onOpenAdjacentWindow,
                                    onDeleteFile = onDeleteFile,
                                    onInboundFolderDrop = { ev ->
                                        onInboundDrop(activity, ev, entry.parentFolder)
                                    }
                                )
                            }
                        }
                        LazyListVerticalScrollbar(listState = listState)
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 132.dp),
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("project_file_grid")
                    ) {
                        items(files, key = { it.relativePath }) { entry ->
                            ProjectFileItemCard(
                                entry = entry,
                                isSelected = selectedPaths.contains(entry.relativePath),
                                isActive = activeFilePath == entry.relativePath,
                                allSelectedPaths = selectedPaths,
                                isGridCard = true,
                                resolvePhysicalFile = resolvePhysicalFile,
                                onOpenFile = onOpenFile,
                                onOpenAdjacentWindow = onOpenAdjacentWindow,
                                onDeleteFile = onDeleteFile,
                                onInboundFolderDrop = { ev ->
                                    onInboundDrop(activity, ev, entry.parentFolder)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectFileItemCard(
    entry: ProjectFileEntry,
    isSelected: Boolean,
    isActive: Boolean,
    allSelectedPaths: Set<String>,
    isGridCard: Boolean,
    resolvePhysicalFile: (String) -> File?,
    onOpenFile: (path: String, ctrlHeld: Boolean, shiftHeld: Boolean) -> Unit,
    onOpenAdjacentWindow: (String) -> Unit,
    onDeleteFile: (String) -> Unit,
    onInboundFolderDrop: (DragEvent) -> Boolean
) {
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()

    var contextMenuOpen by remember { mutableStateOf(false) }
    var menuOffset by remember { mutableStateOf(IntOffset.Zero) }
    var lastCtrlHeld by remember { mutableStateOf(false) }
    var lastShiftHeld by remember { mutableStateOf(false) }

    val latestSelectedPaths by rememberUpdatedState(allSelectedPaths)
    val latestEntryPath by rememberUpdatedState(entry.relativePath)

    val rowDropTarget = remember(entry.parentFolder) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                return onInboundFolderDrop(event.toAndroidDragEvent())
            }
        }
    }

    val containerColor = when {
        isActive -> MaterialTheme.colorScheme.secondaryContainer
        isSelected -> MaterialTheme.colorScheme.surfaceContainerHigh
        isHovered || isFocused -> MaterialTheme.colorScheme.surfaceContainer
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .dragAndDropTarget(
                shouldStartDragAndDrop = { true },
                target = rowDropTarget
            )
    ) {
        Surface(
            color = containerColor,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                // 4-Point Contract Rule 1: >= 48.dp sibling drag grip OUTSIDE combinedClickable and NEVER inside TooltipBox!
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .desktopTouchTarget()
                        .pointerHoverIcon(PointerIcon.Hand)
                        .semantics {
                            contentDescription = "Déplacer ${entry.fileName}"
                        }
                        .dragAndDropSource(
                            transferData = { _ ->
                                val batchPaths = if (latestSelectedPaths.contains(latestEntryPath) && latestSelectedPaths.size > 1) {
                                    latestSelectedPaths.toList()
                                } else {
                                    listOf(latestEntryPath)
                                }
                                val uris = batchPaths.mapNotNull { rel ->
                                    val file = resolvePhysicalFile(rel)
                                    if (file != null && file.exists()) {
                                        runCatching {
                                            FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                file
                                            )
                                        }.getOrNull()
                                    } else null
                                }
                                val clipData = if (uris.isNotEmpty()) {
                                    val firstClip = ClipData.newUri(
                                        context.contentResolver,
                                        entry.fileName,
                                        uris.first()
                                    )
                                    for (idx in 1 until uris.size) {
                                        firstClip.addItem(ClipData.Item(uris[idx]))
                                    }
                                    firstClip
                                } else {
                                    ClipData.newPlainText(entry.fileName, entry.relativePath)
                                }
                                DragAndDropTransferData(
                                    clipData = clipData,
                                    localState = batchPaths,
                                    flags = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ
                                )
                            }
                        )
                ) {
                    Icon(
                        imageVector = Icons.Default.DragIndicator,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    )
                }

                // Main file selectable/clickable area sharing ONE MutableInteractionSource
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .desktopTouchTarget()
                        .heightIn(min = 48.dp)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .hoverable(interactionSource = interactionSource)
                        .pointerInput(entry.relativePath) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    lastCtrlHeld = ev.keyboardModifiers.isCtrlPressed || ev.keyboardModifiers.isMetaPressed
                                    lastShiftHeld = ev.keyboardModifiers.isShiftPressed
                                    if (ev.buttons.isSecondaryPressed) {
                                        val pos = ev.changes.firstOrNull()?.position
                                        if (pos != null) {
                                            menuOffset = IntOffset(pos.x.toInt(), pos.y.toInt())
                                            contextMenuOpen = true
                                            ev.changes.forEach { it.consume() }
                                        }
                                    }
                                }
                            }
                        }
                        .combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = {
                                onOpenFile(entry.relativePath, lastCtrlHeld, lastShiftHeld)
                            },
                            onLongClick = {
                                menuOffset = IntOffset(24, 24)
                                contextMenuOpen = true
                            }
                        )
                        .padding(end = 10.dp, top = 6.dp, bottom = 6.dp)
                ) {
                    Icon(
                        imageVector = if (entry.relativePath.endsWith(".kt")) Icons.Default.Code else Icons.Default.Description,
                        contentDescription = null,
                        tint = if (entry.relativePath.endsWith(".kt")) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.secondary
                        }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isGridCard) entry.fileName.replace(".", " .") else entry.fileName,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = if (isGridCard) 2 else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!isGridCard && entry.parentFolder.isNotEmpty()) {
                            Text(
                                text = entry.parentFolder.substringAfterLast("java/").substringAfterLast("kotlin/"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Pointer-anchored context menu with immediate Esc dismissal
        Box(modifier = Modifier.offset { menuOffset }) {
            DropdownMenu(
                expanded = contextMenuOpen,
                onDismissRequest = { contextMenuOpen = false }
            ) {
                ImmediateEscContainer(onDismiss = { contextMenuOpen = false }) {
                    Column {
                        DropdownMenuItem(
                            text = { Text("Ouvrir dans l'éditeur", maxLines = 1, softWrap = false) },
                            onClick = {
                                contextMenuOpen = false
                                onOpenFile(entry.relativePath, false, false)
                            },
                            modifier = Modifier.desktopTouchTarget()
                        )
                        DropdownMenuItem(
                            text = { Text("Ouvrir en fenêtre adjacente", maxLines = 1, softWrap = false) },
                            onClick = {
                                contextMenuOpen = false
                                onOpenAdjacentWindow(entry.relativePath)
                            },
                            modifier = Modifier.desktopTouchTarget()
                        )
                        DropdownMenuItem(
                            text = { Text("Supprimer le fichier", maxLines = 1, softWrap = false) },
                            onClick = {
                                contextMenuOpen = false
                                onDeleteFile(entry.relativePath)
                            },
                            modifier = Modifier.desktopTouchTarget()
                        )
                    }
                }
            }
        }
    }
}
