package me.ash.reader.ui.page.home.feeds.drawer.feed

import android.net.Uri
import androidx.compose.material.ExperimentalMaterialApi
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.ash.reader.R
import me.ash.reader.domain.model.feed.Feed
import me.ash.reader.domain.model.feed.FeedRewriteSettings
import me.ash.reader.domain.model.group.Group
import me.ash.reader.domain.repository.FeedDao
import me.ash.reader.domain.service.AbstractRssRepository
import me.ash.reader.domain.service.AccountService
import me.ash.reader.domain.service.ChatGptService
import me.ash.reader.domain.service.FeedRewriteService
import me.ash.reader.domain.service.LocalRssService
import me.ash.reader.domain.service.RssService
import me.ash.reader.infrastructure.di.ApplicationScope
import me.ash.reader.infrastructure.di.IODispatcher
import me.ash.reader.infrastructure.di.MainDispatcher
import me.ash.reader.infrastructure.rss.RssHelper

@OptIn(ExperimentalMaterialApi::class)
@HiltViewModel
class FeedOptionViewModel
@Inject
constructor(
    private val rssService: RssService,
    private val accountService: AccountService,
    private val rewriteService: FeedRewriteService,
    chatGptService: ChatGptService,
    @MainDispatcher private val mainDispatcher: CoroutineDispatcher,
    @IODispatcher private val ioDispatcher: CoroutineDispatcher,
    @ApplicationScope private val applicationScope: CoroutineScope,
    private val rssHelper: RssHelper,
    private val feedDao: FeedDao,
) : ViewModel() {

    private val _feedOptionUiState = MutableStateFlow(FeedOptionUiState())
    val feedOptionUiState: StateFlow<FeedOptionUiState> = _feedOptionUiState.asStateFlow()
    val chatGptSession = chatGptService.session

    init {
        viewModelScope.launch(ioDispatcher) {
            rssService.flow().collectLatest {
                it.pullGroups().collectLatest { groups ->
                    _feedOptionUiState.update { it.copy(groups = groups) }
                }
            }
        }
    }

    fun selectFeed(feed: Feed) {
        val account = accountService.currentAccountFlow.value?.takeIf { it.id == feed.accountId }
        val service = account?.let { rssService.get(it.type.id) }
        _feedOptionUiState.update {
            FeedOptionUiState(
                feed = feed,
                groups = it.groups,
                canRename = service?.updateSubscription == true,
                canChangeUrl = service is LocalRssService && service.updateSubscription,
                canMove = service?.moveSubscription == true,
                canUnsubscribe = service?.deleteSubscription == true,
            )
        }
    }

    fun observeRewriteSettings(feedId: String) = rewriteService.observe(feedId)

    fun observeGroupManagedRewrite(feedId: String) = rewriteService.observeGroupManagedFeed(feedId)

    fun observePendingRewrites(feedId: String) = rewriteService.observePending(feedId)

    fun isRewriteAuthorized(settings: FeedRewriteSettings) = rewriteService.isAuthorized(settings)

    suspend fun saveRewriteLanguage(feedId: String, language: String) =
        rewriteService.enable(feedId, language)

    suspend fun disableRewrite(feedId: String) = rewriteService.disable(feedId)

    fun retryRewrites(feedId: String) = rewriteService.retry(feedId)

    fun showNewGroupDialog() {
        _feedOptionUiState.update { it.copy(newGroupDialogVisible = true, newGroupContent = "") }
    }

    fun hideNewGroupDialog() {
        _feedOptionUiState.update { it.copy(newGroupDialogVisible = false, newGroupContent = "") }
    }

    fun inputNewGroup(content: String) {
        _feedOptionUiState.update { it.copy(newGroupContent = content) }
    }

    fun addNewGroup() {
        val name = _feedOptionUiState.value.newGroupContent.trim()
        if (name.isBlank()) return
        updateSelectedFeed(onSuccess = ::hideNewGroupDialog) { service, feed ->
            val groupId = service.addGroup(destFeed = feed, newGroupName = name)
            service.moveFeed(originGroupId = feed.groupId, feed = feed.copy(groupId = groupId))
        }
    }

    fun selectedGroup(groupId: String) {
        if (_feedOptionUiState.value.feed?.groupId == groupId) return
        updateSelectedFeed { service, feed ->
            service.moveFeed(originGroupId = feed.groupId, feed = feed.copy(groupId = groupId))
        }
    }

    fun changeParseFullContentPreset() {
        updateSelectedFeed { service, feed ->
            val isFullContent = !feed.isFullContent
            val isBrowser = !isFullContent && feed.isBrowser
            service.updateFeed(feed.copy(isFullContent = isFullContent, isBrowser = isBrowser))
        }
    }

    fun changeOpenInBrowserPreset() {
        updateSelectedFeed { service, feed ->
            val isBrowser = !feed.isBrowser
            val isFullContent = !isBrowser && feed.isFullContent
            service.updateFeed(feed.copy(isBrowser = isBrowser, isFullContent = isFullContent))
        }
    }

    fun changeAllowNotificationPreset() {
        updateSelectedFeed { service, feed ->
            service.updateFeed(feed.copy(isNotification = !feed.isNotification))
        }
    }

    fun delete(callback: () -> Unit = {}) {
        updateSelectedFeed(onSuccess = callback, refresh = false) { service, feed ->
            service.deleteFeed(feed)
        }
    }

    fun hideDeleteDialog() {
        _feedOptionUiState.update { it.copy(deleteDialogVisible = false) }
    }

    fun showDeleteDialog() {
        _feedOptionUiState.update { it.copy(deleteDialogVisible = true) }
    }

    fun showClearDialog() {
        _feedOptionUiState.update { it.copy(clearDialogVisible = true) }
    }

    fun hideClearDialog() {
        _feedOptionUiState.update { it.copy(clearDialogVisible = false) }
    }

    fun clearFeed(callback: () -> Unit = {}) {
        updateSelectedFeed(onSuccess = callback, refresh = false) { service, feed ->
            service.deleteArticles(feed = feed)
        }
    }

    fun renameFeed(name: String, callback: () -> Unit) {
        val newName = name.trim()
        if (newName.isBlank()) return
        updateSelectedFeed(onSuccess = {
            hideRenameDialog()
            callback()
        }) { service, feed ->
            service.renameFeed(feed.copy(name = newName))
        }
    }

    fun showRenameDialog() {
        _feedOptionUiState.update {
            it.copy(renameDialogVisible = true, newName = _feedOptionUiState.value.feed?.name ?: "")
        }
    }

    fun hideRenameDialog() {
        _feedOptionUiState.update { it.copy(renameDialogVisible = false, newName = "") }
    }

    fun inputNewName(content: String) {
        _feedOptionUiState.update { it.copy(newName = content) }
    }

    fun showFeedUrlDialog() {
        _feedOptionUiState.update {
            it.copy(
                changeUrlDialogVisible = true,
                newUrl = _feedOptionUiState.value.feed?.url ?: "",
            )
        }
    }

    fun hideFeedUrlDialog() {
        _feedOptionUiState.update { it.copy(changeUrlDialogVisible = false, newUrl = "") }
    }

    fun inputNewUrl(content: String) {
        _feedOptionUiState.update { it.copy(newUrl = content) }
    }

    fun changeFeedUrl(url: String) {
        val newUrl = url.trim()
        val uri = Uri.parse(newUrl)
        if (uri.scheme?.lowercase() !in listOf("http", "https") || uri.host.isNullOrBlank()) {
            _feedOptionUiState.update { it.copy(actionError = R.string.feed_management_invalid_url) }
            return
        }
        updateSelectedFeed(onSuccess = ::hideFeedUrlDialog) { service, feed ->
            service.changeFeedUrl(feed.copy(url = newUrl))
        }
    }

    fun reloadIcon() {
        updateSelectedFeed { _, feed ->
            val icon = rssHelper.queryRssIconLink(feed.url)
            if (icon != null) {
                feedDao.update(feed.copy(icon = icon))
            }
        }
    }

    fun clearActionError() {
        _feedOptionUiState.update { it.copy(actionError = null) }
    }

    private fun updateSelectedFeed(
        onSuccess: () -> Unit = {},
        refresh: Boolean = true,
        action: suspend (AbstractRssRepository, Feed) -> Unit,
    ) {
        val selection = _feedOptionUiState.value
        val selectedFeed = selection.feed ?: return
        if (selection.isUpdating) return
        _feedOptionUiState.update { it.copy(isUpdating = true) }
        applicationScope.launch(ioDispatcher) {
            try {
                val account = checkNotNull(accountService.currentAccountFlow.value)
                check(account.id == selectedFeed.accountId)
                val service = rssService.get(account.type.id)
                val feed = checkNotNull(service.findFeedById(selectedFeed.id))
                action(service, feed)
                val updatedFeed = if (refresh) service.findFeedById(feed.id) else null
                withContext(mainDispatcher) {
                    if (_feedOptionUiState.value.feed?.id == selectedFeed.id) {
                        if (updatedFeed != null) {
                            _feedOptionUiState.update { it.copy(feed = updatedFeed) }
                        }
                        onSuccess()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _feedOptionUiState.update {
                    if (it.feed?.id == selectedFeed.id) {
                        it.copy(actionError = R.string.feed_management_action_failed)
                    } else {
                        it
                    }
                }
            } finally {
                _feedOptionUiState.update {
                    if (it.feed?.id == selectedFeed.id) it.copy(isUpdating = false) else it
                }
            }
        }
    }
}

data class FeedOptionUiState(
    val feed: Feed? = null,
    val newGroupContent: String = "",
    val newGroupDialogVisible: Boolean = false,
    val groups: List<Group> = emptyList(),
    val canRename: Boolean = false,
    val canChangeUrl: Boolean = false,
    val canMove: Boolean = false,
    val canUnsubscribe: Boolean = false,
    val isUpdating: Boolean = false,
    val actionError: Int? = null,
    val deleteDialogVisible: Boolean = false,
    val clearDialogVisible: Boolean = false,
    val newName: String = "",
    val renameDialogVisible: Boolean = false,
    val newUrl: String = "",
    val changeUrlDialogVisible: Boolean = false,
)
