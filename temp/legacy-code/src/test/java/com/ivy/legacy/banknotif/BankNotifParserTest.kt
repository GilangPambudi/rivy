package com.ivy.legacy.banknotif

import io.kotest.matchers.shouldBe
import org.junit.Test

class BankNotifParserTest {

    @Test
    fun jagoPayment() {
        BankNotifParser.parse(
            "Kamu telah membayar Rp 73.000 ke Shopee Indonesia. Butuh bantuan? Silakan Tanya Jago di 1500 746."
        ) shouldBe BankNotifParser.Parsed(73_000.0, income = false, party = "Shopee Indonesia")
    }

    @Test
    fun jagoPaymentUppercaseMerchant() {
        BankNotifParser.parse(
            "Kamu telah membayar Rp 33.000 ke ME LAUNDRY. Butuh bantuan? Silakan Tanya Jago di 1500 746."
        ) shouldBe BankNotifParser.Parsed(33_000.0, income = false, party = "ME LAUNDRY")
    }

    @Test
    fun bcaSpent() {
        BankNotifParser.parse("You spent IDR 12,500.00 at Groceries.") shouldBe
            BankNotifParser.Parsed(12_500.0, income = false, party = "Groceries")
    }

    @Test
    fun incomingTransfer() {
        BankNotifParser.parse("Kamu menerima Rp50.000 dari BUDI SANTOSO.") shouldBe
            BankNotifParser.Parsed(50_000.0, income = true, party = "BUDI SANTOSO")
    }

    @Test
    fun noAmount() {
        BankNotifParser.parse("Ada promo menarik untukmu hari ini!") shouldBe null
    }

    @Test
    fun amounts() {
        BankNotifParser.amount("1.500") shouldBe 1_500.0
        BankNotifParser.amount("1.500,50") shouldBe 1_500.5
        BankNotifParser.amount("10,000.00") shouldBe 10_000.0
        BankNotifParser.amount("25000") shouldBe 25_000.0
        BankNotifParser.amount("73.000.") shouldBe 73_000.0
    }
}
