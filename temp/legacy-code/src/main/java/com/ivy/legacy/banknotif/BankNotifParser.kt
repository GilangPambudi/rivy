package com.ivy.legacy.banknotif

object BankNotifParser {

    data class Parsed(
        val amount: Double,
        val income: Boolean,
        val party: String?,
    )

    /** A move between Jago pockets ("Kantong"): either side may be the main pocket. */
    data class PocketMove(
        val from: String?,
        val to: String?,
    )

    private val AMOUNT = Regex("""(?:Rp\.?|IDR)\s*([0-9][0-9.,]*)""", RegexOption.IGNORE_CASE)

    private const val NAME = """[\p{L}\p{N}][\p{L}\p{N} .,&'/()-]*?"""
    private const val END = """(?=\.\s|\.$|\s*\||\s*\n|[^\p{L}\p{N} .,&'/()-]|$)"""

    /**
     * Bank-specific places where the merchant or sender is named, tried in
     * order before the generic "ke/dari/at" search. They keep words from
     * email footers ("Dari nabung, transaksi, hingga investasi") out.
     */
    private val KNOWN = listOf(
        // Jago push and email subject: "Kamu telah membayar Rp 15.000 ke SOTO PAK DI SAWOJAJAR, MLG."
        Regex("""\bmembayar(?:\s+(?:Rp\.?|IDR)\s*[0-9][0-9.,]*)?\s+ke\s+($NAME)$END""", RegexOption.IGNORE_CASE),
        // BCA email: "Payment to : IDM INDOMARET D"
        Regex("""\bPayment to[\s|:]*($NAME)(?=\s*\||\s*\n|\s+Merchant Location|$)""", RegexOption.IGNORE_CASE),
        // Jago email body: "Ke SOTO PAK DI SAWOJAJAR, MLG 9360000000000000001"
        Regex("""\bKe\s+(\p{Lu}[\p{L}\p{N} .,&'/()-]*?)\s+\d{6,}"""),
        // blu email: "bluAccount | | Kedai Kopi Contoh Order ID 111222333"
        Regex("""\bbluAccount[\s|]*($NAME)\s+Order ID""", RegexOption.IGNORE_CASE),
        // blu QRIS push: "Transaksi di WARUNG CONTOH, MLG Rp 14.000 berhasil"
        Regex("""\bTransaksi di\s+($NAME)\s+(?:Rp\.?|IDR)\s*[0-9]""", RegexOption.IGNORE_CASE),
        // blu QRIS email: "bluAccount" on its own line, the merchant on the next one
        Regex("""\bbluAccount[ \t|]*\r?\n[ \t|]*(\p{L}[^\n|]*?)[ \t]*(?:\r?\n|\|)"""),
    )

    private const val POCKET_NAME = """(\p{L}[\p{L}\p{N} &'-]*?)"""
    private const val POCKET_END = """(?=\s*[.,!]|\s+(?:ke|dari|sebesar|senilai|Butuh)\b|\s*$)"""
    private val POCKET_FROM = Regex("""\bdari\s+Kantong\s+$POCKET_NAME$POCKET_END""", RegexOption.IGNORE_CASE)
    private val POCKET_TO = Regex("""\bke\s+Kantong\s+$POCKET_NAME$POCKET_END""", RegexOption.IGNORE_CASE)

    private val PARTY = Regex(
        """\b(?:ke|kepada|to|at|dari|from)\s+(.+?)(?:\.\s|\.$|,|\n|\||$)""",
        RegexOption.IGNORE_CASE
    )

    /** Words that follow "dari/ke" in bank boilerplate and are never a merchant. */
    private val NOT_A_PARTY = setOf(
        "nabung", "transaksi", "investasi", "kantong", "salah", "sejumlah", "rekening",
        "aplikasi", "jago", "blu", "bca", "mybca", "livin", "akun", "kamu",
    )

    private val COMMA_THOUSANDS = Regex("""\d{1,3}(,\d{3})+(\.\d{1,2})?""")
    private val DOT_THOUSANDS = Regex("""\d{1,3}(\.\d{3})+(,\d{1,2})?""")
    private val PLAIN = Regex("""\d+([.,]\d{1,2})?""")

    private val EXPENSE_WORDS = listOf(
        "membayar", "bayar", "pembayaran", "pembelian", "spent", "paid", "payment",
        "transfer ke", "melakukan transfer", "mengirim", "kirim", "debit", "tarik", "menarik",
        "penarikan", "withdraw",
    )
    private val INCOME_WORDS = listOf(
        "menerima", "diterima", "masuk", "received", "incoming", "refund", "cashback", "kredit",
    )

    /** Phrases that settle it as money coming in, whatever else the text says. */
    private val STRONG_INCOME = listOf(
        "dana masuk", "uang masuk", "kamu menerima", "anda menerima", "menerima dana",
        "menerima transfer", "you received",
    )

    /** Whole words only, so "Termasuk" is not "masuk" and "pengirim" is not "kirim". */
    private fun words(list: List<String>, lower: String): List<String> = list.filter { word ->
        Regex("""(?<![\p{L}\p{N}])${Regex.escape(word)}(?![\p{L}\p{N}])""").containsMatchIn(lower)
    }

    fun isIncome(text: String): Boolean {
        val lower = text.lowercase()
        if (words(STRONG_INCOME, lower).isNotEmpty()) return true
        return words(EXPENSE_WORDS, lower).isEmpty() && words(INCOME_WORDS, lower).isNotEmpty()
    }

    fun parse(text: String): Parsed? {
        val match = AMOUNT.find(text) ?: return null
        val amount = amount(match.groupValues[1]) ?: return null
        return Parsed(amount = amount, income = isIncome(text), party = party(text, match.range.last + 1))
    }

    /** "menarik Rp500.000 dari Kantong Langganan" -> from "Langganan". Null when no pocket is named. */
    fun pocketMove(text: String): PocketMove? {
        val from = POCKET_FROM.find(text)?.groupValues?.get(1)?.trim()
        val to = POCKET_TO.find(text)?.groupValues?.get(1)?.trim()
        if (from.isNullOrEmpty() && to.isNullOrEmpty()) return null
        return PocketMove(from = from?.takeIf { it.isNotEmpty() }, to = to?.takeIf { it.isNotEmpty() })
    }

    /**
     * The reasons behind [parse], for the listener log only: which words made
     * it income or expense and which rule found the name. Changes nothing.
     */
    fun explain(text: String): org.json.JSONObject {
        val lower = text.lowercase()
        val match = AMOUNT.find(text)
        val known = KNOWN.indexOfFirst { regex ->
            regex.find(text)?.groupValues?.get(1)?.let(::cleanParty) != null
        }
        return org.json.JSONObject()
            .put("amount_raw", match?.value.orEmpty())
            .put("all_amounts", org.json.JSONArray(AMOUNT.findAll(text).map { it.value }.toList()))
            .put("expense_words", org.json.JSONArray(words(EXPENSE_WORDS, lower)))
            .put("income_words", org.json.JSONArray(words(INCOME_WORDS, lower)))
            .put("strong_income", org.json.JSONArray(words(STRONG_INCOME, lower)))
            .put("party_rule", if (known >= 0) "known_$known" else "generic")
            .put("pocket", pocketMove(text)?.let { "${it.from.orEmpty()} -> ${it.to.orEmpty()}" }.orEmpty())
    }

    fun party(text: String, afterAmount: Int = 0): String? {
        KNOWN.forEach { regex ->
            regex.find(text)?.groupValues?.get(1)?.let(::cleanParty)?.let { return it }
        }
        return PARTY.findAll(text, afterAmount.coerceAtMost(text.length))
            .mapNotNull { cleanParty(it.groupValues[1]) }
            .firstOrNull()
    }

    fun cleanParty(raw: String): String? {
        val value = raw.trim().trimEnd('.', ',', ' ')
        if (value.isEmpty() || value.length > MAX_PARTY) return null
        if (value.none(Char::isLetter)) return null
        if (value.first().isDigit()) return null
        val first = value.split(' ').first().lowercase().trim(',', '.')
        if (first in NOT_A_PARTY) return null
        return value
    }

    fun amount(raw: String): Double? {
        val value = raw.trimEnd('.', ',')
        val normalized = when {
            COMMA_THOUSANDS.matches(value) -> value.replace(",", "")
            DOT_THOUSANDS.matches(value) -> value.replace(".", "").replace(",", ".")
            PLAIN.matches(value) -> value.replace(",", ".")
            else -> return null
        }
        return normalized.toDoubleOrNull()?.takeIf { it > 0.0 }
    }

    private const val MAX_PARTY = 60
}
