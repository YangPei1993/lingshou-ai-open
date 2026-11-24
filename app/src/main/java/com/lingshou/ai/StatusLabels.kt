package com.lingshou.ai

/** Human-readable Chinese labels for engine/vision codes. Unknown codes fall back to the raw code. */
object StatusLabels {
    enum class Tone { IDLE, RUNNING, PAUSED, WARN, DONE }

    private val modes = mapOf(
        "STARTING" to "正在启动", "EXPLORING" to "探索中", "RECOVERING" to "正在恢复",
        "RULE_EXECUTING" to "执行规则动作", "RULE_WAITING" to "按规则等待", "RULE_VERIFYING" to "核对界面变化",
        "RULE_AWAIT_MODEL" to "等待模型判断", "RULE_AWAIT_OBSERVATION" to "等待新观察", "RULE_AWAIT_DISPATCH" to "等待动作回执",
        "RULE_BLOCKED" to "规则已阻塞", "BLOCKED" to "已阻塞", "PAUSED" to "已暂停",
        "INTERRUPTED" to "已中断", "FINISHED" to "已结束"
    )

    private val reasons = mapOf(
        "USER_STOP" to "已手动停止", "USER_PAUSED" to "已手动暂停", "USER_INITIATED" to "用户启动",
        "DURATION_REACHED" to "已达到测试时长", "STEP_LIMIT" to "已达到最大输入次数",
        "SUPERSEDED_BY_USER" to "被新会话取代", "SERVICE_DESTROYED" to "服务被系统结束", "INTERRUPTED" to "会话中断，可恢复",
        "WATCHDOG_STALL" to "工作线程无响应", "REPEATED_RUNTIME_ERROR" to "连续运行错误", "INITIALIZATION_ERROR" to "启动失败",
        "STORAGE_QUOTA_OR_LOW_DISK" to "存储空间不足", "SCREEN_OFF_OR_LOCKED" to "屏幕关闭或已锁屏",
        "THERMAL_GUARD" to "设备过热保护", "LOW_BATTERY" to "电量过低", "ACCESSIBILITY_DISCONNECTED" to "无障碍服务已断开",
        "EXTERNAL_PACKAGE" to "已离开目标应用", "NO_UI_ROOT" to "未读取到界面", "UNOBSERVED" to "尚未观察到界面",
        "NO_ALLOWED_CONTROL" to "没有白名单内的控件", "LEAST_VISITED_ALLOWED_CONTROL" to "点击访问最少的允许控件",
        "NO_VERIFIED_PROGRESS" to "长时间无界面变化", "RELAUNCH_COOLDOWN" to "重启目标冷却中",
        "OBSERVED_CHANGE" to "检测到界面变化", "OBSERVED_PIXEL_CHANGE" to "检测到画面变化", "UNCHANGED" to "界面未变化",
        "POST_GESTURE_PIXEL_CHANGE" to "点击后画面已变化", "WAIT_TIMEOUT" to "等待超时",
        "PAYMENT" to "检测到支付场景，已阻止", "PAYOUT" to "检测到提现场景，已阻止", "WITHDRAW" to "检测到提现场景，已阻止",
        "INSTALL" to "检测到安装场景，已阻止", "LOGIN" to "检测到登录场景，已阻止", "PERMISSION" to "检测到权限请求，已阻止",
        "REWARDED_AD" to "检测到激励广告，已阻止",
        "RULE_AI_QUOTA_EXHAUSTED" to "模型请求额度已用完", "RULE_WAIT_TIMEOUT" to "规则等待超时，需手动继续",
        "RULE_WAIT_DURATION" to "按规则等待中", "RULE_UNSAFE_SCENE" to "风险场景，规则动作已阻止",
        "RULE_UNCHANGED_RETRY_EXHAUSTED" to "多次点击无变化，已停止重试", "RULE_TARGET_NOT_ALLOWED" to "这个控件不允许点击",
        "RULE_STALE_DECISION" to "模型结果已过期", "RULE_SENSITIVE_INPUT" to "涉及敏感输入，已阻止",
        "RULE_RETRY_CAPACITY_EXHAUSTED" to "重试记录已满", "RULE_REQUESTED_STOP" to "规则要求停止",
        "RULE_NO_UI_ROOT" to "未读取到界面", "RULE_INVALID_DECISION" to "模型返回无效动作",
        "RULE_INCOMPLETE_OBSERVATION" to "界面控件太多或部分不可读（可开启宽松模式）", "RULE_EXTERNAL_PACKAGE" to "已离开目标应用",
        "NO_MATCH" to "没有匹配的规则，等待中",
        "AI_IDLE" to "模型空闲", "AI_REQUEST_FAILED" to "模型请求失败", "AI_REQUEST_REVOKED" to "模型请求已作废",
        "AI_FRAME_EXPIRED" to "截图已过期", "AI_CAPTURE_FAILED" to "截图失败", "AI_CAPTURE_MODE_MISMATCH" to "截图模式不匹配",
        "AI_WINDOW_CAPTURE_UNSUPPORTED" to "设备不支持窗口截图", "AI_TEXT_OBSERVATION_EMPTY" to "没有可读的界面文字",
        "RESPONSE_TOO_LARGE" to "模型响应过大", "VISION_STALE_OR_DISABLED" to "视觉结果过期或未启用",
        "VISION_GESTURE_PENDING" to "坐标点击等待确认", "VISION_FRAME_ALREADY_USED" to "该截图已使用过",
        "AI_HTTP_AUTH_REJECTED" to "模型服务拒绝认证（Key 无效或无权限），本会话已停用模型",
        "AI_HTTP_REQUEST_REJECTED" to "模型服务拒绝请求（地址或模型名可能有误），本会话已停用模型",
        "AI_HTTP_RATE_LIMITED" to "模型服务限流，退避后重试", "AI_HTTP_SERVER_ERROR" to "模型服务端错误，退避后重试",
        "AI_HTTP_ERROR" to "模型服务返回异常状态，退避后重试", "AI_NETWORK_ERROR" to "网络错误，退避后重试",
        "AI_REQUEST_TIMEOUT" to "模型请求超时，退避后重试", "AI_PROTOCOL_INVALID" to "模型返回格式无效",
        "API_KEY_NOT_CONFIGURED" to "未配置该服务地址的 API Key，本会话已停用模型",
        "RULE_AI_LOCKED" to "模型已停用，规则无法继续",
        "PERMISSION_PROMPT_ENTERED" to "完全放开：模型正在判断系统权限弹窗",
        "APP_PLANNING" to "正在规划本次任务需要的多个应用",
        "APP_PLAN_REQUIRED" to "请先补充任务应用规划，当前应用界面尚未读取",
        "APP_PLAN_DECLINED" to "模型未将当前应用纳入任务规划，任务未完成",
        "APP_PLAN_UNAVAILABLE" to "无法补充任务应用规划，任务未完成",
        "BAD_apps" to "应用规划为空、重复、过长或超过上限", "TYPE_apps" to "应用规划格式无效",
        "RULE_WAIT_CONDITION" to "本地等待条件满足", "CONDITION_MET" to "等待条件已满足", "CONDITION_TIMEOUT" to "等待条件超时", "PROBE_OK" to "连接成功", "PROBE_VISION_OK" to "能看懂图片",
        "PROBE_VISION_BLIND" to "本次测试图答案不符，尚未通过图像验证", "PROBE_VISION_MISMATCH" to "本次测试图答案不符，尚未通过图像验证",
        "PROBE_OUTPUT_TRUNCATED" to "测试回复达到输出上限，未获得完整答案；这不代表模型不支持图像",
        "PROBE_EMPTY_REPLY" to "服务未返回最终答案，尚未完成测试；这不代表模型不支持图像",
        "PROBE_INCOMPLETE" to "服务中断或过滤了测试回复，尚未完成测试",
        "PROBE_CANCELLED" to "配置已变化或已离开模型页，本次测试已取消",
        "PROBE_UNEXPECTED_REPLY" to "测试返回了非预期的工具调用，尚未完成验证",
        "PROBE_VISION_UNVERIFIED" to "图像测试回复未按格式返回，尚未确认识别结果",
        "RULE_ANSWER" to "已得到规则结果", "RULE_VERIFY_BEFORE_STOP" to "结束前复核是否全部完成", "RULE_REPEATED_TARGET" to "这个目标已经处理过，已提示模型换下一个", "RULE_STUCK" to "多次重复或没有进展，已停止并给出已收集的部分结果",
        "EMPTY_length" to "模型把输出额度用在了思考上，回复为空；已自动加大额度。建议换不带思考的模型，或在高级参数调高单次推理总超时",
        "NOT_JSON" to "回复里没有 JSON", "UNKNOWN_target" to "模型选的控件不在当前界面", "BAD_ruleIndex" to "模型给的规则序号无效",
        "BAD_action" to "模型给了不支持的动作", "TARGET_MISMATCH" to "模型说的目标与选中的控件不一致，已拒绝", "NO_SCROLLABLE" to "当前页面没有可滚动的区域", "RULE_REOPENED_AFTER_BACK" to "返回退出了目标应用，已重新打开", "RULE_APP_SWITCHED" to "已切换到任务里的另一个应用", "UNKNOWN_app" to "模型要打开的应用不在本次任务允许的范围内", "APP_NOT_FOUND" to "手机上没找到模型要打开的应用", "RULE_APP_DENIED" to "你没有允许打开该应用", "RULE_APP_APPROVED" to "已允许打开新应用",
        "TYPING_AWAIT_USER" to "等待你在悬浮条上确认输入", "TYPING_DENIED_BY_USER" to "你拒绝了这次输入", "TYPING_CONFIRM_UNAVAILABLE" to "无法显示输入确认，已取消输入",
        "NOT_EDITABLE" to "模型选的控件不是输入框", "EMPTY_text" to "要输入的文字为空", "TYPED" to "已输入", "RULE_TYPING_DENIED" to "输入被拒绝", "SENSITIVE_FIELD" to "敏感输入框（密码、验证码、支付等）",
        "THINKING_UNSUPPORTED" to "当前服务或模型暂不支持所选思考强度，请在模型设置中选择关闭",
        "REASONING_TOO_LARGE" to "模型思考内容超出本机会话上限，本次结果未执行",
        "TYPING_OFF" to "文字输入权限为关闭", "NEEDS_RELAXED_MODE" to "需要开启宽松模式", "TEXT_NOT_ALLOWED" to "文字为空、过长或含长数字串",
        "TEXT_TOO_LONG" to "文字超过输入上限，本次未输入", "TYPE_text" to "输入内容必须是完整字符串",
        "CONTENT_REVIEW_REQUIRED" to "发布前需要逐项核对完整内容", "CONTENT_INCOMPLETE" to "内容尚未核对完整，本次未发布",
        "DRAFT_NOT_SUBMITTED" to "仍在编辑页，发布尚未完成",
        "SEARCH_ONLY_NOT_SEARCH_FIELD" to "仅搜索权限下只能输入到搜索框", "SEARCH_ONLY_TEXT_NOT_IN_GOAL" to "仅搜索权限下只能输入目标里的词",
        "NOT_SCROLLABLE" to "模型选的控件不能滚动", "BAD_direction" to "滚动方向无效", "EMPTY_content" to "模型没有给出动作或回答",
        "TYPE_arguments" to "动作参数不是完整的 JSON 对象",
        "TYPE_tool_calls" to "模型的工具调用结构无效", "TYPE_tool" to "模型未提供有效的工具调用",
        "AI_PROTOCOL_INVALID:OUTPUT_TRUNCATED" to "模型回复超过输出上限，已丢弃本次结果",
        "CONTROLLER_IN_FOREGROUND" to "控制台在前台，请打开目标应用（可点「打开目标应用」）",
        "AI_CLASSIFYING" to "等待模型判断", "AI_PERCEPTION_TEXT" to "已发送界面文字给模型",
        "AI_PERCEPTION_HYBRID" to "已发送界面文字和窗口图像给模型", "AI_PERCEPTION_WINDOW" to "已发送窗口图像给模型",
        "AI_PERCEPTION_FALLBACK" to "上一步没有进展，改用截图让模型找按钮",
        "AI_PERCEPTION_TEXT_NO_SCREENSHOT" to "这个页面截不了图，改为只发界面文字",
        "PAGE_CHANGED" to "截图时页面变了", "NO_TARGET_WINDOW" to "找不到目标窗口（可能是浮层或系统窗口）",
        "SIZE_MISMATCH" to "截图尺寸与窗口不符", "STALE" to "截图已过期", "VIRTUAL_NO_FRAME" to "虚拟屏没有画面",
        "AI_RESULT_ACCEPTED" to "已收到模型建议", "AI_NETWORK_BUSY" to "上一次请求仍在进行",
        "AI_CAPTURE_UNAVAILABLE" to "截图不可用", "AI_DECISION_EXPIRED" to "模型结果已过期",
        "VISION_DISPATCH_REJECTED" to "本次动作未派发",
        "POINT_BLOCKED_BY_KEYBOARD" to "点击位置被键盘覆盖", "POINT_BLOCKED_BY_OVERLAY" to "点击位置被其他窗口覆盖",
        "POINT_OUTSIDE_TARGET" to "点击位置不在目标应用窗口内", "WINDOW_REGIONS_UNAVAILABLE" to "无法核对窗口覆盖区域",
        "FRAME_CHANGED_OR_EXPIRED" to "画面已变化或过期", "DECISION_EXPIRED" to "模型结果已过期",
        "AI_USAGE_PERSIST_FAILED" to "保存额度失败",
        "RECOVERY_EXHAUSTED" to "多次恢复失败，已阻塞",
        "DEVICE_REBOOT_OR_CLOCK_UNKNOWN" to "设备重启或时钟异常"
    )

    fun mode(code: String) = modes[code] ?: code

    /** Reasons may carry suffixes such as "CODE:detail"; translate the leading code and keep the detail. */
    fun reason(code: String): String {
        if (code.isBlank()) return ""
        reasons[code]?.let { return it }
        val head = code.substringBefore(':').substringBefore(' ')
        val label = reasons[head] ?: modes[head] ?: return code
        val rest = code.removePrefix(head).trimStart(':', ' ')
        return if (rest.isEmpty()) label else "$label · ${reasons[rest] ?: rest}"
    }

    fun tone(s: RunService.LiveStatus?, active: Boolean): Tone = when {
        s == null || !active -> if (s?.finished == true) Tone.DONE else Tone.IDLE
        s.paused -> Tone.PAUSED
        s.mode.contains("BLOCKED") || s.mode == "RECOVERING" -> Tone.WARN
        else -> Tone.RUNNING
    }

    fun duration(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600; val m = total % 3600 / 60; val sec = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
    }
}
