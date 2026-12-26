package com.droid.smallstudio.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import kotlinx.coroutines.launch

/**
 * Mandatory >= 48dp pointer & touch target modifier across all adaptive breakpoints.
 */
fun Modifier.desktopTouchTarget(): Modifier =
    this.minimumInteractiveComponentSize()
        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)

/**
 * Icon-only button wrapped in TooltipBox + PlainTooltip with >= 48dp touch target and Hand cursor.
 * Never use on drag grips!
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioTooltipIconButton(
    tooltip: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = {
            PlainTooltip {
                Text(text = tooltip, maxLines = 1, softWrap = false)
            }
        },
        state = rememberTooltipState()
    ) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier
                .desktopTouchTarget()
                .pointerHoverIcon(PointerIcon.Hand)
        ) {
            Icon(imageVector = icon, contentDescription = tooltip)
        }
    }
}

/**
 * Focus wrapper for DropdownMenu & non-input Dialog bodies ensuring Key.Escape dismisses
 * immediately with zero prior Tab presses.
 */
@Composable
fun ImmediateEscContainer(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    requestInitialFocus: Boolean = true,
    content: @Composable () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(requestInitialFocus) {
        if (requestInitialFocus) {
            runCatching { focusRequester.requestFocus() }
        }
    }
    Box(
        modifier = modifier
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.key == Key.Escape && event.type == KeyEventType.KeyDown) {
                    onDismiss()
                    true
                } else {
                    false
                }
            }
    ) {
        content()
    }
}

/**
 * Visible, draggable vertical scrollbar for ScrollState without adding a narrow clickable node.
 */
@Composable
fun VerticalScrollStateScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier
) {
    if (scrollState.maxValue <= 0) return
    val scope = rememberCoroutineScope()
    val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)

    Canvas(
        modifier = modifier
            .width(10.dp)
            .fillMaxHeight()
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(scrollState.maxValue) {
                detectVerticalDragGestures { change, dragAmount ->
                    change.consume()
                    if (size.height > 0) {
                        val deltaScroll = (dragAmount / size.height.toFloat()) * scrollState.maxValue
                        scope.launch {
                            scrollState.scrollTo(
                                (scrollState.value + deltaScroll.toInt()).coerceIn(0, scrollState.maxValue)
                            )
                        }
                    }
                }
            }
    ) {
        if (size.minDimension <= 0f) return@Canvas
        drawRoundRect(
            color = trackColor,
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
        val viewportRatio = (size.height / (size.height + scrollState.maxValue)).coerceIn(0.12f, 0.9f)
        val thumbHeight = (size.height * viewportRatio).coerceAtLeast(24.dp.toPx())
        val progress = scrollState.value.toFloat() / scrollState.maxValue.toFloat()
        val thumbTop = ((size.height - thumbHeight) * progress).coerceIn(0f, (size.height - thumbHeight).coerceAtLeast(0f))
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(0f, thumbTop),
            size = Size(size.width, thumbHeight),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
    }
}

/**
 * Visible, draggable horizontal scrollbar for ScrollState (e.g. top-docked tool palette & code lines).
 */
@Composable
fun HorizontalScrollStateScrollbar(
    scrollState: ScrollState,
    modifier: Modifier = Modifier
) {
    if (scrollState.maxValue <= 0) return
    val scope = rememberCoroutineScope()
    val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .padding(horizontal = 4.dp, vertical = 2.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(scrollState.maxValue) {
                detectHorizontalDragGestures { change, dragAmount ->
                    change.consume()
                    if (size.width > 0) {
                        val deltaScroll = (dragAmount / size.width.toFloat()) * scrollState.maxValue
                        scope.launch {
                            scrollState.scrollTo(
                                (scrollState.value + deltaScroll.toInt()).coerceIn(0, scrollState.maxValue)
                            )
                        }
                    }
                }
            }
    ) {
        if (size.minDimension <= 0f) return@Canvas
        drawRoundRect(
            color = trackColor,
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
        val viewportRatio = (size.width / (size.width + scrollState.maxValue)).coerceIn(0.15f, 0.9f)
        val thumbWidth = (size.width * viewportRatio).coerceAtLeast(24.dp.toPx())
        val progress = scrollState.value.toFloat() / scrollState.maxValue.toFloat()
        val thumbLeft = ((size.width - thumbWidth) * progress).coerceIn(0f, (size.width - thumbWidth).coerceAtLeast(0f))
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(thumbLeft, 0f),
            size = Size(thumbWidth, size.height),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
    }
}

/**
 * Visible, draggable vertical scrollbar for LazyListState.
 */
@Composable
fun LazyListVerticalScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier
) {
    val totalItems = listState.layoutInfo.totalItemsCount
    val visibleItems = listState.layoutInfo.visibleItemsInfo.size
    if (totalItems <= 0 || visibleItems >= totalItems) return

    val scope = rememberCoroutineScope()
    val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)

    Canvas(
        modifier = modifier
            .width(10.dp)
            .fillMaxHeight()
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .pointerHoverIcon(PointerIcon.Hand)
            .pointerInput(totalItems) {
                detectVerticalDragGestures { change, _ ->
                    change.consume()
                    if (size.height > 0 && totalItems > 1) {
                        val fraction = (change.position.y / size.height.toFloat()).coerceIn(0f, 1f)
                        val targetIndex = (fraction * (totalItems - 1)).toInt()
                        scope.launch { listState.scrollToItem(targetIndex) }
                    }
                }
            }
    ) {
        if (size.minDimension <= 0f) return@Canvas
        drawRoundRect(trackColor, cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()))
        val thumbHeight = (size.height * (visibleItems.toFloat() / totalItems.toFloat())).coerceAtLeast(24.dp.toPx())
        val progress = (listState.firstVisibleItemIndex.toFloat() / (totalItems - visibleItems).coerceAtLeast(1).toFloat())
            .coerceIn(0f, 1f)
        val thumbTop = (size.height - thumbHeight) * progress
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(0f, thumbTop),
            size = Size(size.width, thumbHeight),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
        )
    }
}

/**
 * Content_Zoom + Shift-Wheel Horizontal Scroll modifier:
 * - Ctrl + Mouse Wheel zooms content.
 * - Shift + Mouse Wheel dispatches horizontal scroll.
 * - 2-finger Touch pinch zooms ONLY when >= 2 Touch pointers are down and zero Stylus/Eraser pointers appeared.
 */
fun Modifier.desktopZoomAndShiftWheel(
    horizontalScrollState: ScrollState? = null,
    onZoomFactor: (Float) -> Unit
): Modifier = this
    .pointerInput(horizontalScrollState) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                if (event.type == PointerEventType.Scroll) {
                    val deltaY = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                    if (event.keyboardModifiers.isCtrlPressed && deltaY != 0f) {
                        onZoomFactor(if (deltaY < 0f) 1.08f else 0.92f)
                        event.changes.forEach { it.consume() }
                    } else if (event.keyboardModifiers.isShiftPressed && horizontalScrollState != null && deltaY != 0f) {
                        horizontalScrollState.dispatchRawDelta(deltaY * 48f)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        }
    }
    .pointerInput(Unit) {
        awaitEachGesture {
            var stylusSeen = false
            var previousSpan = 0f
            do {
                val event = awaitPointerEvent()
                if (event.changes.any { it.type == PointerType.Stylus || it.type == PointerType.Eraser }) {
                    stylusSeen = true
                }
                val touchDown = event.changes.filter {
                    it.pressed && it.type == PointerType.Touch && !it.isConsumed
                }
                if (!stylusSeen && touchDown.size >= 2) {
                    val p0 = touchDown[0].position
                    val p1 = touchDown[1].position
                    val span = hypot(p1.x - p0.x, p1.y - p0.y)
                    if (previousSpan > 10f && span > 10f) {
                        val factor = (span / previousSpan).coerceIn(0.85f, 1.15f)
                        if (kotlin.math.abs(factor - 1f) > 0.015f) {
                            onZoomFactor(factor)
                            touchDown.forEach { it.consume() }
                        }
                    }
                    previousSpan = span
                } else {
                    previousSpan = 0f
                }
            } while (event.changes.any { it.pressed })
        }
    }

/**
 * Triple-click paragraph/line selector at PointerEventPass.Initial consuming both 3rd down & 3rd up
 * so BasicTextField's Main pass never collapses the paragraph selection.
 */
@Composable
fun Modifier.tripleClickParagraphSelection(
    currentTextProvider: () -> String,
    currentCursorProvider: () -> Int,
    onSelectParagraph: (TextRange) -> Unit
): Modifier {
    val doubleTapTimeout = LocalViewConfiguration.current.doubleTapTimeoutMillis
    return this.pointerInput(doubleTapTimeout) {
        var clickCount = 0
        var lastDownTime = 0L
        awaitEachGesture {
            val down = awaitPointerEvent(PointerEventPass.Initial)
            val firstChange = down.changes.firstOrNull { it.pressed } ?: return@awaitEachGesture
            val now = firstChange.uptimeMillis
            if (now - lastDownTime <= doubleTapTimeout) {
                clickCount++
            } else {
                clickCount = 1
            }
            lastDownTime = now

            if (clickCount >= 3) {
                clickCount = 0
                down.changes.forEach { it.consume() }
                val text = currentTextProvider()
                if (text.isNotEmpty()) {
                    val anchor = currentCursorProvider().coerceIn(0, text.length)
                    var start = anchor
                    while (start > 0 && text[start - 1] != '\n') start--
                    var end = anchor
                    while (end < text.length && text[end] != '\n') end++
                    onSelectParagraph(TextRange(start, end))
                }
                // Consume remaining events (including 3rd up!) at Initial pass so Main pass doesn't collapse selection
                do {
                    val next = awaitPointerEvent(PointerEventPass.Initial)
                    next.changes.forEach { it.consume() }
                } while (next.changes.any { it.pressed })
            }
        }
    }
}
