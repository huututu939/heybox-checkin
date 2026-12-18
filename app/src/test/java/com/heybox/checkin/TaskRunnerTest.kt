package com.heybox.checkin

import com.heybox.checkin.core.AppInfo
import com.heybox.checkin.core.DeviceInfo
import com.heybox.checkin.core.HeyboxClient
import com.heybox.checkin.core.HeyboxConfig
import com.heybox.checkin.core.PreparedRequest
import com.heybox.checkin.core.RunBudget
import com.heybox.checkin.core.RunTimeoutException
import com.heybox.checkin.core.SessionExpiredException
import com.heybox.checkin.core.SessionInfo
import com.heybox.checkin.core.TaskParser
import com.heybox.checkin.core.TaskRunner
import com.heybox.checkin.core.Transport
import kotlin.math.floor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编排层的端到端单测：用假 Transport 把「已签 / 完整跑一遍 / 签到不确认 / 分享不结算 /
 * 账号不匹配」都走一遍。真实停顿通过 `pause` 注入空实现，测试不会真的等几十秒。
 */
class TaskRunnerTest {

    private val account = "100000000"
    private val today = floor((System.currentTimeMillis() / 1000.0 + 8 * 3600) / 86400).toLong()

    private fun client(api: Transport) = HeyboxClient(
        HeyboxConfig(
            session = SessionInfo(heyboxId = account, pkey = "pkey", deviceId = "device"),
            device = DeviceInfo(model = "test", osVersion = "17"),
            app = AppInfo(),
        ),
        api,
    )

    private fun ok(result: String) = """{"status":"ok","result":$result}"""

    /** 有状态的假接口：签到后余额上涨，分享上报三次后对应任务变成 finish。 */
    private inner class FakeApi(
        private val signNeverConfirms: Boolean = false,
        private val shareNeverSettles: Boolean = false,
        private val wrongUser: Boolean = false,
        /** 签到接口报的奖励；null 表示接口没给。 */
        private val signReward: Long? = null,
        /** 签到接口报的会员加成；null 表示接口没给。 */
        private val memberReward: Long? = null,
        /** 签到成功后的状态轮询故意返回 0，验证不会覆盖前面拿到的奖励。 */
        private val zeroStateReward: Boolean = false,
        /** H 币流水里今天的签到入账；只在签到奖励字段缺失时被读取。 */
        private val ledgerReward: Long? = null,
        /** 任务列表余额不随签到上涨，模拟奖励结算晚于签到状态。 */
        private val staleBalance: Boolean = false,
        /** 签到已经成功，但响应在网络上丢了（超时）。 */
        private val signResponseLost: Boolean = false,
    ) : Transport {
        var signed = false
        var signCalls = 0
        var reportCalls = 0
        /** 任务列表被查了几次：一轮执行里这个数字直接决定会不会被限流。 */
        var taskListCalls = 0
        private val finishedShares = mutableSetOf<String>()
        private var shareIndex = 0
        private var reportsForShare = 0

        override fun execute(request: PreparedRequest): String {
            val url = request.url
            return when {
                "sign_v4/get_sign_state" in url -> {
                    val reward = when {
                        zeroStateReward && signed -> ""","sign_in_coin":0,"sign_in_member_coin":0"""
                        signReward != null || memberReward != null -> buildString {
                            if (signReward != null) append(""","sign_in_coin":$signReward""")
                            if (memberReward != null) append(""","sign_in_member_coin":$memberReward""")
                        }
                        else -> ""
                    }
                    ok(
                        """{"state":"${if (signed && !signNeverConfirms) "ok" else "no"}","signed_date":$today$reward}""",
                    )
                }

                "sign_v3/sign" in url -> {
                    signCalls++
                    if (!signNeverConfirms) signed = true
                    if (signResponseLost) throw java.net.SocketTimeoutException("响应丢失")
                    val reward = buildString {
                        if (signReward != null) append(""","sign_in_coin":$signReward""")
                        if (memberReward != null) append(""","sign_in_member_coin":$memberReward""")
                    }
                    ok("""{"state":"ok"$reward}""")
                }

                "/task/list_v2/" in url -> {
                    taskListCalls++
                    ok(tasks())
                }

                "/store/hcoin/history/" in url -> {
                    val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).apply {
                        timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
                    }.format(java.util.Date())
                    val rows = if (ledgerReward != null && signed) {
                        """{"timestamp":"$date 08:00","event_desc":"完成签到任务","type":"inc","value":$ledgerReward}"""
                    } else {
                        ""
                    }
                    ok("""{"history":[$rows]}""")
                }

                "/account/data_report/" in url -> {
                    reportCalls++
                    reportsForShare++
                    // 每个分享是 show / tap / success 三次上报
                    if (reportsForShare == 3) {
                        if (!shareNeverSettles) finishedShares += TaskParser.SHARE_IDS[shareIndex]
                        shareIndex++
                        reportsForShare = 0
                    }
                    ok("{}")
                }

                "/bbs/app/feeds" in url -> ok("""{"links":[{"linkid":"11","h_src":"post"}]}""")
                "/game/all_recommend/v2" in url -> ok("""{"list":[{"appid":"22","h_src":"game"}]}""")
                "/bbs/app/link/game/comments" in url -> ok("""{"links":[{"linkid":"33","userid":"44"}]}""")
                "/game/comment/share_data/" in url -> ok("""{"comment_detail":{"linkid":"55"}}""")
                else -> throw IllegalStateException("unexpected url: $url")
            }
        }

        private fun tasks(): String {
            fun state(id: String) = when {
                id == "sign" -> if (signed) "finish" else "waiting"
                id in finishedShares -> "finish"
                else -> "waiting"
            }
            val userid = if (wrongUser) "999" else account
            val exp = if (signed) 100 else 10
            val coin = if (signed && !staleBalance) 300 else 100
            return """{
                "user":{"userid":"$userid","battery":5,"level_info":{"exp":$exp,"coin":$coin,"level":1,"max_exp":100}},
                "task_list":[{"title":"每日任务","tasks":[
                    {"report_extra":{"task_id":"sign"},"state":"${state("sign")}"},
                    {"report_extra":{"task_id":"1"},"state":"${state("1")}"},
                    {"report_extra":{"task_id":"19"},"state":"${state("19")}"},
                    {"report_extra":{"task_id":"31"},"state":"${state("31")}"}
                ]}]
            }"""
        }
    }

    private fun runner(api: FakeApi, shares: Set<String> = TaskParser.SHARE_IDS.toSet()) =
        TaskRunner(client(api), account, enabledShares = shares, pause = {})

    /**
     * 预算超时的用例：把墙钟往前拨，模拟进程被系统挂起后恢复。
     *
     * @param freezeAfterUrl 命中这个接口后就把墙钟拨过去（冻结发生在请求发出之后）。
     */
    private fun frozenRunner(
        api: FakeApi,
        freezeAfterUrl: String,
        freezeMs: Long = 60 * 60_000L,
        idleLimitMs: Long = 3 * 60_000L,
    ): Pair<TaskRunner, () -> Long> {
        var now = 1_000_000L
        val clock = { now }
        val freezing = object : Transport {
            override fun execute(request: PreparedRequest): String {
                val body = api.execute(request)
                if (freezeAfterUrl in request.url) now += freezeMs
                return body
            }
        }
        val budget = RunBudget(idleLimitMs = idleLimitMs, now = clock)
        val runner = TaskRunner(
            client(freezing),
            account,
            enabledShares = TaskParser.SHARE_IDS.toSet(),
            pause = {},
            budget = budget,
        )
        return runner to clock
    }

    @Test
    fun `预算超时时中止执行并抛出超时异常`() {
        val api = FakeApi()
        val (runner, _) = frozenRunner(api, freezeAfterUrl = "/task/list_v2/")
        val error = assertThrows(RunTimeoutException::class.java) {
            runBlocking { runner.runDaily() }
        }
        // 超时发生在第一次状态轮询之后
        assertTrue(error.step.contains("签到") || error.step.contains("分享"))
    }

    @Test
    fun `预算够用时正常跑完`() {
        val api = FakeApi()
        val (runner, _) = frozenRunner(api, freezeAfterUrl = "/never-hit-url", freezeMs = 1_000L)
        val report = runBlocking { runner.runDaily() }
        assertEquals(1, api.signCalls)
        assertEquals(9, api.reportCalls)
        assertTrue(report.snapshot.tasks.all { it.state == "finish" })
    }

    @Test
    fun `被冻结很久后中止而不是继续傻等`() {
        val api = FakeApi()
        // 冻结一整天
        val (runner, _) = frozenRunner(api, freezeAfterUrl = "/task/list_v2/", freezeMs = 24 * 3600_000L)
        assertThrows(RunTimeoutException::class.java) {
            runBlocking { runner.runDaily() }
        }
        // 关键：不能把三个分享都跑完——一冻结就该退出
        assertTrue(api.reportCalls < 9)
    }

    @Test
    fun `已签到且分享全关时只做核对`() {
        val api = FakeApi().apply { signed = true }
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertEquals("skipped", report.execution["sign"])
        assertEquals(0, api.signCalls)
        assertEquals(0, api.reportCalls)
        assertEquals(0L, report.expDelta)
    }

    @Test
    fun `收尾不再重查任务列表`() {
        // 真机诊断里一轮执行打了 3 次 task/list_v2（其中两次隔 0.4 秒连着），
        // 小黑盒回「请求过于频繁」。收尾那次可以直接复用结算轮询拿到的快照。
        val api = FakeApi().apply { signed = true }
        runBlocking { runner(api).runDaily() }

        // 只有开头那次 inspect 需要任务列表；三个分享的结算轮询各一次，
        // 但这里都第一轮就 finish 了，所以合计是「开头 1 次 + 每分享 1 次」
        assertEquals(4, api.taskListCalls)
    }

    @Test
    fun `完整跑一遍签到和三个分享`() {
        val api = FakeApi()
        val report = runBlocking { runner(api).runDaily() }

        assertEquals(1, api.signCalls)
        // 三个分享各 show / tap / success 三次上报
        assertEquals(9, api.reportCalls)
        assertEquals("executed", report.execution["sign"])
        assertEquals("executed", report.execution["1"])
        assertEquals("executed", report.execution["19"])
        assertEquals("executed", report.execution["31"])
        assertEquals(90L, report.expDelta)
        assertEquals(200L, report.coinDelta)
        assertTrue(report.snapshot.tasks.all { it.state == "finish" })
    }

    @Test
    fun `签到未确认到账就停止`() {
        val api = FakeApi(signNeverConfirms = true)
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { runner(api, shares = emptySet()).runDaily() }
        }
        assertTrue(error.message.orEmpty().contains("签到未确认到账"))
        assertEquals(0, api.reportCalls)
    }

    @Test
    fun `分享上报后未结算就停止`() {
        val api = FakeApi(shareNeverSettles = true)
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { runner(api).runDaily() }
        }
        assertTrue(error.message.orEmpty().contains("未结算"))
    }

    @Test
    fun `账号不匹配按登录过期处理`() {
        val api = FakeApi(wrongUser = true)
        assertThrows(SessionExpiredException::class.java) {
            runBlocking { runner(api).inspect() }
        }
    }

    @Test
    fun `签到成功但余额未结算时用签到奖励补上增量`() {
        val api = FakeApi(signReward = 110, staleBalance = true)
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertEquals(100L, report.snapshot.coin)
        assertEquals(110L, report.coinDelta)
    }

    @Test
    fun `签到奖励包含会员加成`() {
        val api = FakeApi(signReward = 110, memberReward = 20, staleBalance = true)
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertEquals(130L, report.coinDelta)
    }

    @Test
    fun `状态轮询返回 0 不覆盖已拿到的签到奖励`() {
        val api = FakeApi(signReward = 110, staleBalance = true, zeroStateReward = true)
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertEquals(110L, report.coinDelta)
    }

    @Test
    fun `签到响应丢失但状态里有会员加成时仍能补上`() {
        val api = FakeApi(
            signResponseLost = true,
            signReward = 110,
            memberReward = 20,
            staleBalance = true,
        )
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertEquals(130L, report.coinDelta)
    }

    @Test
    fun `签到奖励字段缺失时从 H 币流水补增量`() {
        val api = FakeApi(ledgerReward = 120, staleBalance = true)
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertEquals(120L, report.coinDelta)
    }

    @Test
    fun `签到成功但流水没有这一笔时标记未入账`() {
        val api = FakeApi(signReward = 110, staleBalance = true)
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertTrue("流水里没有签到入账，应标记未入账", report.signUnpaid)
    }

    @Test
    fun `流水里有签到入账时不标记未入账`() {
        val api = FakeApi(signReward = 110, ledgerReward = 110, staleBalance = true)
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertTrue("流水已经记账，不应报未入账", !report.signUnpaid)
    }

    @Test
    fun `签到响应丢失但状态已成功时按成功处理`() {
        val api = FakeApi(signResponseLost = true, signReward = 110, staleBalance = true)
        val report = runBlocking { runner(api, shares = emptySet()).runDaily() }

        assertEquals(1, api.signCalls)
        assertEquals(110L, report.coinDelta)
    }
}
