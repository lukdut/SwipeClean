package com.lukdut.swipeclean.ui

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.IntentSender
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.lukdut.swipeclean.analysis.AnalysisCoordinator
import com.lukdut.swipeclean.analysis.AnalysisProgress
import com.lukdut.swipeclean.data.AnalysisHistoryRepository
import com.lukdut.swipeclean.data.DeletionMode
import com.lukdut.swipeclean.data.MediaPhoto
import com.lukdut.swipeclean.data.MediaStoreRepository
import com.lukdut.swipeclean.data.PhotoQuality
import com.lukdut.swipeclean.data.PhotoQueue
import com.lukdut.swipeclean.data.PhotoSettings
import com.lukdut.swipeclean.data.Priority
import com.lukdut.swipeclean.data.QualitySignal
import com.lukdut.swipeclean.data.SettingsRepository
import com.lukdut.swipeclean.data.SortOrder
import com.lukdut.swipeclean.data.model.EmbeddingModelRepository
import com.lukdut.swipeclean.data.model.ModelSpec
import com.lukdut.swipeclean.data.FeedbackExample
import com.lukdut.swipeclean.data.PersonalPhotoRanker
import com.lukdut.swipeclean.data.PhotoAnalyzer
import com.lukdut.swipeclean.data.PhotoEmbedding
import com.lukdut.swipeclean.data.PhotoFeedbackRepository
import com.lukdut.swipeclean.data.UnwantedPhotoScorer
import com.lukdut.swipeclean.data.ageDays
import com.lukdut.swipeclean.data.feedbackKey
import com.lukdut.swipeclean.data.reviewKey
import com.lukdut.swipeclean.data.db.AppDatabase
import com.lukdut.swipeclean.data.db.PhotoAnalysisEntity
import com.lukdut.swipeclean.data.db.PhotoReviewStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val PRELOAD_AHEAD = 3
private const val MAX_UNDO_HISTORY = 10

data class ProgressResetState(
    val running: Boolean = false,
    val completed: Boolean = false,
    val error: String? = null
)

data class DeletePreparation(
    val running: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
    val error: String? = null,
    val saving: Boolean = false
)

data class SwipeUiState(
    val currentPhoto: MediaPhoto? = null,
    val upcomingPhotos: List<MediaPhoto> = emptyList(),
    val progress: Pair<Int, Int> = 0 to 0,
    val isDone: Boolean = false,
    val sortOrder: SortOrder = SortOrder.default,
    val priorityReason: String? = null,
    val canUndo: Boolean = false,
    val undoing: Boolean = false,
    val undoError: String? = null
) {
    val nextPhoto: MediaPhoto? get() = upcomingPhotos.firstOrNull()
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val modelRepository = EmbeddingModelRepository.getInstance(application)
    val modelState = modelRepository.state
    private val activeModel = modelState.map { it.installed?.spec }.distinctUntilChanged()
    private val repository = MediaStoreRepository(application)
    private val database = AppDatabase.getInstance(application)
    private val dao = database.photoReviewDao()
    private val analysisDao = database.photoAnalysisDao()
    private val feedbackDao = database.photoFeedbackDao()
    private val feedbackRepository = PhotoFeedbackRepository(database)
    private val settingsRepository = SettingsRepository(
        application.getSharedPreferences("photo_settings", Context.MODE_PRIVATE)
    )
    private val analysisHistory = AnalysisHistoryRepository(application.getSharedPreferences(
        AnalysisHistoryRepository.PREFERENCES_NAME, Context.MODE_PRIVATE))
    private val reviewMutex = Mutex()
    private val undoHistory = mutableListOf<MediaPhoto>()
    private var undoing = false
    private var undoError: String? = null
    private val analysisResults = mutableMapOf<Long, PhotoQuality>()
    private var embeddings = emptyMap<Long, Pair<String, PhotoEmbedding>>()
    private var embeddingsVersion: String? = null
    private var feedbackVersion: String? = null
    private var feedbackExamples = emptyList<FeedbackExample>()
    private var personalScores = emptyMap<Long, Float>()
    private var personalScoresVersion: String? = null
    private var rankingJob: Job? = null
    private var deletePreparationJob: Job? = null
    private var loadJob: Job? = null
    private var photosLoaded = false
    private var loadGeneration = 0
    private var reviewVisible = false
    private var appVisible = false
    private var pendingBatch: DeleteBatch? = null
    private var requestLaunched = false
    private var refreshPending = false
    private var accessDenied = false

    private val _settings = MutableStateFlow(settingsRepository.load())
    private val _allPhotos = MutableStateFlow<List<MediaPhoto>>(emptyList())
    private val _queue = MutableStateFlow(PhotoQueue())
    private val _markedAt = MutableStateFlow<Map<Long, Long>>(emptyMap())
    private val _isLoading = MutableStateFlow(false)
    private val _loadError = MutableStateFlow<String?>(null)
    private val _pendingDeleteSender = MutableStateFlow<IntentSender?>(null)
    private val _analysisProgress = MutableStateFlow(AnalysisProgress())
    private val _hasAnalysisResults = MutableStateFlow(false)
    private val _swipeUiState = MutableStateFlow(SwipeUiState(sortOrder = _settings.value.sortOrder))
    private val _progressReset = MutableStateFlow(ProgressResetState())
    private val _feedbackReset = MutableStateFlow(ProgressResetState())
    private val _feedbackCount = MutableStateFlow(0)
    private val _deletePreparation = MutableStateFlow(DeletePreparation())
    private val _deletionModePrompt = MutableStateFlow(false)

    val settings: StateFlow<PhotoSettings> = _settings.asStateFlow()
    val analysisProgress: StateFlow<AnalysisProgress> = _analysisProgress.asStateFlow()
    val hasAnalysisResults: StateFlow<Boolean> = _hasAnalysisResults.asStateFlow()
    val swipeUiState: StateFlow<SwipeUiState> = _swipeUiState.asStateFlow()
    val progressReset: StateFlow<ProgressResetState> = _progressReset.asStateFlow()
    val feedbackReset: StateFlow<ProgressResetState> = _feedbackReset.asStateFlow()
    val feedbackCount: StateFlow<Int> = _feedbackCount.asStateFlow()
    val deletePreparation: StateFlow<DeletePreparation> = _deletePreparation.asStateFlow()
    val deletionModePrompt: StateFlow<Boolean> = _deletionModePrompt.asStateFlow()
    val sortOrder = _settings.map { it.sortOrder }
        .stateIn(viewModelScope, SharingStarted.Eagerly, _settings.value.sortOrder)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()
    val loadError: StateFlow<String?> = _loadError.asStateFlow()
    val pendingDeleteSender: StateFlow<IntentSender?> = _pendingDeleteSender.asStateFlow()
    val markedCount = _markedAt.map { it.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)
    val currentPhoto = _queue.map { it.current }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val nextPhoto = _queue.map { it.next }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val markedPhotos = combine(_allPhotos, _markedAt) { photos, markedAt ->
        photos.filter { it.id in markedAt }
            .sortedWith(compareByDescending<MediaPhoto> { markedAt.getValue(it.id) }.thenByDescending { it.id })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val swipeProgress = _queue.map { it.index to it.photos.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0 to 0)
    val isDone = _swipeUiState.map { it.isDone }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        viewModelScope.launch { modelRepository.initialize() }
        viewModelScope.launch {
            // Reconnect to saved results when a screen is recreated during background analysis.
            combine(analysisDao.observeAll(), _allPhotos, _isLoading, activeModel) { cached, photos, loading, model ->
                if (photosLoaded && !loading) {
                    applyCachedAnalysis(photos, cached, model)
                    refreshAnalysisProgress()
                    reorderQueue(preserveVisible = true)
                    schedulePersonalRanking()
                    maybeStartAutomaticAnalysis()
                }
            }.collect { }
        }
        viewModelScope.launch {
            AnalysisCoordinator.progress.collect { session ->
                refreshAnalysisProgress()
                if (session?.completed == true && session.skipped == 0 && photosLoaded && !_isLoading.value) {
                    // Photos discovered during a pass may be outside the service's snapshot.
                    // Read committed results so a delayed Room emission cannot start a duplicate pass.
                    applyCachedAnalysis(_allPhotos.value, analysisDao.getAll())
                    maybeStartAutomaticAnalysis()
                }
            }
        }
        viewModelScope.launch {
            combine(feedbackDao.observeAll(), activeModel) { rows, model -> rows to model }.collect { (rows, model) ->
                feedbackExamples = withContext(Dispatchers.Default) {
                    rows.mapNotNull { row ->
                        if (model == null || row.embeddingVersion != model.embeddingVersion) null
                        else PhotoEmbedding.decode(row.embedding, model.dimensions)?.let {
                            FeedbackExample(row.photoKey, it, row.decision, row.ageDays, row.decidedAt)
                        }
                    }
                }
                feedbackVersion = model?.embeddingVersion
                _feedbackCount.value = feedbackExamples.size
                // Keep the last completed ranking until its replacement is ready. Each swipe
                // writes feedback; clearing here would blink the caption during the debounce.
                schedulePersonalRanking()
            }
        }
    }

    fun loadPhotos() = loadPhotos(onlyIfChanged = false)

    private fun loadPhotos(onlyIfChanged: Boolean) {
        accessDenied = false
        if (_progressReset.value.running || undoing || _deletePreparation.value.running ||
            _pendingDeleteSender.value != null) {
            refreshPending = true
            return
        }
        refreshPending = false
        val generation = ++loadGeneration
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _isLoading.value = true
            _loadError.value = null
            try {
                var photos = repository.loadAllPhotos()
                if (onlyIfChanged && photosLoaded && photos == _allPhotos.value) return@launch
                // A changed permission scope may have brought back previously hidden marks.
                // Require a fresh tap in the basket before starting a new deletion.
                _deletionModePrompt.value = false
                AnalysisCoordinator.clearFinishedProgress()
                val reviews = reviewMutex.withLock {
                    val pendingIds = dao.getIdsByStatus(PhotoReviewStatus.TRASH)
                    // Android may have completed a request while this process was gone.
                    // Only an actual trash flag confirms a move; missing files prove nothing.
                    val systemTrashedIds = repository.loadSystemTrashedIds(pendingIds)
                    feedbackRepository.reconcilePendingSystemTrash(systemTrashedIds)
                    photos = photos.filterNot { it.id in systemTrashedIds }
                    // A photo visible again may have been restored through the system gallery.
                    feedbackRepository.reconcileSystemTrash(photos.map { it.id })
                    // Pending writes use the same mutex. Never overlay an old in-memory
                    // decision on a revision that the database just invalidated.
                    feedbackRepository.reconcileReviews(photos)
                }
                val cached = analysisDao.getAll()
                // Missing media may simply be outside the user's current permission scope.
                _allPhotos.value = photos
                undoHistory.retainAll(photos.toHashSet())
                _markedAt.value = photos.mapNotNull { photo ->
                    reviews[photo.id]?.takeIf { it.status == PhotoReviewStatus.TRASH }
                        ?.let { photo.id to it.reviewedAt }
                }.toMap()
                applyCachedAnalysis(photos, cached)
                _queue.value = PhotoQueue(photos.filter { it.id !in reviews })
                photosLoaded = true
                reorderQueue(preserveVisible = false)
                schedulePersonalRanking()
                refreshAnalysisProgress()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _loadError.value = "Не удалось загрузить фотографии. Проверьте доступ к галерее и попробуйте ещё раз."
            } finally {
                if (generation == loadGeneration) _isLoading.value = false
            }
        }
    }

    fun setSortOrder(order: SortOrder) {
        if (order == SortOrder.ByPotentiallyUnwanted && !_hasAnalysisResults.value) return
        updateSettings(_settings.value.copy(sortOrder = order))
    }

    fun setPriority(signal: QualitySignal, priority: Priority) {
        updateSettings(_settings.value.withPriority(signal, priority))
    }

    fun setPersonalization(priority: Priority) {
        updateSettings(_settings.value.copy(personalization = priority))
        schedulePersonalRanking()
    }

    fun setDeletionMode(mode: DeletionMode) {
        if (_deletePreparation.value.running || _pendingDeleteSender.value != null) return
        // A removal preference must not reorder the photo currently being reviewed.
        _settings.value = _settings.value.copy(deletionMode = mode, deletionModeConfirmed = true)
        settingsRepository.save(_settings.value)
    }

    fun dismissDeletionModePrompt() {
        _deletionModePrompt.value = false
    }

    fun confirmDeletionMode(mode: DeletionMode, contentResolver: ContentResolver) {
        setDeletionMode(mode)
        _deletionModePrompt.value = false
        requestDelete(contentResolver)
    }

    fun forgetFeedback() {
        if (_feedbackReset.value.running || _deletePreparation.value.running) return
        _feedbackReset.value = ProgressResetState(running = true)
        viewModelScope.launch {
            try {
                reviewMutex.withLock { feedbackDao.deleteAll() }
                rankingJob?.cancel()
                feedbackExamples = emptyList()
                personalScores = emptyMap()
                _feedbackCount.value = 0
                reorderQueue(preserveVisible = true)
                _feedbackReset.value = ProgressResetState(completed = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _feedbackReset.value = ProgressResetState(error = "Не удалось очистить историю рекомендаций.")
            }
        }
    }

    fun resetProgress() {
        if (undoing || _isLoading.value || _progressReset.value.running || _pendingDeleteSender.value != null ||
            _deletePreparation.value.running) return
        _progressReset.value = ProgressResetState(running = true)
        _isLoading.value = true
        viewModelScope.launch {
            try {
                AnalysisCoordinator.pauseAndJoin()
                AnalysisCoordinator.clearFinishedProgress()
                applyCachedAnalysis(_allPhotos.value, analysisDao.getAll())
                // Wait for pending swipe writes before clearing the saved decisions.
                reviewMutex.withLock { feedbackRepository.resetProgress() }
                undoHistory.clear()
                undoError = null
                _markedAt.value = emptyMap()
                _queue.value = PhotoQueue(_allPhotos.value)
                reorderQueue(preserveVisible = false)
                refreshAnalysisProgress()
                _progressReset.value = ProgressResetState(completed = true)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _progressReset.value = ProgressResetState(
                    error = "Не удалось сбросить прогресс. Попробуйте ещё раз."
                )
            } finally {
                _progressReset.update { it.copy(running = false) }
                _isLoading.value = false
                refreshIfPending()
            }
        }
    }

    private fun updateSettings(settings: PhotoSettings) {
        if (_settings.value == settings) return
        _settings.value = settings
        settingsRepository.save(settings)
        reorderQueue(preserveVisible = false)
    }

    fun startAnalysis(updateModel: Boolean = false) = startAnalysis(updateModel, automatic = false)

    private fun startAnalysis(updateModel: Boolean, automatic: Boolean) {
        viewModelScope.launch {
            // Commit pending decisions before analysis starts enriching them.
            reviewMutex.withLock {
                if (_isLoading.value || AnalysisCoordinator.progress.value?.running == true ||
                    _progressReset.value.running || _deletePreparation.value.running ||
                    _pendingDeleteSender.value != null || modelState.value.initializing || modelState.value.checking) return@withLock
                if (updateModel && modelState.value.available == null) return@withLock
                val model = modelState.value.installed?.spec
                val candidates = _allPhotos.value
                val cached = if (embeddingsVersion == model?.embeddingVersion)
                    candidates.count { it.id in embeddings } else 0
                if (!updateModel && cached == candidates.size) return@withLock
                if (automatic && (!appVisible || _loadError.value != null || model == null ||
                        !analysisHistory.canStartAutomatically(model, candidates.size - cached))) return@withLock
                AnalysisCoordinator.start(getApplication(), candidates.size, cached, updateModel,
                    model?.embeddingVersion, automatic)
            }
        }
    }

    private fun maybeStartAutomaticAnalysis() {
        if (!photosLoaded || _isLoading.value || _loadError.value != null ||
            AnalysisCoordinator.progress.value?.running == true || _deletePreparation.value.running ||
            _pendingDeleteSender.value != null) return
        val model = modelState.value.installed?.spec ?: return
        if (embeddingsVersion != model.embeddingVersion) return
        val photos = _allPhotos.value
        val missing = photos.count { it.id !in embeddings }
        // Recognize complete caches saved before automatic analysis was introduced.
        if (photos.isNotEmpty() && missing == 0) {
            if (!analysisHistory.hasCompletedGalleryAnalysis(model)) analysisHistory.markCompleted(model)
        } else if (appVisible && analysisHistory.canStartAutomatically(model, missing)) {
            startAnalysis(updateModel = false, automatic = true)
        }
    }

    fun setAppVisible(visible: Boolean, partialAccess: Boolean = false) {
        appVisible = visible
        if (!visible) return
        // The selected set can change while the grant itself stays unchanged.
        if (partialAccess) hideGallery()
        loadPhotos(onlyIfChanged = photosLoaded)
    }

    fun onAccessDenied() {
        appVisible = false
        accessDenied = true
        refreshPending = false
        pauseAnalysis()
        deletePreparationJob?.cancel()
        clearDeleteRequest()
        _deletionModePrompt.value = false
        undoHistory.clear()
        hideGallery()
    }

    private fun hideGallery() {
        loadJob?.cancel()
        _deletionModePrompt.value = false
        photosLoaded = false
        _allPhotos.value = emptyList()
        _markedAt.value = emptyMap()
        _queue.value = PhotoQueue()
        publishSwipeState()
    }

    private fun refreshIfPending() {
        if (refreshPending && !accessDenied) loadPhotos()
    }

    fun checkModelUpdate() {
        if (modelState.value.checking || _analysisProgress.value.running || _deletePreparation.value.running) return
        viewModelScope.launch {
            modelRepository.checkForUpdate()
            maybeStartAutomaticAnalysis()
        }
    }

    fun pauseAnalysis() {
        AnalysisCoordinator.pause()
    }

    fun setReviewVisible(visible: Boolean) {
        reviewVisible = visible
    }

    private fun refreshAnalysisProgress() {
        val session = AnalysisCoordinator.progress.value
        if (!photosLoaded) {
            _analysisProgress.value = session ?: AnalysisProgress()
            return
        }
        // Keep the user's saved sort order even while cached analysis is unavailable.
        _hasAnalysisResults.value = analysisResults.isNotEmpty()
        // The service publishes committed counts before Room's observer catches up. Preserve those
        // counts for its model; an update cancelled after activation must use the new model's cache.
        if (session != null && (session.running ||
                session.modelVersion == modelState.value.installed?.spec?.embeddingVersion)) {
            _analysisProgress.value = session
            return
        }
        val pending = _allPhotos.value
        val cached = if (embeddingsVersion == modelState.value.installed?.spec?.embeddingVersion)
            pending.count { it.id in embeddings } else 0
        _analysisProgress.value = (session ?: AnalysisProgress()).copy(
            total = pending.size, analyzed = cached,
            skipped = (session?.skipped ?: 0).coerceAtMost(pending.size - cached))
    }

    private suspend fun applyCachedAnalysis(photos: List<MediaPhoto>, cached: List<PhotoAnalysisEntity>,
        model: ModelSpec? = modelState.value.installed?.spec) {
        val previous = embeddings.takeIf { embeddingsVersion == model?.embeddingVersion }.orEmpty()
        val (qualities, vectors) = withContext(Dispatchers.Default) {
            val byId = cached.associateBy { it.mediaStoreId }
            val quality = mutableMapOf<Long, PhotoQuality>()
            val vectors = mutableMapOf<Long, Pair<String, PhotoEmbedding>>()
            for (photo in photos) {
                ensureActive()
                val entry = byId[photo.id]?.takeIf { it.matches(photo) } ?: continue
                quality[photo.id] = entry.quality
                val key = photo.feedbackKey()
                val vector = if (model != null && entry.embeddingVersion == model.embeddingVersion)
                    previous[photo.id]?.takeIf { it.first == key }?.second ?: entry.currentEmbedding(model)
                else null
                if (vector != null) vectors[photo.id] = key to vector
            }
            quality to vectors
        }
        if (photos != _allPhotos.value || model != modelState.value.installed?.spec) return
        analysisResults.clear()
        analysisResults.putAll(qualities)
        embeddings = vectors
        embeddingsVersion = model?.embeddingVersion
    }

    private fun schedulePersonalRanking() {
        rankingJob?.cancel()
        val modelVersion = modelState.value.installed?.spec?.embeddingVersion
        if (_settings.value.personalization == Priority.OFF || feedbackExamples.isEmpty() || modelVersion == null ||
            embeddingsVersion != modelVersion || feedbackVersion != modelVersion) {
            personalScores = emptyMap()
            reorderQueue(preserveVisible = true)
            return
        }
        val examples = feedbackExamples
        val vectors = embeddings
        val photos = _allPhotos.value
        rankingJob = viewModelScope.launch {
            delay(150) // Merge fast swipes and database batches without doing work on the UI thread.
            val scores = withContext(Dispatchers.Default) {
                val ranker = PersonalPhotoRanker(examples)
                val now = System.currentTimeMillis()
                buildMap {
                    for (photo in photos) {
                        ensureActive()
                        val (key, embedding) = vectors[photo.id] ?: continue
                        put(photo.id, ranker.score(key, embedding, photo.ageDays(now)))
                    }
                }
            }
            if (modelState.value.installed?.spec?.embeddingVersion != modelVersion) return@launch
            personalScores = scores
            personalScoresVersion = modelVersion
            reorderQueue(preserveVisible = true)
        }
    }

    private fun currentPersonalScores(): Map<Long, Float> =
        if (personalScoresVersion == modelState.value.installed?.spec?.embeddingVersion) personalScores
        else emptyMap()

    private fun reorderQueue(preserveVisible: Boolean) {
        _queue.value = _queue.value.reorder(_settings.value, analysisResults, preserveVisible && reviewVisible,
            currentPersonalScores())
        publishSwipeState()
    }

    private fun publishSwipeState() {
        val queue = _queue.value
        val settings = _settings.value
        val reason = if (settings.sortOrder == SortOrder.ByPotentiallyUnwanted) {
            queue.current?.let {
                UnwantedPhotoScorer.score(analysisResults[it.id], currentPersonalScores()[it.id] ?: 0f, settings).reason
            }
        } else null
        // Keep the caption and preload window in sync even when a sort changes the queue.
        val upcoming = (1..PRELOAD_AHEAD).mapNotNull { queue.photos.getOrNull(queue.index + it) }
        _swipeUiState.value = SwipeUiState(queue.current, upcoming, queue.index to queue.photos.size,
            _allPhotos.value.isNotEmpty() && queue.index >= queue.photos.size, settings.sortOrder, reason,
            canUndo = undoHistory.isNotEmpty() && !undoing, undoing = undoing, undoError = undoError)
    }

    fun markForDeletion(photo: MediaPhoto? = _queue.value.current) = reviewCurrent(photo, PhotoReviewStatus.TRASH)
    fun keep(photo: MediaPhoto? = _queue.value.current) = reviewCurrent(photo, PhotoReviewStatus.KEPT)

    private fun canReview(photo: MediaPhoto) = !undoing && !_isLoading.value &&
        !_deletePreparation.value.running && _pendingDeleteSender.value == null && photo == _queue.value.current

    fun deferPhoto(photo: MediaPhoto) {
        if (!canReview(photo)) return
        _queue.update { it.deferCurrent() }
        publishSwipeState()
    }

    private fun reviewCurrent(photo: MediaPhoto?, status: PhotoReviewStatus) {
        if (photo == null || !canReview(photo)) return
        undoHistory.add(photo)
        if (undoHistory.size > MAX_UNDO_HISTORY) undoHistory.removeAt(0)
        undoError = null
        _progressReset.value = ProgressResetState()
        _feedbackReset.value = ProgressResetState()
        val reviewedAt = System.currentTimeMillis()
        viewModelScope.launch {
            reviewMutex.withLock { feedbackRepository.review(photo, status, reviewedAt) }
        }
        if (status == PhotoReviewStatus.TRASH) {
            _deletePreparation.value = DeletePreparation()
            _markedAt.update { it + (photo.id to reviewedAt) }
        }
        _queue.update { it.advance() }
        publishSwipeState()
    }

    fun undoLastReview() {
        if (undoing || _isLoading.value || _deletePreparation.value.running || _pendingDeleteSender.value != null) return
        val photo = undoHistory.lastOrNull() ?: return
        undoing = true
        undoError = null
        publishSwipeState()
        viewModelScope.launch {
            try {
                // Wait for the original swipe write, then remove its decision and feedback together.
                reviewMutex.withLock { feedbackRepository.undoReview(photo) }
                undoHistory.remove(photo)
                _markedAt.update { it - photo.id }
                if (photo in _allPhotos.value) _queue.update { it.returnTo(photo) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                undoError = "Не удалось отменить действие. Попробуйте ещё раз."
            } finally {
                undoing = false
                publishSwipeState()
                refreshIfPending()
            }
        }
    }

    fun clearUndoError() {
        undoError = null
        publishSwipeState()
    }

    fun restorePhoto(photoId: Long) = restore(setOf(photoId))
    fun restoreAll() = restore(_markedAt.value.keys)

    private fun restore(ids: Set<Long>) {
        if (undoing || ids.isEmpty() || _isLoading.value || _deletePreparation.value.running || _pendingDeleteSender.value != null) return
        undoHistory.removeAll { it.id in ids }
        viewModelScope.launch { reviewMutex.withLock { feedbackRepository.restore(ids) } }
        _markedAt.update { it - ids }
        _queue.update { queue -> queue.restore(_allPhotos.value.filter { it.id in ids }) }
        reorderQueue(preserveVisible = true)
        if (!_analysisProgress.value.running) {
            AnalysisCoordinator.clearFinishedProgress()
            refreshAnalysisProgress()
        }
    }

    internal fun requestDelete(contentResolver: ContentResolver, batchSize: Int = MEDIA_REQUEST_LIMIT) {
        if (undoing || _isLoading.value || _deletePreparation.value.running || _pendingDeleteSender.value != null) return
        val photos = _allPhotos.value.filter { it.id in _markedAt.value }
        if (photos.isEmpty()) return
        if (!_settings.value.deletionModeConfirmed) {
            _deletionModePrompt.value = true
            return
        }
        prepareDeleteBatch(DeleteBatch(_settings.value.deletionMode, photos, batchSize), contentResolver)
    }

    private fun prepareDeleteBatch(batch: DeleteBatch, contentResolver: ContentResolver) {
        val photos = batch.photos
        val mode = batch.mode
        _deletePreparation.value = DeletePreparation(running = true, completed = batch.offset, total = batch.total)
        deletePreparationJob = viewModelScope.launch {
            try {
                AnalysisCoordinator.pauseAndJoin()
                // Wait for swipe writes, then check the saved decisions and live MediaStore
                // before extracting features from any file that may have been replaced.
                val candidates = if (batch.offset == 0) batch.selection else photos
                val marked = reviewMutex.withLock {
                    val marks = dao.getAll().associateBy { it.mediaStoreId }
                    candidates.all { photo ->
                        val mark = marks[photo.id]
                        mark?.status == PhotoReviewStatus.TRASH && mark.photoKey == photo.reviewKey()
                    }
                }
                if (!marked || !repository.revisionsMatch(candidates)) {
                    requestReviewAgain()
                    return@launch
                }
                try {
                    // Deletion must never trigger a model download or wait for the internet.
                    modelRepository.initialize()
                    modelState.value.installed?.let { model -> PhotoAnalyzer(getApplication(), model).use { analyzer ->
                        photos.forEachIndexed { index, photo ->
                            ensureActive()
                            val sample = feedbackDao.getByKey(photo.feedbackKey())
                            if (sample != null && (sample.embeddingVersion != model.spec.embeddingVersion ||
                                    PhotoEmbedding.decode(sample.embedding, model.spec.dimensions) == null)) {
                                analyzer.analyze(photo)?.let {
                                    feedbackRepository.saveAnalysis(listOf(PhotoAnalysisEntity.from(photo, it)))
                                }
                            }
                            _deletePreparation.update { it.copy(completed = batch.offset + index + 1) }
                        }
                    } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Recommendations must never prevent the user's explicit deletion.
                    Log.w("SwipeClean", "Could not capture deletion feedback", e)
                }
                ensureActive()
                // Preparing recommendation features can take minutes. Verify again immediately
                // before building the system request, including every subsequent batch.
                if (!repository.revisionsMatch(photos)) {
                    requestReviewAgain()
                    return@launch
                }
                val uris = photos.map { it.uri }
                val sender = when (mode) {
                    DeletionMode.SYSTEM_TRASH -> MediaStore.createTrashRequest(contentResolver, uris, true)
                    DeletionMode.PERMANENT -> MediaStore.createDeleteRequest(contentResolver, uris)
                }.intentSender
                pendingBatch = batch
                requestLaunched = false
                _pendingDeleteSender.value = sender
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _deletePreparation.update { it.copy(error = if (mode == DeletionMode.SYSTEM_TRASH)
                    "Не удалось переместить фото в системную корзину. Попробуйте ещё раз."
                    else "Не удалось запросить удаление. Попробуйте ещё раз.") }
            } finally {
                _deletePreparation.update { it.copy(running = false) }
                AnalysisCoordinator.clearFinishedProgress()
                refreshAnalysisProgress()
                refreshIfPending()
            }
        }
    }

    fun cancelDeletePreparation() {
        deletePreparationJob?.cancel()
    }

    private fun requestReviewAgain() {
        _deletePreparation.update { it.copy(error =
            "Некоторые фото изменились или стали недоступны. Проверьте корзину ещё раз. Изменённые фото вернутся на просмотр.") }
        loadPhotos()
    }

    // Only the first resumed Activity may launch a given confirmation dialog.
    suspend fun claimDeleteRequest(sender: IntentSender): Boolean {
        val batch = pendingBatch ?: return false
        if (requestLaunched || sender != _pendingDeleteSender.value) return false
        // The app could have been in the background between preparation and launch.
        val current = try {
            repository.revisionsMatch(batch.photos)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (batch !== pendingBatch || requestLaunched) return false
        if (!current) {
            clearDeleteRequest()
            requestReviewAgain()
            return false
        }
        requestLaunched = true
        return true
    }

    fun onDeleteCompleted() {
        val batch = pendingBatch ?: return
        _deletePreparation.update { it.copy(running = true, saving = true) }
        clearDeleteRequest()
        viewModelScope.launch {
            try {
                // Commit only this approved batch. Cancelling the next dialog leaves all
                // remaining decisions in Room, even if the process is subsequently killed.
                reviewMutex.withLock {
                    when (batch.mode) {
                        DeletionMode.SYSTEM_TRASH -> feedbackRepository.systemTrashed(batch.photos)
                        DeletionMode.PERMANENT -> feedbackRepository.deleted(batch.photos)
                    }
                }
                removeDeleted(batch.photos)
                val next = batch.next()
                if (next != null && !accessDenied) {
                    prepareDeleteBatch(next, getApplication<Application>().contentResolver)
                    return@launch
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _deletePreparation.update { it.copy(error = "Не удалось обновить корзину. Проверьте оставшиеся фото.") }
                refreshPending = true
            }
            _deletePreparation.update { it.copy(running = false, saving = false) }
            refreshIfPending()
        }
    }

    private fun removeDeleted(deletedPhotos: List<MediaPhoto>) {
        val ids = deletedPhotos.mapTo(hashSetOf()) { it.id }
        undoHistory.removeAll { it.id in ids }
        ids.forEach { analysisResults.remove(it) }
        _markedAt.update { it - ids }
        _allPhotos.update { photos -> photos.filter { it.id !in ids } }
        _queue.update { it.without(ids) }
        publishSwipeState()
        AnalysisCoordinator.clearFinishedProgress()
        refreshAnalysisProgress()
    }

    fun clearDeleteRequest() {
        pendingBatch = null
        requestLaunched = false
        _pendingDeleteSender.value = null
        refreshIfPending()
    }
}
