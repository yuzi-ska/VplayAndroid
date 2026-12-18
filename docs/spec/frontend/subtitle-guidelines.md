# 字幕渲染规范

适用范围：`EmbyRepositoryImpl` 的字幕轨构建、`EmbyMediaSourceFactory` 的文本字幕读取，`SubtitleCueNormalizer` 的 Cue 归一化、`SubtitleCueLayout` 的实测避让，以及 `PlayerScreen` 的 Media3 `SubtitleView` 配置与真机验收。

## 调用链不变量

- 字幕轨只按现有 Emby `MediaStream` → `PlaybackSession.externalSubtitles` → `MediaItem.SubtitleConfiguration` 链路进入 Media3。字体不是字幕路由条件，不得根据语言、码点、字体覆盖率或 Attachment 改写轨道 URL、媒体 ID、会话或选择结果。
- APK 不打包字幕专用字体，不读取固定 `/system/fonts` 文件，不解析 ASS `[Fonts]`，不保留或下载 Emby `Attachment` 字体，也不维护字体 Registry、缓存目录或字体准备线程。`SubtitleView` 使用 Android 系统 `sans-serif`，缺字按系统与 Media3 的正常回退行为处理。
- 字幕文本保持原始 Unicode。PUA 没有跨字体固定语义；客户端不得把 PUA 硬编码替换成汉字、按剧集维护映射、根据已知台词猜字，或用一次性字体补丁伪造显示结果。
- 外挂文本字幕仍必须经过有界读取和编码归一化；响应上限为 10 MiB，下载或解码异常交给 Media3 Loader 的既有错误路径，不得吞掉异常或返回半份字幕。
- 字幕轨选择、字幕响应解码和字幕画面渲染是三个独立环节。正确轨已选中后出现缺字、重叠或错位，应检查实际 Cue 与布局，不得再次修改语言匹配来掩盖渲染问题。

## 外挂字幕起播与跳转

> **必须**
>
> - 详情页预选的外挂字幕只对本次起播的同一媒体源生效。按 Emby 流索引匹配 `emby-external:<索引>`，兼容 Media3 合并时添加的子源编号。字幕轨晚到时等待目标轨。用户在播放中切换或关闭字幕后，不能再用预选覆盖。
> - 外挂 SRT 末句结束处输出空事件，保留原始文字与时间。暂停快进到末句中间应继续显示，越过结束时间应清空，退回后应恢复。内嵌轨与其他格式沿用原解析器。

## 样式与布局不变量

- 保留 `Cue.textSize`、`line`、`position`、anchor、下划线和删除线。ASS 作者可能用“不同字号 + 相邻坐标”避让多组字幕；这些字段属于布局契约。
- 为统一白字黑描边和可靠的系统字体回退，只剥离 `ForegroundColorSpan`、`BackgroundColorSpan`、`TypefaceSpan`、字符级字号 Span 与 Cue window color。Cue 级字号必须校验为有限正值并限制在可读范围；不得调用 `setApplyEmbeddedStyles(false)` 或 `setApplyEmbeddedFontSizes(false)` 全量清除样式。
- 避让与轨道语言无关。所有文本/独立位图 Cue 先按当前 Canvas 字幕输出的实际尺寸测量，再检查水平和垂直矩形相交；不同 position、anchor、数字行位不能分成互不检查的通道。无碰撞时保留作者字号和位置，左右分离的字幕不能因高度相同而移动。
- 文本测量沿 `ui/player/SubtitleCueLayout.kt` 的 `layoutSubtitleCues` → Android `StaticLayout`，匹配 Media3 1.10.1 `SubtitlePainter` 的可用宽度、内边距、行距、字体、字号与锚点。计入自动换行和全部显式换行；不得按最多三行或语言特判估算高度。字体仍为系统 sans-serif，保留原始 Unicode。
- 矩形包含黑色描边，只额外保留 1px。纯几何 `playback/SubtitleCueNormalizer.kt:placeSubtitleCues(cues, bounds, viewportHeightPx, gapPx)` 从水平相交条目的已占区域中寻找最近的空隙，顶部优先向下、底部优先向上，同位中日字幕保持中文在上。无固定 `0.084` 行距，不按同组最大字号给每条预留高度。
- 默认底部留白仍为 Media3 的 8%；无碰撞时未定位 Cue 保持未定位，数字行位保持原语义。发生碰撞的 Cue 只将行位转成实测像素对应的小数 START 锚定，不改时间、文本、选择结果或水平位置。
- 用户已确认（2026-10-13）：正常能容纳时保留作者字号；实际空间不足才按实测高度缩小并重新排版。不能把多个行位 clamp 到同一屏幕边缘制造重叠。缩放每个内容快照独立计算，视图变大或下一组字幕恢复时不保留小字号状态。
- 不引入逐帧布局、字体准备、网络请求或无界缓存。实测排版在 Cue/尺寸事件时触发，Android Test 记录真实字体排版耗时。
- `PlayerView` 会自行监听 `Player.onCues` 并写入原始 Cue。归一化写回必须成为**该帧最后一次写入**：监听器注册次序始终保持在 PlayerView 之后（PlayerView 在每次绑定/重绑 player 时把自己注册到监听器末尾，视图侧每次 `view.player = …` 之后都要回调把归一化监听器 remove+add 置尾，**并立即用归一化版本重写一次 `currentCues`**——`setPlayer` 会先清空、再同步写入原始 Cue，不重写就会以原始坐标叠放到下一个 Cue 事件），`onCues` 内**同步**写回；`post` 延迟写只作兜底。只靠延迟写在主线程繁忙（4K 播放等）时会漏进原始 Cue 的帧——真机表现为双语字幕“一瞬间叠在一起再分开”。旋转或 Controller 重连时先处理当前快照。

## 图形字幕（PGS/VobSub/DVB）

- 图像字幕由 media3 1.10.1 内置链路承载：`MatroskaExtractor`（`S_HDMV/PGS`/`S_VOBSUB`/`S_DVBSUB` → `application/pgs` 等）→ `SubtitleDecoderFactory.DEFAULT` → `DefaultSubtitleParserFactory`（`PgsParser`/`VobsubParser`/`DvbParser`）→ `SubtitlePainter` 的 bitmap 渲染分支。**零新增依赖，勿引入 libass/自研解码器等替代方案**。
- 轨道按 `C.TRACK_TYPE_TEXT` 出现在字幕面板；选择/关闭/切换走既有轨道路径，无需特判。
- 位图 Cue 不进入文本样式/字符处理，常规无碰撞位置保持原样。只在多个独立 Cue 的实测矩形相交时参与几何避让；单张位图内部的多语言排版与烧录到视频中的字幕不是可分离的 Cue，客户端不 OCR 或改造内部像素。
- 位图 cue 的 `bitmapHeight` 必须按「渲染高度跟随渲染宽度等比」修正（`correctBitmapCueAspects`，渲染链在 `renderSubtitleCues`）：`SubtitlePainter` 把画布宽高分别映射到 `SubtitleView` 宽高，两处宽高比不一致时位图被非等比拉伸；画布与视图宽高比一致时修正值与原值相同（no-op），16:9 内容不受影响。`SubtitleView` 尺寸变化（旋转/比例窗口切换/PiP）后必须用新尺寸重写一次 Cue（`PlayerScreen` 的布局监听），否则修正系数过期。
- 位图修正只改高度、不改行位（`cue.line` 仍按画布比例映射到压缩后的视图高）：实测片源字幕位于视图高度 0.80~0.85 处不受影响；若某片源位图贴近视图下沿（line 偏高）且修正后高度增加，底边可能被视图裁掉数像素——遇到实例时再评估是否同步回写 `line`（按底边锚定），不得未测先加。
- 仅覆盖内封图形字幕；外挂 `.sup/.idx+sub` 不在链路。ASS 特效指令（`\k`/`\move`/`\t`/`\clip`/绘图）仍不执行。
- 真机使用原盘 PGS 样本切换不同语言轨，核对字体比例与底部裁剪。

## 已确认根因

### S1E1 简体中文单语字幕重叠（2026-10-11 修复）

- 《学生会也有洞！》内封 SubRip 轨在 `07:32.500` 同时输出两行对白与画面说明，在 `07:32.710` 同时输出画面说明与“学生会长？”；原始解析样本没有位置标签，Cue 的 `line`、`position`、字号及锚点全部未设置。
- `SubtitlePainter` 分别把每条未定位 Cue 画到默认底部，不负责条目间避让；旧归一化器同时要求显式小数行位与汉字/假名混合，因此漏掉此单语轨。
- `normalizeOverlappingSubtitleCues` 把默认底部作为有效位置参与同通道碰撞判断，单语不再跳过；仅碰撞组写入显式行位，文本、作者有效位置与位图路径保持原有契约。这里无法把画面说明放到画面中的日文标牌位置，因为源字幕没有提供该坐标，客户端不猜测画面语义。

### 位图字幕（PGS）字形被压扁（2026-10-05 修复）

- 现象：银翼杀手 2049 的国配字幕轨汉字呈“扁宽”字形（用户描述“字幕被压扁/拉伸”），同片其余文本字幕轨、动画文本轨与系统 UI 均正常。
- 实测（16:9 窗口模式，内容框 1920x799）：国配轨 5 个连续汉字墨迹 48~50×38~40px（w/h 1.20~1.29，且各字宽度几乎相同）；同屏 Compose 标题汉字 42×42~47×46（≈1.0）。切「拉伸」模式（内容框 2400x1080）后同轨字形变为 53~61×51~54（w/h 1.04~1.14）——高度回到 54px 量级（画布原生像素高），证明异常来自位图缩放而非字体。
- 根因：该轨是内封 PGS 位图轨（画布 16:9）。`PgsParser` 按画布比例写入 `cue.size`/`cue.bitmapHeight`，`SubtitlePainter` 用两者分别乘 `SubtitleView` 宽高得到位图矩形；视频为裁边 2.39:1 REMUX 时内容框宽高比 2.39 与画布 16:9 不一致，位图被竖向压到 799/1080≈74%。此前“ColorOS 合成粗体拉宽 20%”的判断不成立（StyleSpan 剥离后字形量测无变化），已回退该改动。
- 修复：`correctBitmapCueAspects` 把 `bitmapHeight` 重写为「渲染高度=渲染宽度×位图宽高比」的比例（等效画布宽度与视图宽度 1:1 映射的等比缩放）；16:9 内容 + 16:9 画布时结果与原值相同（no-op 不变量有单测）。`StyleSpan` 恢复为不剥离（作者粗斜体属于布局/样式契约）。
- 回归验证走真机截图字宽测量：16:9 窗口内国配轨字形应回到 ≈48×53（w/h≈0.9，与画布原生一致）；18:9 屏幕下「拉伸」模式为 ≈1.25 倍等比放大。完整 bitmap 路径无法在 JVM 覆盖（依赖 android.graphics.Bitmap），不得只靠单测声明该路径已验证。

### S02E05 顶部字幕重叠

- 关闭全部嵌入样式会清除 `SsaParser` 写入的 `Cue.textSize`；只按完全相同 `line` 分组又会漏掉边界相交的相邻顶部 Cue。
- 用 StaticLayout 测量字框和描边，在水平相交的字幕之间保留最小可读间距。

### 私用区字符

- 样本中两个 `U+E837` 属于 Unicode 私用区。保留原码点并使用系统字体回退，缺少字形时允许显示缺字符号。

## 防回归测试

- 选轨与跳转：`PlayerTrackOptionsTest` 核对同语言的不同流索引、晚到轨道和手动关闭。`ExternalSubtitleParserTest` 核对 SRT 末句文字和时间戳。

- JVM：`SubtitleCuePlacementTest` 用已测矩形覆盖七种文字、多行完整高度、不等高紧凑间距、数字行位、混合锚点、水平相交/左右独立、边缘、最近空隙、中文在日文上方及幂等；放不下必须返回 null 而非 clamp 重叠。
- JVM：`SubtitleCueNormalizerTest` 锁定字号/样式收敛与 Unicode/PUA 不改写。
- Android Test：`SubtitleCueLayoutTest` 通过真实 `SubtitleView` 每条独立绘制的字形像素判断不重叠，覆盖 en/zh/ja/ko/ar/th/ru、竖/横视图、自动换行、六行、绝对字号、数字行位、水平相交、屏幕边缘、侧边非碰撞不移动、作者不等字号紧凑间距、拥挤小窗缩小、幂等与尺寸变化。确认画面非空、Cue 数量完整。
- Android Test 使用单独 runner 测试 APK，依赖仅 androidTestImplementation；`testBuildType="debug"`，正式包不新增测试代码或运行器。该用例跑 debug 变体；release 包的字幕布局只做本机签名包人工验收。门禁：`./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease --rerun-tasks`；真机：`./gradlew :app:connectedDebugAndroidTest`。
- Contract：`MediaAttachments` 不进入 domain 字幕流，`PlaybackSession` 不包含字体附件，字幕 DataSource 只做受限下载与编码归一化。
- 静态：生产代码和资源不得出现 `SubtitleFontRegistry`、`SubtitleEmbeddedFonts`、随包 Noto 字体资源、Attachment 字体 URL 构建器或字体准备线程。
- 真机：使用本机签名 Release 检查 S02E05 `20:56–20:58` 顶部与底部双语；两种语言不得覆盖，视觉距离应紧凑。`21:09–21:11` 只核对原始 PUA 未被替换，不把缺字当作客户端可猜测修复项。

## 真机检查顺序

1. 使用本机 `assembleRelease` 的正式签名包；GitHub Actions 仅做门禁，Debug 包不作为最终验收对象。
2. 通过 `dumpsys media_session` 记录毫秒位置，再在目标时间点暂停截图。
3. `20:56–20:58` 同时检查顶部相邻定位 Cue 和底部完全同位 Cue；两组都必须可读、互不覆盖且间距不过宽。
4. 切换外挂与内嵌文本字幕，确认选择、下载、编码和渲染链仍按原有路径工作，没有字体附件请求。
5. 检查 `PlaybackException`、崩溃、OOM 和字体附件网络请求；结束后恢复方向锁、常亮设置并清理测试文件。
6. 《学生会也有洞！》S1E1 简体中文单语轨 `07:32.500–07:34`：双行对白/“学生会长？”与画面说明同时出现时均可读；分别检查竖屏、横屏、控制栏显隐、字幕切换和重新进入。
