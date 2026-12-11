package com.ivy.settings.update

import io.kotest.matchers.shouldBe
import org.junit.Test

class UpdaterTest {

    private fun release(tag: String) = Release(
        tag = tag,
        versionName = Updater.versionName(tag),
        versionCode = Updater.versionCode(tag),
        notes = "",
        apkUrl = "",
        shaUrl = null,
    )

    @Test
    fun `version code is the number after the last dash`() {
        Updater.versionCode("v2026.12.12-1650") shouldBe 1650L
        Updater.versionCode("v2026.12.12") shouldBe null
    }

    @Test
    fun `version name shows date and code`() {
        Updater.versionName("v2026.12.12-1650") shouldBe "2026.12.12 (1650)"
    }

    @Test
    fun `newer only when the code is higher`() {
        Updater.isNewer(release("v2026.12.12-1650"), 1649) shouldBe true
        Updater.isNewer(release("v2026.12.12-1650"), 1650) shouldBe false
        Updater.isNewer(release("v2026.12.12"), 1) shouldBe false
    }
}
