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
import com.ivy.data.model.CategoryId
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
    /** Money moved between the owner's own accounts: a Jago pocket move or a paired transfer. */
    val transfer: Boolean = false,
    val fromAccount: String? = null,
    val toAccount: String? = null,
    val fromPocket: String? = null,
    val toPocket: String? = null,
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
    private val log: BankNotifLog,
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

    /** Apps whose notifications the listener log may record: the linked banks and Gmail. */
    fun watches(pkg: String): Boolean =
        pkg == GMAIL_PKG || _state.value.apps.any { it.pkg == pkg }

    fun logListener(event: String) {
        val current = _state.value
        log.log(event) {
            put("enabled", current.enabled)
            put("access", hasAccess())
            put("apps", JSONArray(current.apps.map { it.pkg }))
            put("pending", current.items.size)
        }
    }

    @Synchronized
    fun onNotification(pkg: String, text: String, time: Long) {
        val current = _state.value
        fun drop(reason: String, extra: JSONObject.() -> Unit = {}) = log.log("dropped") {
            put("pkg", pkg)
            put("post_time", time)
            put("reason", reason)
            extra()
        }
        if (!current.enabled) return drop("disabled")
        if (pkg == GMAIL_PKG) {
            if (current.gmail) enrichFromEmail(text, time) else drop("gmail_off")
            return
        }
        val app = current.apps.find { it.pkg == pkg } ?: return
        val key = "$pkg|$time|${text.hashCode()}"
        if (key in seen) return drop("already_seen")
        seen.addLast(key)
        while (seen.size > SEEN_LIMIT) seen.removeFirst()
        sharedPrefs.putString(KEY_SEEN, JSONArray(seen.toList()).toString())
        current.items.firstOrNull {
            it.pkg == pkg && it.text == text && kotlin.math.abs(it.time - time) < DUPLICATE_MS
        }?.let { return drop("duplicate_of") { put("suggestion", it.id) } }
        val parsed = BankNotifParser.parse(text)
            ?: return drop("no_amount") { put("explain", BankNotifParser.explain(text)) }
        val linked = app.accountId?.toString()
        val pocket = BankNotifParser.pocketMove(text)
        val self = pocket == null && isSelf(parsed.party)
        val item = BankNotif(
            id = UUID.randomUUID().toString(),
            pkg = pkg,
            app = app.name,
            amount = parsed.amount,
            income = parsed.income,
            party = parsed.party,
            text = text,
            time = time,
            transfer = pocket != null || self,
            // A pocket move names the other pocket; the main pocket is the linked account.
            fromAccount = when {
                pocket != null -> linked.takeIf { pocket.from == null }
                self && !parsed.income -> linked
                else -> null
            },
            toAccount = when {
                pocket != null -> linked.takeIf { pocket.to == null }
                self && parsed.income -> linked
                else -> null
            },
            fromPocket = pocket?.from,
            toPocket = pocket?.to,
        )
        if (pocket == null) {
            pairedWith(item, linked, current.items)?.let { (other, merged) ->
                writeItems(current.items.map { if (it.id == other.id) merged else it })
                rememberSelf(item.party, other.party)
                log.log("paired") {
                    put("suggestion", other.id)
                    put("pkg", pkg)
                    put("post_time", time)
                    put("amount", parsed.amount)
                    put("income", parsed.income)
                    put("party", parsed.party.orEmpty())
                    put("from_account", merged.fromAccount.orEmpty())
                    put("to_account", merged.toAccount.orEmpty())
                    put("explain", BankNotifParser.explain(text))
                    put("text", text)
                }
                refreshTitle(other.id, reason = "paired")
                return
            }
        }
        writeItems((listOf(item) + current.items).take(ITEMS_LIMIT))
        log.log("suggestion") {
            put("suggestion", item.id)
            put("pkg", pkg)
            put("app", app.name)
            put("post_time", time)
            put("account", app.accountId?.toString().orEmpty())
            put("amount", parsed.amount)
            put("income", parsed.income)
            put("transfer", item.transfer)
            put("self", self)
            put("party", parsed.party.orEmpty())
            put("merchant_key", BankNotifGuess.merchantKey(parsed.party).orEmpty())
            put("explain", BankNotifParser.explain(text))
            put("text", text)
        }
        refreshTitle(item.id, reason = "new")
    }

    /**
     * The other half of a transfer between two linked accounts: same amount, the
     * opposite direction, another app, within [PAIR_MS]. Returns that waiting
     * suggestion and what it becomes, one Transfer from the paying account to
     * the receiving one.
     */
    private fun pairedWith(
        item: BankNotif,
        linked: String?,
        items: List<BankNotif>,
    ): Pair<BankNotif, BankNotif>? {
        val other = items.firstOrNull { o ->
            o.pkg != item.pkg && o.amount == item.amount &&
                kotlin.math.abs(o.time - item.time) <= PAIR_MS &&
                o.fromPocket == null && o.toPocket == null &&
                if (o.transfer) {
                    if (item.income) o.toAccount == null else o.fromAccount == null
                } else {
                    o.income != item.income
                }
        } ?: return null
        val otherAccount = accountOf(other)?.toString()
        val merged = if (item.income) {
            other.copy(
                transfer = true,
                fromAccount = other.fromAccount ?: otherAccount,
                toAccount = linked,
                income = false,
                title = null,
            )
        } else {
            other.copy(
                transfer = true,
                fromAccount = linked,
                toAccount = other.toAccount ?: otherAccount,
                income = false,
                title = null,
            )
        }
        return other to merged
    }

    private fun selfKeys(): Set<String> = runCatching {
        val array = JSONArray(sharedPrefs.getString(KEY_SELF, null) ?: "[]")
        (0 until array.length()).map { array.getString(it) }.toSet()
    }.getOrDefault(emptySet())

    private fun isSelf(party: String?): Boolean =
        BankNotifGuess.merchantKey(party)?.let { it in selfKeys() } == true

    /**
     * Names seen on both ends of a transfer are the owner's own. They are never
     * a merchant again, and whatever was learned for them (a meal title saved by
     * mistake) is forgotten.
     */
    @Synchronized
    private fun rememberSelf(vararg parties: String?) {
        val keys = parties.mapNotNull(BankNotifGuess::merchantKey)
        if (keys.isEmpty()) return
        val all = selfKeys() + keys
        sharedPrefs.putString(KEY_SELF, JSONArray(all.toList()).toString())
        val learned = JSONObject(sharedPrefs.getString(KEY_LEARNED, null) ?: "{}")
        val dropped = learned.keys().asSequence().toList().filter { k -> keys.any { k.startsWith("$it|") } }
        dropped.forEach(learned::remove)
        sharedPrefs.putString(KEY_LEARNED, learned.toString())
        log.log("self_names") {
            put("added", JSONArray(keys))
            put("forgot_learned", JSONArray(dropped))
        }
    }

    private fun enrichFromEmail(text: String, time: Long) {
        val parsed = BankNotifParser.parse(text)
        val merchant = parsed?.party
        val items = _state.value.items
        val target = if (parsed == null || merchant == null) {
            null
        } else {
            items.firstOrNull {
                !it.transfer && it.merchant == null && it.amount == parsed.amount &&
                    kotlin.math.abs(it.time - time) < EMAIL_MATCH_MS
            }
        }
        // Emails without an amount (newsletters, sign-in codes) stay out of the log.
        if (parsed != null) log.log("gmail") {
            put("post_time", time)
            put("amount", parsed?.amount ?: JSONObject.NULL)
            put("merchant", merchant.orEmpty())
            put("matched", target?.id.orEmpty())
            put(
                "result",
                when {
                    parsed == null -> "no_amount"
                    merchant == null -> "no_merchant"
                    target == null -> "no_matching_suggestion"
                    else -> "merchant_added"
                }
            )
            put("explain", BankNotifParser.explain(text))
            put("text", text)
        }
        target ?: return
        writeItems(items.map { if (it.id == target.id) it.copy(merchant = merchant) else it })
        refreshTitle(target.id, reason = "gmail")
    }

    private fun refreshTitle(id: String, reason: String = "start") {
        scope.launch {
            val item = _state.value.items.find { it.id == id } ?: return@launch
            if (item.transfer) {
                resolveTransfer(item, reason)
                return@launch
            }
            val title = runCatching { guess(item, reason).title }.getOrNull() ?: return@launch
            updateItem(id) { it.copy(title = title) }
        }
    }

    /** Fills pocket accounts by name and labels the card "Jago Utama → Blu". */
    private suspend fun resolveTransfer(item: BankNotif, reason: String) {
        val accounts = runCatching { accountRepository.findAll() }.getOrDefault(emptyList())
        fun byPocket(name: String?): String? {
            val pocket = name?.trim()?.lowercase() ?: return null
            val names = accounts.map { it to it.name.value.trim().lowercase() }
            return (
                names.firstOrNull { (_, n) -> n == pocket } ?: names.firstOrNull { (_, n) -> n.endsWith(" $pocket") }
                    ?: names.firstOrNull { (_, n) -> n.contains(pocket) }
                )?.first?.id?.value?.toString()
        }
        val from = item.fromAccount ?: byPocket(item.fromPocket)
        val to = item.toAccount ?: byPocket(item.toPocket)
        fun label(id: String?, pocket: String?): String =
            id?.let { accounts.find { a -> a.id.value.toString() == it }?.name?.value }
                ?: pocket?.let { "Kantong $it" } ?: "?"
        val title = "${label(from, item.fromPocket)} → ${label(to, item.toPocket)}"
        updateItem(item.id) { it.copy(fromAccount = from, toAccount = to, title = title) }
        log.log("transfer") {
            put("suggestion", item.id)
            put("reason", reason)
            put("from_account", from.orEmpty())
            put("to_account", to.orEmpty())
            put("from_pocket", item.fromPocket.orEmpty())
            put("to_pocket", item.toPocket.orEmpty())
            put("label", title)
        }
    }

    @Synchronized
    private fun updateItem(id: String, change: (BankNotif) -> BankNotif) {
        writeItems(_state.value.items.map { if (it.id == id) change(it) else it })
    }

    private fun accountOf(item: BankNotif): UUID? =
        _state.value.apps.find { it.pkg == item.pkg }?.accountId

    private suspend fun guess(item: BankNotif, reason: String): BankNotifGuess.Guess {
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
        val learned = readLearned()
        val time = with(timeConverter) { Instant.ofEpochMilli(item.time).toLocalDateTime() }
        val merchantKey = BankNotifGuess.merchantKey(item.source)
        val (guess, step) = BankNotifGuess.guessWithStep(
            merchant = item.source,
            accountId = accountOf(item),
            income = item.income,
            time = time,
            history = history,
            learned = learned,
        )
        val guessCategoryName = categoryName(guess.categoryId)
        log.log("guess") {
            put("suggestion", item.id)
            put("reason", reason)
            put("source", item.source.orEmpty())
            put("merchant_key", merchantKey.orEmpty())
            put("slot", BankNotifGuess.slot(time.toLocalTime()).name)
            put("history_size", history.size)
            put("learned_keys_for_merchant", merchantKey?.let { key ->
                JSONArray(learned.keys.filter { it.startsWith("$key|") })
            } ?: JSONArray())
            put("step", step)
            put("title", guess.title.orEmpty())
            put("category", guess.categoryId?.toString().orEmpty())
            put("category_name", guessCategoryName)
        }
        return guess
    }

    private suspend fun categoryName(id: UUID?): String = id?.let {
        runCatching { categoryRepository.findById(CategoryId(it))?.name?.value }.getOrNull()
    }.orEmpty()

    private suspend fun accountName(id: UUID?): String = id?.let {
        runCatching { accountRepository.findById(AccountId(it))?.name?.value }.getOrNull()
    }.orEmpty()

    @Synchronized
    fun skip(id: String) {
        removeItem(id)
        log.log("skipped") { put("suggestion", id) }
    }

    @Synchronized
    private fun removeItem(id: String) {
        writeItems(_state.value.items.filterNot { it.id == id })
    }

    @Synchronized
    fun skipAll() {
        val ids = _state.value.items.map { it.id }
        writeItems(emptyList())
        log.log("skipped_all") { put("suggestions", JSONArray(ids)) }
    }

    suspend fun editScreen(id: String): EditTransactionScreen? {
        val item = _state.value.items.find { it.id == id } ?: return null
        if (item.transfer) return transferScreen(item)
        val accountId = accountOf(item)
            ?.takeIf { accountRepository.findById(AccountId(it)) != null }
        val guess = runCatching { guess(item, reason = "open") }.getOrNull()
        val categories = categoryRepository.findAll()
        val oldRemembered = item.source?.let { readCategories()[it.lowercase()] }
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val byName = categories.find { it.name.value.equals(item.party, ignoreCase = true) }?.id?.value
        val categoryId = listOfNotNull(guess?.categoryId, oldRemembered, byName)
            .firstOrNull { id -> categories.any { it.id.value == id } }
        val title = guess?.title ?: item.label
        val prefillAccountName = accountName(accountId)
        val prefillCategoryName = categoryName(categoryId)
        log.log("opened") {
            put("suggestion", item.id)
            put("prefill_type", if (item.income) "INCOME" else "EXPENSE")
            put("prefill_account", accountId?.toString().orEmpty())
            put("prefill_account_name", prefillAccountName)
            put("prefill_title", title.orEmpty())
            put("prefill_category", categoryId?.toString().orEmpty())
            put("prefill_category_name", prefillCategoryName)
            put(
                "category_from",
                when (categoryId) {
                    null -> "none"
                    guess?.categoryId -> "guess"
                    oldRemembered -> "old_remembered"
                    else -> "category_named_like_party"
                }
            )
            put("amount", item.amount)
        }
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

    private suspend fun transferScreen(item: BankNotif): EditTransactionScreen {
        fun uuid(value: String?) = value?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val from = uuid(item.fromAccount)?.takeIf { accountRepository.findById(AccountId(it)) != null }
        val to = uuid(item.toAccount)?.takeIf { accountRepository.findById(AccountId(it)) != null }
        val fromName = accountName(from)
        val toName = accountName(to)
        log.log("opened") {
            put("suggestion", item.id)
            put("prefill_type", "TRANSFER")
            put("prefill_account", from?.toString().orEmpty())
            put("prefill_account_name", fromName)
            put("prefill_to_account", to?.toString().orEmpty())
            put("prefill_to_account_name", toName)
            put("amount", item.amount)
        }
        return EditTransactionScreen(
            initialTransactionId = null,
            type = TransactionType.TRANSFER,
            accountId = from,
            toAccountId = to,
            amount = item.amount,
            title = null,
            description = null,
            dateTime = Instant.ofEpochMilli(item.time),
            bankNotifId = item.id,
        )
    }

    /** The owner saved the suggestion; [type], [amount] and the accounts are only for the log. */
    @Suppress("LongParameterList")
    fun resolved(
        id: String,
        categoryId: UUID?,
        title: String?,
        type: String? = null,
        amount: Double? = null,
        accountId: UUID? = null,
        toAccountId: UUID? = null,
    ) {
        val item = _state.value.items.find { it.id == id }
        scope.launch {
            val savedCategory = categoryName(categoryId)
            val savedAccount = accountName(accountId)
            val savedToAccount = accountName(toAccountId)
            log.log("saved") {
                put("suggestion", id)
                put("found", item != null)
                put(
                    "suggested_type",
                    item?.let { if (it.transfer) "TRANSFER" else if (it.income) "INCOME" else "EXPENSE" }.orEmpty()
                )
                put("suggested_title", item?.title.orEmpty())
                put("suggested_amount", item?.amount ?: JSONObject.NULL)
                put("type", type.orEmpty())
                put("title", title.orEmpty())
                put("category", categoryId?.toString().orEmpty())
                put("category_name", savedCategory)
                put("amount", amount ?: JSONObject.NULL)
                put("account", accountId?.toString().orEmpty())
                put("account_name", savedAccount)
                put("to_account", toAccountId?.toString().orEmpty())
                put("to_account_name", savedToAccount)
            }
        }
        // A transfer teaches no title or category: it is not a merchant.
        if (type == TransactionType.TRANSFER.name || item?.transfer == true) {
            removeItem(id)
            return
        }
        saveLearned(id, item, categoryId, title)
    }

    @Synchronized
    private fun saveLearned(id: String, item: BankNotif?, categoryId: UUID?, title: String?) {
        item ?: return
        val time = with(timeConverter) { Instant.ofEpochMilli(item.time).toLocalDateTime() }
        val key = BankNotifGuess.learnedKey(
            merchantKey = BankNotifGuess.merchantKey(item.source),
            accountId = accountOf(item),
            slot = BankNotifGuess.slot(time.toLocalTime()),
            income = item.income,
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
        removeItem(id)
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
                transfer = o.optBoolean("transfer", false),
                fromAccount = o.optString("from_account").takeIf { it.isNotEmpty() },
                toAccount = o.optString("to_account").takeIf { it.isNotEmpty() },
                fromPocket = o.optString("from_pocket").takeIf { it.isNotEmpty() },
                toPocket = o.optString("to_pocket").takeIf { it.isNotEmpty() },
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
                    .put("transfer", it.transfer)
                    .put("from_account", it.fromAccount.orEmpty())
                    .put("to_account", it.toAccount.orEmpty())
                    .put("from_pocket", it.fromPocket.orEmpty())
                    .put("to_pocket", it.toPocket.orEmpty())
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
        private const val KEY_SELF = "bank_notif_self"
        private const val PAIR_MS = 10 * 60 * 1000L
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
