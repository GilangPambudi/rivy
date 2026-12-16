package com.ivy.legacy.banknotif

import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import kotlin.math.abs

/**
 * Guesses the title and category of a bank notification suggestion from the
 * owner's own data, with no AI:
 * 1. what the owner saved before for the same merchant and time of day,
 * 2. past titles that name the merchant ("Makan Malam - Pak Di" for
 *    "SOTO PAK DI SAWOJAJAR"),
 * 3. a strong habit on the same account around the same time of day
 *    ("Sarapan - Roti" on one account most mornings).
 * Otherwise the title is the tidied merchant name and the category stays empty.
 */
object BankNotifGuess {

    data class Past(
        val title: String,
        val categoryId: UUID?,
        val accountId: UUID?,
        val income: Boolean,
        val time: LocalDateTime,
    )

    data class Learned(
        val title: String?,
        val categoryId: UUID?,
    )

    data class Guess(
        val title: String?,
        val categoryId: UUID?,
    )

    enum class Slot { MORNING, MIDDAY, AFTERNOON, EVENING }

    private val MEALS = listOf("Sarapan", "Makan Siang", "Makan Malam")
    private val DROP_TOKENS = setOf("IDM", "PT", "CV", "UD", "TBK", "QRIS")
    private val GENERIC_WORDS = setOf(
        "makan", "siang", "malam", "sarapan", "jajan", "belanja", "bayar", "beli",
        "transfer", "topup", "top", "up", "dan", "the",
    )

    fun slot(time: LocalTime): Slot = when {
        time < LocalTime.of(10, 30) -> Slot.MORNING
        time < LocalTime.of(15, 30) -> Slot.MIDDAY
        time < LocalTime.of(17, 0) -> Slot.AFTERNOON
        else -> Slot.EVENING
    }

    /** "IDM INDOMARET D" -> "INDOMARET", "SOTO PAK DI SAWOJAJAR, MLG" -> "SOTO PAK DI SAWOJAJAR". */
    fun merchantKey(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val tokens = raw.substringBefore(',')
            .uppercase()
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() && it !in DROP_TOKENS }
            .toMutableList()
        while (tokens.size > 1 && (tokens.last().length == 1 || tokens.last().all(Char::isDigit))) {
            tokens.removeAt(tokens.lastIndex)
        }
        return tokens.joinToString(" ").takeIf { it.any(Char::isLetter) }
    }

    /** "SOTO PAK DI SAWOJAJAR" -> "Soto Pak Di Sawojajar". */
    fun tidyName(key: String): String = key.lowercase().split(' ')
        .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

    /** Money in gets its own keys ("...|in"), so a meal never becomes the title of incoming money. */
    fun learnedKey(merchantKey: String?, accountId: UUID?, slot: Slot, income: Boolean = false): String =
        "${merchantKey ?: "@${accountId ?: "-"}"}|$slot" + if (income) INCOME_SUFFIX else ""

    private fun isIncomeKey(key: String) = key.endsWith(INCOME_SUFFIX)

    private const val INCOME_SUFFIX = "|in"

    @Suppress("LongParameterList")
    fun guess(
        merchant: String?,
        accountId: UUID?,
        income: Boolean,
        time: LocalDateTime,
        history: List<Past>,
        learned: Map<String, Learned>,
    ): Guess = guessWithStep(merchant, accountId, income, time, history, learned).first

    /** Same as [guess], plus the name of the step that produced it, for the listener log. */
    @Suppress("LongParameterList")
    fun guessWithStep(
        merchant: String?,
        accountId: UUID?,
        income: Boolean,
        time: LocalDateTime,
        history: List<Past>,
        learned: Map<String, Learned>,
    ): Pair<Guess, String> {
        val key = merchantKey(merchant)
        val slot = slot(time.toLocalTime())

        val sameDirection = learned.filterKeys { isIncomeKey(it) == income }

        sameDirection[learnedKey(key, accountId, slot, income)]?.let {
            val step = if (key == null) "learned_account_slot" else "learned_merchant_slot"
            return Guess(it.title?.let { t -> mealFor(t, time.toLocalTime()) }, it.categoryId) to step
        }

        if (key != null && !income) {
            sameDirection.entries
                .filter { it.key.startsWith("$key|") }
                .mapNotNull { it.value.title?.let { t -> t to it.value.categoryId } }
                .firstOrNull { (t, _) -> MEALS.any { t.startsWith("$it - ") } }
                ?.let { (t, category) ->
                    return Guess(mealFor(t, time.toLocalTime()), category) to "learned_merchant_meal"
                }
        }

        val pool = history.filter { it.income == income && it.title.isNotBlank() }

        if (key != null) {
            byName(key, pool, slot)?.let { return it.withMeal(time.toLocalTime()) to "history_name" }
            habit(accountId, time, pool, minCount = STRICT_COUNT, minShare = STRICT_SHARE)
                ?.let { return it.withMeal(time.toLocalTime()) to "habit_strict" }
            val categoryOnly = sameDirection.entries
                .firstOrNull { it.key.startsWith("$key|") }?.value?.categoryId
            return Guess(tidyName(key), categoryOnly) to "merchant_name"
        }

        habit(accountId, time, pool, minCount = HABIT_COUNT, minShare = HABIT_SHARE)
            ?.let { return it.withMeal(time.toLocalTime()) to "habit" }
        return Guess(null, null) to "none"
    }

    private fun byName(key: String, pool: List<Past>, slot: Slot): Guess? {
        val words = key.lowercase().split(' ').toSet()
        val matches = pool.filter { past ->
            val name = past.title.substringAfter(" - ", past.title).lowercase()
            val nameWords = name.split(Regex("""[^\p{L}\p{N}]+"""))
                .filter { it.length >= 3 && it !in GENERIC_WORDS }
            nameWords.isNotEmpty() && words.containsAll(nameWords)
        }
        if (matches.isEmpty()) return null
        val sameSlot = matches.filter { slot(it.time.toLocalTime()) == slot }
        return mostCommon(sameSlot.ifEmpty { matches })
    }

    private fun habit(
        accountId: UUID?,
        time: LocalDateTime,
        pool: List<Past>,
        minCount: Int,
        minShare: Double,
    ): Guess? {
        if (accountId == null) return null
        val minute = time.toLocalTime().toSecondOfDay() / 60
        val near = pool.filter {
            it.accountId == accountId &&
                abs(it.time.toLocalTime().toSecondOfDay() / 60 - minute) <= HABIT_WINDOW_MIN &&
                Duration.between(it.time, time).toDays() in 0..HABIT_DAYS
        }
        if (near.isEmpty()) return null
        val groups = near.groupBy { stripMeal(it.title) to it.categoryId }
        val (top, rows) = groups.maxBy { it.value.size }
        if (rows.size < minCount || rows.size.toDouble() / near.size < minShare) return null
        return Guess(rows.maxBy { it.time }.title, top.second)
    }

    private fun mostCommon(rows: List<Past>): Guess {
        val groups = rows.groupBy { stripMeal(it.title) }
        val best = groups.values.maxWith(
            compareBy<List<Past>> { it.size }.thenBy { rows -> rows.maxOf { it.time } }
        )
        val latest = best.maxBy { it.time }
        val category = best.groupingBy { it.categoryId }.eachCount().maxBy { it.value }.key
        return Guess(latest.title, category)
    }

    private fun Guess.withMeal(time: LocalTime) = copy(title = title?.let { mealFor(it, time) })

    private fun stripMeal(title: String): String {
        val meal = MEALS.firstOrNull { title.startsWith("$it - ") } ?: return title
        return title.removePrefix("$meal - ")
    }

    /** Keeps "<meal> - <rest>" titles in line with the time: 18:10 -> "Makan Malam - Pak Di". */
    fun mealFor(title: String, time: LocalTime): String {
        if (MEALS.none { title.startsWith("$it - ") }) return title
        val meal = when {
            time < LocalTime.of(10, 30) -> "Sarapan"
            time < LocalTime.of(16, 0) -> "Makan Siang"
            else -> "Makan Malam"
        }
        return "$meal - ${stripMeal(title)}"
    }

    private const val HABIT_WINDOW_MIN = 30
    private const val HABIT_DAYS = 120L
    private const val HABIT_COUNT = 3
    private const val HABIT_SHARE = 0.6
    private const val STRICT_COUNT = 5
    private const val STRICT_SHARE = 0.8
}
