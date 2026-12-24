package com.heybox.checkin

import com.heybox.checkin.data.LocalAccount
import com.heybox.checkin.data.MigrationAccount
import com.heybox.checkin.data.MigrationHeyboxCredential
import com.heybox.checkin.data.MigrationPayload
import com.heybox.checkin.data.MigrationPlanner
import com.heybox.checkin.data.MigrationSettings
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationPlanTest {

    private fun at(day: Int): Long =
        Calendar.getInstance().apply {
            clear()
            set(2026, 11, day, 9, 10)
        }.timeInMillis

    private fun heybox(slot: Int = 0, id: String = "10001", days: Int = 1) = MigrationAccount(
        platform = Platform.HEYBOX,
        slot = slot,
        accountId = id,
        displayName = null,
        alias = "小黑盒 $id",
        paused = false,
        expiresAt = null,
        heybox = MigrationHeyboxCredential(id, "pkey", "dev", "tok"),
        cookies = null,
        options = null,
        shares = emptySet(),
        records = (1..days).map {
            RunRecord.fromPlatform(at = at(it), platform = Platform.HEYBOX, success = true, summary = "ok")
        },
    )

    private fun bili(slot: Int = 0, id: String = "20002", days: Int = 1) = MigrationAccount(
        platform = Platform.BILIBILI,
        slot = slot,
        accountId = id,
        displayName = null,
        alias = "",
        paused = false,
        expiresAt = null,
        heybox = null,
        cookies = mapOf("SESSDATA" to "s"),
        options = null,
        shares = emptySet(),
        records = (1..days).map {
            RunRecord.fromPlatform(at = at(it), platform = Platform.BILIBILI, success = true, summary = "ok")
        },
    )

    private fun payload(
        accounts: List<MigrationAccount>,
        order: List<String> = emptyList(),
    ) = MigrationPayload(
        version = "2.7.0",
        createdAt = 1L,
        accounts = accounts,
        settings = MigrationSettings(
            scheduled = true,
            startHour = 8,
            endHour = 20,
            windowBias = "uniform",
            hideFromRecents = false,
            appearance = "auto",
            successNotify = true,
            nightQuiet = false,
            pushDigest = false,
            push = emptyList(),
        ),
        order = order,
        deviceIds = emptyMap(),
    )

    @Test
    fun `新机按平台最低空槽分配`() {
        val plan = MigrationPlanner.build(
            local = emptyList(),
            payload = payload(
                accounts = listOf(heybox(slot = 1, id = "10002"), bili(slot = 0, id = "20002"), bili(slot = 1, id = "20003")),
            ),
        )

        assertEquals(3, plan.addedCount)
        assertEquals(0, plan.updatedCount)
        assertTrue(plan.skipped.isEmpty())
        assertEquals(0, plan.accounts.first { it.account.accountId == "10002" }.target?.slot)
        assertEquals(0, plan.accounts.first { it.account.accountId == "20002" }.target?.slot)
        assertEquals(1, plan.accounts.first { it.account.accountId == "20003" }.target?.slot)
    }

    @Test
    fun `同账号原地更新，不同账号进另一个空槽`() {
        val local = listOf(
            LocalAccount(Platform.HEYBOX, 0, "10001", "夜航"),
            LocalAccount(Platform.BILIBILI, 0, "20002", "B站号"),
        )
        val plan = MigrationPlanner.build(
            local = local,
            payload = payload(
                accounts = listOf(
                    heybox(slot = 0, id = "10001"),
                    bili(slot = 0, id = "20002"),
                    bili(slot = 1, id = "20009"),
                ),
            ),
        )

        assertEquals(1, plan.addedCount)
        assertEquals(2, plan.updatedCount)
        assertEquals(0, plan.accounts.first { it.account.accountId == "10001" }.target?.slot)
        assertEquals(0, plan.accounts.first { it.account.accountId == "20002" }.target?.slot)
        assertEquals(1, plan.accounts.first { it.account.accountId == "20009" }.target?.slot)
    }

    @Test
    fun `两个槽都占满时跳过多出来的账号`() {
        val local = listOf(
            LocalAccount(Platform.BILIBILI, 0, "20001", "旧号 1"),
            LocalAccount(Platform.BILIBILI, 1, "20002", "旧号 2"),
        )
        val plan = MigrationPlanner.build(
            local = local,
            payload = payload(accounts = listOf(bili(slot = 0, id = "20009", days = 3))),
        )

        assertEquals(0, plan.addedCount)
        assertEquals(0, plan.updatedCount)
        assertEquals(1, plan.skipped.size)
        assertNull(plan.accounts.single().target)
        assertEquals(0, plan.totalDays)
    }

    @Test
    fun `本地占了一个槽时另一个槽分给新账号，超出的跳过`() {
        val local = listOf(LocalAccount(Platform.BILIBILI, 1, "20002", "旧号"))
        val plan = MigrationPlanner.build(
            local = local,
            payload = payload(accounts = listOf(bili(slot = 0, id = "20003"), bili(slot = 1, id = "20004"))),
        )

        assertEquals(1, plan.addedCount)
        assertEquals(1, plan.skipped.size)
        assertEquals(0, plan.accounts.first { it.account.accountId == "20003" }.target?.slot)
        assertNull(plan.accounts.first { it.account.accountId == "20004" }.target)
    }

    @Test
    fun `导入顺序按迁移包顺序映射并保留本机额外账号`() {
        val local = listOf(
            LocalAccount(Platform.HEYBOX, 0, "10001", "夜航"),
            LocalAccount(Platform.SMZDM, 0, "30003", "值得买"),
        )
        val payload = payload(
            accounts = listOf(
                heybox(slot = 0, id = "10001"),
                bili(slot = 0, id = "20002"),
            ),
            order = listOf("bilibili:20002", "heybox:10001"),
        )
        val plan = MigrationPlanner.build(local, payload)

        val refs = MigrationPlanner.order(local, payload, plan)
        assertEquals(
            listOf("bilibili:0", "heybox:0", "smzdm:0"),
            refs.map { it.id },
        )
    }

    @Test
    fun `总天数只统计真正恢复的账号`() {
        val local = listOf(
            LocalAccount(Platform.BILIBILI, 0, "20001", "旧号 1"),
            LocalAccount(Platform.BILIBILI, 1, "20002", "旧号 2"),
        )
        val plan = MigrationPlanner.build(
            local = local,
            payload = payload(
                accounts = listOf(
                    heybox(slot = 0, id = "10001", days = 5),
                    bili(slot = 0, id = "20009", days = 7),
                ),
            ),
        )

        assertEquals(5, plan.totalDays)
        assertEquals(1, plan.skipped.size)
    }
}
