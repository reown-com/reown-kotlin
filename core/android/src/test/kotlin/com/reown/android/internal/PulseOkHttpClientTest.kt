package com.reown.android.internal

import com.reown.android.internal.common.di.pulseOkHttpClient
import okhttp3.OkHttpClient
import org.junit.Assert.assertFalse
import org.junit.Test

class PulseOkHttpClientTest {

    @Test
    fun `pulse client should not silently retry requests`() {
        val baseClient = OkHttpClient.Builder().retryOnConnectionFailure(true).build()

        assertFalse(pulseOkHttpClient(baseClient).retryOnConnectionFailure)
    }
}
