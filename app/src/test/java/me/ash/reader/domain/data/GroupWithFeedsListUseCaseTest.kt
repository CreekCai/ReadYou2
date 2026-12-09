package me.ash.reader.domain.data

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import me.ash.reader.domain.model.account.Account
import me.ash.reader.domain.model.account.AccountType
import me.ash.reader.domain.model.group.Group
import me.ash.reader.domain.model.group.GroupWithFeed
import me.ash.reader.domain.service.AccountService
import me.ash.reader.domain.service.LocalRssService
import me.ash.reader.domain.service.RssService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class GroupWithFeedsListUseCaseTest {
    @Test
    fun alreadyLoadedAccountCanStartCollectorsDuringConstruction() {
        // Run launches immediately to deterministically expose reads of fields declared after init.
        val errors = mutableListOf<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, error ->
                errors.add(error)
            }
        )
        try {
            val account = mock<Account>()
            whenever(account.type).thenReturn(AccountType.Local)
            val accounts = mock<AccountService>()
            whenever(accounts.currentAccountFlow).thenReturn(MutableStateFlow<Account?>(account))
            whenever(accounts.getCurrentAccountId()).thenReturn(1)
            val filters = mock<FilterStateUseCase>()
            whenever(filters.filterStateFlow).thenReturn(MutableStateFlow(FilterState()))
            val feeds = MutableStateFlow(mutableListOf<GroupWithFeed>())
            val repository = mock<LocalRssService>()
            whenever(repository.pullFeeds()).thenReturn(feeds)
            whenever(repository.pullImportant(false, false)).thenReturn(MutableStateFlow(emptyMap()))
            val rss = mock<RssService>()
            whenever(rss.get()).thenReturn(repository)
            whenever(rss.get(AccountType.Local.id)).thenReturn(repository)

            val useCase = GroupWithFeedsListUseCase(
                scope, Dispatchers.Unconfined, mock(), rss, filters, mock(), accounts
            )
            assertTrue("Startup collectors failed: $errors", errors.isEmpty())
            val group = GroupWithFeed(Group("custom", "News", 1), mutableListOf())
            feeds.value = mutableListOf(group)
            assertTrue("Feed update failed: $errors", errors.isEmpty())
            assertEquals(listOf(group), useCase.groupWithFeedListFlow.value)
        } finally {
            scope.cancel()
        }
    }
}
