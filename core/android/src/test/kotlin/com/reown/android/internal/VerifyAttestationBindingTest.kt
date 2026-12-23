package com.reown.android.internal

import com.reown.android.internal.common.crypto.codec.ChaChaPolyCodec
import com.reown.android.internal.common.crypto.kmr.KeyManagementRepository
import com.reown.android.internal.common.json_rpc.data.JsonRpcSerializer
import com.reown.android.internal.common.json_rpc.domain.relay.RelayJsonRpcInteractor
import com.reown.android.internal.common.model.SymmetricKey
import com.reown.android.internal.common.model.Validation
import com.reown.android.internal.common.model.type.ClientParams
import com.reown.android.internal.common.model.type.JsonRpcClientSync
import com.reown.android.internal.common.scope
import com.reown.android.internal.common.storage.rpc.JsonRpcHistory
import com.reown.android.internal.common.wcKoinApp
import com.reown.android.relay.RelayConnectionInterface
import com.reown.android.verify.client.VerifyClient
import com.reown.android.verify.data.VerifyService
import com.reown.android.verify.domain.JWTRepository
import com.reown.android.verify.domain.ResolveAttestationIdUseCase
import com.reown.android.verify.domain.VerifyPublicKeyStorageRepository
import com.reown.android.verify.domain.VerifyRepository
import com.reown.android.verify.model.JWK
import com.reown.android.verify.model.Origin
import com.reown.android.verify.model.VerifyContext
import com.reown.foundation.network.model.Relay
import com.squareup.moshi.Moshi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import retrofit2.Response
import kotlin.test.assertEquals

/**
 * A Verify v2 attestation is bound to the hash of the encrypted message, exactly as the relay delivers it.
 * These tests take a relay message through decryption and Verify, so they fail if anything else is hashed.
 *
 * The message, hashes and attestations were generated with the JS SDK (@walletconnect/utils 2.21.0), not with this code:
 * https://github.com/reown-com/reown_flutter/blob/develop/packages/reown_sign/test/shared/verify_v2_test_vector.js
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class VerifyAttestationBindingTest {
    private val originalScope = scope
    private val originalKoinApp = wcKoinApp
    private val verifyService = mockk<VerifyService>()

    @After
    fun tearDown() {
        scope = originalScope
        wcKoinApp = originalKoinApp
    }

    @Test
    fun `attestation bound to the encrypted relay message resolves to VALID`() {
        val context = resolveRelayMessage(VALID_ATTESTATION)

        assertEquals(VerifyContext(REQUEST_ID, ORIGIN, Validation.VALID, VERIFY_URL, false), context)
    }

    @Test
    fun `scam attestation bound to the encrypted relay message is reported as scam`() {
        val context = resolveRelayMessage(SCAM_ATTESTATION)

        assertEquals(true, context.isScam)
        assertEquals(ORIGIN, context.origin)
    }

    @Test
    fun `attestation bound to the decrypted message resolves to UNKNOWN`() {
        val context = resolveRelayMessage(ATTESTATION_BOUND_TO_DECRYPTED_MESSAGE)

        assertEquals(VerifyContext(REQUEST_ID, "", Validation.UNKNOWN, VERIFY_URL, null), context)
    }

    @Test
    fun `message without attestation is looked up in Verify v1 by the decrypted message hash`() {
        coEvery { verifyService.resolveAttestation(DECRYPTED_ID) } returns Response.success(Origin(DECRYPTED_ID, ORIGIN, false))

        val context = resolveRelayMessage(attestation = null)

        assertEquals(VerifyContext(REQUEST_ID, ORIGIN, Validation.VALID, VERIFY_URL, false), context)
        coVerify(exactly = 1) { verifyService.resolveAttestation(DECRYPTED_ID) }
    }

    private fun resolveRelayMessage(attestation: String?): VerifyContext {
        val contexts = mutableListOf<VerifyContext>()

        runTest {
            val testScope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
            scope = testScope
            wcKoinApp = koinApplication {
                modules(module {
                    single { JsonRpcSerializer(emptySet(), mapOf(REQUEST_METHOD to TestRpc::class), emptySet(), Moshi.Builder()) }
                    single { verifyRepository(testScope) }
                })
            }
            val relayMessages = MutableSharedFlow<Relay.Model.Call.Subscription.Request>()
            val interactor = relayInteractor(relayMessages)
            val resolveAttestationId = ResolveAttestationIdUseCase(VerifyClient(wcKoinApp, testScope), mockk(relaxed = true), VERIFY_URL)
            testScope.launch {
                interactor.clientSyncJsonRpc.collect { request -> resolveAttestationId(request, ORIGIN, onResolve = contexts::add) }
            }

            relayMessages.emit(relayRequest(attestation))
        }

        return contexts.single()
    }

    private fun relayInteractor(relayMessages: MutableSharedFlow<Relay.Model.Call.Subscription.Request>): RelayJsonRpcInteractor {
        val relay = mockk<RelayConnectionInterface> { every { subscriptionRequest } returns relayMessages }
        val keyManagementRepository = mockk<KeyManagementRepository> { every { getSymmetricKey(TOPIC) } returns SymmetricKey(SYM_KEY) }
        val jsonRpcHistory = mockk<JsonRpcHistory> { every { setRequest(any(), any(), any(), any(), any()) } returns true }

        return RelayJsonRpcInteractor(
            relay = relay,
            chaChaPolyCodec = ChaChaPolyCodec(keyManagementRepository),
            jsonRpcHistory = jsonRpcHistory,
            pushMessageStorage = mockk { every { arePushNotificationsEnabled } returns MutableStateFlow(false) },
            logger = mockk(relaxed = true),
            backoffStrategy = mockk()
        )
    }

    private fun verifyRepository(testScope: CoroutineScope): VerifyRepository {
        val jwtRepository = JWTRepository()
        val publicKey = jwtRepository.generateP256PublicKeyFromJWK(
            JWK(crv = "P-256", ext = true, keyOps = listOf("verify"), kty = "EC", x = JWK_X, y = JWK_Y)
        )
        val publicKeyStorage = mockk<VerifyPublicKeyStorageRepository> { coEvery { getPublicKey() } returns Pair(publicKey, Long.MAX_VALUE) }

        return VerifyRepository(verifyService, jwtRepository, Moshi.Builder().build(), publicKeyStorage, testScope)
    }

    private fun relayRequest(attestation: String?) = Relay.Model.Call.Subscription.Request(
        id = 1L,
        params = Relay.Model.Call.Subscription.Request.Params(
            subscriptionId = "subscriptionId",
            subscriptionData = Relay.Model.Call.Subscription.Request.Params.SubscriptionData(
                topic = TOPIC, message = RELAY_MESSAGE, publishedAt = 0L, attestation = attestation, tag = 1100
            )
        )
    )

    data class TestParams(val requiredNamespaces: Map<String, Any>) : ClientParams

    data class TestRpc(
        override val id: Long,
        override val jsonrpc: String,
        override val method: String,
        override val params: TestParams
    ) : JsonRpcClientSync<TestParams>

    private companion object {
        const val VERIFY_URL = "https://verify.test.url"
        const val SYM_KEY = "7f5a1c9e2b3d4f60718293a4b5c6d7e8f9011223344556677889900aabbccdd0"
        const val TOPIC = "90e7c9d064f9398dc3694edfdd4d845c017cee69cb6956072b63dd7c43cc3527"
        const val ORIGIN = "https://verify-test.example.com"

        // Public part of the ES256 key the attestations below are signed with
        const val JWK_X = "YHkaz7NpBKP-BtpO_MJ0nb9110weA4fL3YWiY1lVZXg"
        const val JWK_Y = "VxZ65KBs4QtvNs2dnqzNlFEncWzraAZjYvKaivVOQD4"

        const val REQUEST_ID = 1765363200000001L
        const val REQUEST_METHOD = "wc_sessionPropose"
        const val RELAY_MESSAGE =
            "AAECAwQFBgcICQoLDHrWXEttMeDae+GqTOFjOEMzJSv8MklFKWkzyFL5AOZLMQYCvz4zduKAjryFoaGiiU72f1fAmEaJRR2Dzmd97NSg+MmuYAP7Y3vYRXk5" +
                "vREeRNcVFRI1ZCtWy7QYwup6TdpA4R4b8dCPSOsF38gCNYbCkKEQjOAraJE81JEHupCmYYa4Nsx6vswQg4CCoRUbDc7dzx6QweBlF+cEFoGCj9R6eK/VQKOm" +
                "Rm6UZmJEuVFbRNMOPng6p3xusvETc9cHMznP4k6fSo7FN0P+ryB8Dq6G5i9MFaEYIAU4hoNSUO4HKjqIeogG2k+otIVrDysb1iNrgOlPMb8sDlQmuB5jcW+2" +
                "rBpibNb4lYVe3vPqckOhoeGYhz1puUSH4zyXHL+2WJa+g5ecpscTrwsvaXVDgME6qjREQNwNq/BdaiU0cmyc4rcGj29Hoq6O3yfHcgsN3ydTpfBpZztAncty" +
                "gpagDtWGCG5mL+/fMvaBiDPhjWQ1EnmKgY//jPkokRattxwYV4zIbxjflz2RSZW4PdQdIW6UX3spJmo0dKwKsR+dhnZvCsDzEi/kPbD2NxQqAcI6Vee8OE3u" +
                "7NawNKfggWbNxQ1incS7vmgl02TuDa7Elym1TTDwmsgojXJsL1dmHBhWexr7KLGXlBlhiO3h5IAquSvExgS9olFp8s9GQKHBL2lzAZrVruIyHUiE"

        // Hash of the decrypted message, used by the Verify v1 lookup
        const val DECRYPTED_ID = "4d185979a3bbfde1646075c84b10ea3a363342b75b1a2f3f702f0964cb3074cf"

        // The id claim is the hash of RELAY_MESSAGE
        const val VALID_ATTESTATION =
            "eyJhbGciOiJFUzI1NiIsInR5cCI6IkpXVCJ9.eyJpZCI6Ijk2YjdmNGFmOTYyYTkyZmEyYWEyODQxYmYwODEzZWFlZGNlYzA3NjY4OWMwNzVlNzU4YTg2OWU" +
                "zOGUzNjE1NGEiLCJvcmlnaW4iOiJodHRwczovL3ZlcmlmeS10ZXN0LmV4YW1wbGUuY29tIiwiaXNTY2FtIjpmYWxzZSwiaXNWZXJpZmllZCI6dHJ1ZSwiZXh" +
                "wIjo0MTAyNDQ0ODAwfQ.CQd_JsZZrAj7kwLJ0vJGi0Cv0KvJbCPlsk_ntCH4i13B5uTy8-68j4BPZsLAKAxPh2Z9L7tsWiRpfVq_TXd4Rg"
        const val SCAM_ATTESTATION =
            "eyJhbGciOiJFUzI1NiIsInR5cCI6IkpXVCJ9.eyJpZCI6Ijk2YjdmNGFmOTYyYTkyZmEyYWEyODQxYmYwODEzZWFlZGNlYzA3NjY4OWMwNzVlNzU4YTg2OWU" +
                "zOGUzNjE1NGEiLCJvcmlnaW4iOiJodHRwczovL3ZlcmlmeS10ZXN0LmV4YW1wbGUuY29tIiwiaXNTY2FtIjp0cnVlLCJpc1ZlcmlmaWVkIjpmYWxzZSwiZXh" +
                "wIjo0MTAyNDQ0ODAwfQ.qLriMTnrbucbXaAkE5zqVbwahkGmzQqQnGf6CV-z1qBYNnE8OEInZG4U8tSe90v92bpz58Wa5eksm41uDl4ifQ"

        // The id claim is DECRYPTED_ID
        const val ATTESTATION_BOUND_TO_DECRYPTED_MESSAGE =
            "eyJhbGciOiJFUzI1NiIsInR5cCI6IkpXVCJ9.eyJpZCI6IjRkMTg1OTc5YTNiYmZkZTE2NDYwNzVjODRiMTBlYTNhMzYzMzQyYjc1YjFhMmYzZjcwMmYwOTY" +
                "0Y2IzMDc0Y2YiLCJvcmlnaW4iOiJodHRwczovL3ZlcmlmeS10ZXN0LmV4YW1wbGUuY29tIiwiaXNTY2FtIjpmYWxzZSwiaXNWZXJpZmllZCI6dHJ1ZSwiZXh" +
                "wIjo0MTAyNDQ0ODAwfQ.KnpOTNWOIgMolfVrPLgQXiHUV9dPF8L-uL3ry_frqb5Dr2r4om2e_fzhmqe6SMt16fJvdEjVwYbM0C7ji_6JsA"
    }
}
