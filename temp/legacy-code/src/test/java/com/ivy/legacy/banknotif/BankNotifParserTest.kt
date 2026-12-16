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
        BankNotifParser.parse("You spent IDR 9,500.00 at Groceries.") shouldBe
            BankNotifParser.Parsed(12_500.0, income = false, party = "Groceries")
    }

    @Test
    fun incomingTransfer() {
        BankNotifParser.parse("Kamu menerima Rp50.000 dari BUDI SANTOSO.") shouldBe
            BankNotifParser.Parsed(50_000.0, income = true, party = "BUDI SANTOSO")
    }

    @Test
    fun jagoPaymentKeepsFullMerchant() {
        BankNotifParser.parse(
            "Kamu telah membayar Rp 15.000 ke SOTO PAK DI SAWOJAJAR, MLG. Butuh bantuan? Silakan Tanya Jago di 1500 746."
        )?.party shouldBe "SOTO PAK DI SAWOJAJAR, MLG"
    }

    @Test
    fun jagoEmailIgnoresFooter() {
        BankNotifParser.parse(
            "Kamu telah membayar ke SOTO PAK DI SAWOJAJAR, MLG\uD83D\uDCB8\nRingkasan transaksi Dari 100200300400 " +
                "Ke SOTO PAK DI SAWOJAJAR, MLG 9360000000000000001 Jumlah Rp 15.000 " +
                "Dari nabung, transaksi, hingga investasi, lakukan dengan caramu sendiri."
        )?.party shouldBe "SOTO PAK DI SAWOJAJAR, MLG"
    }

    @Test
    fun footerAloneIsNoMerchant() {
        BankNotifParser.parse(
            "Jumlah Rp 15.000. Dari nabung, transaksi, hingga investasi, lakukan dengan caramu sendiri."
        )?.party shouldBe null
    }

    @Test
    fun bcaEmailPaymentTo() {
        BankNotifParser.parse(
            "| Transaction Type | : | QRIS Payment |\n| Payment to | : | IDM INDOMARET D |\n" +
                "| Merchant Location | : | KOTA CONTOH |\n| Total Payment | : | IDR 9,500.00 |"
        )?.party shouldBe "IDM INDOMARET D"
    }

    @Test
    fun bluEmail() {
        BankNotifParser.parse(
            "Total Bayar Rp25.000,00 Budi bluAccount Kedai Kopi Contoh Order ID 111222333-444555666"
        )?.party shouldBe "Kedai Kopi Contoh"
    }

    @Test
    fun bluQrisPush() {
        BankNotifParser.parse("Transaksi di WARUNG CONTOH SUHAT, LWK Rp 14.000 berhasil") shouldBe
            BankNotifParser.Parsed(14_000.0, income = false, party = "WARUNG CONTOH SUHAT, LWK")
    }

    @Test
    fun bluQrisEmail() {
        BankNotifParser.parse(
            "Total\nRp14.000,00\nBudi Contoh\nbluAccount\nWARUNG CONTOH SUHAT, LWK\nMALANG\n" +
                "Tipe Transaksi\nQRIS\nBiaya Termasuk PPN (Bila ada)"
        ) shouldBe BankNotifParser.Parsed(14_000.0, income = false, party = "WARUNG CONTOH SUHAT, LWK")
    }

    @Test
    fun bluIncomingIsIncome() {
        BankNotifParser.parse("Hore! Ada dana masuk Rp 519.230 dari BUDI SANTOSO")?.income shouldBe true
    }

    @Test
    fun wordsInsideOtherWordsDoNotCount() {
        BankNotifParser.isIncome("Nama pengirim Budi, biaya termasuk PPN Rp 1.000") shouldBe false
    }

    @Test
    fun jagoPocketWithdrawal() {
        BankNotifParser.pocketMove(
            "Kamu menarik Rp500.000 dari Kantong Tabungan Contoh. Butuh bantuan? Silakan Tanya Jago di 1500 746."
        ) shouldBe BankNotifParser.PocketMove(from = "Tabungan Contoh", to = null)
    }

    @Test
    fun jagoPocketToPocket() {
        BankNotifParser.pocketMove("Kamu memindahkan Rp50.000 dari Kantong Utama ke Kantong Langganan.") shouldBe
            BankNotifParser.PocketMove(from = "Utama", to = "Langganan")
    }

    @Test
    fun noPocket() {
        BankNotifParser.pocketMove("Kamu telah membayar Rp 15.000 ke SOTO PAK DI SAWOJAJAR, MLG.") shouldBe null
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
