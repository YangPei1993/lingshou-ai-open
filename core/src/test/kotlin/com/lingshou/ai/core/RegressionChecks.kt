package com.lingshou.ai.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.nio.file.Files
import java.util.zip.ZipInputStream

/** 针对审查缺陷的生产路径回归；不访问模型、设备或真实截图。 */
fun regressionChecks(case: (String, () -> Unit) -> Unit) {
    case("HTTP fragmented UTF-8 response is read through EOF") {
        val expected = "{\"choices\":[{\"message\":{\"content\":\"开始游戏\"}}]}"
        val bytes = expected.toByteArray(Charsets.UTF_8)
        val stream = object : InputStream() {
            var position = 0
            override fun available() = 0
            override fun read() = if (position < bytes.size) bytes[position++].toInt() and 255 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position == bytes.size) return -1
                val n = minOf(3, len, bytes.size - position)
                bytes.copyInto(b, off, position, position + n); position += n
                return n
            }
        }
        check(readBoundedResponse(stream.bufferedReader()) == expected)
    }
    case("HTTP exact size limit accepted, overflow and empty response rejected") {
        check(readBoundedResponse(StringReader("12345"), 5) == "12345")
        check(runCatching { readBoundedResponse(StringReader("123456"), 5) }.isFailure)
        check(runCatching { readBoundedResponse(StringReader(""), 5) }.isFailure)
    }
    case("restored AI budget cannot exceed session quota or reset usage") {
        val s = SessionState(RunConfig("test.app", aiEnabled = true, aiMaxRequests = 3), "quota", 0, 0, 1)
        s.aiRequests = 2; s.aiFailures = 1; s.aiCacheHits = 4
        val restored = CheckpointCodec.decode(CheckpointCodec.encode(s))
        val budget = AiRequestBudget(restored)
        check(budget.reserve())
        check(!budget.reserve())
        check(restored.aiRequests == 3L && restored.aiFailures == 1L && restored.aiCacheHits == 4L)
        val again = CheckpointCodec.decode(CheckpointCodec.encode(restored))
        check(!AiRequestBudget(again).reserve())
        check(again.aiRequests == 3L)
    }
    case("failed AI request still consumes quota and disabled AI cannot reserve") {
        val s = SessionState(RunConfig("test.app", aiEnabled = true, aiMaxRequests = 1), "quota", 0, 0, 1)
        val budget = AiRequestBudget(s)
        check(budget.reserve()); s.aiFailures++
        check(!budget.reserve() && s.aiRequests == 1L)
        check(!AiRequestBudget(SessionState(RunConfig("test.app"), "off", 0, 0, 1)).reserve())
    }
    case("old checkpoint screenshot options cannot re-enable disk capture") {
        val original = SessionState(RunConfig("test.app"), "legacy", 0, 0, 1)
        val text = CheckpointCodec.encode(original)
        for (version in listOf(4, 5)) {
            val legacy = text.replace("schema=5", "schema=$version") + "\nscreenshots=true\nmaxEvidence=500\nevidenceCooldown=5000\n"
            val savedAgain = CheckpointCodec.encode(CheckpointCodec.decode(legacy))
            check(!savedAgain.contains("screenshots=true"))
        }
    }
    case("report archive excludes legacy screenshots unknown files and symlinks") {
        val dir = Files.createTempDirectory("report-regression").toFile()
        try {
            dir.resolve("summary.json").writeText("{\"schema\":5}")
            dir.resolve("events.jsonl").writeText("{}\n")
            dir.resolve("evidence-123.jpg").writeText("synthetic fixture, not an image")
            dir.resolve("private.txt").writeText("synthetic fixture")
            dir.resolve("checkpoint.properties").writeText("rulesText=测试私有规则原文\n")
            dir.resolve("summary.json.bak").writeText("old")
            Files.createSymbolicLink(dir.resolve("report.html").toPath(), dir.resolve("private.txt").toPath())
            val output = ByteArrayOutputStream()
            ReportArchive.write(dir, output)
            val entries = linkedMapOf<String, String>()
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                }
            }
            check(entries.keys == setOf("summary.json", "events.jsonl"))
            check(entries["summary.json"] == "{\"schema\":5}")
        } finally { dir.deleteRecursively() }
    }
    fun visualEngine(): Pair<ExplorerEngine, Observation> {
        val config = RunConfig("test.app", aiEnabled = true, visionGesturesEnabled = true)
        val engine = ExplorerEngine(SessionState(config, "canvas", 0, 0, 1))
        val observation = Observation("test.app", "canvas", "same-tree", emptyList(),
            listOf(Target("vision:test", "", "开始游戏")))
        return engine to observation
    }
    case("Canvas pixel progress prevents false stall without asserting UI or business success") {
        val (engine, observation) = visualEngine()
        for (now in listOf(0L, 15_000L, 30_000L, 46_000L, 60_000L)) {
            val action = engine.next(observation, now)
            check(action.kind == ActionKind.CLICK) { "unexpected ${action.kind} at $now" }
            engine.onDispatched(action, true, now)
            check(engine.onVisualProgress(action, observation, 0L, -1L, now + 1_000, now + 1_000))
        }
        check(engine.state.visionObservedChanges == 5L)
        check(engine.state.verifiedTransitions == 0L)
        check(engine.next(observation, 107_000).reason == "NO_VERIFIED_PROGRESS")
    }
    case("visual progress rejects failed dispatch, unchanged pixels, foreign and unsafe observations") {
        val (engine, observation) = visualEngine()
        val action = engine.next(observation, 0)
        engine.onDispatched(action, false, 0)
        check(!engine.onVisualProgress(action, observation, 0L, -1L, 1000, 1000))
        engine.onDispatched(action, true, 0)
        for (bad in listOf(observation.copy(packageName = "foreign.app"),
            observation.copy(labels = listOf("确认支付")), observation.copy(hasSensitiveInput = true))) {
            check(!engine.onVisualProgress(action, bad, 0L, -1L, 1000, 1000))
        }
        check(!engine.onVisualProgress(action, observation, 0L, 1L, 1000, 1000))
        check(engine.state.lastProgressMs == 0L && engine.state.visionObservedChanges == 0L)
    }
    case("visual progress rejects stale captures and cannot replay callbacks") {
        val (engine, observation) = visualEngine()
        val action = engine.next(observation, 100)
        engine.onDispatched(action, true, 100)
        check(!engine.onVisualProgress(action, observation, 0L, -1L, 99, 1000))
        check(!engine.onVisualProgress(action, observation, 0L, -1L, 1000, 20_000))
        check(engine.onVisualProgress(action, observation, 0L, -1L, 1000, 1000))
        check(!engine.onVisualProgress(action, observation, 0L, -1L, 1000, 1001))
    }
    case("paused stopped expired or superseded actions cannot refresh visual progress") {
        for (mode in listOf("pause", "stop", "deadline", "superseded")) {
            val (engine, observation) = visualEngine()
            val action = engine.next(observation, 0)
            engine.onDispatched(action, true, 0)
            when (mode) {
                "pause" -> engine.setPaused(true, 500)
                "stop" -> engine.finish("USER_STOP", 500)
                "superseded" -> engine.onDispatched(Action(ActionKind.BACK, "recovery"), true, 500)
            }
            val now = if (mode == "deadline") engine.state.deadlineMs else 1000L
            check(!engine.onVisualProgress(action, observation, 0L, -1L, now, now))
            check(engine.state.visionObservedChanges == 0L)
        }
    }
}
