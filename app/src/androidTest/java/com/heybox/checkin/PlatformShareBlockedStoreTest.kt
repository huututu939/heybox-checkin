package com.heybox.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.data.AccountRef
import com.heybox.checkin.data.AccountRegistry
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.PlatformStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** B 站分享风控暂停的落盘：能读、能过期、删账号能清干净。 */
@RunWith(AndroidJUnit4::class)
class PlatformShareBlockedStoreTest {

    @Test
    fun 分享暂停状态能读写并随账号删除清理() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val slot = AccountRegistry.freeSlot(context, Platform.BILIBILI)
        assumeTrue("没有空槽位，跳过分享暂停测试", slot != null)
        val store = PlatformStore(context)
        val ref = AccountRef(Platform.BILIBILI, slot!!)
        try {
            store.upsert(
                Platform.BILIBILI,
                slot,
                "bili-share-test-${System.currentTimeMillis()}",
                displayName = "测试B站",
            )
            assertFalse(store.shareBlocked(ref))
            store.setShareBlocked(ref, System.currentTimeMillis() + 60_000L)
            assertTrue(store.shareBlocked(ref))
            store.clearShareBlocked(ref)
            assertFalse(store.shareBlocked(ref))

            store.setShareBlocked(ref, System.currentTimeMillis() + 60_000L)
            store.remove(ref)
            assertFalse("删除账号后不能留下暂停状态", store.shareBlocked(ref))
        } finally {
            store.remove(ref)
        }
    }
}
