package com.ivy.legacy.banknotif

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.ivy.base.legacy.SharedPrefs
import com.ivy.base.model.TransactionType
import com.ivy.data.model.AccountId
import com.ivy.data.repository.AccountRepository
import com.ivy.data.repository.CategoryRepository
import com.ivy.navigation.EditTransactionScreen
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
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
) {
    val label: String? get() = merchant ?: party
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
) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<BankNotifsState> = _state.asStateFlow()

    private val seen = ArrayDeque<String>()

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

    fun hasAccess(): Boolean =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    fun accessIntent(): Intent =
        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun setEnabled(enabled: Boolean) {
        sharedPrefs.putBoolean(KEY_ENABLED, enabled)
        _state.value = _state.value.copy(enabled = enabled, access = hasAccess())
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
        val key = "$pkg|$text"
        if (key in seen) return
        seen.addLast(key)
        if (seen.size > SEEN_LIMIT) seen.removeFirst()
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
    }

    private fun enrichFromEmail(text: String, time: Long) {
        val parsed = BankNotifParser.parse(text) ?: return
        val merchant = parsed.party ?: return
        val items = _state.value.items
        val target = items.firstOrNull {
            it.merchant == null && it.amount == parsed.amount && kotlin.math.abs(it.time - time) < EMAIL_MATCH_MS
        } ?: return
        writeItems(items.map { if (it.id == target.id) it.copy(merchant = merchant) else it })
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
        val accountId = _state.value.apps.find { it.pkg == item.pkg }?.accountId
            ?.takeIf { accountRepository.findById(AccountId(it)) != null }
        val remembered = item.label?.let { readCategories()[it.lowercase()] }
            ?.let(UUID::fromString)
        val categories = categoryRepository.findAll()
        val byName = categories.find { it.name.value.equals(item.party, ignoreCase = true) }?.id?.value
        val categoryId = remembered?.takeIf { id -> categories.any { it.id.value == id } } ?: byName
        val title = item.merchant ?: item.party.takeIf { byName == null }
        return EditTransactionScreen(
            initialTransactionId = null,
            type = if (item.income) TransactionType.INCOME else TransactionType.EXPENSE,
            accountId = accountId,
            categoryId = categoryId,
            amount = item.amount,
            title = title,
            description = item.text,
            dateTime = Instant.ofEpochMilli(item.time),
            bankNotifId = item.id,
        )
    }

    @Synchronized
    fun resolved(id: String, categoryId: UUID?) {
        val item = _state.value.items.find { it.id == id } ?: return
        val party = item.label
        if (party != null && categoryId != null) {
            val categories = readCategories().toMutableMap()
            categories[party.lowercase()] = categoryId.toString()
            sharedPrefs.putString(KEY_CATEGORIES, JSONObject(categories.toMap()).toString())
        }
        skip(id)
    }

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
                merchant = o.optString("merchant").takeIf { it.isNotEmpty() },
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
                    .put("text", it.text)
                    .put("time", it.time)
            )
        }
        sharedPrefs.putString(KEY_ITEMS, array.toString())
        _state.value = _state.value.copy(items = items)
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
        private const val SEEN_LIMIT = 50
        private const val ITEMS_LIMIT = 100
        private const val DUPLICATE_MS = 10 * 60 * 1000L
        private const val EMAIL_MATCH_MS = 30 * 60 * 1000L
        private const val KEY_GMAIL = "bank_notif_gmail"
        private const val GMAIL_PKG = "com.google.android.gm"
    }
}
