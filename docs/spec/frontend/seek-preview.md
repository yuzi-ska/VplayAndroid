# 播放画面滑动预览

调用链：`PlayerVideoSurface → PlayerViewModel.loadSeekThumbnails(mediaId) → EmbyRepository.getSeekThumbnails → EmbyApi.getThumbnailSet`。图片走现有 Coil/OkHttp，不在本地解码视频，不下载整份 BIF。

- 索引：`GET /Items/{id}/ThumbnailSet?MediaSourceId=...&Width=320`，响应 `Thumbnails: [{PositionTicks, ImageTag}]`。`204/404` 与空数组表示无预览；异常响应超过 1 MiB 拒绝，条目超过 10000 拒绝；过滤负时间/空 tag，按时间去重、升序。
- 单帧：`GET /Items/{id}/Images/Thumbnail?MediaSourceId=...&PositionTicks=...&tag=...&maxWidth=320&quality=80`。tag 可能整集相同，必须把 PositionTicks 放入图片与缓存标识。两端均保留实际所选 MediaSourceId，认证只走头，不在 URL 放 token。
- `SeekThumbnails.frameAt(positionMs)` 取不晚于目标时间的最近索引帧；首帧之前无图，最后一帧覆盖到片尾；不假定固定十秒间隔。
- 所有权：原生触摸持有一次手势，Compose 只保存目标位置投影；索引由画面宿主按 mediaId + EmbySession 保存，退出即释放。ViewModel 返回前核对播放会话，Controller 已切媒体的手势不得提交旧目标。
- 仅画面横向拖动越过 24dp 且方向明确时取索引；单击、双击、播放进度条和其他按钮均不取图。非可 seek/未知时长禁用拖动；目标与秒数、松手 seek 共用夹紧到时间线边界的值。
- ACTION_UP 只提交一次；ACTION_CANCEL、多指、旋转、后台和 PiP 取消预览与请求，不提交 seek。退出/切集取消协程，晚到结果不可回写。
- 横向拖动开始后，向上移动至少 48dp 且进入播放器顶部四分之一区域时进入取消状态，只显示资源 `player_seek_cancel`（“取消”），不显示讲解或缩略图；松手不 seek。移回区域外恢复预览/松手提交。退出边界增加 12dp 缓冲，容纳抖动；从顶部区域开始横向拖动也不能因轻微纵向偏移误取消。判定使用播放器高度，横竖屏一致；`finish(x,y)` 必须用 UP 最终坐标重新判定。
- `PlayerView.useController` 始终为 `false`。横向预览期间隐藏 Compose 播控，缺图时保留秒数提示。检查松手、取消和切集后的控件显隐与触摸。
- 索引等待 3s 超时落 `Failed`（只保留秒数，下一次手势重试一次）；服务端 204/404/空列表是 `Unavailable` 终态，本次媒体不再请求；加载中被手势取消（松手、`active` 变 false）必须回滚到可重试的 `NotLoaded` 并重新抛出取消，不得停在 `Loading`（停住会让本次播放永久无缩略图）。状态机见 `ui/player/PlayerSeekPreview.kt` 的 `SeekIndexLoader`。单帧失败只停止本次手势图片，下次手势可恢复。不得增加错误/加载占位、海报或章节图。
- 同一索引帧不重复请求；120ms 窗口只保留最新目标，不积压。图片 320×180 内解码，仅在手势期间持有，不进入海报内存缓存，磁盘复用现有有界缓存。目标变化后旧图立即隐藏，不把新目标配到旧图。

验证：`SeekThumbnailsTest` 覆盖请求、认证、时间边界、相同 tag、乱序重复/非法索引、空/404/超限响应；`PlayerScrubGestureTest` 覆盖不含历史点的位移、反向、边界、纵向和取消；`PlayerViewModelTest` 覆盖按需加载、片源匹配和晚到结果；`SeekIndexLoaderTest` 覆盖取消回滚、超时/异常落 `Failed` 后可重试、空索引终态与 `Ready` 不重复请求。

签名 Release 分别使用有预览和无预览的样本，检查横向拖动、停住、反向、松手跳转、向上取消、切集、旋转、PiP 和返回。记录服务端索引响应与画面中的目标时间。

官方接口见 [ThumbnailSet](https://dev.emby.media/reference/RestAPI/BifService/getItemsByIdThumbnailset.html) 和[图片](https://dev.emby.media/reference/RestAPI/ImageService/getItemsByIdImagesByType.html)。
