# AGENTS.md

This file provides guidance to AI coding agents when working with code in this repository.

## AI Skills

When writing or modifying Kotlin code in this repository, use the **kotlin-coding** skill located at:
- `.claude/skills/kotlin-coding/SKILL.md` - Core patterns and validation checklist
- `.claude/skills/kotlin-coding/REFERENCE.md` - Extended patterns and examples

These skills encode project-specific conventions including use case patterns, Koin DI setup, coroutines usage, and data modeling.

## Project Overview

**reown-kotlin** is the official Kotlin/Android SDK for WalletConnect and Reown protocols. It enables:

- **Wallets**: Session management, transaction signing, push notifications
- **dApps**: Wallet connections, session requests, blockchain interactions
- **Payments**: Crypto payment links via WalletConnect Pay

**Tech Stack:**
- Kotlin 2.2.0, JVM 11, Min SDK 23, Target SDK 35
- Koin (DI), Moshi + KSP (JSON), SQLDelight (DB)
- Retrofit + OkHttp (HTTP), Scarlet (WebSocket)
- Coroutines 1.10.2, Jetpack Compose (UI)

**License:** WalletConnect Community License

## Repository Structure

```
reown-kotlin/
├── foundation/              # Pure Kotlin/JVM - crypto, JWT, HTTP utilities
├── core/
│   ├── android/             # Android core - relay, pairing, verification
│   ├── modal/               # Shared modal UI components
│   └── bom/                 # Bill of Materials for version management
├── protocol/
│   ├── sign/                # WalletConnect Sign protocol implementation
│   └── notify/              # Notification protocol implementation
├── product/
│   ├── walletkit/           # High-level wallet SDK
│   ├── appkit/              # High-level dApp SDK with Compose UI
│   ├── pay/                 # Payment SDK (standalone, uses Rust/UniFFI)
│   └── pos/                 # Point of Sale application
├── sample/
│   ├── wallet/              # Wallet reference implementation
│   ├── dapp/                # dApp reference implementation
│   ├── modal/               # Modal integration example
│   └── pos/                 # POS example
├── buildSrc/                # Custom Gradle plugins and build logic
├── gradle/
│   ├── libs.versions.toml   # Version catalog (dependencies)
│   ├── proguard-rules/      # ProGuard configurations
│   └── consumer-rules/      # Consumer ProGuard rules
├── .claude/skills/          # AI agent skills for this project
└── docs/                    # Documentation files
```

## Key Commands

### Build Commands

```bash
# Build all modules
./gradlew build

# Build specific module
./gradlew :core:android:build
./gradlew :protocol:sign:build
./gradlew :product:walletkit:build

# Clean build
./gradlew clean
```

### Testing

```bash
# Run all unit tests
./gradlew test

# Run unit tests for specific module
./gradlew :protocol:sign:testDebugUnitTest

# Run single test class
./gradlew :protocol:sign:testDebugUnitTest --tests "com.reown.sign.SomeTest"

# Run single test method
./gradlew :protocol:sign:testDebugUnitTest --tests "com.reown.sign.SomeTest.testMethod"

# Run instrumented tests (requires emulator/device)
./gradlew connectedAndroidTest
```

### E2E Tests (Maestro)

The wallet sample has Maestro-based E2E tests for the WalletConnect Pay flow.

**Prerequisites:**
- [Maestro CLI](https://maestro.mobile.dev/) installed
- Android emulator running
- Wallet app built with `ENABLE_TEST_MODE=true` and `TEST_WALLET_PRIVATE_KEY` set (forces the funded test wallet account)

**Setup:**

```bash
# 1. Download test flows from WalletConnect/actions repo
./scripts/setup-maestro-pay-tests.sh

# 2. Create .env.maestro from the example and fill in merchant credentials
cp .env.maestro.example .env.maestro

# 3. Build and install the wallet app with test mode enabled
ENABLE_TEST_MODE=true TEST_WALLET_PRIVATE_KEY=<key> ./gradlew :sample:wallet:assembleDebug
adb install sample/wallet/build/outputs/apk/debug/*.apk
```

**Running tests:**

```bash
# Run all Pay E2E tests
APP_ID=com.reown.sample.wallet.debug ./scripts/run-maestro-pay-tests.sh

# Run a specific test file
maestro test --env APP_ID=com.reown.sample.wallet.debug --env DEEPLINK_PREFIX='kotlin-web3wallet://wc?uri=' .maestro/pay_single_option_nokyc.yaml
```

**Payment link delivery:** The flows don't scan QR codes or type URLs. After launching the wallet they open `<DEEPLINK_PREFIX><url-encoded payment link>` with Maestro `openLink`. For this wallet the prefix is `kotlin-web3wallet://wc?uri=` (the `run-maestro-pay-tests.sh` default and what CI passes). `Web3WalletViewModel.pair()` URL-decodes the `uri` param and routes payment links to the Pay flow.

**`ENABLE_TEST_MODE`:** This env var makes the wallet use the `TEST_WALLET_PRIVATE_KEY` account (the funded E2E wallet) instead of a generated one. It defaults to `false` for all builds (debug, internal, release). Only CI E2E builds and local test runs should set it to `true`.

**USDT-on-Polygon Permit2 flow (`pay_usdt_polygon`):** USDT on Polygon is a plain ERC-20 (no EIP-3009/2612), so WC Pay uses the [Permit2](https://github.com/Uniswap/permit2) path — the wallet sends an `approve` (allowance) tx **and then** the payment tx. The flow best-effort observes the approve step via the `pay-loading-setup-note` testID, then asserts the success screen. It selects the option by its stable `pay-option-{assetSymbol}-{networkName}` testID (e.g. `pay-option-usdt-polygon`), which is additive to the order-dependent `pay-option-{index}`. (USDT on Arbitrum is EIP-3009 / signature-based and never needs an on-chain approve — Polygon is used precisely because it does.)

After the suite, `ci_e2e_pay_tests.yml` calls the shared `WalletConnect/actions/maestro/permit2-reset` action to reset the USDT Permit2 allowance back to 0 so each run re-exercises `approve` (it signs a tx, so it's a Node step, not a Maestro `runScript`; the key goes via env, never the CLI). `e2e_balance_check.yml` also monitors USDT + POL (gas) on Polygon and pings the faucet bot on Slack when low. The test wallet must hold USDT **and** a little POL (gas) on Polygon.

**CI test wallet:** CI doesn't store a private key. `.github/actions/derive-e2e-wallet` derives this repo's account (`m/44'/60'/0'/0/3`) from the `TEST_WALLET_MNEMONIC` secret, which the other SDK repos share. Each repo/leg has its own index, so no other repo's Permit2 reset or nonce races with this suite. The derived key is passed to the build as `TEST_WALLET_PRIVATE_KEY`, and the job fails if the address doesn't match the `TEST_WALLET_ADDRESS_ANDROID` repo variable. The job runs in the `e2e-wallet-kotlin` concurrency group, so runs from different refs queue instead of paying from the wallet at the same time. To set or rotate the wallet (keep `--mnemonic-index` in sync with `index` in `ci_e2e_pay_tests.yml`):

```bash
gh secret set TEST_WALLET_MNEMONIC -R reown-com/reown-kotlin < mnemonic.txt
gh variable set TEST_WALLET_ADDRESS_ANDROID -R reown-com/reown-kotlin \
  --body "$(cast wallet address --mnemonic mnemonic.txt --mnemonic-index 3)"
```

A new address must be funded (Base USDC, Optimism USDC, Polygon USDT and POL, with each token under $9.99) and must submit Pay's compliance details form once, or the no-KYC flows fail. Faucet requests run in the `e2e-faucet-requests` concurrency group with a cooldown, because the faucet bot drops a same-chain request that arrives before its previous send is mined.

**Retry and artifacts:** The CI leg runs `.github/scripts/maestro/maestro-android.sh`, which installs and smoke-checks the APK, then calls `maestro-suite.sh`. If any flow fails, the suite re-runs only the flows that the JUnit report marks as failed, once. `pay-e2e-debug-artifacts` holds the recordings, JUnit reports, the Maestro console log and a filtered logcat (plus the events and crash buffers). The full logcat (`pay-e2e-full-logcat`) is uploaded only when the job fails.

### Code Quality

```bash
# Run lint
./gradlew lint

# Generate coverage report (JaCoCo)
./gradlew jacocoTestReport
```

### Sample Apps

```bash
# Build sample apps
./gradlew :sample:wallet:assembleDebug
./gradlew :sample:dapp:assembleDebug
./gradlew :sample:modal:assembleDebug
./gradlew :sample:pos:assembleDebug
```

Sample apps auto-generate mock `google-services.json` and `secrets.properties` files on first build if they are missing, so no manual setup is needed for debug builds.

## Architecture Overview

### Layer Structure

The SDK follows a four-layer architecture where each layer depends only on layers below it:

```
┌─────────────────────────────────────────────────────────┐
│  PRODUCT LAYER                                          │
│  product/walletkit/  - High-level wallet SDK            │
│  product/appkit/     - High-level dApp SDK (Compose UI) │
│  product/pay/        - Payment integration (standalone) │
│  product/pos/        - Point of Sale                    │
├─────────────────────────────────────────────────────────┤
│  PROTOCOL LAYER                                         │
│  protocol/sign/      - WalletConnect Sign protocol      │
│  protocol/notify/    - Notification protocol            │
├─────────────────────────────────────────────────────────┤
│  CORE LAYER                                             │
│  core/android/       - Android core (relay, pairing)    │
│  core/modal/         - Shared modal UI components       │
│  core/bom/           - Bill of Materials                │
├─────────────────────────────────────────────────────────┤
│  FOUNDATION LAYER                                       │
│  foundation/         - Pure Kotlin/JVM (crypto, JWT)    │
└─────────────────────────────────────────────────────────┘
```

### Key Architectural Patterns

**Singleton with Delegation**: Public SDKs expose singleton objects that delegate to internal protocol implementations:
```kotlin
object SignClient : SignInterface by SignProtocol.instance
object CoreClient : CoreInterface by CoreProtocol.instance
object WalletKit : WalletInterface by WalletKitProtocol.instance
```

**Delegate Pattern**: Event-driven callbacks through delegate interfaces:
- `CoreDelegate` for core events
- `SignClient.WalletDelegate` for wallet-side sign events
- `SignClient.DappDelegate` for dApp-side sign events

**Dependency Injection (Koin)**: Modular DI with functional DSL:
```kotlin
fun featureModule() = module {
    includes(coreModule())
    single<UseCaseInterface> { UseCase(get(), get()) }
}
```

**Use Case Pattern**: Single-responsibility business logic:
```kotlin
internal class FeatureUseCase(...) : FeatureUseCaseInterface {
    override suspend fun execute(): Result<T> = supervisorScope {
        runCatching { ... }
    }
}
```

**Repository Pattern**: SQLDelight-backed repositories for persistence (sessions, proposals, notifications).

### Database Schema

SQLDelight databases with compile-time schema verification:
- `AndroidCoreDatabase` in core/android
- `SignDatabase` in protocol/sign
- `NotifyDatabase` in protocol/notify

Migrations are strictly validated. Schema files are in `src/main/sqldelight/`.

### Key Entry Points

- `CoreClient.initialize()` - Initialize core relay connection
- `SignClient.initialize()` - Initialize Sign protocol
- `WalletKit.initialize()` - Initialize wallet SDK (wraps Sign)
- `AppKit.initialize()` - Initialize dApp SDK (wraps Sign)
- `WalletConnectPay.initialize()` - Initialize payment SDK (standalone)

## Development Notes

### Coding Conventions

- **Visibility**: Use `internal` by default for SDK internals
- **JVM Interop**: Add `@file:JvmSynthetic` to hide Kotlin-only APIs from Java
- **Async**: Use `supervisorScope` + `runCatching` in use cases
- **State**: Private `_mutableState` → public `state.asStateFlow()`
- **Naming**: `*UseCase`, `*Repository`, `*DTO`, `*DO` suffixes
- **DI Tags**: Use enum-based qualifiers (e.g., `SignDITags.HTTP_CLIENT`)
- **Icons/Assets**: Use XML vector drawables in `res/drawable/` for all icons and graphics. Never define icons as inline `ImageVector.Builder` code in Kotlin. Load drawables via `painterResource(R.drawable.*)` in Compose.

### Testing Conventions

- **Framework**: JUnit 4, Mockk, Robolectric
- **Coroutines**: Use `StandardTestDispatcher` + `runTest` + `advanceUntilIdle()`
- **Naming**: Backtick test names: `` `should return success when valid` ``

### Lint Configuration

- Lint errors abort the build (`abortOnError = true`)
- Warnings are ignored (`ignoreWarnings = true`)
- No ktlint/detekt - uses Android Lint only

### Important Constraints

- Min SDK: 23 (POS module requires 29)
- Target SDK: 35
- Kotlin: 2.2.0
- JVM Target: 11
- Compose Compiler: 1.6.0

## Versioning and Publishing

### Version Management

Versions are centralized in `buildSrc/src/main/kotlin/Versions.kt`:

```kotlin
const val BOM_VERSION = "1.5.2"
const val FOUNDATION_VERSION = "1.5.2"
const val CORE_VERSION = "1.5.2"
const val SIGN_VERSION = "1.5.2"
// ... all modules share the same version
```

Version catalog for dependencies: `gradle/libs.versions.toml`

### Publishing to Maven Central

**Repository**: Maven Central via Sonatype OSSRH

**Artifacts published**:
| Module | Group | Artifact ID |
|--------|-------|-------------|
| Foundation | com.reown | foundation |
| Core | com.reown | android-core |
| Sign | com.reown | sign |
| Notify | com.reown | notify |
| WalletKit | com.reown | walletkit |
| AppKit | com.reown | appkit |
| Modal Core | com.reown | modal-core |
| BOM | com.reown | android-bom |

**Publishing commands**:
CI runs these on every push to `master` (`.github/workflows/ci_release_artifacts.yml`); you normally don't run them yourself.

```bash
# Build and publish every SDK to Maven Local
./gradlew releaseAllSDKs -Ptype=local

# Publish to Sonatype staging (skips modules whose version is already on Maven Central)
./gradlew releaseAllSDKs -Ptype=sonatype

# Upload the open staging repositories to the Central Portal
./gradlew closeAndReleaseMultipleRepositories
```

**Required environment variables**:
- `CENTRAL_PORTAL_USERNAME` - Sonatype username
- `CENTRAL_PORTAL_PASSWORD` - Sonatype password
- `SIGNING_KEY_ID` - GPG key ID
- `SIGNING_KEY` - GPG private key (armored)
- `SIGNING_PASSWORD` - GPG key passphrase

**Publication includes**:
- Release AAR/JAR
- Sources JAR (`sourcesJar`)
- Javadoc JAR (`javadocJar` via Dokka)
- POM with license, developer, and SCM information

### Version Bumping Workflow

1. Update versions in `buildSrc/src/main/kotlin/Versions.kt`. Bump every module that changed since the last release, including `PAY_VERSION` and `POS_VERSION`: modules whose version is already on Maven Central are skipped, so an unbumped module ships nothing new.
2. Commit with message `chore: bump version to X.Y.Z` and merge it into `develop`.
3. Open a PR from `develop` to `master` named `BOM_X.Y.Z` and merge it with **"Create a merge commit"**, not squash. A squash leaves `master` out of `develop`'s history and the next release PR conflicts.
4. The push to `master` runs `ci_release_artifacts.yml`: it publishes the SDKs to Maven Central, then `ci_github_release.yml` creates the `BOM_X.Y.Z` tag and GitHub Release, dispatches the release sample builds (`ci_release_sample.yml`) and posts to Slack.
5. Don't create the tag or release by hand. If the artifacts were published but a later job failed, use "Re-run failed jobs" on that run, or run `ci_github_release.yml` with the version.

## WalletConnectPay Module

### Overview

`WalletConnectPay` is a standalone payment SDK in `product/pay/` that enables crypto payments via payment links. It uses a Rust backend via UniFFI bindings (`yttrium-wcpay`). Unlike other SDKs, it has no dependencies on Core, Sign, or WalletKit.

**Key files:**
- `product/pay/src/main/java/com/walletconnect/pay/WalletConnectPay.kt` - Main SDK singleton
- `product/pay/src/main/java/com/walletconnect/pay/Pay.kt` - Data models
- `product/pay/src/main/java/com/walletconnect/pay/Mappers.kt` - UniFFI type mappings

### Payment Flow

```
1. getPaymentOptions(paymentLink, accounts)
   → Returns: merchant info, payment options, optional data collection fields

2. [If collectDataAction exists] Collect user data (TEXT/DATE fields)

3. getRequiredPaymentActions(paymentId, optionId)
   → Returns: list of WalletRpcAction to sign (eth_signTypedData_v4, personal_sign)

4. Sign each action with wallet's private key

5. confirmPayment(paymentId, optionId, data, collectedData)
   → Returns: PaymentStatus (SUCCEEDED, PROCESSING, FAILED, EXPIRED)
```

### Public API

```kotlin
object WalletConnectPay {
    fun initialize(config: Pay.SdkConfig)
    val isInitialized: Boolean

    suspend fun getPaymentOptions(
        paymentLink: String,
        accounts: List<String>  // CAIP-10 format: "eip155:1:0x..."
    ): Result<Pay.PaymentOptionsResponse>

    suspend fun getRequiredPaymentActions(
        paymentId: String,
        optionId: String
    ): Result<List<Pay.RequiredAction>>

    suspend fun confirmPayment(
        paymentId: String,
        optionId: String,
        signatures: List<String> = emptyList(),  // deprecated alias for data
        collectedData: List<Pay.CollectDataFieldResult>? = null,
        data: List<String>? = null  // plain strings or JSON-encoded objects (e.g. TRON); falls back to signatures
    ): Result<Pay.ConfirmPaymentResponse>

    fun shutdown()
}
```

### Sample Implementation

See `sample/wallet/src/main/kotlin/com/reown/sample/wallet/`:
- `PaymentViewModel.kt` - Complete payment flow with StateFlow
- `PaymentRoute.kt` - Jetpack Compose UI

## Wallet Sample Design System

When writing or modifying UI code in the wallet sample (`sample/wallet/`), you **must** use the design token system defined in `sample/common/src/main/kotlin/com/reown/sample/common/ui/theme/`. **Never hardcode colors, spacing, border radius, or font styles.**

### How to access tokens

All tokens are available via the `WCTheme` object inside any `@Composable` function:

```kotlin
val colors = WCTheme.colors         // WCColors - semantic light/dark colors
val typography = WCTheme.typography  // WCTypography - KH Teka font styles
val spacing = WCTheme.spacing       // WCSpacing - spacing scale (0dp–64dp)
val borderRadius = WCTheme.borderRadius // WCBorderRadius - radius scale + pre-built shapes
```

### Rules

- **Colors**: Use `WCTheme.colors.*` (e.g., `WCTheme.colors.bgPrimary`, `WCTheme.colors.textSecondary`). Never use `Color(0xFF...)` inline.
- **Spacing/Padding**: Use `WCTheme.spacing.*` (e.g., `WCTheme.spacing.spacing4` for 16dp). Never use raw `16.dp`.
- **Border radius**: Use `WCTheme.borderRadius.*` (e.g., `WCTheme.borderRadius.radius4` for 16dp) or pre-built shapes (`WCTheme.borderRadius.shapeLarge`). Never use `RoundedCornerShape(16.dp)`.
- **Typography**: Use `WCTheme.typography.*` (e.g., `WCTheme.typography.bodyLgMedium`). Never define inline `TextStyle(fontSize = 16.sp, ...)`.
- **Font**: The custom font is KH Teka (Regular/Medium). It is already set as `defaultFontFamily` in Material Typography and in all `WCTypography` styles.

### Token files

| File | Contents |
|------|----------|
| `WCColors.kt` | `WCColors` data class, `LightWCColors`, `DarkWCColors`, `LocalWCColors` |
| `Spacing.kt` | `WCSpacing` object with `spacing0`–`spacing13` |
| `BorderRadius.kt` | `WCBorderRadius` object with `radius0`–`radius13`, `radiusFull`, pre-built shapes |
| `Type.kt` | `KhTekaFontFamily`, `WCTypography` data class, `DefaultWCTypography`, `LocalWCTypography` |
| `Theme.kt` | `WCSampleAppTheme`, `WCTheme` accessor object, `CompositionLocalProvider` setup |
| `Color.kt` | Legacy colors (deprecated, kept for backward compat) |

## Pull Requests

- Opening a PR or refreshing its description: `/pr-handoff` (`.claude/skills/pr-handoff/`), which writes the agent blocks through `/visual-recap`.
- `Why`, `Decisions`, `Worth looking at` and the Breaking change checkbox in `.github/pull_request_template.md` are author-owned. Never write them unless the author supplies or approves the exact text in the current conversation.
