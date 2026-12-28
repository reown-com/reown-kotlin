package com.reown.sample.wallet.ui

sealed interface Web3WalletEvent

object NoAction : Web3WalletEvent, NotifyEvent

interface SignEvent : Web3WalletEvent {
    object SessionProposal : SignEvent
    object SessionAuthenticate : SignEvent
    data class SessionRequest(val arrayOfArgs: ArrayList<String?>, val numOfArgs: Int) : SignEvent
    data class Fulfilment(val isError: Boolean) : SignEvent
    data class ExpiredRequest(val id: Long) : SignEvent
    data class Disconnect(val topic: String?) : SignEvent
    data class ConnectionState(val isAvailable: Boolean) : SignEvent
}