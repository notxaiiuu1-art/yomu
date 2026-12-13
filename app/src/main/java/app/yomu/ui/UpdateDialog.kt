package app.yomu.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.core.AppUpdate
import kotlinx.coroutines.launch

/** "Neue Version da" → download with progress → Android's install prompt. */
@Composable
fun UpdateDialog() {
    val state by AppUpdate.state.collectAsState()
    val context = LocalContext.current
    when (val s = state) {
        is AppUpdate.State.Available -> AlertDialog(
            onDismissRequest = AppUpdate::dismiss,
            title = { Text("Yomu ${s.release.version} ist da") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text("Du hast ${app.yomu.BuildConfig.VERSION_NAME}. Das Update wird direkt in der App geladen und installiert, deine Bibliothek bleibt.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // Android asks once whether Yomu may install apps.
                    if (!context.packageManager.canRequestPackageInstalls()) {
                        context.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
                        )
                    } else {
                        Yomu.scope.launch(kotlinx.coroutines.Dispatchers.Main) { AppUpdate.install(context.applicationContext, s.release) }
                    }
                }) { Text("Jetzt updaten") }
            },
            dismissButton = { TextButton(onClick = AppUpdate::dismiss) { Text("Später") } },
        )
        is AppUpdate.State.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Update wird geladen …") },
            text = {
                Column {
                    LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    Text("${(s.progress * 100).toInt()} %", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {},
        )
        is AppUpdate.State.Failed -> AlertDialog(
            onDismissRequest = AppUpdate::dismiss,
            title = { Text("Update") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = AppUpdate::dismiss) { Text("OK") } },
        )
        AppUpdate.State.UpToDate -> AlertDialog(
            onDismissRequest = AppUpdate::dismiss,
            title = { Text("Alles aktuell") },
            text = { Text("Du hast die neueste Version (${app.yomu.BuildConfig.VERSION_NAME}).") },
            confirmButton = { TextButton(onClick = AppUpdate::dismiss) { Text("OK") } },
        )
        else -> Unit
    }
}
