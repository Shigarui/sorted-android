package com.shigarui.sorted.storage

import android.accounts.Account
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import com.shigarui.sorted.AppLog
import com.shigarui.sorted.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One shared HTTP client for the cloud APIs (Google Drive, Dropbox, Microsoft Graph). */
object CloudHttp {
    val client: OkHttpClient by lazy {
        OkHttpClient.Builder().driveRouting()
            .connectionPool(ConnectionPool(8, 60, TimeUnit.SECONDS))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    val EMPTY = ByteArray(0).toRequestBody(null)
}

/** Pure OAuth helpers (PKCE + authorize URLs) so they can be unit-tested on the JVM. */
object OAuthUrls {
    const val REDIRECT_URI = "com.shigarui.sorted://oauth/onedrive"
    const val ONEDRIVE_SCOPES = "Files.ReadWrite.All User.Read offline_access"

    fun newVerifier(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(48).also { random.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun challenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** Dropbox "no redirect" flow: Dropbox shows a code that the user pastes back into Sorted. */
    fun dropboxAuthorize(appKey: String, challenge: String): String =
        "https://www.dropbox.com/oauth2/authorize?client_id=${enc(appKey.trim())}&response_type=code" +
            "&code_challenge=${enc(challenge)}&code_challenge_method=S256&token_access_type=offline"

    fun oneDriveAuthorize(clientId: String, challenge: String, state: String): String =
        "https://login.microsoftonline.com/common/oauth2/v2.0/authorize?client_id=${enc(clientId.trim())}" +
            "&response_type=code&redirect_uri=${enc(REDIRECT_URI)}&response_mode=query" +
            "&scope=${enc(ONEDRIVE_SCOPES)}&code_challenge=${enc(challenge)}&code_challenge_method=S256" +
            "&state=${enc(state)}&prompt=select_account"
}

/** An access token plus when it stops working. */
data class AccessToken(val value: String, val expiresAtMs: Long)

/** Caches an access token and refreshes it shortly before it expires, or after a 401. */
class TokenSource(private val rejected: suspend (String) -> Unit = {}, private val fetch: suspend () -> AccessToken) {
    private val lock = Mutex()
    @Volatile private var current: AccessToken? = null

    suspend fun get(): String = lock.withLock {
        val c = current
        if (c != null && System.currentTimeMillis() < c.expiresAtMs - 60_000L) return c.value
        fetch().also { current = it }.value
    }

    suspend fun invalidate(value: String? = null) = lock.withLock {
        if (value != null && current?.value != value) return@withLock
        val old = current
        current = null
        if (old != null) rejected(old.value)
    }
}

// ------------------------------------------------------------------ Dropbox + Microsoft token endpoints

object OAuthTokens {
    private suspend fun post(url: String, form: FormBody, what: String): JSONObject = withContext(Dispatchers.IO) {
        CloudHttp.client.newCall(Request.Builder().url(url).post(form).build()).executeCancellable().use { res ->
            val body = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val why = runCatching {
                    val o = JSONObject(body)
                    o.optString("error_description").ifEmpty { o.optString("error_summary") }.ifEmpty { o.optString("error") }
                }.getOrDefault("").ifEmpty { "HTTP ${res.code}" }
                throw IOException("$what: ${why.lineSequence().first()}")
            }
            JSONObject(body)
        }
    }

    private fun expiry(o: JSONObject) = System.currentTimeMillis() + o.optLong("expires_in", 3600L) * 1000L

    /** Returns the long-lived refresh token. */
    suspend fun dropboxExchange(appKey: String, code: String, verifier: String): String {
        val o = post(
            "https://api.dropboxapi.com/oauth2/token",
            FormBody.Builder().add("code", code.trim()).add("grant_type", "authorization_code")
                .add("code_verifier", verifier).add("client_id", appKey.trim()).build(),
            "Dropbox sign-in",
        )
        return o.optString("refresh_token").ifEmpty { throw IOException("Dropbox didn't return a refresh token") }
    }

    suspend fun dropboxRefresh(appKey: String, refreshToken: String): AccessToken {
        val o = post(
            "https://api.dropboxapi.com/oauth2/token",
            FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refreshToken)
                .add("client_id", appKey.trim()).build(),
            "Dropbox sign-in expired (sign in again in Settings → Connections)",
        )
        return AccessToken(o.getString("access_token"), expiry(o))
    }

    /** Returns (access token, refresh token). */
    suspend fun oneDriveExchange(clientId: String, code: String, verifier: String): Pair<AccessToken, String> {
        val o = post(
            "https://login.microsoftonline.com/common/oauth2/v2.0/token",
            FormBody.Builder().add("client_id", clientId.trim()).add("grant_type", "authorization_code")
                .add("code", code).add("redirect_uri", OAuthUrls.REDIRECT_URI).add("code_verifier", verifier)
                .add("scope", OAuthUrls.ONEDRIVE_SCOPES).build(),
            "Microsoft sign-in",
        )
        val refresh = o.optString("refresh_token").ifEmpty { throw IOException("Microsoft didn't return a refresh token") }
        return AccessToken(o.getString("access_token"), expiry(o)) to refresh
    }

    /** Microsoft rotates refresh tokens: [onNewRefresh] receives the replacement to store. */
    suspend fun oneDriveRefresh(clientId: String, refreshToken: String, onNewRefresh: (String) -> Unit): AccessToken {
        val o = post(
            "https://login.microsoftonline.com/common/oauth2/v2.0/token",
            FormBody.Builder().add("client_id", clientId.trim()).add("grant_type", "refresh_token")
                .add("refresh_token", refreshToken).add("scope", OAuthUrls.ONEDRIVE_SCOPES).build(),
            "Microsoft sign-in expired (sign in again in Settings → Connections)",
        )
        o.optString("refresh_token").takeIf { it.isNotEmpty() && it != refreshToken }?.let(onNewRefresh)
        return AccessToken(o.getString("access_token"), expiry(o))
    }
}

// ------------------------------------------------------------------ browser redirect (OneDrive)

data class OAuthRedirect(val code: String?, val state: String?, val error: String?)

/** Holds the in-flight browser sign-in and delivers the redirect back to the open dialog. */
object OAuthBridge {
    @Volatile var pendingVerifier: String = ""
    @Volatile var pendingState: String = ""
    private val _results = MutableStateFlow<OAuthRedirect?>(null)
    val results: StateFlow<OAuthRedirect?> = _results

    fun begin(): Pair<String, String> {
        pendingVerifier = OAuthUrls.newVerifier()
        pendingState = OAuthUrls.newVerifier().take(16)
        _results.value = null
        return pendingVerifier to pendingState
    }

    fun deliver(uri: Uri) {
        if (pendingState.isBlank() || pendingVerifier.isBlank() || uri.getQueryParameter("state") != pendingState || _results.value != null) return
        _results.value = OAuthRedirect(
            code = uri.getQueryParameter("code"),
            state = uri.getQueryParameter("state"),
            error = uri.getQueryParameter("error_description") ?: uri.getQueryParameter("error"),
        )
    }

    fun cancel() { pendingState = ""; pendingVerifier = ""; consume() }

    fun consume() {
        _results.value = null
    }

    fun openBrowser(ctx: Context, url: String) {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Receives `com.shigarui.sorted://oauth/...` from the browser, hands it to [OAuthBridge], and returns to Sorted. */
class OAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.data?.let { OAuthBridge.deliver(it) }
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}

// ------------------------------------------------------------------ Google Drive (Play Services)

object GoogleDriveAuth {
    private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive"

    fun request(email: String?): AuthorizationRequest {
        val b = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_SCOPE)))
        if (!email.isNullOrBlank()) b.setAccount(Account(email, "com.google"))
        return b.build()
    }

    suspend fun authorize(ctx: Context, email: String?): AuthorizationResult =
        Identity.getAuthorizationClient(ctx).authorize(request(email)).await()

    suspend fun clearRejectedToken(ctx: Context, token: String) {
        val request = com.google.android.gms.auth.api.identity.ClearTokenRequest.builder().setToken(token).build()
        Identity.getAuthorizationClient(ctx).clearToken(request).await()
    }

    fun resultFromIntent(ctx: Context, data: Intent?): AuthorizationResult =
        Identity.getAuthorizationClient(ctx).getAuthorizationResultFromIntent(data)

    /** Token without any screen; asks the user to sign in again from Settings if Google needs consent. */
    suspend fun silentToken(ctx: Context, email: String): AccessToken {
        val r = try {
            authorize(ctx, email)
        } catch (e: Exception) {
            AppLog.w("GDrive", "Authorization failed: ${e.message}")
            throw IOException("Google sign-in failed: ${e.message}", e)
        }
        if (r.hasResolution()) throw IOException("Google needs you to sign in again: Settings → Connections → edit → Sign in with Google")
        val token = r.accessToken ?: throw IOException("Google didn't return an access token")
        // Play Services refreshes these itself; re-ask well before the usual hour is up.
        return AccessToken(token, System.currentTimeMillis() + 45 * 60_000L)
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { cont.resume(it) }
        addOnFailureListener { cont.resumeWithException(it) }
        addOnCanceledListener { cont.cancel() }
    }
}
