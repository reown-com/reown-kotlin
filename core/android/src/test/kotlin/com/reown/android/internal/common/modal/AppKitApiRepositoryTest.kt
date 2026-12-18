package com.reown.android.internal.common.modal

import android.content.Context
import com.reown.android.internal.common.modal.data.model.WalletListing
import com.reown.android.internal.common.modal.data.network.AppKitService
import com.reown.android.internal.common.modal.data.network.model.SkipInvalidItemsAdapterFactory
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

internal class AppKitApiRepositoryTest {
    private val baseUrl = "https://wallet-directory.example/"
    private val context = mockk<Context> {
        every { packageManager } returns mockk()
    }
    private val walletWithImage = """
        {"id":"with-image","name":"Wallet","homepage":"https://wallet.example","order":10,"image_id":"wallet-image"}
    """.trimIndent()

    @Test
    fun `getWallets accepts numeric and string orders`() = runTest {
        val walletWithStringOrder = """
            {"id":"string-order","name":"Wallet","homepage":"https://wallet.example","order":"20","image_id":"other-image"}
        """.trimIndent()

        val listing = getWallets(walletWithImage, walletWithStringOrder)

        assertEquals(listOf("10", "20"), listing.wallets.map { it.order })
        assertEquals(baseUrl + "getWalletImage/wallet-image", listing.wallets.first().imageUrl)
    }

    @Test
    fun `getWallets keeps the page when a wallet has no image id field`() = runTest {
        val walletWithoutImage = """
            {"id":"missing-image","name":"Wallet","homepage":"https://wallet.example","order":20}
        """.trimIndent()

        val listing = getWallets(walletWithImage, walletWithoutImage)

        assertEquals(2, listing.totalCount)
        assertEquals(listOf("with-image", "missing-image"), listing.wallets.map { it.id })
        assertEquals("", listing.wallets.last().imageUrl)
    }

    @Test
    fun `getWallets keeps the page when a wallet has a null image id`() = runTest {
        val walletWithNullImage = """
            {"id":"null-image","name":"Wallet","homepage":"https://wallet.example","order":20,"image_id":null}
        """.trimIndent()

        val listing = getWallets(walletWithNullImage, walletWithImage)

        assertEquals(2, listing.totalCount)
        assertEquals(listOf("null-image", "with-image"), listing.wallets.map { it.id })
        assertEquals("", listing.wallets.first().imageUrl)
    }

    @Test
    fun `getWallets keeps a wallet with null homepage and missing order`() = runTest {
        val walletWithoutHomepage = """
            {"id":"no-homepage","name":"Wallet","homepage":null,"image_id":"wallet-image"}
        """.trimIndent()

        val wallet = getWallets(walletWithoutHomepage).wallets.single()

        assertEquals("no-homepage", wallet.id)
        assertEquals("", wallet.homePage)
        assertEquals("", wallet.order)
    }

    @Test
    fun `getWallets skips invalid wallets and loads the rest of the page`() = runTest {
        val walletWithoutId = """{"name":"Missing Id","homepage":"https://wallet.example","order":2}"""
        val walletWithoutName = """{"id":"no-name","homepage":"https://wallet.example","order":3}"""
        val walletWithNullId = """{"id":null,"name":"Null Id","order":4}"""
        val walletWithWrongType = """{"id":"wrong-type","name":{"en":"Wallet"},"order":5}"""
        val otherWallet = """{"id":"other","name":"Other","homepage":"https://other.example","order":6}"""

        val listing = getWallets(walletWithImage, walletWithoutId, walletWithoutName, walletWithNullId, walletWithWrongType, otherWallet)

        assertEquals(6, listing.totalCount)
        assertEquals(listOf("with-image", "other"), listing.wallets.map { it.id })
    }

    @Test
    fun `getWallets returns an empty page when every wallet is invalid`() = runTest {
        val listing = getWallets("""{"name":"Missing Id"}""")

        assertTrue(listing.wallets.isEmpty())
    }

    private suspend fun getWallets(vararg wallets: String): WalletListing {
        val json = """{"count":${wallets.size},"data":[${wallets.joinToString(",")}]}"""
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        // Same setup as appKitModule(): the shared Moshi (KotlinJsonAdapterFactory last) plus SkipInvalidItemsAdapterFactory
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
            .newBuilder().add(SkipInvalidItemsAdapterFactory).build()
        val service = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(AppKitService::class.java)
        val repository = AppKitApiRepository(context, baseUrl, service)
        return repository.getWallets(sdkType = "w3m", page = 1).getOrThrow()
    }
}
