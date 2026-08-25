package io.campusflow.app.feature.tasks

import kotlin.math.roundToInt

fun applicabilityLabel(value: String?): String? = when (value) {
    "RELEVANT" -> "与我有关"
    "IRRELEVANT" -> "与我无关"
    "UNKNOWN" -> "待确认"
    null -> null
    else -> value
}

fun relationLabel(value: String?): String? = when (value) {
    "NEW" -> "新通知"
    "SUPPLEMENT" -> "补充通知"
    "CORRECTION" -> "更正通知"
    "CANCELLATION" -> "取消通知"
    null -> null
    else -> value
}

fun confidenceLabel(value: Double?): String? = value?.let {
    "${(it.coerceIn(0.0, 1.0) * 100).roundToInt()}%"
}
