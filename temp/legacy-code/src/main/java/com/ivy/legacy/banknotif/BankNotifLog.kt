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
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class BankNotifLogState(
    val entries: Int = 0,
    val since: Instant? = null,
    val backupConnected: Boolean = false,
    val backupLastSuccess: Instant? = null,
    val backupLastError: String? = null,
)

/**
 * A plain diary of what the bank notification listener sees and decides: the
 * raw notification, how it was parsed, which guess was made and why, and what
 * the owner saved in the end. It stays in the app's private storage, never
 * syncs anywhere, and leaves only when the owner exports it from Settings.
 * It is there to study how suggestions go wrong, so it keeps everything,
 * one JSON object per line. When the owner connects a file (in the Drive
 * "Rivy" folder), the whole log is copied there about a minute after new
 * lines arrive, so Claude can read it without a manual export.
 */
@Singleton
class BankNotifLog @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val file: File get() = File(context.filesDir, FILE_NAME)
    private val writer = Executors.newSingleThreadScheduledExecutor()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var backupPending: ScheduledFuture<*>? = null

    private val _state = MutableStateFlow(BankNotifLogState())
    val state: StateFlow<BankNotifLogState> = _state.asStateFlow()

    init {
        writer.execute { _state.value = readState().withBackup() }
    }

    private fun BankNotifLogState.withBackup() = copy(
        backupConnected = backupUri() != null,
        backupLastSuccess = prefs.getLong(KEY_BACKUP_SUCCESS, 0L).takeIf { it > 0L }
            ?.let(Instant::ofEpochMilli),
        backupLastError = prefs.getString(KEY_BACKUP_ERROR, null),
    )

    private fun backupUri(): Uri? = prefs.getString(KEY_BACKUP_URI, null)?.let(Uri::parse)

    /** Keeps a copy of the log in [uri] from now on and writes it right away. */
    fun connectBackup(uri: Uri) {
        runCatching { context.contentResolver.takePersistableUriPermission(uri, URI_FLAGS) }
        prefs.edit().putString(KEY_BACKUP_URI, uri.toString())
            .remove(KEY_BACKUP_SUCCESS).remove(KEY_BACKUP_ERROR).apply()
        _state.value = _state.value.withBackup()
        backupNow()
    }

    fun disconnectBackup() {
        backupUri()?.let { uri ->
            runCatching { context.contentResolver.releasePersistableUriPermission(uri, URI_FLAGS) }
        }
        prefs.edit().remove(KEY_BACKUP_URI).remove(KEY_BACKUP_SUCCESS).remove(KEY_BACKUP_ERROR).apply()
        _state.value = _state.value.withBackup()
    }

    fun backupNow() {
        writer.execute { backup() }
    }

    /** Runs on [writer]: one backup at most every [BACKUP_DELAY_S] seconds. */
    private fun scheduleBackup() {
        if (backupUri() == null) return
        if (backupPending?.isDone == false) return
        backupPending = writer.schedule({ backup() }, BACKUP_DELAY_S, TimeUnit.SECONDS)
    }

    private fun backup() {
        val uri = backupUri() ?: return
        val result = exportTo(uri)
        prefs.edit().apply {
            if (result.isSuccess) {
                putLong(KEY_BACKUP_SUCCESS, System.currentTimeMillis())
                remove(KEY_BACKUP_ERROR)
            } else {
                putString(KEY_BACKUP_ERROR, result.exceptionOrNull()?.message ?: "Unknown error")
            }
        }.apply()
        _state.value = _state.value.withBackup()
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
            scheduleBackup()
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
        const val BACKUP_FILE_NAME = "rivy-listener-log.jsonl"
        private const val PREFS = "bank_notif_log"
        private const val KEY_BACKUP_URI = "backup_uri"
        private const val KEY_BACKUP_SUCCESS = "backup_last_success"
        private const val KEY_BACKUP_ERROR = "backup_last_error"
        private const val BACKUP_DELAY_S = 60L
        private const val URI_FLAGS =
            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private val TIME: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT
        private val LOCAL: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
