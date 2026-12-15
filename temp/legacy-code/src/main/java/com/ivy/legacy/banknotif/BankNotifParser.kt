package com.ivy.legacy.banknotif

object BankNotifParser {

    data class Parsed(
        val amount: Double,
        val income: Boolean,
        val party: String?,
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
    )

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
        "transfer ke", "mengirim", "kirim", "debit", "tarik", "withdraw",
    )
    private val INCOME_WORDS = listOf(
        "menerima", "diterima", "masuk", "received", "incoming", "refund", "cashback", "kredit",
    )

    fun parse(text: String): Parsed? {
        val match = AMOUNT.find(text) ?: return null
        val amount = amount(match.groupValues[1]) ?: return null
        val lower = text.lowercase()
        val income = EXPENSE_WORDS.none { it in lower } && INCOME_WORDS.any { it in lower }
        return Parsed(amount = amount, income = income, party = party(text, match.range.last + 1))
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
            .put("expense_words", org.json.JSONArray(EXPENSE_WORDS.filter { it in lower }))
            .put("income_words", org.json.JSONArray(INCOME_WORDS.filter { it in lower }))
            .put("party_rule", if (known >= 0) "known_$known" else "generic")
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
