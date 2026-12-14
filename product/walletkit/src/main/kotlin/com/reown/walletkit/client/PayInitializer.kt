@file:JvmSynthetic

package com.reown.walletkit.client

import com.walletconnect.pay.Pay
import com.walletconnect.pay.WalletConnectPay

/**
 * Initializes the WalletConnect Pay SDK on first use instead of in [WalletKit.initialize].
 *
 * Only the [WalletKit.Pay] payment calls reach this object. Wallets that never call them
 * leave the whole Pay SDK (and its uniffi bindings) unreachable, so R8 can remove it.
 * Keep it that way: nothing outside the Pay payment calls should reference this object
 * or [WalletConnectPay].
 */
internal object PayInitializer {

    /**
     * Initializes Pay once, if it is not initialized yet.
     *
     * @param isWalletKitInitialized whether [WalletKit.initialize] has been called
     * @param config builds the Pay config; only called when Pay must be initialized
     */
    @Synchronized
    fun ensureInitialized(isWalletKitInitialized: Boolean, config: () -> Pay.SdkConfig): Result<Unit> {
        // The app may have initialized Pay itself, before or without WalletKit.
        if (WalletConnectPay.isInitialized) return Result.success(Unit)

        if (!isWalletKitInitialized) {
            return Result.failure(IllegalStateException("WalletKit is not initialized. Call WalletKit.initialize() first."))
        }

        return try {
            WalletConnectPay.initialize(config())
            Result.success(Unit)
        } catch (e: Exception) {
            initializationFailure(e)
        } catch (e: LinkageError) {
            // The native library is missing, e.g. the app excluded libuniffi_yttrium_wcpay.so
            // but still calls WalletKit.Pay. Report it instead of crashing the app.
            initializationFailure(e)
        }
    }

    private fun initializationFailure(cause: Throwable): Result<Unit> =
        // Another caller (e.g. the app on another thread) may have won the race to initialize.
        if (WalletConnectPay.isInitialized) {
            Result.success(Unit)
        } else {
            Result.failure(IllegalStateException("WalletConnect Pay SDK initialization failed: ${cause.message}", cause))
        }
}
