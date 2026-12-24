package com.heybox.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.core.AppInfo
import com.heybox.checkin.core.DeviceInfo
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.core.SessionInfo
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.MigrationCrypto
import com.heybox.checkin.data.MigrationImport
import com.heybox.checkin.data.MigrationPackage
import com.heybox.checkin.data.MigrationPlanner
import com.heybox.checkin.data.MigrationSnapshot
import com.heybox.checkin.data.MigrationTransfer
import com.heybox.checkin.data.MigrationUri
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformOptions
import com.heybox.checkin.data.PlatformStore
import com.heybox.checkin.data.RunRecord
import com.heybox.checkin.data.SessionStore
import com.heybox.checkin.data.localMigrationAccounts
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 在 Android 运行时上验证一次完整的「快照 → 加密 → 解密 → 导入」。
 *
 * 只创建临时测试账号并只导入这两个账号，结束无论成败都清掉；槽位不够就跳过，
 * 不会动到机器上已有的真实账号。
 */
@RunWith(AndroidJUnit4::class)
class MigrationStoreTest {

    @Test
    fun 迁移包能在设备上还原凭据历史与选项() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val heyboxSlot = AccountRegistry.freeSlot(context, Platform.HEYBOX)
        val biliSlot = AccountRegistry.freeSlot(context, Platform.BILIBILI)
        assumeTrue("没有空槽位，跳过迁移测试", heyboxSlot != null && biliSlot != null)

        val stamp = System.currentTimeMillis()
        val heyboxId = "mig-test-hb-$stamp"
        val biliId = "mig-test-bili-$stamp"
        val hbStore = SessionStore(context, heyboxSlot!!)
        val platformStore = PlatformStore(context)
        val biliRef = AccountRef(Platform.BILIBILI, biliSlot!!)
        val day = stamp - 3600_000L

        try {
            hbStore.save(
                HeyboxConfig(
                    session = SessionInfo(heyboxId, "pkey-mig-test", "dev-mig-test", "tok-mig-test"),
                    device = DeviceInfo("model", "os", "360"),
                    app = AppInfo(),
                ),
            )
            hbStore.upsertAccount(heyboxSlot, heyboxId, alias = "迁移测试", now = stamp)
            hbStore.setShareTaskEnabled("1", true)
            hbStore.setPaused(false)
            hbStore.mergeHistory(listOf(RunRecord.fromPlatform(day, Platform.HEYBOX, true, "迁移测试")))

            platformStore.upsert(
                platform = Platform.BILIBILI,
                slot = biliSlot,
                accountId = biliId,
                displayName = "测试B站",
                alias = "B站测试",
                now = stamp,
            )
            platformStore.saveCookies(
                biliRef,
                mapOf("SESSDATA" to "secret-mig-test", "DedeUserID" to biliId),
                displayName = "测试B站",
            )
            platformStore.setOptions(biliRef, PlatformOptions(share = true))
            platformStore.setPaused(biliRef, true)
            platformStore.mergeHistory(biliRef, listOf(RunRecord.fromPlatform(day, Platform.BILIBILI, true, "迁移测试")))

            val captured = MigrationSnapshot.capture(context, now = stamp)
            val mine = captured.copy(
                accounts = captured.accounts.filter { it.accountId == heyboxId || it.accountId == biliId },
                order = emptyList(),
                deviceIds = emptyMap(),
            )
            assertEquals(2, mine.accounts.size)

            val text = MigrationPackage.encode(mine)
            val sealed = MigrationCrypto.sealWithPassphrase(
                text.toByteArray(Charsets.UTF_8),
                "migrate-test-pass".toCharArray(),
                iterations = 10_000,
            )
            val opened = String(
                MigrationCrypto.openWithPassphrase(sealed, "migrate-test-pass".toCharArray()),
                Charsets.UTF_8,
            )
            val restored = MigrationPackage.decode(opened)!!
            assertEquals(2, restored.accounts.size)

            // 删掉本机账号，模拟一台新手机
            hbStore.removeAccount(heyboxSlot)
            platformStore.remove(biliRef)

            val plan = MigrationPlanner.build(localMigrationAccounts(context), restored)
            assertEquals(2, plan.addedCount)
            val result = MigrationImport.apply(context, restored, plan)
            assertEquals(2, result.added)
            assertEquals(0, result.failed.size)

            val newHeyboxRef = plan.accounts.first { it.account.accountId == heyboxId }.target!!
            val newBiliRef = plan.accounts.first { it.account.accountId == biliId }.target!!
            assertEquals(heyboxId, AccountRegistry.identity(context, newHeyboxRef))
            val imported = SessionStore(context, newHeyboxRef.slot).storedSession()
            assertEquals("pkey-mig-test", imported?.pkey)
            assertEquals("dev-mig-test", imported?.deviceId)
            assertEquals("tok-mig-test", imported?.tokenId)
            assertTrue("1" in SessionStore(context, newHeyboxRef.slot).enabledShares())
            assertEquals(1, AccountRegistry.history(context, newHeyboxRef).size)

            assertEquals(biliId, AccountRegistry.identity(context, newBiliRef))
            val importedCookies = PlatformStore(context).cookies(newBiliRef)
            assertEquals("secret-mig-test", importedCookies?.get("SESSDATA"))
            assertTrue(PlatformStore(context).options(newBiliRef).share)
            assertTrue(PlatformStore(context).paused(newBiliRef))
            assertEquals(1, AccountRegistry.history(context, newBiliRef).size)
        } finally {
            AccountRegistry.all(context).forEach { entry ->
                val id = AccountRegistry.identity(context, entry.ref)
                if (id == heyboxId || id == biliId) {
                    when (entry.platform) {
                        Platform.HEYBOX -> runCatching { SessionStore(context, entry.slot).removeAccount(entry.slot) }
                        else -> runCatching { PlatformStore(context).remove(entry.ref) }
                    }
                }
            }
        }
    }

    @Test
    fun 局域网直传在设备上能完成一次收发() {
        val plain = "device-lan-test".toByteArray()
        val key = MigrationCrypto.randomKey()
        val cipher = MigrationCrypto.sealWithKey(plain, key)
        val token = MigrationUri.randomToken()
        val host = MigrationTransfer.Host(cipher, token, timeoutMs = 5_000, server = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")))
        val pool = Executors.newSingleThreadExecutor()
        try {
            val future = pool.submit<MigrationTransfer.HostResult> { host.await() }
            val received = MigrationTransfer.receive("127.0.0.1", host.port, token, 3_000, 3_000)
            assertArrayEquals(cipher, received)
            assertEquals(plain.toList(), MigrationCrypto.openWithKey(received, key).toList())
            assertEquals(MigrationTransfer.HostResult.Delivered, future.get(5, TimeUnit.SECONDS))
        } finally {
            host.close()
            pool.shutdownNow()
        }
    }
}
