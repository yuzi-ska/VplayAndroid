package com.vplay.android.domain.model

data class SeekThumbnail(val positionTicks: Long, val imageTag: String)

/** 当前片源的服务端预览索引；按时间升序，图片在手势发生时才加载。 */
data class SeekThumbnails(
    val itemId: String,
    val mediaSourceId: String?,
    val frames: List<SeekThumbnail>,
) {
    fun frameAt(positionMs: Long): SeekThumbnail? {
        if (positionMs < 0 || positionMs > Long.MAX_VALUE / 10_000) return null
        val ticks = positionMs * 10_000
        val index = frames.binarySearchBy(ticks) { it.positionTicks }
        return frames.getOrNull(if (index >= 0) index else -index - 2)
    }
}
