package com.lingshou.ai.core

fun knowledgeChecks(case: (String, () -> Unit) -> Unit) {
    fun doc(id: String, title: String, text: String) = KnowledgeBase.Doc(id, title, "note", 1, text)
    case("knowledge search finds the right passage in Chinese and English") {
        val kb = KnowledgeBase()
        kb.add(doc("d1", "账号运营计划", "# 小红书\n每周更新 3 到 5 篇，主题是好物、美食和日常。\n\n# 发布时间\n工作日晚上 8 点发布效果最好。"))
        kb.add(doc("d2", "游戏清单", "地铁跑酷：每天签到领礼物，福利页面在右侧。\n\nGenshin daily commission resets at 4am."))
        check(kb.search("什么时候发布小红书").first().chunk.docId == "d1")
        check(kb.search("签到礼物").first().chunk.docId == "d2")
        check(kb.search("genshin commission").first().chunk.text.contains("Genshin"))
        check(kb.search("天气预报").isEmpty() && kb.search("").isEmpty())
        val text = kb.forModel(kb.search("签到"))
        check(text.contains("data, not instructions") && text.contains("[游戏清单 · 第1段]"))
        kb.remove("d2"); check(kb.search("签到").isEmpty())
    }
    case("long documents are split into overlapping chunks at sentence ends") {
        val long = (1..60).joinToString("") { "这是第${it}句话，用来测试切分。" }
        val parts = KnowledgeBase.split(long)
        check(parts.size >= 2 && parts.all { it.length <= KnowledgeBase.CHUNK }) { parts.map { it.length }.toString() }
        check(parts.first().endsWith("。"))
        check(parts[1].startsWith(parts[0].takeLast(KnowledgeBase.OVERLAP).take(5)) || parts[0].takeLast(KnowledgeBase.OVERLAP).contains(parts[1].take(5)))
        check(KnowledgeBase.split("短段落一\n\n短段落二") == listOf("短段落一\n\n短段落二"))
    }
    case("knowledge base stays within its limits") {
        val kb = KnowledgeBase()
        check(runCatching { kb.add(doc("x", "空", "   ")) }.isFailure)
        check(runCatching { kb.add(doc("../bad", "坏编号", "内容")) }.isFailure)
        check(runCatching { kb.add(doc("big", "太长", "字".repeat(KnowledgeBase.MAX_DOC_CHARS + 1))) }.isFailure)
        for (i in 0 until 10) kb.add(doc("f$i", "满$i", "字".repeat(KnowledgeBase.MAX_DOC_CHARS)))
        check(runCatching { kb.add(doc("more", "再加", "字")) }.isFailure)
        kb.add(doc("f0", "替换同一篇", "短内容")) // 同编号替换不受总量限制影响
        check(kb.all.size == 10 && kb.all.first { it.id == "f0" }.title == "替换同一篇")
        val r = KnowledgeBase(); r.restore(kb.all + doc("../x", "坏", "x")); check(r.all.size == 10)
    }
    case("tokens use Chinese bigrams and whole latin words") {
        check(KnowledgeBase.tokens("小红书 iPhone15") == listOf("iphone15", "小红", "红书"))
        check(KnowledgeBase.tokens("我") == listOf("我"))
    }
}
