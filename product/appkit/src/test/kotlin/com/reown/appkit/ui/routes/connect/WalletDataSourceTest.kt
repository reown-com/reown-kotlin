package com.reown.appkit.ui.routes.connect

import com.reown.android.internal.common.modal.data.model.Wallet
import com.reown.android.internal.common.modal.data.model.WalletListing
import com.reown.android.internal.common.modal.domain.usecase.GetInstalledWalletsIdsUseCaseInterface
import com.reown.android.internal.common.modal.domain.usecase.GetSampleWalletsUseCaseInterface
import com.reown.android.internal.common.modal.domain.usecase.GetWalletsUseCaseInterface
import com.reown.android.internal.common.wcKoinApp
import com.reown.appkit.domain.usecase.GetRecentWalletUseCase
import com.reown.appkit.engine.AppKitEngine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.koin.dsl.module

internal class WalletDataSourceTest {
    private val getWalletsUseCase: GetWalletsUseCaseInterface = mockk()
    private val getInstalledWalletsIdsUseCase: GetInstalledWalletsIdsUseCaseInterface = mockk()
    private val getRecentWalletUseCase: GetRecentWalletUseCase = mockk()
    private val getSampleWalletsUseCase: GetSampleWalletsUseCaseInterface = mockk()
    private val appKitEngine: AppKitEngine = mockk()
    private val includeIds = mutableListOf("included")

    @Before
    fun setup() {
        // The includeIds path skips installed/recommended/sample wallets, so only getWalletsUseCase drives paging
        every { appKitEngine.includeWalletsIds } returns includeIds
        every { appKitEngine.coinbaseIsEnabled() } returns false
        every { getRecentWalletUseCase() } returns null
        coEvery { getInstalledWalletsIdsUseCase(any()) } returns emptyList()
        wcKoinApp.koin.loadModules(
            modules = listOf(
                module {
                    single { getWalletsUseCase }
                    single { getInstalledWalletsIdsUseCase }
                    single { getRecentWalletUseCase }
                    single { getSampleWalletsUseCase }
                    single { appKitEngine }
                }
            ),
            allowOverride = true
        )
    }

    @Test
    fun `should stop paging when a page comes back empty`() = runTest {
        // The API counts 5 wallets but 2 were dropped while parsing, so the list never reaches the count
        stubPage(page = 1, totalCount = 5, ids = listOf("a", "b", "c"))
        stubPage(page = 2, totalCount = 5, ids = emptyList())
        val dataSource = WalletDataSource(showError = {})
        dataSource.fetchInitialWallets()

        dataSource.fetchMoreWallets()
        dataSource.fetchMoreWallets()
        dataSource.fetchMoreWallets()

        assertEquals(listOf("a", "b", "c"), dataSource.wallets.map { it.id })
        assertEquals(3, dataSource.totalWalletsCount)
        coVerify(exactly = 1) { getWalletsUseCase(sdkType = any(), page = 2, search = null, excludeIds = any(), includeIds = any()) }
        coVerify(exactly = 0) { getWalletsUseCase(sdkType = any(), page = 3, search = any(), excludeIds = any(), includeIds = any()) }
    }

    @Test
    fun `should keep the server count while pages still return wallets`() = runTest {
        stubPage(page = 1, totalCount = 4, ids = listOf("a", "b"))
        stubPage(page = 2, totalCount = 4, ids = listOf("c", "d"))
        val dataSource = WalletDataSource(showError = {})
        dataSource.fetchInitialWallets()

        dataSource.fetchMoreWallets()
        dataSource.fetchMoreWallets()

        assertEquals(listOf("a", "b", "c", "d"), dataSource.wallets.map { it.id })
        assertEquals(4, dataSource.totalWalletsCount)
        coVerify(exactly = 0) { getWalletsUseCase(sdkType = any(), page = 3, search = any(), excludeIds = any(), includeIds = any()) }
    }

    @Test
    fun `should stop search paging when a search page comes back empty`() = runTest {
        stubPage(page = 1, totalCount = 5, ids = listOf("a", "b", "c"))
        stubPage(page = 1, totalCount = 4, ids = listOf("s1", "s2"), search = "wal")
        stubPage(page = 2, totalCount = 4, ids = emptyList(), search = "wal")
        val dataSource = WalletDataSource(showError = {})
        dataSource.fetchInitialWallets()
        dataSource.searchWallet("wal")

        dataSource.fetchMoreWallets()
        dataSource.fetchMoreWallets()
        dataSource.fetchMoreWallets()

        coVerify(exactly = 1) { getWalletsUseCase(sdkType = any(), page = 2, search = "wal", excludeIds = any(), includeIds = any()) }
        coVerify(exactly = 0) { getWalletsUseCase(sdkType = any(), page = 3, search = any(), excludeIds = any(), includeIds = any()) }
    }

    private fun stubPage(page: Int, totalCount: Int, ids: List<String>, search: String? = null) {
        coEvery {
            getWalletsUseCase(sdkType = any(), page = page, search = search, excludeIds = any(), includeIds = includeIds)
        } returns WalletListing(page = page, totalCount = totalCount, wallets = ids.map(::wallet))
    }

    private fun wallet(id: String) = Wallet(
        id = id,
        name = "Wallet $id",
        homePage = "",
        imageUrl = "",
        order = "",
        mobileLink = null,
        playStore = null,
        webAppLink = null,
        linkMode = null
    )
}
