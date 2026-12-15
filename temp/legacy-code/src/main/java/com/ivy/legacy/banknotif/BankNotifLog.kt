package com.ivy.legacy.banknotif

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

data class BankNotifLogState(
    val entries: Int = 0,
    val since: Instant? = null,
)

/**
 * A plain diary of what the bank notification listener sees and decides: the
 * raw notification, how it was parsed, which guess was made and why, and what
 * the owner saved in the end. It stays in the app's private storage, never
 * syncs anywhere, and leaves only when the owner exports it from Settings.
 * It is there to study how suggestions go wrong, so it keeps everything,
 * one JSON object per line.
 */
@Singleton
class BankNotifLog @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val file: File get() = File(context.filesDir, FILE_NAME)
    private val writer = Executors.newSingleThreadExecutor()

    private val _state = MutableStateFlow(BankNotifLogState())
    val state: StateFlow<BankNotifLogState> = _state.asStateFlow()

    init {
        writer.execute { _state.value = readState() }
    }

    /** Appends one line. Never throws, never blocks the caller. */
    fun log(event: String, build: JSONObject.() -> Unit = {}) {
        val now = Instant.now()
        val line = runCatching {
            JSONObject()
                .put("at", TIME.format(now))
                .put("local", LOCAL.format(now.atZone(ZoneId.systemDefault())))
                .put("event", event)
                .apply(build)
                .toString()
        }.getOrElse {
            JSONObject().put("at", TIME.format(now)).put("event", event)
                .put("log_error", it.toString()).toString()
        }
        writer.execute {
            runCatching {
                file.appendText(line + "\n")
                val current = _state.value
                _state.value = current.copy(
                    entries = current.entries + 1,
                    since = current.since ?: now,
                )
            }
        }
    }

    /** Copies the whole log to a file the owner picked. */
    fun exportTo(uri: Uri): Result<Unit> = runCatching {
        val source = file
        context.contentResolver.openOutputStream(uri, "wt").use { out ->
            requireNotNull(out) { "Cannot open the chosen file" }
            if (source.exists()) source.inputStream().use { it.copyTo(out) }
        }
    }

    fun exportFileName(): String =
        "rivy-listener-log-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
            .format(Instant.now().atZone(ZoneId.systemDefault())) + ".jsonl"

    private fun readState(): BankNotifLogState = runCatching {
        val f = file
        if (!f.exists()) return@runCatching BankNotifLogState()
        var count = 0
        var first: String? = null
        f.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                if (line.isBlank()) return@forEach
                if (first == null) first = line
                count++
            }
        }
        val since = first?.let {
            runCatching { Instant.parse(JSONObject(it).getString("at")) }.getOrNull()
        }
        BankNotifLogState(entries = count, since = since)
    }.getOrDefault(BankNotifLogState())

    companion object {
        private const val FILE_NAME = "bank-notif-log.jsonl"
        private val TIME: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT
        private val LOCAL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
