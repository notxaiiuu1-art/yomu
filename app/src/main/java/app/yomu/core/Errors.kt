package app.yomu.core

import eu.kanade.tachiyomi.network.HttpException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Turns exceptions into a sentence a person can do something with. */
object Errors {

    fun friendly(e: Throwable): String {
        val cause = generateSequence(e) { it.cause }.take(6).toList()
        cause.firstNotNullOfOrNull { it as? HttpException }?.let { return http(it.code) }
        // Some extensions throw their own exceptions with "HTTP error 403" in the text.
        cause.firstNotNullOfOrNull { c -> Regex("HTTP (?:error )?(\\d{3})").find(c.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull() }
            ?.let { return http(it) }
        return when {
            cause.any { it is UnknownHostException } -> "Keine Internetverbindung (oder die Seite gibt es nicht mehr)."
            cause.any { it is SocketTimeoutException } -> "Die Seite antwortet nicht. Später nochmal versuchen."
            cause.any { it is ConnectException } -> "Die Seite ist gerade nicht erreichbar."
            cause.any { it is SSLException } -> "Sichere Verbindung zur Seite fehlgeschlagen."
            cause.any { it.message.orEmpty().contains("cloudflare", ignoreCase = true) } ->
                "Die Seite prüft gerade, ob du ein Mensch bist. Öffne sie einmal über „Web“."
            e is IOException -> "Verbindungsproblem: ${e.message ?: "unbekannt"}"
            else -> e.message?.takeIf { it.isNotBlank() } ?: "Unbekannter Fehler (${e.javaClass.simpleName})"
        }
    }

    private fun http(code: Int): String = when (code) {
        403, 503 -> "Die Seite blockiert gerade (HTTP $code). Öffne sie einmal über „Web“, dann nochmal versuchen."
        404 -> "Nicht gefunden (HTTP 404). Vielleicht wurde der Comic entfernt oder ist umgezogen."
        429 -> "Zu viele Anfragen an die Seite (HTTP 429). Kurz warten."
        in 500..599 -> "Die Seite hat gerade Probleme (HTTP $code)."
        else -> "Fehler von der Seite (HTTP $code)."
    }
}
