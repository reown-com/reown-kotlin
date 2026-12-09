package com.reown.r8check

import android.app.Application
import com.reown.android.Core
import com.reown.android.CoreClient
import com.reown.android.relay.ConnectionType
import com.reown.walletkit.client.Wallet
import com.reown.walletkit.client.WalletKit

// A wallet that uses WalletKit but not WalletConnect Pay. Never call WalletKit.Pay payment
// methods here: the R8 check relies on Pay being unreachable.
class R8CheckApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CoreClient.initialize(
            application = this,
            projectId = "r8check",
            metaData = Core.Model.AppMetaData("r8check", "r8check", "https://reown.com", emptyList(), "r8check://"),
            connectionType = ConnectionType.AUTOMATIC,
            onError = {}
        )
        WalletKit.initialize(Wallet.Params.Init(core = CoreClient), onError = {})
        // A plain string check: it must not pull in the Pay SDK.
        println(WalletKit.Pay.isPaymentLink("https://pay.walletconnect.com/pay_123"))
    }
}
