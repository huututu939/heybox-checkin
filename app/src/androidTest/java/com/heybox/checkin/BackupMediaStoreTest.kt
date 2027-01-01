package com.heybox.checkin

import android.content.ContentValues
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heybox.checkin.data.HistoryBackup
import com.heybox.checkin.data.Platform
import com.heybox.checkin.data.RunRecord
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 自动备份在真文件系统上的行为。
 *
 * 修之前的毛病：写备份时先按固定名去 MediaStore 查，查不到就新建一份。
 * 卸载重装后旧文件的归属标记被系统清掉，那几份永远查不到，
 * 于是每次执行都新建一份，目录里攒到 32 份后唯一名的候选空间用尽，
 * 备份从那天起就再也写不进去（连带恢复提示也不弹了）。
 *
 * 这里钉住四件事：写得进去、读得回来、目录里不会越攒越多、别人的文件不会被误删。
 */
@RunWith(AndroidJUnit4::class)
class BackupMediaStoreTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val collection = MediaStore.Files.getContentUri("external")
    private val dir = "Documents/盒签"

    /** 本次测试造出来的文件，收尾时逐个清掉。 */
    private val created = mutableListOf<String>()

    private fun shell(cmd: String): String {
        val fd = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).use {
            it.readBytes().toString(Charsets.UTF_8)
        }
    }

    /** 目录里属于本应用的备份行：MediaStore 只让应用看到自己拥有的行。 */
    private fun ownedNames(): List<String> {
        val out = mutableListOf<String>()
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf("$dir/", "盒签备份%"),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) out += cursor.getString(0)
        }
        return out
    }

    /** 应用身份能不能看见这个文件（看归属标记，不是看名字）。 */
    private fun visibleToApp(name: String): Boolean {
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
            arrayOf("$dir/", name),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) return true
        }
        return false
    }

    private fun writeOnce(tag: String): String {
        val accountId = "probe-$tag-${System.currentTimeMillis()}"
        val record = RunRecord.fromPlatform(
            at = System.currentTimeMillis(),
            platform = Platform.BILIBILI,
            success = true,
            summary = "探针记录",
            tasks = mapOf("checkin" to "finish"),
        )
        HistoryBackup.writeAccount(context, Platform.BILIBILI, accountId, listOf(record))
        return accountId
    }

    /**
     * 每条用例从「目录里只有自己上一轮留下的备份」开始。
     *
     * 只删自己能看见的行；卸载重装留下的孤儿行（归属标记被清空）不动，
     * 「看不见的旧文件」那条用例正是要在这种处境里跑。
     */
    @Before
    fun 清理自己写的备份() {
        ownedNames().forEach { name ->
            context.contentResolver.delete(
                collection,
                "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                arrayOf("$dir/", name),
            )
        }
    }

    @After
    fun 收尾() {
        created.forEach { name ->
            // 应用身份删自己那份，归属标记被清空的用 shell 删
            runCatching {
                context.contentResolver.delete(
                    collection,
                    "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                    arrayOf("$dir/", name),
                )
            }
            shell(
                "content delete --uri content://media/external/file " +
                    "--where \"_display_name='$name'\"",
            )
        }
    }

    @Test
    fun 备份写进去也能读回来() {
        val accountId = writeOnce("read")
        val raw = HistoryBackup.readRaw(context)
        assertNotNull("备份写完却读不回来", raw)
        assertTrue("读回来的内容里没有这个账号：$raw", raw!!.contains(accountId))
    }

    @Test
    fun 反复写不会在目录里越攒越多() {
        writeOnce("a")
        writeOnce("b")
        writeOnce("c")
        val names = ownedNames()
        Log.i(TAG, "写三次后目录里属于本应用的行：$names")
        assertEquals("目录里应该只剩自己写的那一份，实际：$names", 1, names.size)
    }

    @Test
    fun 目录里已有同名备份时覆盖同一份而不是新建() {
        val name = "盒签备份-同名测试-${System.currentTimeMillis()}.json"
        created += name
        val uri = context.contentResolver.insert(
            collection,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            },
        )
        assertNotNull("应该能先造出一份已有的备份文件", uri)
        // 已有备份得是能读的合法备份；写入方遇到读不出来的文件会跳过这次写入以免覆盖别人的内容
        context.contentResolver.openOutputStream(uri!!, "wt")?.use {
            it.write("""{"app":"heybox-checkin","schema":2,"accounts":[]}""".toByteArray(Charsets.UTF_8))
        }
        val accountId = writeOnce("same")
        val names = ownedNames()
        Log.i(TAG, "覆盖同名后目录里的行：$names")
        assertEquals("应该覆盖原来那份而不是再建一份，实际：$names", 1, names.size)
        val raw = HistoryBackup.readRaw(context)
        assertTrue("覆盖后应该能读回新写入的账号：$raw", raw.orEmpty().contains(accountId))
    }

    @Test
    fun 目录里全是看不见的旧文件时照样写得进去() {
        // 真机上的处境：卸载重装后旧文件的归属标记被系统清空，
        // 应用既查不到也删不掉，目录里堆着一堆写不出去也读不到的旧文件。
        // 这台模拟器上 Documents/盒签/ 里就留着这样一批旧文件，
        // 所以这条测试跑在真实处境里，不是摆出来的。
        val accountId = writeOnce("zombie")
        val raw = HistoryBackup.readRaw(context)
        assertNotNull("目录里全是看不见的旧文件就写不进去了", raw)
        assertTrue(raw!!.contains(accountId))
        assertEquals("目录里属于自己的备份应该只有一份", 1, ownedNames().size)
    }

    @Test
    fun 目录里跟备份无关的文件不会被删() {
        val name = "笔记-${System.currentTimeMillis()}.txt"
        created += name
        context.contentResolver.insert(
            collection,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            },
        )
        writeOnce("other")
        assertTrue("目录里跟备份无关的文件被删了", visibleToApp(name))
    }

    companion object {
        private const val TAG = "HBBackupStore"
    }
}
