/*
 * Emby 认证拦截器：统一注入 X-Emby-Token 和 X-Emby-Authorization 请求头。
 *
 * 从请求 tag 获取 EmbyAuth：这种方式避免了拦截器持有全局会话状态，支持并发多会话请求。
 * 头注入策略：X-Emby-Token 仅在 accessToken 存在时注入；X-Emby-Authorization 总是注入（如有）。
 * 与桌面端对齐：登录探针请求只有 authorizationHeader 没有 token；已认证请求两者都有。
 */

package com.vplay.android.core.network

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

class EmbyAuthInterceptor : Interceptor {

    companion object {
        const val HEADER_X_EMBY_TOKEN = "X-Emby-Token"
        const val HEADER_X_EMBY_AUTHORIZATION = "X-Emby-Authorization"
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalRequest = chain.request()
        val auth = originalRequest.tag(EmbyAuth::class.java)

        val requestBuilder = originalRequest.newBuilder()

        auth?.let {
            // X-Emby-Token：仅在有 accessToken 时注入（登录探针不需要）
            it.accessToken?.let { token ->
                requestBuilder.header(HEADER_X_EMBY_TOKEN, token)
            }
            // X-Emby-Authorization：MediaBrowser 完整头信息（登录探针和已认证请求都需要）
            it.authorizationHeader?.let { header ->
                requestBuilder.header(HEADER_X_EMBY_AUTHORIZATION, header)
            }
        }

        return chain.proceed(requestBuilder.build())
    }

    /** 每次网络跳转重新检查 origin，覆盖 API、图片和 Media3 的直接请求头。 */
    class RedirectGuard : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val initial = chain.call().request()
            val request = chain.request()
            val auth = initial.tag(EmbyAuth::class.java)
            if (ServerAddressRegistry.isTrustedRedirect(initial.url, request.url, auth?.serverUrl)) return chain.proceed(request)
            // 307/308 保留密码等请求体，302 转成 GET 也不能把外站响应当作写入确认。
            if (initial.body != null && auth != null) {
                throw java.net.ProtocolException("Authenticated Emby requests must not redirect across origins")
            }

            val builder = request.newBuilder()
                .removeHeader(HEADER_X_EMBY_TOKEN)
                .removeHeader(HEADER_X_EMBY_AUTHORIZATION)
            // 服务端 Location 可能复制原 query；只剥离本次 Emby 凭据，保留 CDN 自身参数。
            val copiedCredential = request.url.queryParameterValues("api_key").any { key ->
                !key.isNullOrBlank() && (key == initial.url.queryParameter("api_key") ||
                    key == initial.header(HEADER_X_EMBY_TOKEN) || key == auth?.accessToken)
            }
            if (copiedCredential) {
                builder.url(request.url.newBuilder().removeAllQueryParameters("api_key").build())
            }
            return chain.proceed(builder.build())
        }
    }
}

// 便捷扩展：给 Request 附加 EmbyAuth tag
fun Request.Builder.embyAuth(auth: EmbyAuth): Request.Builder = tag(EmbyAuth::class.java, auth)
