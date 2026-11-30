package com.ivy.legacy.banknotif

object BankNotifParser {

    data class Parsed(
        val amount: Double,
        val income: Boolean,
        val party: String?,
    )

    private val AMOUNT = Regex("""(?:Rp\.?|IDR)\s*([0-9][0-9.,]*)""", RegexOption.IGNORE_CASE)
    private val PARTY = Regex(
        """\b(?:ke|kepada|to|at|dari|from)\s+(.+?)(?:\.\s|\.$|,|\n|$)""",
        RegexOption.IGNORE_CASE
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
        val party = PARTY.find(text, match.range.last + 1)
            ?.groupValues?.get(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.length <= MAX_PARTY }
        return Parsed(amount = amount, income = income, party = party)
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
