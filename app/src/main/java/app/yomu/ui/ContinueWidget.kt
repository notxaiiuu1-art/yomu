package app.yomu.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.yomu.R
import app.yomu.Yomu
import app.yomu.core.Images
import kotlinx.coroutines.launch

/** Home-screen widget: the comic read last, one tap continues on the right page. */
class ContinueWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Yomu.scope.launch {
            try {
                render(context, manager, ids)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** Called when reading progress changed (the app went to the background). */
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ContinueWidget::class.java))
            if (ids.isEmpty()) return
            Yomu.scope.launch { render(context, manager, ids) }
        }

        private suspend fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val favorites = Yomu.library.favorites.value.associateBy { Yomu.library.key(it.sourceId, it.url) }
            val last = Yomu.library.progress.value.entries
                .filter { it.value.lastReadAt > 0 && it.value.lastChapterUrl != null }
                .maxByOrNull { it.value.lastReadAt }
            val views = RemoteViews(context.packageName, R.layout.widget_continue)
            if (last == null) {
                views.setTextViewText(R.id.widget_title, "Yomu")
                views.setTextViewText(R.id.widget_chapter, "Noch nichts gelesen")
                views.setOnClickPendingIntent(android.R.id.background, open(context, null))
            } else {
                val (key, p) = last
                val sourceId = key.substringBefore('|').toLongOrNull() ?: 0L
                val url = key.substringAfter('|')
                val saved = favorites[key]
                val title = p.title ?: saved?.title ?: "Weiterlesen"
                val thumbnail = p.thumbnail ?: saved?.thumbnail
                views.setTextViewText(R.id.widget_title, title)
                views.setTextViewText(
                    R.id.widget_chapter,
                    listOfNotNull(p.lastChapterName, "Seite ${p.lastPage + 1}").joinToString(" · "),
                )
                if (!thumbnail.isNullOrBlank()) {
                    runCatching { Images.cover(thumbnail, Yomu.extensions.source(sourceId), 200) }.getOrNull()
                        ?.let { views.setImageViewBitmap(R.id.widget_cover, it) }
                }
                views.setOnClickPendingIntent(
                    android.R.id.background,
                    open(context, Triple(sourceId, url, title)),
                )
            }
            manager.updateAppWidget(ids, views)
        }

        private fun open(context: Context, comic: Triple<Long, String, String>?): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (comic != null) {
                    putExtra(MainActivity.EXTRA_SOURCE, comic.first)
                    putExtra(MainActivity.EXTRA_URL, comic.second)
                    putExtra(MainActivity.EXTRA_TITLE, comic.third)
                    putExtra(MainActivity.EXTRA_RESUME, true)
                }
            }
            return PendingIntent.getActivity(context, 77, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
