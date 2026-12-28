package me.shedaniel.nicochannel.core.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import me.shedaniel.nicochannel.core.model.TelemetryCategory
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val CLIENT_ID = "0z6iwg5G4M7Ir4mpx8iAM6jAtw8XEZJo"
internal const val REDIRECT = "https://nicochannel.jp/login/login-redirect"

class Auth0PkceHelper(
    private val client: OkHttpClient = networkHttpClient(),
    private val baseUrl: String = "https://auth.nicochannel.jp",
) {
    class Authorization(val url: String, val verifier: String, val state: String)

    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    fun verifier(): String = encoder.encodeToString(ByteArray(32).also(random::nextBytes))
    fun challenge(verifier: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

    fun authorize(): Authorization {
        val state = verifier()
        val verifier = verifier()
        val url = baseUrl.toHttpUrl().newBuilder().addPathSegment("authorize")
            .addQueryParameter("client_id", CLIENT_ID)
            .addQueryParameter("redirect_uri", REDIRECT)
            .addQueryParameter("audience", "api.nicochannel.jp")
            .addQueryParameter("scope", "openid profile email offline_access")
            .addQueryParameter("response_type", "code")
            .addQueryParameter("ext-group_id", "1")
            .addQueryParameter("ext-redirect_url", "$ORIGIN/")
            .addQueryParameter("ext-platform_id", "CHPL")
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("code_challenge", challenge(verifier))
            .addQueryParameter("state", state).build()
        return Authorization(url.toString(), verifier, state)
    }

    fun parseCallback(callback: String, expectedState: String): String {
        val url = callback.toHttpUrl()
        require(url.newBuilder().query(null).build() == REDIRECT.toHttpUrl())
        require(url.queryParameterValues("state").singleOrNull() == expectedState && expectedState.isNotBlank())
        require("error" !in url.queryParameterNames)
        return requireNotNull(url.queryParameterValues("code").singleOrNull()?.takeIf(String::isNotBlank))
    }

    suspend fun exchange(callback: String, authorization: Authorization) = token(
        FormBody.Builder().add("grant_type", "authorization_code")
            .add("code", parseCallback(callback, authorization.state))
            .add("redirect_uri", REDIRECT).add("code_verifier", authorization.verifier),
    )

    suspend fun refresh(refreshToken: String) = token(
        FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refreshToken),
        refreshToken,
    )

    private suspend fun token(form: FormBody.Builder, previous: String? = null): AuthTokens {
        val data = client.json(Request.Builder().url(baseUrl.trimEnd('/') + "/oauth/token")
            .category(TelemetryCategory.AUTH).post(form.add("client_id", CLIENT_ID).build()).build())
        return AuthTokens(
            requireNotNull(data.str("access_token")), data.str("refresh_token") ?: previous,
            data.num("expires_in")?.let { System.currentTimeMillis() + it * 1000 },
        )
    }
}

class InMemoryAuthTokenStore(@Volatile private var tokens: AuthTokens? = null) : AuthTokenStore {
    override suspend fun read() = tokens
    override suspend fun save(tokens: AuthTokens) { this.tokens = tokens }
    override suspend fun clear() { tokens = null }
}

class EncryptedAuthTokenStore(context: Context) : AuthTokenStore {
    private val prefs = context.applicationContext.getSharedPreferences("nico-auth", Context.MODE_PRIVATE)
    private val alias = "nico-auth-v1"
    private val key by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    override suspend fun read(): AuthTokens? = withContext(Dispatchers.IO) {
        val encoded = prefs.getString("tokens", null) ?: return@withContext null
        val bytes = Base64.getDecoder().decode(encoded)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        val data = Json.parseToJsonElement(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()).jsonObject
        AuthTokens(requireNotNull(data.str("access")), data.str("refresh"), data.num("expiry"))
    }

    override suspend fun save(tokens: AuthTokens) = withContext(Dispatchers.IO) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val json = buildJsonObject {
            put("access", tokens.accessToken)
            put("refresh", tokens.refreshToken)
            put("expiry", tokens.expiresAtEpochMs)
        }
        val encrypted = cipher.iv + cipher.doFinal(json.toString().encodeToByteArray())
        check(prefs.edit().putString("tokens", Base64.getEncoder().encodeToString(encrypted)).commit())
    }

    override suspend fun clear() = withContext(Dispatchers.IO) { check(prefs.edit().clear().commit()) }
}

class DefaultAuthSessionManager(
    private val store: AuthTokenStore,
    private val auth: Auth0PkceHelper = Auth0PkceHelper(),
) : AuthSessionManager {
    private val lock = Mutex()
    private val signedIn = MutableStateFlow(false)
    override val isSignedIn = signedIn.asStateFlow()
    @Volatile private var tokens: AuthTokens? = null
    private val restored = CoroutineScope(Dispatchers.IO).async {
        tokens = runCatching { store.read() }.getOrElse {
            if (it is CancellationException) throw it
            runCatching { store.clear() }
            null
        }
        signedIn.value = tokens != null
    }

    override suspend fun signIn(tokens: AuthTokens) {
        restored.await()
        lock.withLock { save(tokens) }
    }

    private suspend fun save(value: AuthTokens) {
        store.save(value)
        tokens = value
        signedIn.value = true
    }

    override suspend fun accessToken(forceRefresh: Boolean): String? {
        restored.await()
        val current = tokens ?: return null
        val expired = current.expiresAtEpochMs?.let { it <= System.currentTimeMillis() + 30_000 } == true
        return if (forceRefresh || expired && current.refreshToken != null) refreshRejected(current.accessToken)
        else current.accessToken
    }

    internal suspend fun refreshRejected(rejected: String): String? = lock.withLock {
        val current = tokens ?: return null
        if (current.accessToken != rejected) return current.accessToken
        val refresh = current.refreshToken ?: return null
        try {
            auth.refresh(refresh).also { save(it) }.accessToken
        } catch (e: ApiException) {
            if (e.errorCode != "invalid_grant") throw e
            clear()
            null
        }
    }

    private suspend fun clear() {
        store.clear()
        tokens = null
        signedIn.value = false
    }

    override suspend fun signOut() {
        restored.await()
        lock.withLock { clear() }
    }
}
