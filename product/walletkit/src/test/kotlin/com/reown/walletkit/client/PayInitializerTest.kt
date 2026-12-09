package com.reown.walletkit.client

import com.walletconnect.pay.Pay
import com.walletconnect.pay.WalletConnectPay
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class PayInitializerTest {
    private val config = Pay.SdkConfig(appId = "projectId", packageName = "com.example.wallet", clientId = "clientId")
    private val payInitialized = AtomicBoolean(false)
    private val initializeCalls = AtomicInteger(0)

    @Before
    fun setUp() {
        mockkObject(WalletConnectPay)
        every { WalletConnectPay.isInitialized } answers { payInitialized.get() }
        every { WalletConnectPay.initialize(any()) } answers {
            initializeCalls.incrementAndGet()
            check(!payInitialized.getAndSet(true)) { "WalletConnectPay is already initialized" }
        }
    }

    @After
    fun tearDown() {
        unmockkObject(WalletConnectPay)
    }

    @Test
    fun `should initialize Pay on first call`() {
        val result = PayInitializer.ensureInitialized(isWalletKitInitialized = true) { config }

        assertTrue(result.isSuccess)
        verify(exactly = 1) { WalletConnectPay.initialize(config) }
    }

    @Test
    fun `should initialize Pay only once across calls`() {
        repeat(3) { PayInitializer.ensureInitialized(isWalletKitInitialized = true) { config } }

        assertEquals(1, initializeCalls.get())
    }

    @Test
    fun `should fail without initializing Pay when WalletKit is not initialized`() {
        var configBuilt = false

        val result = PayInitializer.ensureInitialized(isWalletKitInitialized = false) { configBuilt = true; config }

        assertTrue(result.isFailure)
        assertFalse(configBuilt)
        verify(exactly = 0) { WalletConnectPay.initialize(any()) }
    }

    @Test
    fun `should succeed when the app already initialized Pay itself`() {
        payInitialized.set(true)

        val result = PayInitializer.ensureInitialized(isWalletKitInitialized = false) { config }

        assertTrue(result.isSuccess)
        verify(exactly = 0) { WalletConnectPay.initialize(any()) }
    }

    @Test
    fun `should succeed when another caller initialized Pay during the race`() {
        every { WalletConnectPay.initialize(any()) } answers {
            payInitialized.set(true)
            throw IllegalStateException("WalletConnectPay is already initialized")
        }

        val result = PayInitializer.ensureInitialized(isWalletKitInitialized = true) { config }

        assertTrue(result.isSuccess)
    }

    @Test
    fun `should return failure when Pay initialization throws`() {
        every { WalletConnectPay.initialize(any()) } throws RuntimeException("boom")

        val result = PayInitializer.ensureInitialized(isWalletKitInitialized = true) { config }

        assertTrue(result.isFailure)
        assertEquals("WalletConnect Pay SDK initialization failed: boom", result.exceptionOrNull()?.message)
    }

    @Test
    fun `should return failure instead of crashing when the native library is missing`() {
        every { WalletConnectPay.initialize(any()) } throws UnsatisfiedLinkError("libuniffi_yttrium_wcpay.so not found")

        val result = PayInitializer.ensureInitialized(isWalletKitInitialized = true) { config }

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.cause is UnsatisfiedLinkError)
    }

    @Test
    fun `should initialize Pay once when called concurrently`() {
        val threads = 8
        val executor = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val results = (1..threads).map {
            executor.submit<Result<Unit>> {
                start.await()
                PayInitializer.ensureInitialized(isWalletKitInitialized = true) { config }
            }
        }

        start.countDown()
        val allSucceeded = results.all { it.get(5, TimeUnit.SECONDS).isSuccess }
        executor.shutdown()

        assertTrue(allSucceeded)
        assertEquals(1, initializeCalls.get())
    }
}
