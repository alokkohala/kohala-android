# KohalaMobile for Android (`ai.kohala:kohala-mobile`)

Official Kotlin client for the [Kohala](https://kohala.ai) **Mobile API**
(`mk_` bearer tokens). Coroutines-based, with the Lani chat stream exposed
as a cold `Flow`. Method names mirror the Swift `KohalaMobile` package
one-for-one so the two mobile SDKs stay in lockstep.

This is *not* a wrapper for the `pk_`-key `/api/v1` surface — use
`@kohala/sdk` or the `kohala` Python package for that. Mobile tokens are
available on **Business and Kohala Enterprise** accounts, are scoped to an
explicit route allowlist, and fail closed: revoking the token, downgrading
the plan, or deactivating the account cuts off access immediately
(`401`/`403`).

## Installation

Via [JitPack](https://jitpack.io/#alokkohala/kohala-android):

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}

// build.gradle.kts
dependencies {
    implementation("com.github.alokkohala:kohala-android:1.1.0")
}
```

A source zip with SHA-256 checksum is also available from
`https://kohala.ai/api/sdk/android/download` (release metadata at
`https://kohala.ai/api/sdk/releases`).

Plain JVM library — works in Android apps (minSdk 26+) and server-side
Kotlin alike. Dependencies: `kotlinx-coroutines-core` and
`kotlinx-serialization-json` only; HTTP uses stdlib `HttpURLConnection`
(swap in an OkHttp-backed `HttpTransport` if your app already ships OkHttp).

## Quick start

```kotlin
// Password login (mints a long-lived mk_ token — store it in the
// Android Keystore / EncryptedSharedPreferences; it is shown once):
val login = KohalaMobileClient.login(
    baseUrl = "https://kohala.ai",
    email = "you@example.com",
    password = "…",
    deviceName = "Pixel 9",
)

// …or exchange a scanned QR pairing code (accepts the full
// "kohala-pair:v1:<code>" payload or the bare code):
val paired = KohalaMobileClient.exchangePairingCode(
    baseUrl = "https://kohala.ai",
    code = scannedQrText,
)

val client = KohalaMobileClient("https://kohala.ai", login.token)

// Lani chat with attachments + streaming:
val att = client.uploadAttachment(pdfBytes, "report.pdf", "application/pdf")
client.sendMessage(conversationId, "Summarize this", listOf(att.id))
    .collect { event ->
        when (event) {
            is LaniStreamEvent.Text -> render(event.text)
            is LaniStreamEvent.Error -> showError(event.message)
            LaniStreamEvent.Done -> finishTurn()
            else -> {}
        }
    }

// Canvas approvals:
client.canvasApprovals()
client.decideApproval(id = 12, approve = true)

// Render a koan in a WebView (the two /render routes are the only ones
// that accept ?mobile_token= as a query parameter):
webView.loadUrl(client.koanRenderUrl("my-koan"))

// User-facing credit balance (1 credit = balance.tokensPerCredit raw
// tokens; same conversion as the web app). scope is "team" when the
// caller bills to a team wallet, else "personal":
val balance = client.creditBalance()
println("${balance.credits} of ${balance.monthlyAllocationCredits} credits")
```

## Error handling

Every non-2xx response throws a typed `KohalaMobileException` with
`status`, optional `code`, `message`, and — on attachment-send `400`s —
`badIds`. Convenience flags: `isAuthFailure` (401 → re-authenticate),
`isForbidden` (403 → route off the allowlist or plan downgraded),
`isRateLimited` (429).

## Building & testing in this workspace

This Replit workspace has no Gradle; the checked-in Gradle files are for
consumers and CI. Locally:

```bash
./scripts/test.sh    # compiles + runs the offline test suite (stubbed HTTP)
./scripts/build.sh   # produces build/kohala-mobile.jar
```

The scripts probe `/nix/store` for a JDK + Kotlin compiler and fetch the
two runtime jars from Maven Central into git-ignored `libs/`. The test
suite is a zero-dependency `main()` runner (no JUnit), so the same tests
also run under Gradle via `./gradlew check`.

## Publishing

Maven Central publishing is a maintainer-gated release step — see
`packages/README.md`.
