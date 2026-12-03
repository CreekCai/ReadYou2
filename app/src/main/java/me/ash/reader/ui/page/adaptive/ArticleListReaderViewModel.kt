package me.ash.reader.ui.page.adaptive

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.util.fastFirstOrNull
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Date
import javax.inject.Inject
import kotlin.collections.any
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.ash.reader.R
import me.ash.reader.domain.data.ArticlePagingListUseCase
import me.ash.reader.domain.data.DiffMapHolder
import me.ash.reader.domain.data.FilterState
import me.ash.reader.domain.data.FilterStateUseCase
import me.ash.reader.domain.data.GroupWithFeedsListUseCase
import me.ash.reader.domain.data.PagerData
import me.ash.reader.domain.model.article.Article
import me.ash.reader.domain.model.article.ArticleAiContent
import me.ash.reader.domain.model.article.ArticleFlowItem
import me.ash.reader.domain.model.article.ArticleWithFeed
import me.ash.reader.domain.repository.ArticleAiContentDao
import me.ash.reader.domain.model.general.MarkAsReadConditions
import me.ash.reader.domain.service.ChatGptException
import me.ash.reader.domain.service.ChatGptService
import me.ash.reader.domain.service.ChatGptSessionState
import me.ash.reader.domain.service.GoogleReaderRssService
import me.ash.reader.domain.service.LocalRssService
import me.ash.reader.domain.service.ReadingTextUpdate
import me.ash.reader.domain.service.RssService
import me.ash.reader.domain.service.SyncWorker
import me.ash.reader.domain.service.TranslationPreviewBuffer
import me.ash.reader.domain.service.TranslationPreviewText
import me.ash.reader.domain.service.TranslationPreviewUpdate
import me.ash.reader.infrastructure.android.AndroidImageDownloader
import me.ash.reader.infrastructure.android.AndroidStringsHelper
import me.ash.reader.infrastructure.android.TextToSpeechManager
import me.ash.reader.infrastructure.di.ApplicationScope
import me.ash.reader.infrastructure.di.IODispatcher
import me.ash.reader.infrastructure.preference.PullToLoadNextFeedPreference
import me.ash.reader.infrastructure.preference.SettingsProvider
import me.ash.reader.infrastructure.rss.ReaderCacheHelper
import org.jsoup.nodes.Entities
import timber.log.Timber

@OptIn(FlowPreview::class)
@HiltViewModel
class ArticleListReaderViewModel
@Inject
constructor(
    private val rssService: RssService,
    @IODispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    val diffMapHolder: DiffMapHolder,
    private val filterStateUseCase: FilterStateUseCase,
    private val groupWithFeedsListUseCase: GroupWithFeedsListUseCase,
    val settingsProvider: SettingsProvider,
    private val readerCacheHelper: ReaderCacheHelper,
    val textToSpeechManager: TextToSpeechManager,
    private val imageDownloader: AndroidImageDownloader,
    private val articleListUseCase: ArticlePagingListUseCase,
    private val chatGptService: ChatGptService,
    private val articleAiContentDao: ArticleAiContentDao,
    private val strings: AndroidStringsHelper,
    private val workManager: WorkManager,
) : ViewModel() {

    private val _summarizationState = MutableStateFlow<SummarizationState>(SummarizationState.Idle)
    val summarizationState: StateFlow<SummarizationState> = _summarizationState.asStateFlow()

    private val _isSummaryVisible = MutableStateFlow(false)
    val isSummaryVisible: StateFlow<Boolean> = _isSummaryVisible.asStateFlow()

    private var summaryJob: Job? = null
    private var articleLoadJob: Job? = null
    private var contentJob: Job? = null
    private var translationJob: Job? = null
    private val _translationPreview = MutableStateFlow<ReaderTranslationPreview?>(null)
    internal val translationPreview = _translationPreview.asStateFlow()

    fun summarizeArticle(onSignIn: () -> Unit) {
        val clickedAt = SystemClock.elapsedRealtime()
        if (articleLoadJob?.isActive == true) return
        when (_summarizationState.value) {
            SummarizationState.Loading -> return
            is SummarizationState.Streaming, is SummarizationState.Success -> {
                _isSummaryVisible.update { !it }
                return
            }
            else -> Unit
        }

        val snapshot = _readerState.value
        val articleId = snapshot.articleId ?: return
        if (!checkAiAccess(onSignIn)) return

        val currentText = snapshot.content.articleText()
        _isSummaryVisible.value = true
        if (currentText == null) {
            _summarizationState.value =
                SummarizationState.Error(strings.getString(R.string.reader_no_article_content))
            return
        }

        val timing = ReadingStreamTiming("summary", clickedAt)
        _summarizationState.value = SummarizationState.Loading
        summaryJob = viewModelScope.launch {
            try {
                chatGptService.summarize(currentText).collect { update ->
                    currentCoroutineContext().ensureActive()
                    if (_readerState.value.articleId != articleId) return@collect
                    when (update) {
                        is ReadingTextUpdate.Paragraphs ->
                            _summarizationState.value = SummarizationState.Streaming(update.text, timing)
                        is ReadingTextUpdate.Complete -> {
                            timing.complete()
                            _summarizationState.value = SummarizationState.Success(update.text, timing)
                            articleAiContentDao.upsert(
                                ArticleAiContent(
                                    articleId = articleId,
                                    type = ArticleAiContent.Type.SUMMARY,
                                    status = ArticleAiContent.Status.SUCCESS,
                                    content = update.text,
                                )
                            )
                        }
                    }
                }
            } catch (error: CancellationException) {
                if (currentCoroutineContext().isActive && _readerState.value.articleId == articleId) {
                    _summarizationState.value = SummarizationState.Idle
                    _isSummaryVisible.value = false
                }
                throw error
            } catch (error: Exception) {
                if (currentCoroutineContext().isActive && _readerState.value.articleId == articleId) {
                    _summarizationState.value = SummarizationState.Error(
                        (error as? ChatGptException)?.message
                            ?: strings.getString(R.string.reader_summary_failed)
                    )
                }
            }
        }
    }

    fun translateArticle(progressive: Boolean, onSignIn: () -> Unit, onError: (String) -> Unit) {
        val clickedAt = SystemClock.elapsedRealtime()
        if (articleLoadJob?.isActive == true) return
        val snapshot = _readerState.value
        val articleId = snapshot.articleId ?: return
        if (translationJob?.isActive == true) {
            translationJob?.cancel()
            _translationPreview.value = null
            return
        }
        if (!checkAiAccess(onSignIn) || snapshot.content is ReaderState.Loading) return

        val currentText = snapshot.content.translationSource.articleText()
        if (currentText == null) {
            onError(strings.getString(R.string.reader_no_article_content))
            return
        }

        val timing = ReadingStreamTiming("translation", clickedAt)
        _translationPreview.value = if (progressive) ReaderTranslationPreview(articleId, timing) else null
        translationJob = viewModelScope.launch {
            try {
                if (progressive) {
                    val buffer = TranslationPreviewBuffer()
                    chatGptService.previewTranslation(currentText).collect { update ->
                        currentCoroutineContext().ensureActive()
                        val preview = _translationPreview.value
                        if (preview == null || preview.timing !== timing || _readerState.value.articleId != articleId) {
                            return@collect
                        }
                        _translationPreview.value = when (update) {
                            is TranslationPreviewUpdate.Append -> preview.copy(text = buffer.append(update.text))
                            is TranslationPreviewUpdate.Complete -> {
                                val finalText = buffer.finish(update.text)
                                timing.complete()
                                preview.copy(text = finalText, complete = true)
                            }
                        }
                    }
                } else {
                    _readerState.showCompletedTranslation(snapshot, timing) {
                        chatGptService.translate(currentText)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (currentCoroutineContext().isActive && _readerState.value.articleId == articleId) {
                    onError(
                        (error as? ChatGptException)?.message
                            ?: strings.getString(R.string.reader_translation_failed)
                    )
                }
            } finally {
                val current = _translationPreview.value
                if (current != null && current.timing === timing && !current.complete) {
                    _translationPreview.value = null
                }
            }
        }
    }

    private fun checkAiAccess(onSignIn: () -> Unit): Boolean {
        val session = chatGptService.session.value
        if (session.canUseAi) return true
        if (session != ChatGptSessionState.Loading) onSignIn()
        return false
    }

    val flowUiState: StateFlow<FlowUiState?> =
        articleListUseCase.pagerFlow
            .combine(groupWithFeedsListUseCase.groupWithFeedListFlow) {
                pagerData,
                groupWithFeedsList ->
                val filterState = pagerData.filterState
                var nextFilterState: FilterState? = null
                if (filterState.group != null) {
                    val groupList = groupWithFeedsList.map { it.group }
                    val index = groupList.indexOfFirst { it.id == filterState.group.id }
                    if (index != -1) {
                        val nextGroup = groupList.getOrNull(index + 1)
                        if (nextGroup != null) {
                            nextFilterState = filterState.copy(group = nextGroup)
                        }
                    } else {
                        val allGroupList =
                            rssService.get().queryAllGroupWithFeeds().map { it.group }
                        val index = allGroupList.indexOfFirst { it.id == filterState.group.id }
                        if (index != -1) {
                            val nextGroup =
                                allGroupList.subList(index, allGroupList.size).fastFirstOrNull {
                                    groupList.map { it.id }.contains(it.id)
                                }
                            if (nextGroup != null) {
                                nextFilterState = filterState.copy(group = nextGroup)
                            }
                        }
                    }
                } else if (filterState.feed != null) {
                    val feedList = groupWithFeedsList.flatMap { it.feeds }
                    val index = feedList.indexOfFirst { it.id == filterState.feed.id }
                    if (index != -1) {
                        val nextFeed = feedList.getOrNull(index + 1)
                        if (nextFeed != null) {
                            nextFilterState = filterState.copy(feed = nextFeed)
                        }
                    } else {
                        val allFeedList =
                            rssService.get().queryAllGroupWithFeeds().flatMap { it.feeds }
                        val index = allFeedList.indexOfFirst { it.id == filterState.feed.id }
                        if (index != -1) {
                            val nextFeed =
                                allFeedList.subList(index, allFeedList.size).fastFirstOrNull {
                                    feedList.map { it.id }.contains(it.id)
                                }
                            if (nextFeed != null) {
                                nextFilterState = filterState.copy(feed = nextFeed)
                            }
                        }
                    }
                }
                FlowUiState(nextFilterState = nextFilterState, pagerData = pagerData)
            }
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val syncWorkerStatusFlow =
        workManager
            .getWorkInfosByTagFlow(SyncWorker.SYNC_TAG)
            .map { it.any { workInfo -> workInfo.state == WorkInfo.State.RUNNING } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _isSyncingFlow = MutableStateFlow(false)
    val isSyncingFlow = _isSyncingFlow.asStateFlow()

    init {
        viewModelScope.launch {
            syncWorkerStatusFlow.debounce(500L).collect { _isSyncingFlow.value = it }
        }
    }

    fun updateReadStatus(
        groupId: String?,
        feedId: String?,
        articleId: String?,
        conditions: MarkAsReadConditions,
        isUnread: Boolean,
    ) {
        applicationScope.launch(ioDispatcher) {
            rssService
                .get()
                .markAsRead(
                    groupId = groupId,
                    feedId = feedId,
                    articleId = articleId,
                    before = conditions.toDate(),
                    isUnread = isUnread,
                )
        }
    }

    fun updateStarredStatus(articleId: String?, isStarred: Boolean) {
        applicationScope.launch(ioDispatcher) {
            if (articleId != null) {
                rssService.get().markAsStarred(articleId = articleId, isStarred = isStarred)
            }
        }
    }

    fun markAsReadFromListByDate(date: Date, isBefore: Boolean) {
        viewModelScope.launch(ioDispatcher) {
            val items =
                articleListUseCase.itemSnapshotList
                    .filterIsInstance<ArticleFlowItem.Article>()
                    .map { it.articleWithFeed }
                    .filter {
                        if (isBefore) {
                            date > it.article.date && it.article.isUnread
                        } else {
                            date < it.article.date && it.article.isUnread
                        }
                    }
                    .distinctBy { it.article.id }

            diffMapHolder.updateDiff(articleWithFeed = items.toTypedArray(), isUnread = false)
        }
    }

    fun loadNextFeedOrGroup() {
        viewModelScope.launch {
            if (
                settingsProvider.settings.pullToSwitchFeed ==
                    PullToLoadNextFeedPreference.MarkAsReadAndLoadNextFeed
            ) {
                markAllAsRead()
            }
            flowUiState.value?.nextFilterState?.let { filterStateUseCase.updateFilterState(it) }
        }
    }

    fun markAllAsRead() {
        viewModelScope.launch {
            val items =
                articleListUseCase.itemSnapshotList.items
                    .filterIsInstance<ArticleFlowItem.Article>()
                    .map { it.articleWithFeed }

            diffMapHolder.updateDiff(articleWithFeed = items.toTypedArray(), isUnread = false)
        }
    }

    fun sync() {
        diffMapHolder.commitDiffsToDb()
        viewModelScope.launch {
            _isSyncingFlow.value = true
            val isSyncing = syncWorkerStatusFlow.value
            if (!isSyncing) {
                delay(1000L)
                if (syncWorkerStatusFlow.value == false) {
                    _isSyncingFlow.value = false
                }
            }
        }
        applicationScope.launch(ioDispatcher) {
            val filterState = filterStateUseCase.filterStateFlow.value
            val service = rssService.get()
            when (service) {
                is LocalRssService ->
                    service.doSyncOneTime(
                        feedId = filterState.feed?.id,
                        groupId = filterState.group?.id,
                    )

                is GoogleReaderRssService ->
                    service.doSyncOneTime(
                        feedId = filterState.feed?.id,
                        groupId = filterState.group?.id,
                    )

                else -> service.doSyncOneTime()
            }
        }
    }

    fun resetFilter() =
        filterStateUseCase.updateFilterState(feed = null, group = null, searchContent = null)

    fun changeFilter(filterState: FilterState) {
        filterStateUseCase.updateFilterState(
            filterState.feed,
            filterState.group,
            filterState.filter,
        )
    }

    fun inputSearchContent(content: String? = null) {
        if (content != filterStateUseCase.filterStateFlow.value.searchContent)
            filterStateUseCase.updateFilterState(searchContent = content)
    }

    private val _readingUiState = MutableStateFlow(ReadingUiState())
    val readingUiState: StateFlow<ReadingUiState> = _readingUiState.asStateFlow()

    private val _readerState: MutableStateFlow<ReaderState> = MutableStateFlow(ReaderState())
    val readerStateStateFlow = _readerState.asStateFlow()

    private val currentArticle: Article?
        get() = readingUiState.value.articleWithFeed?.article

    fun initData(articleId: String, listIndex: Int? = null) {
        cancelReadingWork()
        _summarizationState.value = SummarizationState.Idle
        _isSummaryVisible.value = false

        articleLoadJob = viewModelScope.launch {
            val snapshotList = articleListUseCase.itemSnapshotList
            val itemByIndex =
                (listIndex?.let { snapshotList.getOrNull(it) } as? ArticleFlowItem.Article)
                    ?.articleWithFeed?.takeIf { it.article.id == articleId }
            val item =
                itemByIndex ?: snapshotList.firstNotNullOfOrNull { item ->
                    (item as? ArticleFlowItem.Article)?.articleWithFeed
                        ?.takeIf { it.article.id == articleId }
                } ?: rssService.get().findArticleById(articleId)
            if (item == null) {
                _readingUiState.value = ReadingUiState()
                _readerState.value = ReaderState()
                return@launch
            }
            val (article, feed) = item
            val cachedSummary = articleAiContentDao.query(article.id, ArticleAiContent.Type.SUMMARY)
            val content =
                when {
                    article.rewrittenContent != null -> article.descriptionForReading()
                    feed.isFullContent ->
                        readerCacheHelper.readFullContent(article.id).getOrNull()
                            ?.let { ReaderState.FullContent(it) } ?: ReaderState.Loading
                    else -> article.descriptionForReading()
                }

            if (diffMapHolder.checkIfUnread(item)) {
                diffMapHolder.updateDiff(item, isUnread = false)
            }
            _readingUiState.value = ReadingUiState(item, isStarred = article.isStarred)
            _summarizationState.value = cachedSummary
                ?.takeIf { it.status == ArticleAiContent.Status.SUCCESS }
                ?.content?.takeIf { it.isNotBlank() }
                ?.let { SummarizationState.Success(it) } ?: SummarizationState.Idle
            _readerState.value = ReaderState(
                articleId = article.id,
                feedName = feed.name,
                title = article.displayTitle,
                author = article.author,
                link = article.link,
                publishedDate = article.date,
                content = content,
            ).prefetchArticleId()
            if (content == ReaderState.Loading) renderFullContent()
        }
    }

    fun clearReadingData() {
        cancelReadingWork()
        _readingUiState.value = ReadingUiState()
        _readerState.value = ReaderState()
        _summarizationState.value = SummarizationState.Idle
        _isSummaryVisible.value = false
    }

    private fun cancelReadingWork() {
        articleLoadJob?.cancel()
        cancelContentWork()
        summaryJob?.cancel()
    }

    internal fun clearTranslationPreview() {
        if (_translationPreview.value == null) return
        _translationPreview.value = null
        translationJob?.cancel()
    }

    private fun cancelContentWork() {
        contentJob?.cancel()
        translationJob?.cancel()
        _translationPreview.value = null
    }

    fun renderDescriptionContent() {
        cancelContentWork()
        val article = currentArticle ?: return
        _readerState.update {
            it.copy(
                title = article.displayTitle,
                content = article.descriptionForReading(),
                showingOriginalDescription = false,
            )
        }
    }

    fun toggleOriginalDescription() {
        if (_readerState.value.showingOriginalDescription) {
            renderDescriptionContent()
            return
        }
        val article = currentArticle ?: return
        cancelContentWork()
        _readerState.update {
            it.copy(
                title = article.title,
                content = ReaderState.Description(article.rawDescription),
                showingOriginalDescription = true,
            )
        }
    }

    fun renderFullContent() {
        val article = currentArticle ?: return
        cancelContentWork()
        _readerState.update { it.copy(content = ReaderState.Loading) }
        contentJob = viewModelScope.launch {
            val content = readerCacheHelper.readOrFetchFullContent(article).fold(
                onSuccess = { ReaderState.FullContent(it) },
                onFailure = {
                    if (it is CancellationException) throw it
                    ReaderState.Error(it.message.orEmpty())
                },
            )
            if (_readerState.value.articleId == article.id) {
                _readerState.update { it.copy(content = content) }
            }
        }
    }

    fun updateStarredStatus(isStarred: Boolean) {
        applicationScope.launch(ioDispatcher) {
            _readingUiState.update { it.copy(isStarred = isStarred) }
            currentArticle?.let {
                rssService.get().markAsStarred(articleId = it.id, isStarred = isStarred)
            }
        }
    }

    fun ReaderState.prefetchArticleId(): ReaderState {
        val items = articleListUseCase.itemSnapshotList
        val currentId = currentArticle?.id
        val index =
            items.indexOfFirst { item ->
                item is ArticleFlowItem.Article && item.articleWithFeed.article.id == currentId
            }
        var previousArticle: ReaderState.PrefetchResult? = null
        var nextArticle: ReaderState.PrefetchResult? = null

        if (index >= 0) {
            val prevIterator = items.listIterator(index)
            while (prevIterator.hasPrevious()) {
                val previousIndex = prevIterator.previousIndex()
                val prev = prevIterator.previous()
                if (prev is ArticleFlowItem.Article) {
                    previousArticle =
                        ReaderState.PrefetchResult(
                            articleId = prev.articleWithFeed.article.id,
                            index = previousIndex,
                        )
                    break
                }
            }
            val nextIterator = items.listIterator(index + 1)
            while (nextIterator.hasNext()) {
                val nextIndex = nextIterator.nextIndex()
                val next = nextIterator.next()
                if (
                    next is ArticleFlowItem.Article && next.articleWithFeed.article.id != currentId
                ) {
                    nextArticle =
                        ReaderState.PrefetchResult(
                            articleId = next.articleWithFeed.article.id,
                            index = nextIndex,
                        )
                    break
                }
            }
        }

        Timber.d("$previousArticle, $nextArticle, $listIndex")
        return copy(nextArticle = nextArticle, previousArticle = previousArticle, listIndex = index)
    }

    fun downloadImage(
        url: String,
        onSuccess: (Uri) -> Unit = {},
        onFailure: (Throwable) -> Unit = {},
    ) {
        viewModelScope.launch {
            imageDownloader.downloadImage(url).onSuccess(onSuccess).onFailure(onFailure)
        }
    }
}

sealed class SummarizationState {
    object Idle : SummarizationState()
    object Loading : SummarizationState()
    data class Streaming(val summary: String, val timing: ReadingStreamTiming) : SummarizationState()
    data class Success(val summary: String, val timing: ReadingStreamTiming? = null) : SummarizationState()
    data class Error(val message: String) : SummarizationState()
}

class ReadingStreamTiming internal constructor(
    private val task: String,
    private val clickedAt: Long,
) {
    private var firstParagraphRecorded = false

    fun firstParagraphShown() {
        if (firstParagraphRecorded) return
        firstParagraphRecorded = true
        val elapsedMs = SystemClock.elapsedRealtime() - clickedAt
        Log.i("ReadYouAiReading", "$task first_paragraph_ms=$elapsedMs")
    }

    internal fun complete() {
        val elapsedMs = SystemClock.elapsedRealtime() - clickedAt
        Log.i("ReadYouAiReading", "$task complete_ms=$elapsedMs")
    }
}

internal data class ReaderTranslationPreview(
    val articleId: String,
    val timing: ReadingStreamTiming,
    val text: TranslationPreviewText = TranslationPreviewText(),
    val complete: Boolean = false,
)

private fun Article.descriptionForReading(): ReaderState.Description =
    ReaderState.Description(rewrittenContent?.let(::plainTextReadingHtml) ?: rawDescription)

private fun ReaderState.ContentState.articleText(): String? =
    if (this is ReaderState.Error) null else text?.takeIf { it.isNotBlank() }

internal fun plainTextReadingHtml(text: String): String =
    text.trim().lineSequence().joinToString(separator = "<br>") { Entities.escape(it) }

private val ReaderState.ContentState.translationSource: ReaderState.ContentState
    get() = (this as? ReaderState.TranslatedContent)?.source ?: this

internal val ReaderState.readingViewKey
    get() = articleId to content.translationSource::class

internal suspend fun MutableStateFlow<ReaderState>.showCompletedTranslation(
    snapshot: ReaderState,
    timing: ReadingStreamTiming? = null,
    translate: suspend () -> String,
) {
    val translatedHtml = plainTextReadingHtml(translate())
    currentCoroutineContext().ensureActive()
    timing?.complete()
    update { current ->
        if (current.articleId == snapshot.articleId && current.content === snapshot.content) {
            current.copy(
                content = ReaderState.TranslatedContent(translatedHtml, snapshot.content.translationSource, timing)
            )
        } else current
    }
}

data class FlowUiState(val pagerData: PagerData, val nextFilterState: FilterState? = null)

data class ReadingUiState(
    val articleWithFeed: ArticleWithFeed? = null,
    val isStarred: Boolean = false,
)

data class ReaderState(
    val articleId: String? = null,
    val feedName: String = "",
    val title: String? = null,
    val author: String? = null,
    val link: String? = null,
    val publishedDate: Date = Date(0L),
    val content: ContentState = Loading,
    val showingOriginalDescription: Boolean = false,
    val listIndex: Int? = null,
    val nextArticle: PrefetchResult? = null,
    val previousArticle: PrefetchResult? = null,
) {
    data class PrefetchResult(val articleId: String, val index: Int)

    sealed interface ContentState {
        val text: String?
            get() {
                return when (this) {
                    is Description -> content
                    is Error -> message
                    is FullContent -> content
                    is TranslatedContent -> content
                    Loading -> null
                }
            }
    }

    data class FullContent(val content: String) : ContentState

    data class TranslatedContent(
        val content: String,
        val source: ContentState,
        val timing: ReadingStreamTiming?,
    ) : ContentState

    data class Description(val content: String) : ContentState

    data class Error(val message: String) : ContentState

    data object Loading : ContentState
}
