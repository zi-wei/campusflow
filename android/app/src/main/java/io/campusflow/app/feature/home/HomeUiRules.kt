package io.campusflow.app.feature.home

import io.campusflow.app.core.agent.LocalAgentPhase
import io.campusflow.app.core.agent.LocalAgentRuntimeState

enum class HomeDestination { TODAY, SOURCES, SETTINGS }

fun destinationTitle(destination: HomeDestination): String = when (destination) {
    HomeDestination.TODAY -> "今日"
    HomeDestination.SOURCES -> "来源"
    HomeDestination.SETTINGS -> "设置"
}

fun agentStateLabel(state: LocalAgentRuntimeState): String = when (state.phase) {
    LocalAgentPhase.NOT_CONFIGURED -> "待配置"
    LocalAgentPhase.READY -> "运行中"
    LocalAgentPhase.ANALYZING -> "解析中"
    LocalAgentPhase.ERROR -> "需处理"
}

fun taskStatusLabel(status: String): String = when (status) {
    "WAITING_CONTEXT" -> "待补信息"
    "NEEDS_USER_REVIEW", "WAITING_REVIEW" -> "待确认"
    "APPLICABILITY_CHECKED" -> "已整理"
    "CONFIRMED" -> "已确认"
    "IRRELEVANT" -> "与我无关"
    "CANCELLED" -> "已取消"
    else -> status
}

fun pendingAnalysisLabel(count: Int): String = if (count == 0) {
    "已处理"
} else {
    "$count 条待解析"
}
