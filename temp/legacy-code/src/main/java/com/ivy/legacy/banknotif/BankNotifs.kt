package com.ivy.legacy.banknotif

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ivy.base.legacy.SharedPrefs
import com.ivy.base.model.TransactionType
import com.ivy.base.time.TimeConverter
import com.ivy.data.model.Expense
import com.ivy.data.model.Income
import com.ivy.data.model.AccountId
import com.ivy.data.repository.AccountRepository
import com.ivy.data.repository.CategoryRepository
import com.ivy.data.repository.TransactionRepository
import com.ivy.navigation.EditTransactionScreen
import com.ivy.wallet.android.notification.IvyNotificationChannel
import com.ivy.wallet.android.notification.NotificationService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class BankNotifStyle { STRIP, CARD }

data class BankApp(
    val pkg: String,
    val name: String,
    val accountId: UUID?,
)

data class BankNotif(
    val id: String,
    val pkg: String,
    val app: String,
    val amount: Double,
    val income: Boolean,
    val party: String?,
    val text: String,
    val time: Long,
    val merchant: String? = null,
    val title: String? = null,
) {
    /** The name from the bank: the Gmail merchant when found, else the notification's own. */
    val source: String? get() = merchant ?: party
    val label: String?
        get() = title ?: BankNotifGuess.merchantKey(source)?.let(BankNotifGuess::tidyName)
}

data class BankNotifsState(
    val enabled: Boolean = false,
    val access: Boolean = false,
    val gmail: Boolean = false,
    val style: BankNotifStyle = BankNotifStyle.STRIP,
    val apps: List<BankApp> = emptyList(),
    val items: List<BankNotif> = emptyList(),
) {
    val active: Boolean get() = enabled && apps.isNotEmpty()
    val visibleItems: List<BankNotif> get() = if (active) items else emptyList()
}

@Singleton
class BankNotifs @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sharedPrefs: SharedPrefs,
    private val accountRepository: AccountRepository,
    private val categoryRepository: CategoryRepository,
    private val transactionRepository: TransactionRepository,
    private val timeConverter: TimeConverter,
    private val notificationService: NotificationService,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(read())
    val state: StateFlow<BankNotifsState> = _state.asStateFlow()

    /**
     * Notifications already turned into suggestions, kept across restarts so a
     * reconnect that re-reads the notification shade does not bring back a
     * suggestion the owner already added or skipped.
     */
    private val seen: ArrayDeque<String> = ArrayDeque(
        runCatching {
            val array = JSONArray(sharedPrefs.getString(KEY_SEEN, null) ?: "[]")
            (0 until array.length()).map { array.getString(it) }
        }.getOrDefault(emptyList())
    )

    /** Suggestions counted in the notification; set at start so starting never posts it. */
    private var noticeCount: Int = if (_state.value.active) _state.value.items.size else 0

    init {
        _state.value.items.filter { it.title == null }.forEach { refreshTitle(it.id) }
        ensureListening()
    }

    private fun read(): BankNotifsState = BankNotifsState(
        enabled = sharedPrefs.getBoolean(KEY_ENABLED, false),
        access = hasAccess(),
        gmail = sharedPrefs.getBoolean(KEY_GMAIL, false),
        style = sharedPrefs.getString(KEY_STYLE, null)
            ?.let { runCatching { BankNotifStyle.valueOf(it) }.getOrNull() }
            ?: BankNotifStyle.STRIP,
        apps = readApps(),
        items = readItems(),
    )

    fun refreshAccess() {
        _state.value = _state.value.copy(access = hasAccess())
    }

    /**
     * Asks Android to reconnect the notification listener. Samsung and RAM
     * cleaners stop it silently while access still shows "allowed", and
     * Android does not reconnect it by itself. Safe to call often: it does
     * nothing when the listener is already connected.
     */
    fun ensureListening() {
        val current = _state.value
        if (!current.active || !hasAccess()) return
        runCatching {
            NotificationListenerService.requestRebind(ComponentName(context, BankNotifListener::class.java))
        }
    }

    fun hasAccess(): Boolean =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    fun accessIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun setEnabled(enabled: Boolean) {
        sharedPrefs.putBoolean(KEY_ENABLED, enabled)
        _state.value = _state.value.copy(enabled = enabled, access = hasAccess())
        updateNotice(_state.value.items.size)
    }

    fun setGmail(gmail: Boolean) {
        sharedPrefs.putBoolean(KEY_GMAIL, gmail)
        _state.value = _state.value.copy(gmail = gmail)
    }

    fun setStyle(style: BankNotifStyle) {
        sharedPrefs.putString(KEY_STYLE, style.name)
        _state.value = _state.value.copy(style = style)
    }

    @Synchronized
    fun setApp(app: BankApp) {
        val apps = _state.value.apps.filterNot { it.pkg == app.pkg } + app
        writeApps(apps.sortedBy { it.name.lowercase() })
    }

    @Synchronized
    fun removeApp(pkg: String) {
        writeApps(_state.value.apps.filterNot { it.pkg == pkg })
    }

    fun installedApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .filter { it.first != context.packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }

    @Synchronized
    fun onNotification(pkg: String, text: String, time: Long) {
        val current = _state.value
        if (!current.enabled) return
        if (pkg == GMAIL_PKG && current.gmail) {
            enrichFromEmail(text, time)
            return
        }
        val app = current.apps.find { it.pkg == pkg } ?: return
        val key = "$pkg|$time|${text.hashCode()}"
        if (key in seen) return
        seen.addLast(key)
        while (seen.size > SEEN_LIMIT) seen.removeFirst()
        sharedPrefs.putString(KEY_SEEN, JSONArray(seen.toList()).toString())
        if (current.items.any { it.pkg == pkg && it.text == text && kotlin.math.abs(it.time - time) < DUPLICATE_MS }) {
            return
        }
        val parsed = BankNotifParser.parse(text) ?: return
        val item = BankNotif(
            id = UUID.randomUUID().toString(),
            pkg = pkg,
            app = app.name,
            amount = parsed.amount,
            income = parsed.income,
            party = parsed.party,
            text = text,
            time = time,
        )
        writeItems((listOf(item) + current.items).take(ITEMS_LIMIT))
        refreshTitle(item.id)
    }

    private fun enrichFromEmail(text: String, time: Long) {
        val parsed = BankNotifParser.parse(text) ?: return
        val merchant = parsed.party ?: return
        val items = _state.value.items
        val target = items.firstOrNull {
            it.merchant == null && it.amount == parsed.amount && kotlin.math.abs(it.time - time) < EMAIL_MATCH_MS
        } ?: return
        writeItems(items.map { if (it.id == target.id) it.copy(merchant = merchant) else it })
        refreshTitle(target.id)
    }

    private fun refreshTitle(id: String) {
        scope.launch {
            val item = _state.value.items.find { it.id == id } ?: return@launch
            val title = runCatching { guess(item).title }.getOrNull() ?: return@launch
            updateItem(id) { it.copy(title = title) }
        }
    }

    @Synchronized
    private fun updateItem(id: String, change: (BankNotif) -> BankNotif) {
        writeItems(_state.value.items.map { if (it.id == id) change(it) else it })
    }

    private fun accountOf(item: BankNotif): UUID? =
        _state.value.apps.find { it.pkg == item.pkg }?.accountId

    private suspend fun guess(item: BankNotif): BankNotifGuess.Guess {
        val now = Instant.now()
        val history = transactionRepository.findAllBetween(
            startDate = now.minus(Duration.ofDays(HISTORY_DAYS)),
            endDate = now.plus(Duration.ofDays(1)),
        ).mapNotNull { trn ->
            val title = trn.title?.value ?: return@mapNotNull null
            val (account, income) = when (trn) {
                is Expense -> trn.account.value to false
                is Income -> trn.account.value to true
                else -> return@mapNotNull null
            }
            BankNotifGuess.Past(
                title = title,
                categoryId = trn.category?.value,
                accountId = account,
                income = income,
                time = with(timeConverter) { trn.time.toLocalDateTime() },
            )
        }
        return BankNotifGuess.guess(
            merchant = item.source,
            accountId = accountOf(item),
            income = item.income,
            time = with(timeConverter) { Instant.ofEpochMilli(item.time).toLocalDateTime() },
            history = history,
            learned = readLearned(),
        )
    }

    @Synchronized
    fun skip(id: String) {
        writeItems(_state.value.items.filterNot { it.id == id })
    }

    @Synchronized
    fun skipAll() {
        writeItems(emptyList())
    }

    suspend fun editScreen(id: String): EditTransactionScreen? {
        val item = _state.value.items.find { it.id == id } ?: return null
        val accountId = accountOf(item)
            ?.takeIf { accountRepository.findById(AccountId(it)) != null }
        val guess = runCatching { guess(item) }.getOrNull()
        val categories = categoryRepository.findAll()
        val oldRemembered = item.source?.let { readCategories()[it.lowercase()] }
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val byName = categories.find { it.name.value.equals(item.party, ignoreCase = true) }?.id?.value
        val categoryId = listOfNotNull(guess?.categoryId, oldRemembered, byName)
            .firstOrNull { id -> categories.any { it.id.value == id } }
        val title = guess?.title ?: item.label
        return EditTransactionScreen(
            initialTransactionId = null,
            type = if (item.income) TransactionType.INCOME else TransactionType.EXPENSE,
            accountId = accountId,
            categoryId = categoryId,
            amount = item.amount,
            title = title,
            description = null,
            dateTime = Instant.ofEpochMilli(item.time),
            bankNotifId = item.id,
        )
    }

    @Synchronized
    fun resolved(id: String, categoryId: UUID?, title: String?) {
        val item = _state.value.items.find { it.id == id } ?: return
        val time = with(timeConverter) { Instant.ofEpochMilli(item.time).toLocalDateTime() }
        val key = BankNotifGuess.learnedKey(
            merchantKey = BankNotifGuess.merchantKey(item.source),
            accountId = accountOf(item),
            slot = BankNotifGuess.slot(time.toLocalTime()),
        )
        if (!title.isNullOrBlank() || categoryId != null) {
            val learned = JSONObject(sharedPrefs.getString(KEY_LEARNED, null) ?: "{}")
            learned.put(
                key,
                JSONObject()
                    .put("title", title?.trim().orEmpty())
                    .put("category", categoryId?.toString().orEmpty())
            )
            sharedPrefs.putString(KEY_LEARNED, learned.toString())
        }
        skip(id)
    }

    private fun readLearned(): Map<String, BankNotifGuess.Learned> = runCatching {
        val o = JSONObject(sharedPrefs.getString(KEY_LEARNED, null) ?: return@runCatching emptyMap())
        o.keys().asSequence().associateWith { key ->
            val v = o.getJSONObject(key)
            BankNotifGuess.Learned(
                title = v.optString("title").takeIf { it.isNotBlank() },
                categoryId = v.optString("category").takeIf { it.isNotBlank() }
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() },
            )
        }
    }.getOrDefault(emptyMap())

    private fun readApps(): List<BankApp> = runCatching {
        val array = JSONArray(sharedPrefs.getString(KEY_APPS, null) ?: return@runCatching emptyList())
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            BankApp(
                pkg = o.getString("pkg"),
                name = o.getString("name"),
                accountId = o.optString("account").takeIf { it.isNotEmpty() }?.let(UUID::fromString),
            )
        }
    }.getOrDefault(emptyList())

    private fun writeApps(apps: List<BankApp>) {
        val array = JSONArray()
        apps.forEach {
            array.put(
                JSONObject()
                    .put("pkg", it.pkg)
                    .put("name", it.name)
                    .put("account", it.accountId?.toString().orEmpty())
            )
        }
        sharedPrefs.putString(KEY_APPS, array.toString())
        _state.value = _state.value.copy(apps = apps)
    }

    private fun readItems(): List<BankNotif> = runCatching {
        val array = JSONArray(sharedPrefs.getString(KEY_ITEMS, null) ?: return@runCatching emptyList())
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            BankNotif(
                id = o.getString("id"),
                pkg = o.getString("pkg"),
                app = o.getString("app"),
                amount = o.getDouble("amount"),
                income = o.getBoolean("income"),
                party = o.optString("party").takeIf { it.isNotEmpty() },
                merchant = o.optString("merchant").takeIf { it.isNotEmpty() }
                    ?.let(BankNotifParser::cleanParty),
                title = o.optString("title").takeIf { it.isNotEmpty() },
                text = o.getString("text"),
                time = o.getLong("time"),
            )
        }
    }.getOrDefault(emptyList())

    private fun writeItems(items: List<BankNotif>) {
        val array = JSONArray()
        items.forEach {
            array.put(
                JSONObject()
                    .put("id", it.id)
                    .put("pkg", it.pkg)
                    .put("app", it.app)
                    .put("amount", it.amount)
                    .put("income", it.income)
                    .put("party", it.party.orEmpty())
                    .put("merchant", it.merchant.orEmpty())
                    .put("title", it.title.orEmpty())
                    .put("text", it.text)
                    .put("time", it.time)
            )
        }
        sharedPrefs.putString(KEY_ITEMS, array.toString())
        _state.value = _state.value.copy(items = items)
        updateNotice(items.size)
    }


    /**
     * One quiet notification with the number of suggestions waiting for review,
     * posted when a new one arrives and kept in step while the owner adds or
     * skips them. It is never posted just because the app started.
     */
    @Synchronized
    private fun updateNotice(pending: Int) {
        val count = if (_state.value.active) pending else 0
        val previous = noticeCount
        noticeCount = count
        if (count == 0) {
            runCatching { notificationService.dismissNotification(NOTICE_ID) }
            return
        }
        val shown = runCatching {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .activeNotifications.any { it.id == NOTICE_ID }
        }.getOrDefault(false)
        if (count <= previous && !shown) return
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?.let {
                PendingIntent.getActivity(
                    context,
                    NOTICE_ID,
                    it,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            }
        val notification = notificationService
            .defaultIvyNotification(
                channel = IvyNotificationChannel.BANK_SUGGESTIONS,
                priority = NotificationCompat.PRIORITY_LOW,
            )
            .setContentTitle(if (count == 1) "1 new transaction" else "$count new transactions")
            .setContentText("Detected from your bank notifications. Tap to review.")
            .setNumber(count)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
        notificationService.showNotification(notification, NOTICE_ID)
    }

    fun shouldAskNotificationPermission(): Boolean =
        _state.value.active && !sharedPrefs.getBoolean(KEY_ASKED_POST, false)

    fun markNotificationPermissionAsked() {
        sharedPrefs.putBoolean(KEY_ASKED_POST, true)
    }

    private fun readCategories(): Map<String, String> = runCatching {
        val o = JSONObject(sharedPrefs.getString(KEY_CATEGORIES, null) ?: return@runCatching emptyMap())
        o.keys().asSequence().associateWith { o.getString(it) }
    }.getOrDefault(emptyMap())

    companion object {
        private const val KEY_ENABLED = "bank_notif_enabled"
        private const val KEY_STYLE = "bank_notif_style"
        private const val KEY_APPS = "bank_notif_apps"
        private const val KEY_ITEMS = "bank_notif_items"
        private const val KEY_CATEGORIES = "bank_notif_categories"
        private const val KEY_LEARNED = "bank_notif_learned"
        private const val HISTORY_DAYS = 120L
        private const val SEEN_LIMIT = 200
        private const val KEY_SEEN = "bank_notif_seen"
        private const val KEY_ASKED_POST = "bank_notif_asked_post"
        private const val NOTICE_ID = 4207
        private const val ITEMS_LIMIT = 100
        private const val DUPLICATE_MS = 10 * 60 * 1000L
        private const val EMAIL_MATCH_MS = 30 * 60 * 1000L
        private const val KEY_GMAIL = "bank_notif_gmail"
        private const val GMAIL_PKG = "com.google.android.gm"
    }
}
