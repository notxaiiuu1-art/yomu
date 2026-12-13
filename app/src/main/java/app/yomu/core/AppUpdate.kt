package app.yomu.core

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import app.yomu.BuildConfig
import app.yomu.Yomu
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Updates Yomu from its GitHub releases, inside the app: checks for a newer build, downloads
 * the APK and hands it to Android's installer (one confirmation tap).
 */
object AppUpdate {

    private const val LATEST = "https://api.github.com/repos/notxaiiuu1-art/yomu/releases/latest"

    data class Release(val version: String, val number: Int, val apkUrl: String, val notes: String)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data object Installing : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** The build number of this app ("1.0.42" → 42). */
    val currentNumber: Int get() = BuildConfig.VERSION_NAME.substringAfterLast('.').toIntOrNull() ?: 0

    /** Asks GitHub for the newest release; [quiet] = don't show "up to date" or errors. */
    suspend fun check(quiet: Boolean = false): Release? {
        if (_state.value is State.Downloading || _state.value is State.Installing) return null
        if (!quiet) _state.value = State.Checking
        return try {
            val release = withContext(Dispatchers.IO) {
                val body = Yomu.network.client.newCall(GET(LATEST)).awaitSuccess().use { it.body.string() }
                parse(Yomu.json.parseToJsonElement(body).jsonObject)
            }
            Yomu.prefs.lastUpdateCheck.set(System.currentTimeMillis())
            if (release != null && release.number > currentNumber) {
                _state.value = State.Available(release)
                release
            } else {
                _state.value = if (quiet) State.Idle else State.UpToDate
                null
            }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _state.value = if (quiet) State.Idle else State.Failed(Errors.friendly(e))
            null
        }
    }

    private fun parse(json: JsonObject): Release? {
        val tag = json["tag_name"]?.jsonPrimitive?.contentOrNull ?: return null
        val number = tag.substringAfterLast('.').toIntOrNull() ?: return null
        val apk = json["assets"]?.jsonArray
            ?.map { it.jsonObject }
            ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk") == true }
            ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull ?: return null
        val notes = json["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        return Release(tag.removePrefix("v"), number, apk, notes)
    }

    fun dismiss() {
        if (_state.value !is State.Downloading && _state.value !is State.Installing) _state.value = State.Idle
    }

    /** Downloads the APK and starts the installer. */
    suspend fun install(context: Context, release: Release) {
        _state.value = State.Downloading(release, 0f)
        try {
            val file = withContext(Dispatchers.IO) {
                val dir = File(context.cacheDir, "update").apply { mkdirs() }
                val file = File(dir, "yomu.apk")
                Yomu.network.client.newCall(GET(release.apkUrl)).awaitSuccess().use { response ->
                    val total = response.body.contentLength()
                    response.body.byteStream().use { input ->
                        file.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024)
                            var done = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                done += n
                                if (total > 0) _state.value = State.Downloading(release, done.toFloat() / total)
                            }
                        }
                    }
                }
                file
            }
            _state.value = State.Installing
            withContext(Dispatchers.IO) { startInstall(context, file) }
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _state.value = State.Failed("Update fehlgeschlagen: ${Errors.friendly(e)}")
        }
    }

    private fun startInstall(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("yomu.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, UpdateReceiver::class.java)
            val pending = PendingIntent.getBroadcast(
                context,
                id,
                intent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.commit(pending.intentSender)
        }
    }

    internal fun installFinished(ok: Boolean, message: String?) {
        _state.value = if (ok) State.Idle else State.Failed("Installation abgebrochen${message?.let { ": $it" } ?: ""}")
    }
}

/** Gets the installer's answer; shows Android's "Update installieren?" when it is needed. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> AppUpdate.installFinished(true, null)
            else -> AppUpdate.installFinished(
                false,
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Status $status",
            )
        }
    }
}
