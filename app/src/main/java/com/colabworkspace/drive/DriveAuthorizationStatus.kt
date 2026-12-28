package com.colabworkspace.drive

/** Public status numbers only: never include Google's raw response or token. */
object DriveAuthorizationStatus {
    fun retryRequest(code: Int?, alreadyRetried: Boolean): Boolean = code == 8 && !alreadyRetried

    fun message(code: Int?, cancelled: Boolean = false): String = when (code) {
        8 -> "Google Play services reported an internal error (status 8). Try Choose Google account, or update Google Play services and retry. You can also upload via the Drive app."
        10 -> "Google authorization error 10 (developer error). Register the app package and installed signing SHA-1 in an Android OAuth client and enable Drive API."
        7 -> "Google authorization error 7 (network). Check your connection and retry."
        4 -> "Google authorization error 4 (sign-in required). Sign in to a Google account on this phone and retry."
        16 -> "Google consent was cancelled or denied (status 16). Retry and approve Drive access, or use the Drive app/picker."
        17 -> "Google authorization error 17 (API unavailable). Update Google Play services and verify OAuth configuration."
        null -> if (cancelled)
            "Google returned no authorization result. Consent may have been cancelled or Google may have rejected the OAuth setup. Check the app registration below, or use Drive directly."
        else "Google authorization failed without a status. Check Play services and OAuth setup."
        else -> "Google authorization failed (status $code). Try choosing your account again."
    }
}
