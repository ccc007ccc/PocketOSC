package io.pocketosc.online

import org.json.JSONObject

/** Inspect a bounded JSON body only for combinations with known meanings. Never send
 * a prompt to test an account, or use a message substring to decide whether to continue. */
internal fun OnlineRequest.hasErrorDetails(status: Int) = when (provider) {
    OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL -> status == 403 || status == 400 && dashScopeAsr != null
    OnlineProvider.SILICONFLOW -> status == 400
    OnlineProvider.ZHIPU -> status == 400 || status == 429
    OnlineProvider.OPENAI, OnlineProvider.MOONSHOT -> status == 429
    OnlineProvider.OPENROUTER -> status == 400 || status == 403
    else -> false
}

internal fun OnlineRequest.errorDetails(status: Int, body: JSONObject): OnlineError? {
    val error = body.optJSONObject("error")
    val code = when (val value = error?.opt("code")) {
        is Int, is Long -> value.toString()
        is String -> value
        else -> null
    }
    return when (provider) {
        OnlineProvider.DASHSCOPE, OnlineProvider.DASHSCOPE_INTL -> when {
            status == 400 && dashScopeAsr != null && body.isEmptyDashScopeAudio() -> OnlineError.NO_SPEECH
            status == 403 && (error ?: body).opt("code") == "Arrearage" -> OnlineError.PAYMENT
            else -> null
        }
        // https://docs.siliconflow.cn/docs/userguide/faqs/error-code
        OnlineProvider.SILICONFLOW -> if (body.opt("code") == 20012) OnlineError.NOT_FOUND else null
        // https://docs.bigmodel.cn/cn/api/api-code
        OnlineProvider.ZHIPU -> when {
            status == 400 && code in setOf("1211", "1221", "1222") -> OnlineError.NOT_FOUND
            status == 400 && code == "1261" -> OnlineError.TOO_LARGE
            status == 400 && code == "1301" -> OnlineError.REJECTED
            status == 429 && code in setOf("1113", "1316", "1317", "1318", "1319", "1320", "1321") -> OnlineError.PAYMENT
            status == 429 && code in setOf("1309", "1311", "1314", "1315") -> OnlineError.AUTH
            else -> null
        }
        // https://developers.openai.com/api/docs/guides/error-codes
        OnlineProvider.OPENAI -> when (code) {
            "insufficient_quota", "credit_balance_exhausted", "organization_spend_limit_exceeded",
            "project_spend_limit_exceeded", "api_key_spend_limit_exceeded", "organization_usage_limit_exceeded" ->
                OnlineError.PAYMENT
            else -> null
        }
        // https://platform.kimi.com/docs/api/errors
        OnlineProvider.MOONSHOT -> if (error?.opt("type") == "exceeded_current_quota_error") OnlineError.PAYMENT else null
        // https://openrouter.ai/docs/api_reference/errors-and-debugging
        OnlineProvider.OPENROUTER -> {
            val metadata = error?.optJSONObject("metadata") ?: return null
            val type = metadata.opt("error_type")
            when {
                status == 403 && metadata.opt("limit_source") in setOf("openrouter_guardrail_budget",
                    "openrouter_workspace_budget", "openrouter_key_limit") -> OnlineError.PAYMENT
                status == 403 && type in setOf("content_policy_violation", "refusal") -> OnlineError.REJECTED
                status == 400 && type in setOf("context_length_exceeded", "string_too_long") -> OnlineError.TOO_LARGE
                else -> null
            }
        }
        else -> null
    }
}
