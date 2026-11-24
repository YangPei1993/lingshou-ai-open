package com.lingshou.ai

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 会话记录：只在应用私有目录；去重、上限、删除与清空；格式 2 的追加写入、索引重建、断电容错与格式 1 迁移。 */
@RunWith(AndroidJUnit4::class)
class ChatStoreChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    // 测试会清空会话目录；先备份、结束后恢复，避免删掉设备上已有的会话。
    private val dir get() = File(ctx.filesDir, "chats")
    private val backup get() = File(ctx.cacheDir, "chats-test-backup")
    @Before fun setUp() { backup.deleteRecursively(); if (dir.isDirectory) dir.copyRecursively(backup, overwrite = true); ChatStore.clear(ctx) }
    @After fun tearDown() {
        ChatStore.clear(ctx)
        if (backup.isDirectory) { backup.copyRecursively(dir, overwrite = true); backup.deleteRecursively() }
        ChatStore.dropCache()
    }

    @Test fun testCreateAppendDedupeAndBound() {
        val c = ChatStore.create(ctx, "打开设置告诉我版本号，这是一个很长很长很长很长很长的标题", "com.android.settings")
        assertTrue(c.title.length <= 40)
        ChatStore.append(ctx, c.id, "user", "打开设置"); ChatStore.append(ctx, c.id, "status", "开始")
        ChatStore.append(ctx, c.id, "status", "开始") // 连续重复不记
        ChatStore.append(ctx, c.id, "thought", "  ")   // 空白不记
        assertEquals(listOf("user", "status"), ChatStore.load(ctx, c.id)!!.messages.map { it.role })
        repeat(ChatStore.MAX_MESSAGES + 20) { ChatStore.append(ctx, c.id, "action", "第$it 步") }
        assertEquals(ChatStore.MAX_MESSAGES, ChatStore.load(ctx, c.id)!!.messages.size)
        // 从磁盘重新读取结果一致。
        ChatStore.dropCache()
        assertEquals(ChatStore.MAX_MESSAGES, ChatStore.load(ctx, c.id)!!.messages.size)
        assertEquals("第${ChatStore.MAX_MESSAGES + 19} 步", ChatStore.load(ctx, c.id)!!.messages.last().text)
        assertTrue(c.id.matches(Regex("[A-Za-z0-9]{24}")))
        assertTrue(File(dir, "${c.id}.jsonl").absolutePath.startsWith(ctx.filesDir.absolutePath))
    }

    @Test fun testListDeleteAndClear() {
        val a = ChatStore.create(ctx, "A", "x.y"); Thread.sleep(5); val b = ChatStore.create(ctx, "B", "x.y")
        Thread.sleep(5); ChatStore.append(ctx, a.id, "user", "later")
        assertEquals(listOf(a.id, b.id), ChatStore.list(ctx).map { it.id })
        ChatStore.delete(ctx, a.id); assertNull(ChatStore.load(ctx, a.id)); assertEquals(1, ChatStore.list(ctx).size)
        ChatStore.clear(ctx); assertTrue(ChatStore.list(ctx).isEmpty())
        // 空 id（没有选中会话）和含路径的 id 都返回 null，不抛异常、不访问路径。
        assertNull(ChatStore.load(ctx, "")); assertNull(ChatStore.load(ctx, "../../escape"))
        ChatStore.append(ctx, "../../escape", "user", "x"); ChatStore.delete(ctx, "../x")
        assertFalse(File(ctx.filesDir, "escape.jsonl").exists())
    }

    @Test fun testSummaryCarriesWhatTheListNeeds() {
        val c = ChatStore.create(ctx, "查版本", "com.android.settings")
        ChatStore.append(ctx, c.id, "user", "查版本"); ChatStore.append(ctx, c.id, "status", "已完成"); ChatStore.append(ctx, c.id, "answer", "Android 16")
        val s = ChatStore.list(ctx).single()
        assertEquals("查版本", s.title); assertEquals("com.android.settings", s.target); assertEquals(3, s.count); assertEquals("done", s.end)
        val marked = ChatStore.create(ctx, "英文标记", "x.y")
        ChatStore.append(ctx, marked.id, "status", "Done", ChatMarks.DONE)
        assertEquals("done", ChatStore.list(ctx).first { it.id == marked.id }.end)
        assertEquals(ChatMarks.DONE, ChatStore.load(ctx, marked.id)!!.messages.single().code)
        assertEquals(ChatStore.load(ctx, c.id)!!.messages.last().time, s.updated)
    }

    @Test fun testAppendOnlyWritesTheNewLineAndCompactsPastTheLimit() {
        val c = ChatStore.create(ctx, "长任务", "x.y")
        val f = File(dir, "${c.id}.jsonl")
        ChatStore.append(ctx, c.id, "action", "第一步")
        val before = f.readBytes()
        ChatStore.append(ctx, c.id, "action", "第二步")
        val after = f.readBytes()
        // 原有内容一字不改，只在末尾多一行。
        assertTrue(after.size > before.size && after.copyOf(before.size).contentEquals(before))
        assertEquals(2, after.toString(Charsets.UTF_8).lines().count { it.isNotBlank() })
        repeat(ChatStore.MAX_MESSAGES + 200) { ChatStore.append(ctx, c.id, "action", "步骤 $it") }
        assertTrue("压缩后文件行数有上限", f.readLines().count { it.isNotBlank() } <= ChatStore.MAX_MESSAGES + 100)
    }

    @Test fun testTornLastLineIsSkippedAndNextAppendIsIntact() {
        val c = ChatStore.create(ctx, "断电", "x.y")
        ChatStore.append(ctx, c.id, "user", "开始")
        File(dir, "${c.id}.jsonl").appendText("""{"role":"action","te""") // 写到一半
        ChatStore.dropCache()
        assertEquals(listOf("开始"), ChatStore.load(ctx, c.id)!!.messages.map { it.text })
        ChatStore.append(ctx, c.id, "answer", "完成")
        ChatStore.dropCache()
        assertEquals(listOf("开始", "完成"), ChatStore.load(ctx, c.id)!!.messages.map { it.text })
    }

    @Test fun testIndexIsRebuiltWhenMissingOrCorrupt() {
        val c = ChatStore.create(ctx, "会被重建", "com.android.settings")
        ChatStore.append(ctx, c.id, "user", "你好"); ChatStore.append(ctx, c.id, "status", "已结束：手动停止")
        for (damage in listOf<(File) -> Unit>({ it.delete() }, { it.writeText("{not json") }, { it.writeText("""{"format":99,"chats":[]}""") })) {
            damage(File(dir, "index.json"))
            ChatStore.dropCache()
            val s = ChatStore.list(ctx).single()
            assertEquals("会被重建", s.title); assertEquals("com.android.settings", s.target)
            assertEquals(2, s.count); assertEquals("end:USER_STOP", s.end)
            assertEquals(listOf("你好", "已结束：手动停止"), ChatStore.load(ctx, c.id)!!.messages.map { it.text })
        }
        // 重建后写回的索引是当前格式。
        assertEquals(ChatStore.FORMAT, JSONObject(File(dir, "index.json").readText()).getInt("format"))
    }

    @Test fun testFormat1ChatsAreMigrated() {
        dir.mkdirs()
        val id = "abcdef0123456789abcdef01"
        File(dir, "$id.json").writeText(JSONObject().put("id", id).put("title", "旧会话").put("target", "com.android.settings").put("created", 1000L)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("text", "旧的目标").put("time", 1100L))
                .put(JSONObject().put("role", "status").put("text", "已完成").put("time", 1200L))).toString())
        File(dir, "broken.json").writeText("{坏的") // 损坏的旧文件原样保留，不影响其他会话
        ChatStore.dropCache()
        val s = ChatStore.list(ctx).single()
        assertEquals(id, s.id); assertEquals("旧会话", s.title); assertEquals("com.android.settings", s.target)
        assertEquals(1000L, s.created); assertEquals(1200L, s.updated); assertEquals("done", s.end)
        assertEquals(listOf("旧的目标", "已完成"), ChatStore.load(ctx, id)!!.messages.map { it.text })
        assertFalse(File(dir, "$id.json").exists())
        assertTrue(File(dir, "$id.jsonl").exists())
        assertTrue(File(dir, "broken.json.corrupt").exists() && !File(dir, "broken.json").exists())
        // 迁移后能继续追加，重启后仍在。
        ChatStore.append(ctx, id, "answer", "新的回答")
        ChatStore.dropCache()
        assertEquals("新的回答", ChatStore.load(ctx, id)!!.messages.last().text)
        assertEquals("旧会话", ChatStore.list(ctx).single().title)
    }
}
