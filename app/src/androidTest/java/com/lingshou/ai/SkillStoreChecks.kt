package com.lingshou.ai

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.lingshou.ai.core.Skill
import com.lingshou.ai.core.Skills
import java.io.File

/** 技能存储：测试前后恢复设备上原有的技能和内置技能开关。 */
@RunWith(AndroidJUnit4::class)
class SkillStoreChecks {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext
    private fun withBackup(block: () -> Unit) {
        val dir = File(ctx.filesDir, "skills"); val backup = File(ctx.cacheDir, "skills-backup").apply { deleteRecursively() }
        if (dir.exists()) dir.copyRecursively(backup, true)
        val prefs = ctx.getSharedPreferences("explorer_v5", Context.MODE_PRIVATE)
        val saved = prefs.getStringSet("disabledBuiltinSkills", null)?.toSet()
        try { dir.deleteRecursively(); prefs.edit().remove("disabledBuiltinSkills").commit(); block() } finally {
            dir.deleteRecursively(); if (backup.exists()) backup.copyRecursively(dir, true); backup.deleteRecursively()
            prefs.edit().apply { if (saved == null) remove("disabledBuiltinSkills") else putStringSet("disabledBuiltinSkills", saved) }.commit()
        }
    }

    @Test fun testBuiltinsCanBeDisabledButNotDeleted() = withBackup {
        val b = SkillStore.list(ctx).first { it.source == Skill.Source.BUILTIN }
        SkillStore.setEnabled(ctx, b, false)
        assertFalse(SkillStore.list(ctx).first { it.id == b.id }.enabled)
        assertFalse(Skills.catalog(SkillStore.list(ctx)).contains(b.name))
        SkillStore.delete(ctx, b); assertNotNull(SkillStore.list(ctx).firstOrNull { it.id == b.id })
        SkillStore.setEnabled(ctx, b.copy(enabled = false), true); assertTrue(SkillStore.list(ctx).first { it.id == b.id }.enabled)
    }

    @Test fun testUserSkillsSaveUpdateAndDelete() = withBackup {
        val s = SkillStore.save(ctx, "整理周报", "每周五整理本周任务结果", "1. 查知识库\n2. 汇总", Skill.Source.ASSISTANT)
        val again = SkillStore.save(ctx, "整理周报", "每周五整理", "1. 新步骤", Skill.Source.USER)
        assertEquals(s.id, again.id)
        val mine = SkillStore.list(ctx).filter { it.source != Skill.Source.BUILTIN }
        assertEquals(1, mine.size); assertEquals("1. 新步骤", mine[0].body)
        try { SkillStore.save(ctx, SkillStore.builtins[0].name, "d", "b", Skill.Source.USER); fail("不能和内置技能重名") } catch (_: IllegalStateException) {}
        SkillStore.setEnabled(ctx, mine[0], false); assertFalse(SkillStore.list(ctx).first { it.id == s.id }.enabled)
        SkillStore.delete(ctx, mine[0]); assertTrue(SkillStore.list(ctx).none { it.id == s.id })
    }

    @Test fun testEditingDisabledSkillKeepsItsIdentityAndState() = withBackup {
        val saved = SkillStore.save(ctx, "整理周报", "每周五整理", "查知识库", Skill.Source.IMPORTED)
        SkillStore.setEnabled(ctx, saved, false)
        val original = SkillStore.list(ctx).first { it.id == saved.id }
        val edited = SkillStore.edit(ctx, original, "编写周报", "汇总本周工作", "先查知识库，再分组汇总")
        assertEquals(original.copy(name = "编写周报", description = "汇总本周工作", body = "先查知识库，再分组汇总"), edited)
        assertEquals(listOf(edited), SkillStore.list(ctx).filter { it.source != Skill.Source.BUILTIN })
        assertFalse(Skills.catalog(SkillStore.list(ctx)).contains(edited.name))
    }
}
