/*
 * 创建时间：2026-11-07 23:00:00
 *
 * 凭据脱敏：响应体摘要、异常 message 与「查看详细」弹窗都会离开进程（release logcat / 剪贴板），
 * 而反向代理与 5xx 异常页常把请求行、请求头原样回显，所以任何外发文本都要先过这里。
 */

package com.vplay.android.core.network

/**
 * 一条规则覆盖四种真实形态：
 * - header：`X-Emby-Token: xxx`、`X-Emby-Authorization: MediaBrowser ..., Token="xxx"`
 * - 带认证方案的头：`Authorization: Bearer xxx`（方案后面才是凭据，不吞掉方案就会把值漏掉）
 * - query/body：`api_key=xxx`、`access_token=xxx`
 * - 登录体与 JSON：`Pw=xxx`、`{"Pw":"xxx"}`、`{"token":"xxx"}`（键带引号也要吃下）
 *
 * `=` 与 `:` 两种分隔、键后引号可选、值带引号或不带引号、大小写不敏感。
 * 宁可在 `token: xxx` 这类非机密文本上多打几个 `***`，也不能让一个 token 漏出去。
 *
 * 值有三个分支，缺一就会漏出尾巴：
 * - 双引号值：`\\.` 吃掉转义，否则 `{"Pw":"abc\"def"}` 会在第一个 `\"` 处截断；
 * - 单引号值；
 * - 裸值：`&`（参数分隔）或 `"`（键结束）或换行或 `=`（下一个键值对）才是边界。
 *   逗号、分号、空格都是密码的合法字符，拿它们当边界等于把后半截密码留在原文里。
 *   闭引号可选：代理截断的 `Token="abc` 也必须整段打码，否则失败方向是明文泄漏。
 */
private val SECRET_PATTERN = Regex(
    "(?i)\\b(api[_-]?key|access[_-]?token|x-emby-token|token|authorization|password|pw)" +
        "\\s*[\"']?\\s*[=:]\\s*(?:(?:bearer|basic|digest|negotiate)\\s+)?" +
        "(\"(?:\\\\.|[^\"\\\\])*\"?|'[^']*'?|[^\\r\\n&\"'=]+)",
)

internal fun redactSecrets(text: String): String =
    SECRET_PATTERN.replace(text) { match -> "${match.groupValues[1]}=***" }
