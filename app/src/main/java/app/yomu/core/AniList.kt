package app.yomu.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.yomu.Yomu
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File

/**
 * Keeps AniList up to date: when a chapter is finished, the comic's progress on AniList is
 * set to that chapter. Login uses AniList's own page (the token comes back to the app via
 * the link yomu://anilist), so Yomu never sees the password.
 */
object AniList {

    const val REDIRECT = "yomu://anilist"
    private const val API = "https://graphql.anilist.co"

    private val _user = MutableStateFlow<String?>(null)
    /** Name of the logged-in AniList user, null when not connected. */
    val user: StateFlow<String?> = _user.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    val connected get() = Yomu.prefs.anilistToken.get().isNotBlank()

    /** Comic key → AniList media id (null = searched, not found). */
    private val ids = HashMap<String, Int?>()
    private val idsFile by lazy { File(Yomu.app.filesDir, "anilist.json") }

    fun login(context: Context) {
        val id = Yomu.prefs.anilistClientId.get().trim()
        if (id.isEmpty()) {
            _message.value = "Erst die Client-ID eintragen."
            return
        }
        val url = "https://anilist.co/api/v2/oauth/authorize?client_id=${Uri.encode(id)}&response_type=token"
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun logout() {
        Yomu.prefs.anilistToken.set("")
        _user.value = null
    }

    /** yomu://anilist#access_token=…&token_type=Bearer&expires_in=… */
    fun handleRedirect(uri: Uri): Boolean {
        if (uri.scheme != "yomu" || uri.host != "anilist") return false
        val params = (uri.fragment ?: uri.query).orEmpty().split('&').associate {
            it.substringBefore('=') to Uri.decode(it.substringAfter('=', ""))
        }
        val token = params["access_token"]
        if (token.isNullOrBlank()) {
            _message.value = "AniList-Anmeldung abgebrochen."
            return true
        }
        Yomu.prefs.anilistToken.set(token)
        Yomu.scope.launch { refreshUser() }
        return true
    }

    suspend fun refreshUser() {
        if (!connected) return
        val data = runCatching { query("query { Viewer { name } }", JsonObject(emptyMap())) }.getOrNull()
        val name = data?.get("Viewer")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
        _user.value = name
        _message.value = if (name != null) "Mit AniList verbunden: $name" else "AniList-Anmeldung ist abgelaufen. Bitte neu verbinden."
    }

    fun clearMessage() {
        _message.value = null
    }

    /**
     * A chapter was finished: sets the progress on AniList. Runs in the background and
     * never bothers the reader when it fails.
     */
    fun chapterRead(sourceId: Long, mangaUrl: String, title: String, chapterNumber: Float, readCount: Int) {
        if (!connected || !Yomu.prefs.anilistSync.get()) return
        val progress = if (chapterNumber >= 1f) chapterNumber.toInt() else readCount
        if (progress <= 0) return
        Yomu.scope.launch {
            runCatching {
                val key = Yomu.library.key(sourceId, mangaUrl)
                val media = mediaId(key, title) ?: return@launch
                query(
                    "mutation (\$id: Int, \$p: Int) { SaveMediaListEntry(mediaId: \$id, progress: \$p, status: CURRENT) { id progress } }",
                    buildJsonObject {
                        put("id", media)
                        put("p", progress)
                    },
                )
            }
        }
    }

    private suspend fun mediaId(key: String, title: String): Int? {
        loadIds()
        if (ids.containsKey(key)) return ids[key]
        val data = query(
            "query (\$s: String) { Media(search: \$s, type: MANGA) { id } }",
            buildJsonObject { put("s", title) },
        )
        val id = data?.get("Media")?.jsonObject?.get("id")?.jsonPrimitive?.intOrNull
        ids[key] = id
        saveIds()
        return id
    }

    private fun loadIds() {
        if (ids.isNotEmpty() || !idsFile.exists()) return
        runCatching {
            Yomu.json.parseToJsonElement(idsFile.readText()).jsonObject.forEach { (k, v) ->
                ids[k] = v.jsonPrimitive.intOrNull
            }
        }
    }

    private fun saveIds() {
        runCatching {
            val obj = buildJsonObject { ids.forEach { (k, v) -> put(k, v) } }
            idsFile.writeText(obj.toString())
        }
    }

    private suspend fun query(q: String, variables: JsonObject): JsonObject? = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("query", q)
            put("variables", variables)
        }.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(API)
            .post(body)
            .header("Authorization", "Bearer ${Yomu.prefs.anilistToken.get()}")
            .header("Accept", "application/json")
            .build()
        Yomu.network.client.newCall(request).execute().use { response ->
            if (response.code == 401) {
                Yomu.prefs.anilistToken.set("")
                _user.value = null
                return@withContext null
            }
            val text = response.body.string()
            Yomu.json.parseToJsonElement(text).jsonObject["data"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.jsonObject
        }
    }
}
