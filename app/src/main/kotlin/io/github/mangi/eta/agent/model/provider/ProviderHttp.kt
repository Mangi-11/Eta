package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.R
import io.github.mangi.eta.agent.auth.CodexOAuth
import io.github.mangi.eta.agent.magpie.MagpieActionResult
import io.github.mangi.eta.agent.magpie.MagpieGatewayHost
import io.github.mangi.eta.agent.runtime.AgentRunController
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.provider.ProviderConnectionProfile
import io.github.mangi.eta.data.repository.ProviderCredentialRepository
import java.net.ConnectException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * 统一执行模型服务商 HTTP 请求：
 * - 凭据仅在请求发送前解析，401 恢复止于响应头，不重放已经开始的模型流；
 * - 本机 Magpie 端口首次命中连接拒绝时，按需拉起网关并单次重放（同样止于响应头前）。
 */
internal object ProviderHttp {
    fun <T> execute(
        client: OkHttpClient,
        providerId: String,
        authMode: String,
        request: Request,
        controller: AgentRunController,
        accessToken: (String, String, AgentRunController, String?) -> String =
            { id, mode, run, rejected -> ProviderCredentialRepository.accessToken(id, mode, run, rejected) },
        ensureLocalMagpieStarted: (AgentRunController) -> MagpieActionResult =
            MagpieGatewayHost::ensureStartedForRequest,
        consume: (Response) -> T,
    ): T {
        val profile = ProviderConnectionProfile.forAuthMode(authMode)
        profile?.requireRequestTarget(request.url)
        val httpClient = if (profile == null) client else client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
        var rejectedToken: String? = null
        var refreshed = false
        var localMagpieStartAttempted = false
        while (true) {
            controller.throwIfCancelled()
            val token = profile?.let { accessToken(providerId, authMode, controller, rejectedToken) }
            val authorized = if (token == null) request else request.newBuilder()
                .header("Authorization", "Bearer $token")
                .apply {
                    if (profile == ProviderConnectionProfile.OPENAI_CODEX) {
                        header("ChatGPT-Account-Id", CodexOAuth.accountId(token))
                    }
                }
                .build()
            val call = httpClient.newCall(authorized)
            val binding = controller.register(call::cancel)
            var responseReceived = false
            try {
                controller.throwIfCancelled()
                call.execute().use { response ->
                    responseReceived = true
                    controller.throwIfCancelled()
                    if (profile != null && response.code == 401 && !refreshed) {
                        rejectedToken = token
                        refreshed = true
                    } else {
                        if (profile != null && response.code == 401) {
                            val failure = AgentModelFailure.http(response.code, response.peekBody(16_384).string())
                            if (failure.code != "HTTP_401") throw failure
                            throw AgentModelFailure(
                                "OAUTH_UNAUTHORIZED", false, "订阅登录已失效，请重新登录服务商账户。",
                            )
                        }
                        return consume(response)
                    }
                }
            } catch (failure: Throwable) {
                controller.throwIfCancelled()
                if (!responseReceived &&
                    isConnectException(failure) &&
                    MagpieGatewayHost.isLocalMagpieEndpoint(request.url)
                ) {
                    if (!localMagpieStartAttempted) {
                        localMagpieStartAttempted = true
                        when (val startResult = ensureLocalMagpieStarted(controller)) {
                            MagpieActionResult.Success -> continue
                            is MagpieActionResult.Failed -> throw localMagpieFailure(startResult)
                        }
                    }
                    throw localMagpieUnavailableFailure()
                }
                throw failure
            } finally {
                binding.close()
            }
        }
    }

    private fun localMagpieFailure(result: MagpieActionResult.Failed): AgentModelFailure =
        AgentModelFailure(
            code = "LOCAL_MAGPIE_UNAVAILABLE",
            retryable = false,
            message = when (result.code) {
                "NOT_INSTALLED", "HOST_UNINITIALIZED" -> AppStrings.get(
                    R.string.magpie_err_gateway_not_running,
                    "本机 Magpie 网关未运行，请在 Linux 工具环境 → Magpie 中启动。",
                )
                "ENVIRONMENT_NOT_READY" -> AppStrings.get(
                    R.string.magpie_status_env_required,
                    "请先安装 Linux 基础环境与基础工具，再在本机运行 Magpie。",
                )
                "ROOT_REQUIRED" -> AppStrings.get(
                    R.string.capability_linux_root_lost,
                    "当前环境使用 chroot，需要恢复 Root 授权；也可以选择 PRoot 安装独立环境",
                )
                "BACKGROUND_START_NOT_ALLOWED" -> AppStrings.get(
                    R.string.magpie_err_background_start_not_allowed,
                    "当前处于后台，系统限制无法自动启动本机 Magpie 网关，请返回 Eta 后重试。",
                )
                "EXITED_EARLY" -> AppStrings.get(
                    R.string.magpie_msg_start_exited_early,
                    "Magpie 启动后提前退出，请查看运行日志排查原因。",
                )
                "STARTUP_TIMEOUT" -> AppStrings.get(
                    R.string.magpie_msg_start_timeout,
                    "Magpie 启动超时，网关端口暂未就绪，请稍后重试或查看运行日志。",
                )
                "MAX_TASKS_REACHED" -> AppStrings.get(
                    R.string.magpie_err_max_tasks_reached,
                    "后台守护任务数量已达上限，无法自动启动本机 Magpie 网关，请先停止部分后台任务。",
                )
                else -> AppStrings.get(
                    R.string.magpie_err_auto_start_failed,
                    "自动启动本机 Magpie 网关失败，请在 Linux 工具环境 → Magpie 中查看状态与日志。",
                )
            },
        )

    private fun localMagpieUnavailableFailure(): AgentModelFailure = AgentModelFailure(
        code = "LOCAL_MAGPIE_UNAVAILABLE",
        retryable = false,
        message = AppStrings.get(
            R.string.magpie_err_gateway_not_running,
            "本机 Magpie 网关未运行，请在 Linux 工具环境 → Magpie 中启动。",
        ),
    )

    private fun isConnectException(throwable: Throwable): Boolean {
        var current: Throwable? = throwable
        while (current != null) {
            if (current is ConnectException) return true
            current = current.cause
        }
        return false
    }
}
