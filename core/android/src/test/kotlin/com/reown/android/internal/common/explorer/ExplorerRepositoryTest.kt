package com.reown.android.internal.common.explorer

import com.reown.android.internal.common.explorer.data.network.ExplorerService
import com.reown.android.internal.common.explorer.data.network.model.WalletListingDTO
import com.reown.android.internal.common.model.ProjectId
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory

// Robolectric is needed because Listing.homepage is an android.net.Uri
@RunWith(RobolectricTestRunner::class)
// Pinned because Robolectric does not support the module's compile/target SDK yet
@Config(sdk = [35])
internal class ExplorerRepositoryTest {
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()

    private fun service(responseJson: String): ExplorerService {
        val interceptor = Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(responseJson.toResponseBody("application/json".toMediaType()))
                .build()
        }
        return Retrofit.Builder()
            .baseUrl("https://registry.walletconnect.org/")
            .client(OkHttpClient.Builder().addInterceptor(interceptor).build())
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(ExplorerService::class.java)
    }

    private fun listingJson(id: String, imageIdField: String) = """
        "$id": {
          "id": "$id",
          "name": "Dapp $id",
          "description": null,
          "homepage": "https://$id.io/",
          "chains": ["eip155:1"],
          "versions": ["2"],
          "sdks": ["sign_v2"],
          "app_type": "dapp",
          $imageIdField
          "image_url": { "sm": "sm", "md": "md", "lg": "lg" },
          "app": { "browser": "https://$id.io/", "ios": null, "android": null, "mac": null, "windows": null,
                   "linux": null, "chrome": null, "firefox": null, "safari": null, "edge": null, "opera": null },
          "injected": null,
          "mobile": { "native": null, "universal": null },
          "desktop": { "native": "", "universal": null },
          "supported_standards": [],
          "metadata": { "shortName": null, "colors": { "primary": null, "secondary": null } },
          "updatedAt": "2024-01-01T00:00:00+00:00"
        }
    """.trimIndent()

    @Test
    fun `should map dapp listings with missing or null image_id to empty imageId`() = runTest {
        val json = """
            {
              "listings": {
                ${listingJson("with-image", "\"image_id\": \"img-1\",")},
                ${listingJson("missing-image", "")},
                ${listingJson("null-image", "\"image_id\": null,")}
              },
              "count": 3,
              "total": 3
            }
        """.trimIndent()

        val listings = ExplorerRepository(service(json), ProjectId("test-project-id")).getAllDapps()

        assertEquals(3, listings.count)
        assertEquals(
            mapOf("with-image" to "img-1", "missing-image" to "", "null-image" to ""),
            listings.listings.associate { it.id to it.imageId }
        )
    }

    @Test
    fun `should parse explorer wallet listing without image_id`() {
        val json = """
            {
              "listings": {
                "wallet-1": {
                  "id": "wallet-1",
                  "name": "Wallet One",
                  "description": null,
                  "homepage": "https://one.io",
                  "mobile": { "native": "one://", "universal": null },
                  "app": { "browser": null, "ios": null, "android": null, "mac": null, "windows": null,
                           "linux": null, "chrome": null, "firefox": null, "safari": null, "edge": null, "opera": null }
                }
              },
              "count": 1,
              "total": 1
            }
        """.trimIndent()

        val walletListing = moshi.adapter(WalletListingDTO::class.java).fromJson(json)!!

        assertNull(walletListing.listings.getValue("wallet-1").imageId)
    }
}
