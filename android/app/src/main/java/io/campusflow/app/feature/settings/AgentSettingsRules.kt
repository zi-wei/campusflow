package io.campusflow.app.feature.settings

import io.campusflow.app.core.agent.normalizeAgentBaseUrl

fun validAgentSettings(
    baseUrl: String,
    model: String,
    typedApiKey: String,
    hasStoredApiKey: Boolean,
): Boolean = runCatching { normalizeAgentBaseUrl(baseUrl) }.isSuccess &&
    model.isNotBlank() &&
    (typedApiKey.isNotBlank() || hasStoredApiKey)

fun validModelFetch(
    baseUrl: String,
    typedApiKey: String,
    hasStoredApiKey: Boolean,
): Boolean = runCatching { normalizeAgentBaseUrl(baseUrl) }.isSuccess &&
    (typedApiKey.isNotBlank() || hasStoredApiKey)
