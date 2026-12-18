/*
 * 创建时间：2026-07-26 12:00:00
 *
 * 外挂文本字幕的编码归一化：media3 的 SsaParser/WebvttParser/SubripParser 只认
 * UTF-8/UTF-16（UTF-16 需 BOM，无 BOM 一律按 UTF-8 解码）。国内字幕组的 .ass/.srt
 * 常为 GBK/GB2312 编码，被按 UTF-8 解码会乱码；字节序列无效时解析器抛异常，
 * ExoPlayer 会整条禁用字幕轨（Disabling track due to error），表现为"字幕解析错误/无法显示"。
 *
 * 处理方式：字幕 URL 封装为 vplay-sub:// scheme，由 PlaybackService 的 DataSource
 * 拦截下载原始字节，此处做 BOM 检测 + 严格 UTF-8 校验 + GB18030 兜底转码，
 * 输出 media3 可正确解析的 UTF-8 字节流。
 */

package com.vplay.android.playback

import android.net.Uri
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

object SubtitleEncoding {

    /** 字幕专用 scheme：只有被该 scheme 封装的请求才走编码归一化，音视频流不经过 */
    const val SUBTITLE_SCHEME = "vplay-sub"

    private const val URL_QUERY_PARAM = "url"

    /** 把原始字幕 URL 封装为 vplay-sub:// 形式，原 URL 放 query 参数（自动编码） */
    fun encodeSubtitleUri(originalUrl: String): Uri {
        return Uri.Builder()
            .scheme(SUBTITLE_SCHEME)
            .authority("subtitle")
            .appendQueryParameter(URL_QUERY_PARAM, originalUrl)
            .build()
    }

    /** 取出封装前的原始字幕 URL；非字幕 scheme 返回 null */
    fun decodeSubtitleUrl(uri: Uri): String? {
        return if (uri.scheme == SUBTITLE_SCHEME) uri.getQueryParameter(URL_QUERY_PARAM) else null
    }

    /**
     * 字幕字节归一化为 UTF-8：
     * - 带 UTF-8/UTF-16 BOM：原样返回（media3 的 detectUtfCharset 能识别）
     * - 无 BOM 且是合法 UTF-8：原样返回
     * - 其余（GBK/GB2312/GB18030 等）：按 GB18030 解码后转 UTF-8（GB18030 是 GBK 超集，覆盖全部中文编码）
     * - 极端未知编码：返回原字节，宁可乱码也不破坏字幕轨加载
     */
    fun normalizeSubtitleBytesToUtf8(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty()) return bytes
        // UTF-8 BOM (EF BB BF)
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return bytes
        }
        // UTF-16 LE (FF FE) / BE (FE FF) BOM
        if (bytes.size >= 2 &&
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ||
                bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
        ) {
            return bytes
        }
        // 无 BOM：合法 UTF-8 直接放行，避免无谓重编码
        if (isStrictUtf8(bytes)) return bytes
        return try {
            String(bytes, Charset.forName("GB18030")).toByteArray(StandardCharsets.UTF_8)
        } catch (e: Exception) {
            bytes
        }
    }

    /** 严格 UTF-8 校验：任何无效序列都判定为非法，避免把 GBK 字节误当 UTF-8 */
    private fun isStrictUtf8(bytes: ByteArray): Boolean {
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
            true
        } catch (e: Exception) {
            false
        }
    }
}
