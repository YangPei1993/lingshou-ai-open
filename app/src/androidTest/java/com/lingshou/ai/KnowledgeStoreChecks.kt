package com.lingshou.ai

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 知识库存储与导入：只用测试文件；测试前后恢复设备上原有的知识库。 */
@RunWith(AndroidJUnit4::class)
class KnowledgeStoreChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private fun withBackup(block: () -> Unit) {
        val dir = File(ctx.filesDir, "knowledge"); val backup = File(ctx.cacheDir, "kb-backup").apply { deleteRecursively() }
        if (dir.exists()) dir.copyRecursively(backup, true)
        try { KnowledgeStore.clear(ctx); block() } finally {
            KnowledgeStore.clear(ctx); if (backup.exists()) backup.copyRecursively(dir, true); backup.deleteRecursively(); KnowledgeStore.invalidate()
        }
    }

    @Test fun testNotesPersistAndAreSearchable() = withBackup {
        val d = KnowledgeStore.add(ctx, "账号计划", "工作日晚上 8 点发布小红书笔记效果最好。", "note")
        assertEquals(d.id, KnowledgeStore.base(ctx).search("小红书 发布").first().chunk.docId)
        // 重新从文件读取后仍在。
        val reread = File(ctx.filesDir, "knowledge/${d.id}.json")
        assertTrue(reread.exists())
        KnowledgeStore.delete(ctx, d.id); assertTrue(KnowledgeStore.base(ctx).search("小红书").isEmpty()); assertFalse(reread.exists())
    }

    @Test fun testImportUtf8AndGbkTextButRejectBinary() = withBackup {
        val utf = File(ctx.cacheDir, "utf.md").apply { writeText("# 游戏\n地铁跑酷每天签到", Charsets.UTF_8) }
        val gbk = File(ctx.cacheDir, "gbk.txt").apply { writeBytes("原神每日委托凌晨四点刷新".toByteArray(charset("GB18030"))) }
        val bin = File(ctx.cacheDir, "x.bin").apply { writeBytes(ByteArray(2000) { (it % 7).toByte() }) }
        try {
            KnowledgeStore.import(ctx, Uri.fromFile(utf)); KnowledgeStore.import(ctx, Uri.fromFile(gbk))
            assertTrue(KnowledgeStore.base(ctx).search("签到").isNotEmpty() && KnowledgeStore.base(ctx).search("每日委托").isNotEmpty())
            try { KnowledgeStore.import(ctx, Uri.fromFile(bin)); fail("二进制文件必须拒绝") } catch (_: IllegalStateException) {}
        } finally { utf.delete(); gbk.delete(); bin.delete() }
    }

    @Test fun testEditingImportedDocumentPersistsAndReindexesTheSameId() = withBackup {
        val old = KnowledgeStore.add(ctx, "原题", "旧关键词 zzzold", "file:示例.md")
        val text = "新版内容 zzznew\n\n" + "保持文档的剩余段落。".repeat(2_300)
        val edited = KnowledgeStore.edit(ctx, old, "新题", text)
        assertEquals(old.copy(title = "新题", text = text), edited)
        assertEquals(listOf(edited), KnowledgeStore.base(ctx).all)
        assertTrue(KnowledgeStore.base(ctx).search("zzzold").isEmpty())
        assertEquals(old.id, KnowledgeStore.base(ctx).search("zzznew").first().chunk.docId)
        KnowledgeStore.invalidate()
        assertEquals(edited, KnowledgeStore.base(ctx).all.single())
    }
}
