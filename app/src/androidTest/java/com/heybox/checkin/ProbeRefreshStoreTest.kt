package com.heybox.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.core.platform.SessionProbeResult
import com.heybox.checkin.data.AccountEntry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformStore
import com.heybox.checkin.data.SessionHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 探测刷新后的凭据要写回，但不能顺手改账号状态。
 *
 * 背景：杉果刷新会让旧 refresh_token 立刻作废。以前自检/诊断包走 probeAll 只拿结论
 * 不写回，自检成功刷新一次反而把手里换成了已作废的旧令牌，下一趟就被判成登录过期。
 */
@RunWith(AndroidJUnit4::class)
class ProbeRefreshStoreTest {

    @Test
    fun 探测刷新后的凭据会写回且不改账号状态() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val slot = AccountRegistry.freeSlot(context, Platform.SONKWO)
        assumeTrue("没有空槽位，跳过探测写回测试", slot != null)
        val store = PlatformStore(context)
        val ref = AccountRef(Platform.SONKWO, slot!!)
        val accountId = "sonkwo-probe-test-${System.currentTimeMillis()}"
        try {
            store.upsert(Platform.SONKWO, slot, accountId, displayName = "测试杉果")
            store.saveCookies(
                ref,
                mapOf(
                    "access_token" to "old-token",
                    "refresh_token" to "old-rt",
                    "access_token_expires_in" to "1000",
                ),
            )
            store.markExpired(ref)
            val entry = AccountEntry(
                ref = ref,
                label = "测试杉果",
                platform = Platform.SONKWO,
                slot = slot,
                expired = true,
                paused = false,
                hasCredentials = true,
            )
            val fresh = mapOf(
                "access_token" to "new-token",
                "refresh_token" to "new-rt",
                "access_token_expires_in" to "2000",
            )
            SessionHealth.rememberRefreshed(context, entry, SessionProbeResult.Ok(fresh))

            val saved = store.cookies(ref)
            assertEquals("new-token", saved?.get("access_token"))
            assertEquals("new-rt", saved?.get("refresh_token"))
            assertEquals("2000", saved?.get("access_token_expires_in"))
            assertTrue("探测写回不该清掉「已过期」标记", store.expired(ref))
        } finally {
            store.remove(ref)
        }
    }
}
