# **WalletKit - Kotlin**

Kotlin implementation of WalletKit for Android applications.

![Maven Central](https://img.shields.io/maven-central/v/com.walletconnect/web3wallet)

## Requirements

* Android min SDK 23
* Java 11

## Documentation and usage
* [WalletKit installation](https://docs.walletconnect.com/2.0/kotlin/web3wallet/installation)
* [WalletKit usage](https://docs.walletconnect.com/2.0/kotlin/web3wallet/wallet-usage)

## Installation

root/build.gradle.kts:

```gradle
allprojects {
 repositories {
    mavenCentral()
    maven { url "https://jitpack.io" }
 }
}
```

app/build.gradle.kts

```gradle
implementation(platform("com.reown:android-bom:{BOM version}"))
implementation("com.reown:android-core")
implementation("com.reown:walletkit")
```
## WalletConnect Pay

WalletKit includes the WalletConnect Pay SDK and initializes it lazily, on the first `WalletKit.Pay` call
(`getPaymentOptions`, `getRequiredPaymentActions`, `confirmPayment` or `isInitialized`). If that
initialization fails, the call returns `Result.failure` (or `isInitialized` returns `false`).
`WalletKit.Pay.isPaymentLink` is a plain string check and never initializes Pay.

### Not using Pay

If your wallet never calls `WalletKit.Pay`, R8 removes the Pay SDK's Kotlin code and its bindings from
minified builds automatically. R8 can't remove native libraries, so to also drop the Pay native library
(about 2 MB per ABI), exclude it in your app's `build.gradle.kts`:

```kotlin
android {
    packaging {
        jniLibs.excludes += "**/libuniffi_yttrium_wcpay.so"
    }
}
```

Only do this if the app never calls `WalletKit.Pay` payment methods: with the library excluded,
those calls return `Result.failure` instead of working.
