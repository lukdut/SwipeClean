package com.lukdut.swipeclean.ui

import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil.ImageLoader
import coil.compose.AsyncImagePainter
import coil.imageLoader
import com.lukdut.swipeclean.data.MediaPhoto
import com.lukdut.swipeclean.data.SortOrder
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

private const val SWIPE_THRESHOLD_FRACTION = 0.35f
private const val ROTATION_MAX_DEG = 18f
private const val DISMISS_DURATION_MS = 280

private class DismissedPhoto(
    val photo: MediaPhoto,
    val painter: Painter,
    val startOffset: Offset,
    val keep: Boolean,
    val zoomState: PhotoZoomState
) {
    var coversCenter by mutableStateOf(true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SwipeScreen(
    viewModel: AppViewModel,
    onOpenTrash: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAnalysis: () -> Unit,
    onReselectPhotos: (() -> Unit)? = null
) {
    val swipeState by viewModel.swipeUiState.collectAsState()
    val currentPhoto = swipeState.currentPhoto
    val markedCount by viewModel.markedCount.collectAsState()
    val progress = swipeState.progress
    val isDone = swipeState.isDone
    val isLoading by viewModel.isLoading.collectAsState()
    val sortOrder = swipeState.sortOrder
    val analysis by viewModel.analysisProgress.collectAsState()
    val hasAnalysisResults by viewModel.hasAnalysisResults.collectAsState()
    val priorityReason = swipeState.priorityReason
    val loadError by viewModel.loadError.collectAsState()

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(swipeState.undoError) {
        swipeState.undoError?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearUndoError()
        }
    }

    DisposableEffect(viewModel) {
        viewModel.setReviewVisible(true)
        onDispose { viewModel.setReviewVisible(false) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onOpenSettings) {
                            Icon(Icons.Default.Settings, contentDescription = "Настройки")
                        }
                    },
                    title = {
                        SortMenu(
                            current = sortOrder,
                            hasAnalysisResults = hasAnalysisResults,
                            onSelect = viewModel::setSortOrder,
                            onOpenAnalysis = onOpenAnalysis
                        )
                    },
                    actions = {
                        BadgedBox(
                            badge = {
                                if (markedCount > 0) {
                                    Badge { Text(markedCount.toString()) }
                                }
                            }
                        ) {
                            IconButton(onClick = onOpenTrash) {
                                Icon(Icons.Default.Delete, contentDescription = "Корзина")
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
                if (onReselectPhotos != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Доступны только выбранные фото",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium
                        )
                        TextButton(onClick = onReselectPhotos) { Text("Изменить выбор") }
                    }
                }
                if (analysis.running || (!analysis.completed && analysis.remaining > 0 &&
                        sortOrder == SortOrder.ByPotentiallyUnwanted)) {
                    val completed = analysis.analyzed + analysis.skipped
                    val percent = if (analysis.total > 0) completed.toLong() * 100 / analysis.total else 0
                    val status = when {
                        !analysis.running && analysis.remaining > 0 -> "приостановлено"
                        else -> "$percent%"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button, onClickLabel = "Открыть настройки анализа",
                                onClick = onOpenAnalysis)
                            .heightIn(min = 28.dp)
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Анализ: $completed из ${analysis.total} ($status)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else if (!isLoading && loadError == null && progress.second > 0) {
                    val (reviewed, total) = progress
                    val percent = reviewed.toLong() * 100 / total
                    Text(
                        text = "Просмотрено: $reviewed из $total ($percent%)",
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 28.dp)
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentAlignment = Alignment.Center
        ) {
            when {
                isLoading -> CircularProgressIndicator()
                loadError != null -> Column(Modifier.padding(24.dp)) {
                    Text(loadError!!)
                    TextButton(onClick = viewModel::loadPhotos) { Text("Повторить") }
                }
                isDone -> DoneContent(markedCount = markedCount, onOpenTrash = onOpenTrash,
                    canUndo = swipeState.canUndo, undoing = swipeState.undoing, onUndo = viewModel::undoLastReview)
                currentPhoto != null -> SwipeContent(
                    currentPhoto = currentPhoto,
                    upcomingPhotos = swipeState.upcomingPhotos,
                    progress = progress,
                    onDelete = { viewModel.markForDeletion(currentPhoto) },
                    onKeep = { viewModel.keep(currentPhoto) },
                    onDefer = { viewModel.deferPhoto(currentPhoto) },
                    canUndo = swipeState.canUndo,
                    actionsEnabled = !swipeState.undoing,
                    onUndo = viewModel::undoLastReview,
                    priorityReason = priorityReason,
                    showPriorityReason = sortOrder == SortOrder.ByPotentiallyUnwanted
                )
                else -> EmptyContent()
            }
        }
    }
}

@Composable
private fun EmptyContent() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            Icons.Default.CheckCircle,
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = MaterialTheme.colorScheme.outline
        )
        Text(
            "Фото не найдены",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DoneContent(markedCount: Int, onOpenTrash: () -> Unit,
    canUndo: Boolean, undoing: Boolean, onUndo: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.padding(32.dp)
    ) {
        Icon(
            Icons.Default.CheckCircle,
            contentDescription = null,
            modifier = Modifier.size(80.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Text(
            "Все фото просмотрены!",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        if (canUndo || undoing) {
            TextButton(onClick = onUndo, enabled = canUndo) {
                Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Отменить последнее действие")
            }
        }
        if (markedCount > 0) {
            Text(
                "$markedCount фото помечено для удаления",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            androidx.compose.material3.Button(onClick = onOpenTrash) {
                Icon(Icons.Default.Delete, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Открыть корзину")
            }
        } else {
            Text(
                "Нет фото для удаления",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
internal fun SwipeContent(
    currentPhoto: MediaPhoto,
    upcomingPhotos: List<MediaPhoto>,
    progress: Pair<Int, Int>,
    onDelete: () -> Unit,
    onKeep: () -> Unit,
    canUndo: Boolean = false,
    actionsEnabled: Boolean = true,
    onUndo: () -> Unit = {},
    onDefer: (() -> Unit)? = null,
    priorityReason: String? = null,
    showPriorityReason: Boolean = true,
    imageLoader: ImageLoader = LocalContext.current.imageLoader
) {
    var attempt by remember(currentPhoto) { mutableIntStateOf(0) }
    val previews = rememberSwipePreviews(currentPhoto, upcomingPhotos, attempt, imageLoader)
    val state = previews.first().state
    val painter = (state as? AsyncImagePainter.State.Success)?.painter
    val nextPhoto = upcomingPhotos.firstOrNull()
    var drawn by remember(currentPhoto, painter) { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val dismissedPhotos = remember { mutableStateListOf<DismissedPhoto>() }
    val zoomState = remember(currentPhoto) { PhotoZoomState() }
    var dragOffset by remember(currentPhoto) { mutableStateOf(Offset.Zero) }
    var isDragging by remember(currentPhoto) { mutableStateOf(false) }
    var isDismissed by remember(currentPhoto) { mutableStateOf(false) }
    val canReview = actionsEnabled && !isDismissed && painter != null && drawn &&
        dismissedPhotos.none { it.coversCenter }
    var returnAnimation by remember(currentPhoto) { mutableStateOf<Job?>(null) }
    val animatedOffset = remember(currentPhoto) { Animatable(Offset.Zero, Offset.VectorConverter) }
    val visualOffset = if (isDragging) dragOffset else animatedOffset.value

    fun dismissPhoto(keep: Boolean) {
        if (isDismissed || !canReview) return
        isDismissed = true
        returnAnimation?.cancel()
        dismissedPhotos += DismissedPhoto(
            photo = currentPhoto,
            painter = painter,
            startOffset = if (isDragging) dragOffset else animatedOffset.value,
            keep = keep,
            zoomState = zoomState
        )
        // Advance immediately; the outgoing card finishes its animation independently.
        if (keep) onKeep() else onDelete()
    }

    fun returnToCenter() {
        if (isDismissed) return
        val startOffset = dragOffset
        returnAnimation?.cancel()
        returnAnimation = coroutineScope.launch {
            animatedOffset.snapTo(startOffset)
            isDragging = false
            animatedOffset.animateTo(Offset.Zero, spring(stiffness = Spring.StiffnessMedium))
        }
    }

    DisposableEffect(currentPhoto) {
        onDispose { returnAnimation?.cancel() }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val (current, total) = progress
        LinearProgressIndicator(
            progress = { if (total > 0) (current + 1).toFloat() / total else 0f },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .height(4.dp)
        )

        // Keep the photo's bounds stable as asynchronous recommendations appear or change.
        if (showPriorityReason) {
            Text(
                priorityReason.orEmpty(),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                minLines = 1,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(top = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            val cardWidthPx = constraints.maxWidth.toFloat()
            val swipeFraction = (visualOffset.x / (cardWidthPx * SWIPE_THRESHOLD_FRACTION))
                .coerceIn(-1f, 1f)

            // Back card — scale up as the front card moves away
            if (nextPhoto != null && swipeFraction != 0f) {
                val backScale = 0.92f + 0.08f * abs(swipeFraction).coerceIn(0f, 1f)
                val nextState = previews[1].state
                Box(Modifier.fillMaxSize().clearAndSetSemantics { }
                    .graphicsLayer { scaleX = backScale; scaleY = backScale }) {
                    if (nextState is AsyncImagePainter.State.Success) {
                        PhotoCard(nextPhoto, nextState.painter, Modifier.fillMaxSize())
                    } else {
                        PhotoPlaceholder(failed = nextState is AsyncImagePainter.State.Error)
                    }
                }
            }

            // Keep the touch target still while the photo moves underneath the finger.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(currentPhoto, canReview) {
                        if (!canReview) return@pointerInput
                        detectTapGestures(onTap = { if (!isDismissed) zoomState.reset() })
                    }
                    .pointerInput(currentPhoto, cardWidthPx, canReview) {
                        if (!canReview) return@pointerInput
                        detectPhotoGestures(
                            isZoomed = { zoomState.isZoomed },
                            onTransformStart = { returnToCenter() },
                            onTransform = { centroid, pan, zoom ->
                                if (!isDismissed) zoomState.transform(centroid, pan, zoom, size)
                            },
                            onDragStart = {
                                returnAnimation?.cancel()
                                if (!isDragging) dragOffset = animatedOffset.value
                                isDragging = true
                            },
                            onDragEnd = {
                                val threshold = cardWidthPx * SWIPE_THRESHOLD_FRACTION
                                when {
                                    dragOffset.x > threshold -> dismissPhoto(keep = true)
                                    dragOffset.x < -threshold -> dismissPhoto(keep = false)
                                    else -> returnToCenter()
                                }
                            },
                            onDragCancel = { returnToCenter() },
                            onDrag = { dragAmount ->
                                dragOffset += dragAmount
                            }
                        )
                    }
            ) {
                if (painter == null) {
                    PhotoPlaceholder(
                        failed = state is AsyncImagePainter.State.Error,
                        onRetry = { attempt++ },
                        onDefer = onDefer?.takeIf { nextPhoto != null && actionsEnabled }
                    )
                } else if (!isDismissed) {
                    PhotoCard(
                        photo = currentPhoto,
                        painter = painter,
                        swipeFraction = swipeFraction,
                        zoomState = zoomState,
                        modifier = Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                drawContent()
                                // Success alone can arrive before the first frame is visible.
                                drawn = true
                            }
                            .offset { IntOffset(visualOffset.x.roundToInt(), visualOffset.y.roundToInt()) }
                            .graphicsLayer {
                                rotationZ = (visualOffset.x / cardWidthPx) * ROTATION_MAX_DEG
                            }
                    )
                }
            }

            dismissedPhotos.forEach { dismissed ->
                key(dismissed) {
                    DismissedPhotoCard(
                        dismissed = dismissed,
                        cardWidthPx = cardWidthPx,
                        onFinished = { dismissedPhotos.remove(dismissed) }
                    )
                }
            }

            PhotoMetadata(
                photo = currentPhoto,
                modifier = Modifier.align(Alignment.BottomCenter)
            )

            OpenInGalleryButton(
                photo = currentPhoto,
                enabled = actionsEnabled && !isDismissed,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            )
        }

        // Action buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalIconButton(
                onClick = { dismissPhoto(keep = false) },
                enabled = canReview,
                shape = FloatingActionButtonDefaults.shape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                ),
                modifier = Modifier.size(60.dp)
            ) {
                Icon(Icons.Default.Delete, contentDescription = "Удалить", modifier = Modifier.size(28.dp))
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "${current + 1} / $total",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                IconButton(
                    onClick = {
                        returnAnimation?.cancel()
                        dismissedPhotos.clear()
                        onUndo()
                    },
                    enabled = canUndo && actionsEnabled,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = "Отменить последнее действие")
                }
            }

            FilledTonalIconButton(
                onClick = { dismissPhoto(keep = true) },
                enabled = canReview,
                shape = FloatingActionButtonDefaults.shape,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ),
                modifier = Modifier.size(60.dp)
            ) {
                Icon(Icons.Default.Favorite, contentDescription = "Оставить", modifier = Modifier.size(28.dp))
            }
        }
    }
}

@Composable
private fun PhotoMetadata(photo: MediaPhoto, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val dateText = remember(photo.dateTaken, photo.dateAdded, configuration) {
        // MediaStore stores DATE_TAKEN in milliseconds and DATE_ADDED in seconds.
        val timestamp = when {
            photo.dateTaken > 0L -> photo.dateTaken
            photo.dateAdded > 0L -> photo.dateAdded * 1_000L
            else -> null
        }
        timestamp?.let { DateFormat.getDateFormat(context).format(Date(it)) } ?: "Дата неизвестна"
    }
    val sizeText = remember(photo.size, configuration) {
        if (photo.size > 0L) Formatter.formatShortFileSize(context, photo.size) else "Размер неизвестен"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        PhotoMetadataLabel(dateText, Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(8.dp))
        PhotoMetadataLabel(sizeText, Modifier.weight(1f, fill = false))
    }
}

@Composable
private fun PhotoMetadataLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelMedium,
        color = Color.White,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun DismissedPhotoCard(
    dismissed: DismissedPhoto,
    cardWidthPx: Float,
    onFinished: () -> Unit
) {
    val offsetX = remember { Animatable(dismissed.startOffset.x) }
    val direction = if (dismissed.keep) 1f else -1f

    LaunchedEffect(dismissed, cardWidthPx) {
        offsetX.animateTo(direction * cardWidthPx * 1.6f, tween(DISMISS_DURATION_MS)) {
            // Button dismissals start at the center. Allow the next action once the
            // outgoing card clears the middle, while the rest of its animation runs.
            if (value * direction >= cardWidthPx * 0.7f) dismissed.coversCenter = false
        }
        onFinished()
    }

    PhotoCard(
        photo = dismissed.photo,
        painter = dismissed.painter,
        swipeFraction = (offsetX.value / (cardWidthPx * SWIPE_THRESHOLD_FRACTION)).coerceIn(-1f, 1f),
        zoomState = dismissed.zoomState,
        modifier = Modifier
            .fillMaxSize()
            .offset { IntOffset(offsetX.value.roundToInt(), dismissed.startOffset.y.roundToInt()) }
            .graphicsLayer { rotationZ = (offsetX.value / cardWidthPx) * ROTATION_MAX_DEG }
            .clearAndSetSemantics { }
    )
}

@Composable
internal fun SortMenu(
    current: SortOrder,
    hasAnalysisResults: Boolean,
    onSelect: (SortOrder) -> Unit,
    onOpenAnalysis: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics {
                contentDescription = "Сортировка"
                stateDescription = current.label
            }
        ) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(
                current.label,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            SortOrder.groups.entries.forEachIndexed { index, (groupLabel, orders) ->
                if (index > 0) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (groupLabel != null) {
                    Text(
                        groupLabel,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                orders.forEach { order ->
                    val needsAnalysis = order == SortOrder.ByPotentiallyUnwanted && !hasAnalysisResults
                    DropdownMenuItem(
                        text = {
                            Text(
                                order.label,
                                fontWeight = if (order == current) FontWeight.Bold else FontWeight.Normal,
                                color = when {
                                    order == current -> MaterialTheme.colorScheme.primary
                                    else -> MaterialTheme.colorScheme.onSurface
                                }
                            )
                        },
                        trailingIcon = {
                            if (order == current) {
                                Icon(Icons.Default.Check, contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary)
                            } else {
                                Spacer(Modifier.size(24.dp))
                            }
                        },
                        modifier = Modifier.semantics {
                            selected = order == current
                            if (needsAnalysis) stateDescription = "Сначала выполните анализ в настройках"
                        },
                        onClick = {
                            expanded = false
                            if (needsAnalysis) onOpenAnalysis() else onSelect(order)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PhotoPlaceholder(failed: Boolean, onRetry: (() -> Unit)? = null, onDefer: (() -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        if (failed) {
            Text("Не удалось загрузить фото", style = MaterialTheme.typography.titleMedium)
            Row {
                if (onRetry != null) TextButton(onClick = onRetry) { Text("Повторить") }
                if (onDefer != null) TextButton(onClick = onDefer) { Text("Отложить") }
            }
        } else {
            CircularProgressIndicator()
            Text("Загружаем фото…", style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun PhotoCard(
    photo: MediaPhoto,
    painter: Painter,
    modifier: Modifier = Modifier,
    swipeFraction: Float = 0f,
    zoomState: PhotoZoomState? = null
) {
    Box(
        // Hide the next photo behind the fitted image's margins without a visible card frame.
        modifier = modifier.background(MaterialTheme.colorScheme.background).clipToBounds()
    ) {
        zoomState?.imageSize = painter.intrinsicSize
        Image(
            painter = painter,
            contentDescription = photo.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    if (zoomState != null) {
                        stateDescription = "Масштаб: ${(zoomState.scale * 100).roundToInt()}%"
                    }
                }
                .graphicsLayer {
                    scaleX = zoomState?.scale ?: 1f
                    scaleY = zoomState?.scale ?: 1f
                    translationX = zoomState?.offset?.x ?: 0f
                    translationY = zoomState?.offset?.y ?: 0f
                }
        )

        // Delete overlay (swipe left)
        if (swipeFraction < -0.05f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Color(0xFFE53935).copy(alpha = (-swipeFraction).coerceIn(0f, 0.75f))
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = (-swipeFraction * 1.5f).coerceIn(0f, 1f)),
                    modifier = Modifier.size(88.dp)
                )
            }
        }

        // Keep overlay (swipe right)
        if (swipeFraction > 0.05f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        Color(0xFF43A047).copy(alpha = swipeFraction.coerceIn(0f, 0.75f))
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Favorite,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = (swipeFraction * 1.5f).coerceIn(0f, 1f)),
                    modifier = Modifier.size(88.dp)
                )
            }
        }
    }
}
