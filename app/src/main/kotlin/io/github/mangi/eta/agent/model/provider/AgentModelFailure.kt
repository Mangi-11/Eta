package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import javax.net.ssl.SSLException

/** Provider 边界只分类失败；重试预算与上下文由 Loop 持有。 */
internal class AgentModelFailure(
    val code: String,
    val retryable: Boolean,
    message: String,
    cause: Throwable? = null,
) : IllegalStateException(message, cause) {
    companion object {
        private val transientStatus = setOf(408, 429, 500, 502, 503, 504, 524, 529)
        private val permanentCodes = setOf(
            "insufficient_quota", "quota_exceeded", "billing_error", "usage_limit_reached",
            "gousagelimiterror", "freeusagelimiterror",
            "subscription_sharing_usage_limit_exceeded",
            "subscription_sharing_workplace_individual_usage_limit_exceeded",
        )
        private val permanentMessageHints = listOf(
            "insufficient_quota",
            "quota exceeded",
            "out of budget",
            "billing",
            "usage limit",
            "available balance",
            "gousagelimiterror",
            "freeusagelimiterror",
        )
        /** 统一按小写规范化匹配，避免供应商/网关大小写与 `_error` 后缀差异漏判瞬态重试。 */
        private val transientCodes = setOf(
            "rate_limit_exceeded", "rate_limit_error", "too_many_requests",
            "overloaded", "overloaded_error", "model_overloaded", "capacity_exceeded", "slow_down",
            "server_error", "internal_server_error", "internal_error", "api_error",
            "provider_unavailable", "service_unavailable", "service_unavailable_error", "upstream_unavailable",
            "upstream_error", "upstream_stream_read_error", "bad_gateway", "gateway_timeout",
            "request_timeout", "timeout",
            "resource_exhausted", "unavailable", "internal", "deadline_exceeded", "aborted",
        )
        private val transientMessagePattern = Regex(
            listOf(
                "overloaded",
                "server_busy",
                "servers are currently busy",
                "currently experiencing high demand",
                "model is at capacity",
                "rate.?limit",
                "too many requests",
                "service.?(?:is.?)?(?:temporarily.?)?unavailable",
                "provider.?(?:is.?)?temporarily.?unavailable",
                "upstream.?(?:sse.?)?(?:stream|request).?failed",
                "unable to forward upstream",
                "stream disconnected before completion",
                "stream was interrupted",
                "connection.?(?:closed|reset|lost|refused)",
                "socket hang up",
                "please retry your request",
                "try your request again",
                "you can retry your request",
            ).joinToString("|"),
            RegexOption.IGNORE_CASE,
        )
        private val nonOverflowPattern = Regex(
            "rate.?limit|too many requests|throttling|service.?unavailable|overloaded",
            RegexOption.IGNORE_CASE,
        )
        private val overflowCodes = setOf(
            "context_length_exceeded",
            "context_window_exceeded",
            "model_context_window_exceeded",
            "prompt_too_long",
            "input_too_long",
            "request_too_large",
        )
        private val overflowMessagePattern = Regex(
            listOf(
                "maximum context length",
                "prompt (?:is )?too long",
                "prompt exceeds max length",
                "input is too long",
                "exceeds the context window",
                "context window exceeded",
                "context window exceeds",
                "model_context_window_exceeded",
                "exceeded model token limit",
                "token limit exceeded",
                "too many tokens",
                "request payload size exceeds",
                "decoded body exceeds \\d+ bytes",
                "range of input length should be",
                "(?:input|total|prompt) token(?: count)?.*exceed",
                "exceeds the maximum.*input tokens",
            ).joinToString("|"),
            RegexOption.IGNORE_CASE,
        )

        private val invalidApiKeyReasons = setOf("API_KEY_INVALID", "API_KEY_EXPIRED")

        fun http(status: Int, body: String, includeParameterDetails: Boolean = false): AgentModelFailure {
            val error = try {
                JSONObject(body).optJSONObject("error")
            } catch (_: org.json.JSONException) {
                null
            }
            authenticationFailure(error)?.let { return it }
            if (isContextOverflow(error, status)) return AgentModelFailure(
                "CONTEXT_OVERFLOW",
                false,
                AppStrings.get(R.string.model_err_context_overflow, "模型上下文超过容量限制。"),
            )
            val permanent = isPermanent(error, body)
            if (status == 400 && includeParameterDetails && !permanent) {
                ProviderParameterDiagnostics.describe(error)?.let { details ->
                    return AgentModelFailure(
                        "HTTP_400",
                        false,
                        AppStrings.get(
                            R.string.model_err_http_400_details,
                            "模型请求参数无效（HTTP 400；%1\$s），请检查模型配置。",
                            details,
                        ),
                    )
                }
            }
            return AgentModelFailure(
                code = "HTTP_$status",
                retryable = status in transientStatus && !permanent,
                message = if (permanent) {
                    AppStrings.get(
                        R.string.model_err_http_quota,
                        "模型接口额度或计费受限（HTTP %1\$d），请检查服务商账户。",
                        status,
                    )
                } else when (status) {
                    400 -> AppStrings.get(R.string.model_err_http_400, "模型请求参数无效（HTTP 400），请检查模型配置。")
                    401 -> AppStrings.get(R.string.model_err_http_401, "模型接口认证失败（HTTP 401），请检查 API Key。")
                    403 -> AppStrings.get(R.string.model_err_http_403, "模型接口拒绝访问（HTTP 403），请检查账户与模型权限。")
                    404 -> AppStrings.get(R.string.model_err_http_404, "模型接口或模型不存在（HTTP 404），请检查接口地址与模型名称。")
                    429 -> AppStrings.get(R.string.model_err_http_429, "模型接口暂时限流（HTTP 429）。")
                    else -> AppStrings.get(R.string.model_err_http_other, "模型接口返回 HTTP %1\$d", status)
                },
            )
        }

        fun stream(error: JSONObject, message: String): AgentModelFailure {
            authenticationFailure(error)?.let { return it }
            if (isContextOverflow(error)) return AgentModelFailure(
                "CONTEXT_OVERFLOW",
                false,
                AppStrings.get(R.string.model_err_context_overflow, "模型上下文超过容量限制。"),
            )
            val codes = listOf(
                error.optString("code"),
                error.optString("type"),
                error.optString("status"),
                error.optJSONObject("metadata")?.optString("error_type").orEmpty(),
            ).map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            val errorMessage = error.optString("message")
            return AgentModelFailure(
                code = "PROVIDER_STREAM_ERROR",
                retryable = !isPermanent(error, errorMessage) &&
                    (codes.any { it in transientCodes || it.toIntOrNull() in transientStatus } ||
                        transientMessagePattern.containsMatchIn(errorMessage)),
                message = message,
            )
        }

        fun incompleteStream(message: String) = AgentModelFailure("STREAM_INCOMPLETE", true, message)

        fun transport(failure: Exception): AgentModelFailure? = when (failure) {
            is AgentModelFailure -> failure
            is InterruptedIOException -> AgentModelFailure(
                "MODEL_TIMEOUT",
                true,
                AppStrings.get(
                    R.string.model_err_timeout,
                    "模型请求等待超时（连接或写入超时，或读取响应等待超过 %1\$d 分钟）。",
                    AgentHttpClient.MODEL_READ_TIMEOUT_MS / 60_000,
                ),
                failure,
            )
            is SSLException, is ProtocolException -> null
            is IOException -> AgentModelFailure(
                "MODEL_CONNECTION_FAILED",
                true,
                AppStrings.get(
                    R.string.model_err_connection_failed,
                    "模型连接中断或暂时无法建立，请检查网络与服务商状态。",
                ),
                failure,
            )
            else -> null
        }

        private fun isContextOverflow(error: JSONObject?, status: Int? = null): Boolean {
            if (status == 413) return true
            if (error == null) return false
            val code = error.optString("code").trim().lowercase()
            val type = error.optString("type").trim().lowercase()
            if (code in overflowCodes || type in overflowCodes) return true
            val message = error.optString("message")
            if (message.isBlank() || nonOverflowPattern.containsMatchIn(message)) return false
            return overflowMessagePattern.containsMatchIn(message)
        }

        private fun authenticationFailure(error: JSONObject?): AgentModelFailure? {
            if (error == null) return null
            val details = error.optJSONArray("details")
            val invalidKey = (0 until (details?.length() ?: 0)).any { index ->
                details?.optJSONObject(index)?.optString("reason") in invalidApiKeyReasons
            }
            return if (invalidKey || error.optString("status") == "UNAUTHENTICATED") {
                AgentModelFailure(
                    "PROVIDER_AUTH_FAILED",
                    false,
                    AppStrings.get(R.string.model_err_auth_failed, "模型接口认证失败，请检查 API Key。"),
                )
            } else null
        }

        private fun isPermanent(error: JSONObject?, body: String): Boolean {
            val code = error?.optString("code")?.trim()?.lowercase()
            val type = error?.optString("type")?.trim()?.lowercase()
            return code in permanentCodes || type in permanentCodes ||
                permanentMessageHints.any { body.contains(it, ignoreCase = true) }
        }
    }
}
