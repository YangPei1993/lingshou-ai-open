package com.lingshou.ai.core

/** 同一任务中每个应用的用途；用途只是模型规划数据，不参与安全策略。 */
data class PlannedApplication(val packageName: String, val purpose: String)
/** 仅来自本机包管理器的前台应用元数据，不含该应用的界面内容。 */
data class ApplicationCandidate(val packageName: String, val label: String) {
    fun planningObservation(ownerPackage: String) = Observation(ownerPackage, "APP_PLANNING",
        digest("$packageName:$label"), emptyList(), emptyList())
}
