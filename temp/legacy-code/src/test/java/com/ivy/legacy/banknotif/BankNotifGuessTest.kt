package com.ivy.legacy.banknotif

import com.ivy.legacy.banknotif.BankNotifGuess.Past
import io.kotest.matchers.shouldBe
import org.junit.Test
import java.time.LocalDateTime
import java.util.UUID

class BankNotifGuessTest {

    private val bca = UUID.randomUUID()
    private val jago = UUID.randomUUID()
    private val makan = UUID.randomUUID()
    private val belanja = UUID.randomUUID()
    private val now = LocalDateTime.of(2026, 11, 30, 18, 10)

    private fun past(title: String, account: UUID, day: Int, hour: Int, minute: Int, category: UUID? = makan) =
        Past(title, category, account, income = false, time = LocalDateTime.of(2026, 11, day, hour, minute))

    private val history = listOf(
        past("Makan Siang - Pak Di", jago, 26, 13, 8),
        past("Makan Malam - Pak Di", bca, 27, 18, 9),
        past("Makan Malam - Pak Di", jago, 25, 18, 10),
        past("Sarapan - Roti", bca, 30, 8, 57),
        past("Sarapan - Roti", bca, 26, 8, 20),
        past("Sarapan - Roti", bca, 24, 8, 58),
        past("Sarapan - Roti", bca, 17, 9, 0),
        past("Sarapan - Roti", bca, 13, 9, 4),
        past("Sarapan - Roti", bca, 16, 8, 45),
        past("Tissue", bca, 24, 10, 5, belanja),
        past("Lampu Meja", bca, 20, 10, 10, belanja),
        past("Bensin", bca, 18, 9, 55, belanja),
    )

    @Test
    fun merchantKeys() {
        BankNotifGuess.merchantKey("IDM INDOMARET D") shouldBe "INDOMARET"
        BankNotifGuess.merchantKey("SOTO PAK DI SAWOJAJAR, MLG") shouldBe "SOTO PAK DI SAWOJAJAR"
        BankNotifGuess.merchantKey("BAKSO AL AMIN 2") shouldBe "BAKSO AL AMIN"
        BankNotifGuess.merchantKey("100200300400") shouldBe null
    }

    @Test
    fun pakDiAtNightFromPastTitles() {
        BankNotifGuess.guess("SOTO PAK DI SAWOJAJAR, MLG", jago, false, now, history, emptyMap()) shouldBe
            BankNotifGuess.Guess("Makan Malam - Pak Di", makan)
    }

    @Test
    fun pakDiAtLunch() {
        BankNotifGuess.guess(
            "SOTO PAK DI SAWOJAJAR, MLG", jago, false, now.withHour(12).withMinute(30), history, emptyMap()
        ).title shouldBe "Makan Siang - Pak Di"
    }

    @Test
    fun indomaretMorningFollowsHabit() {
        BankNotifGuess.guess("IDM INDOMARET D", bca, false, now.withHour(8).withMinute(55), history, emptyMap()) shouldBe
            BankNotifGuess.Guess("Sarapan - Roti", makan)
    }

    @Test
    fun newShopWithoutHabitIsNotGuessed() {
        BankNotifGuess.guess(
            "TOKO SERBA ADA", bca, false, now.withHour(10).withMinute(0), history, emptyMap()
        ) shouldBe BankNotifGuess.Guess("Toko Serba Ada", null)
    }

    @Test
    fun learnedChoiceWins() {
        val key = BankNotifGuess.learnedKey("TOKO SERBA ADA", bca, BankNotifGuess.Slot.MORNING)
        BankNotifGuess.guess(
            "TOKO SERBA ADA", bca, false, now.withHour(10).withMinute(0), history,
            mapOf(key to BankNotifGuess.Learned("Jajan - Air Mineral", belanja)),
        ) shouldBe BankNotifGuess.Guess("Jajan - Air Mineral", belanja)
    }
}
