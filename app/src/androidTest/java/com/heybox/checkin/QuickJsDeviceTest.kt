package com.heybox.checkin

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.core.script.QuickJsError
import com.heybox.checkin.core.script.QuickJsException
import com.heybox.checkin.core.script.QuickJsSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** QuickJS 原生沙箱的 PoC 验证：基本求值、无宿主能力、超时、取消、内存与栈上限。 */
@RunWith(AndroidJUnit4::class)
class QuickJsDeviceTest {

    @Test
    fun 基本求值与中文返回值() {
        QuickJsSession().use { session ->
            assertEquals("3", session.eval("1 + 2"))
            assertEquals("你好", session.eval("\"你好\""))
            assertEquals(
                """{"a":1,"b":"x"}""",
                session.eval("JSON.stringify({a: 1, b: 'x'})"),
            )
        }
    }

    @Test
    fun 不暴露文件模块与宿主能力() {
        QuickJsSession().use { session ->
            assertEquals("undefined", session.eval("typeof require"))
            assertEquals("undefined", session.eval("typeof std"))
            assertEquals("undefined", session.eval("typeof os"))
            assertEquals("undefined", session.eval("typeof process"))
        }
    }

    @Test
    fun 死循环会被墙钟超时打断() {
        QuickJsSession().use { session ->
            val started = System.nanoTime()
            try {
                session.eval("while (true) {}", timeoutMs = 200)
                fail("死循环应该被超时打断")
            } catch (e: QuickJsException) {
                assertEquals(QuickJsError.TIMEOUT, e.kind)
            }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("超时打断太慢：${elapsedMs}ms", elapsedMs < 2_000)
        }
    }

    @Test
    fun 外部取消能打断长循环() {
        val session = QuickJsSession()
        try {
            val started = CountDownLatch(1)
            val done = CountDownLatch(1)
            var error: QuickJsException? = null
            val thread = Thread {
                try {
                    started.countDown()
                    session.eval("while (true) {}", timeoutMs = 30_000)
                } catch (e: QuickJsException) {
                    error = e
                } finally {
                    done.countDown()
                }
            }
            thread.start()
            assertTrue(started.await(2, TimeUnit.SECONDS))
            Thread.sleep(100)
            val cancelledAt = System.nanoTime()
            session.cancel()
            assertTrue("取消后脚本没有及时退出", done.await(2, TimeUnit.SECONDS))
            assertEquals(QuickJsError.CANCELLED, error?.kind)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelledAt)
            assertTrue("取消打断太慢：${elapsedMs}ms", elapsedMs < 1_500)
        } finally {
            session.close()
        }
    }

    @Test
    fun 超过内存上限会失败() {
        QuickJsSession().use { session ->
            try {
                session.eval(
                    "let a = []; while (true) { a.push(new Array(10000).fill(1)); }",
                    timeoutMs = 5_000,
                    memoryLimitBytes = 8L * 1024 * 1024,
                )
                fail("无限分配应该触发内存上限")
            } catch (e: QuickJsException) {
                assertEquals(QuickJsError.OUT_OF_MEMORY, e.kind)
            }
        }
    }

    @Test
    fun 超过栈上限会失败() {
        QuickJsSession().use { session ->
            try {
                session.eval(
                    "function f() { return f() + 1; } f()",
                    timeoutMs = 2_000,
                    stackLimitBytes = 256L * 1024,
                )
                fail("无限递归应该触发栈上限")
            } catch (e: QuickJsException) {
                assertEquals(QuickJsError.STACK_OVERFLOW, e.kind)
            }
        }
    }

    @Test
    fun 语法错误归类为脚本错误() {
        QuickJsSession().use { session ->
            try {
                session.eval("function (")
                fail("语法错误应该抛异常")
            } catch (e: QuickJsException) {
                assertEquals(QuickJsError.SCRIPT, e.kind)
            }
        }
    }

    @Test
    fun 每次求值互不残留全局状态() {
        QuickJsSession().use { session ->
            session.eval("globalThis.__leak = 1")
            assertEquals("undefined", session.eval("typeof globalThis.__leak"))
        }
    }

    @Test
    fun cancel与close并发调用不会崩() {
        repeat(20) {
            val session = QuickJsSession()
            val worker = Thread {
                runCatching { session.eval("while (true) {}", timeoutMs = 5_000) }
            }
            worker.start()
            Thread.sleep(5)
            val closer = Thread {
                session.cancel()
                session.close()
            }
            closer.start()
            closer.join(3_000)
            worker.join(3_000)
            assertTrue("并发关闭后求值线程没有退出", !worker.isAlive)
        }
    }

    @Test
    fun 关闭后调用cancel与completeHttp不崩溃() {
        val session = QuickJsSession()
        session.close()
        session.cancel()
        session.completeHttp(1, true, "x")
        session.close()
    }
}
