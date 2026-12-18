/*
 * 创建时间：2026-06-21 12:00:00
 *
 * OkHttp 客户端工厂：统一配置 OkHttpClient。
 *
 * 超时配置：connect 15s（较慢网络的握手）、read/write 30s（较大请求体/响应体）、call 60s（整次调用）。
 * 拦截器：总是添加 EmbyAuthInterceptor，统一处理认证头注入。
 * 不做「忽略证书错误」开关：任何发布包都走系统信任链，自签名服务器由用户自行导入 CA。
 */

package com.vplay.android.core.network

import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object OkHttpFactory {

    private const val CONNECT_TIMEOUT_SECONDS = 15L
    private const val READ_TIMEOUT_SECONDS = 30L
    private const val WRITE_TIMEOUT_SECONDS = 30L
    private const val PROBE_TIMEOUT_SECONDS = 2L

    // 整次调用上限：readTimeout 只管两次读之间的间隔，服务端慢吞吞地滴数据仍可无限拖住请求
    private const val CALL_TIMEOUT_SECONDS = 60L

    // 弹幕源（弹弹play 及其兼容服务）响应明显慢于 Emby，参考客户端实测按 60s 配置
    private const val DANMAKU_TIMEOUT_SECONDS = 60L

    fun create(): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(EmbyAuthInterceptor())
            .addNetworkInterceptor(EmbyAuthInterceptor.RedirectGuard())
            .build()
    }

    /**
     * 内网地址探测专用 client：短超时快速判定可达性，避免不在内网时探测挂满 15s。
     * 从主 client 派生，共享连接池/调度器；client 构造统一收敛在本工厂。
     */
    fun createProbe(base: OkHttpClient): OkHttpClient =
        base.newBuilder()
            .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            // 探测只信任候选 origin 自己返回的 Id；跨源重定向会扩大后续凭据请求的信任边界。
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

    /**
     * 弹幕源专用 client：弹弹play 与其兼容服务响应慢（官方/参考客户端按 60s 量级配置），
     * 从主 client 派生共享连接池与调度器；不带 tag 的请求不会注入 Emby 凭据。
     */
    fun createDanmaku(base: OkHttpClient): OkHttpClient =
        base.newBuilder()
            .followRedirects(false)
            .connectTimeout(DANMAKU_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(DANMAKU_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(DANMAKU_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
}
