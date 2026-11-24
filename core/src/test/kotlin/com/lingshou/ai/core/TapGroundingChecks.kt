package com.lingshou.ai.core

fun tapGroundingChecks(case: (String, () -> Unit) -> Unit) {
    val texts = listOf(ScreenText("签到礼物", VisionBox(20, 300, 90, 330)), ScreenText("福利", VisionBox(930, 300, 975, 330)),
        ScreenText("看视频领双倍", VisionBox(300, 700, 700, 760)), ScreenText("领取", VisionBox(420, 800, 580, 850)),
        ScreenText("开始", VisionBox(100, 900, 200, 940)), ScreenText("开始", VisionBox(800, 900, 900, 940)))

    case("taps snap to the on-device text that matches the label, nearest to the guess") {
        val s = TapGrounding.snap("签到礼物", 80, 340, texts)!!
        check(s.box.centerX == 55 && s.box.centerY == 315)
        check(TapGrounding.snap("签到", 10, 10, texts)!!.text == "签到礼物")       // 部分匹配
        check(TapGrounding.snap("开始", 820, 880, texts)!!.box.left == 800)        // 同名取最近
        check(TapGrounding.snap("开始", null, null, texts) == null)                // 无参考点时必须唯一
        check(TapGrounding.snap("设置", 500, 500, texts) == null && TapGrounding.snap("", 1, 1, texts) == null)
        check(TapGrounding.snap("我", 500, 500, listOf(ScreenText("我的", VisionBox(0, 0, 50, 50)))) == null) // 单字不靠包含关系
    }
    case("the text under the final point becomes the label, so a wrong model label cannot slip past the floor") {
        val under = TapGrounding.textAt(500, 730, texts)!!.text
        check(under == "看视频领双倍" && GamePolicy.incentiveAd(under))
        check(TapGrounding.textAt(500, 820, texts)!!.text == "领取")
        check(TapGrounding.textAt(500, 500, texts) == null)
    }
    case("zoom crops stay inside the window and map back to window coordinates") {
        val r = TapGrounding.cropRegion(10, 990)
        check(r.left == 0 && r.bottom == 1000 && r.right - r.left == TapGrounding.CROP_W && r.bottom - r.top == TapGrounding.CROP_H)
        val mid = TapGrounding.cropRegion(500, 500)
        check(TapGrounding.fromCrop(mid, 500, 500) == (500 to 500))
        check(TapGrounding.fromCrop(mid, 0, 0) == (mid.left to mid.top) && TapGrounding.fromCrop(mid, 1000, 1000) == (mid.right to mid.bottom))
        check(runCatching { TapGrounding.fromCrop(mid, 1001, 0) }.isFailure)
        check(TapGrounding.tapBox(30, 40).isSafe() && TapGrounding.tapBox(500, 500).let { it.centerX == 500 && it.centerY == 500 })
    }
    case("the first missed coordinate tap is a retry with advice; the second counts as stuck") {
        val c = RunConfig("g.app", aiEnabled = true, rulesText = "领取今日礼品", agentMode = true, fullAccess = true, visionGesturesEnabled = true)
        val e = ExplorerEngine(SessionState(c, "run-g", 0, 0, 1))
        val gift = Target("vision:" + digest(normalized("签到礼物")), "", "签到礼物")
        val o = Observation("g.app", "home", "c", emptyList(), listOf(gift))
        var t = 0L
        fun tap() {
            val a = e.next(o, t, ruleEvaluation = RuleEvaluation(RuleDecision(1, ActionKind.CLICK, gift.key, "签到礼物", confidence = 1.0), "home", "c", t, t))
            check(a.kind == ActionKind.CLICK) { a.reason }; e.onDispatched(a, true, t); t += 4_000; e.next(o, t); t += 100
        }
        tap(); check(e.stuckCount == 0 && e.modelContext().contains("可能没点中")) { e.modelContext() }
        tap(); check(e.stuckCount == 1)
    }
}
