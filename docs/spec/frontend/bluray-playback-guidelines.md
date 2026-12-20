# 蓝光客户端兼容约束

蓝光功能随常规版本交付。原始 M2TS 验证包格式和轨道，BDMV 验证播放列表与片段，未加密 UDF ISO 还要验证目录和 Range 读取。

- 只读取现有 Emby 原始流，不增加文件服务、来源配置、服务器转码或重封装。
- M2TS 必须按真实的连续同步字节识别 192 字节包，剥除 4 字节到达时间前缀；普通媒体沿原路径处理。
- 188 字节虚拟地址与 192 字节物理地址的映射必须使用 Long。短读取、包内 Seek、截断包、大文件偏移、重试与关闭均需验证。
- 包长探测结果由单个 MediaSource 拥有。读取分批进行，缓冲有界；不按单个包/ISO 扇区发网络请求。
- 高码率 M2TS 使用 1 MiB 的 PCR 搜索窗口，仅影响已确认的 192 字节流；用真实 PCR Seeker 和真机深位置续播验证，不扩大普通媒体的播放缓冲。非零 HTTP Range 必须在消费响应体前校验 206 与 Content-Range，拒绝从头顺序跳过；连接池与超时复用现有 OkHttp。
- DTS-HD core 和 HD 扩展必须作为一个访问单元送入现有音频解码器；不得分别播放同一段声音。Seek 中的孤立扩展只在重新同步阶段跳过，缺失扩展的完整单元不得静默降级到有损 core。
- DTS 时间轴按 core 头的样本数与采样率推进，不能使用 HD 输出采样率。后续 PES 未携带 PTS 时保留有效时钟；Seek 后尚无时钟的数据等待有效 PTS，整条输入始终无 PTS 时明确报错。
- 蓝光 LPCM 归一化保留有效位深、字节序和声道含义。验收时分别记录输入格式、AudioSink 配置和设备输出格式。
- PGS Display Set 可以跨 PES，只有 END 段才提交样本，尺寸上限 4 MiB，解析与位图渲染仍由 Media3 承担。
- 没有有效时间基准的 PGS 集合在写入下游前丢弃；不能写入字节后跳过 metadata，避免未提交样本绕过上限并占用下游缓冲。集合中途出现 PTS 不改变当前集合，下一完整集合重新建立时间。
- Emby 流索引按 PMT 声明顺序绑定，并校验 codec；不可按 Media3 Renderer 分组顺序推算索引。Format.id 保留 Emby 索引，标签与语言来自会话元数据。
- 详情页选择的音轨，在蓝光轨道映射完成后只应用一次。首页续播等没有显式音轨选择的入口，按 Emby 默认音轨、首条音轨的顺序选择，与详情页一致；之后的手动切轨、Seek 不能被初始选择覆盖。普通 MKV/MP4 不匹配蓝光 Format.id，保持原轨道策略。
- Emby 标为 `bluray` 的条目可能只提供主片 M2TS。用流首、中、尾的 Range 和实际包长核对，单独检查 `PlaybackInfo` 是否提供播放列表与片段清单。完整 BDMV 导航需要 MPLS、CLPI 与所引用的全部 M2TS。目录接口受限时只处理可读媒体流。
- ISO 仅限未加密的蓝光 UDF。检查镜像字节、头中尾 Range、目录、播放列表和片段读取。
- ISO 媒体源在 Media3 Loader 中打开 libbluray 1.5.0 / libudfread 1.2.0，不在 UI 或播放线程中发现原盘；不重复引入 FFmpeg 核心。选择正片 MPLS、按 IN/OUT 精确裁剪并按顺序拼接，外挂字幕保持整部正片时钟，复用默认媒体源工厂。
- 每次 prepare 拥有独立 ISO 会话，目录和正片共用 4 MiB 块缓存。消费响应体前必须核对 HTTP 206、Content-Range 起止和镜像总大小。已知 Content-Length 时校验长度，读取所需字节时遇到截断必须报错。
- native 文件读取串行化，索引查询使用独立的只读锁，不等待网络，不移动文件位置。Source 释放先取消在途 Call；借用文件句柄归还后释放 UDF、title 信息和 JNI GlobalRef。失败、重试、取消不得保留被部分覆盖的缓存。
- 发现阶段使用 16 个 256 KiB 槽循环淘汰。首次打开片段命中发现阶段的目录块时，保留这一个槽供拖动后重开文件复用，剩余 3.75 MiB 给正片。未命中时正片使用全部 4 MiB。
- 正片从实际请求偏移开始读，收到本次 UDF 所需字节即可返回。已读部分允许回读。连续读到窗口的四分之三时最多提前请求下一段，预读回调只移交响应，数据仍由当前读取线程校验和写入。跨窗口跳转丢弃无关预读。最后一个片段关闭时释放两路响应，保留会话中的目录块。
- 换块时最多等预读响应头 500 ms，包含在 OkHttp 调度器中排队的时间。超时后取消预读，检查会话仍有效再同步请求同一 Range。晚到的旧响应直接关闭。取消会话应立即唤醒等待线程，禁止启动补读。
- ISO 片段和已确认的 192 字节 M2TS 都使用 Media3 `FLAG_ALLOW_NON_IDR_KEYFRAMES`，允许从非 IDR 的 H.264 I 帧恢复。普通 188 字节 TS 保留默认策略。蓝光已有 AUD，不启用 `FLAG_DETECT_ACCESS_UNITS`。
- 原盘内部轨道来自 MPLS 的 PID/语言/轨道序号，跨片段用稳定标识；缺失 Emby 内部轨道元数据时不能捏造 Emby 索引。章节通过媒体元数据传给 MediaController；普通文件复用已有 Emby 章节请求，不增加重复查询。
- ISO 有 Emby 内封音轨元数据时，用 MPLS 逻辑音轨序号绑定对应会话音轨，复用 `bindBlurayStreamFormat` 的 codec 校验、Emby 索引、标签和语言，使现有一次性起播选择生效。没有元数据时保留原盘标识；视频、PGS 与外挂字幕不套用音轨索引。
- ISO 的 `TimestampAdjuster.MODE_NO_OFFSET` 保留原始 PTS，MPLS IN 与正片累计时间仅在输出端转换一次。Media3 1.10.1 下该模式的 offset 为 0、firstSampleTimestampUs 为 TIME_UNSET，`TsExtractor.seek` 不重新基准化；依赖升级须用真实 TsExtractor 验证首次、深位置、连续和返回开头的 Seek，不能凭常量值推断 getter 行为。
- MPLS 的 OUT 是有意裁剪，允许丢弃最后一个未完成的 DTS/LPCM/PGS 单元；同一逻辑不得放宽普通 M2TS 短读取或损坏数据的检查。
- 验收使用本机签名 Release 包、普通 ADB 与有界诊断代码；不依赖 root，不更改系统、KernelSU 或服务器配置。
- 单独为 FFmpeg Renderer 创建的 AudioSink 由该 Renderer 包装层拥有；最终 `release()` 必须释放 Sink 的音频输出 Provider/路由监听，即使 Renderer 自身释放失败也不遗漏。平台 Renderer 的原 Sink 仍由平台 Renderer 释放，不跨所有者释放。

验收报告应区分代码测试、真实帧/轨道证据、实际试听、包体成本与未完成项目；首帧、Seek、CPU/PSS、掉帧、请求量和 20 次进入退出必须按实际测量记录。

## 读取与时间轴回归契约

实现位置：`playback/BlurayDtsReader.kt`、`BlurayTsPayloadReaderFactory.kt`、`M2tsDataSource.kt`、`EmbyMediaSourceFactory.kt`。

| 输入/状态 | 必须行为 | 可执行断言 |
| --- | --- | --- |
| core 48 kHz、HD 输出 96 kHz，512 样本/访问单元 | core 时钟不受输出 Format 更新影响 | 三个访问单元时间为 0 / 10,666 / 21,333 us，保留取整余量 |
| DTS 已建立时钟，后续 `packetStarted(C.TIME_UNSET, flags)` | 延续时钟，不覆盖 Media3 内部有效时间 | 真实 DtsReader 处理下一合成访问单元，不触发 IllegalStateException |
| Seek 后无 PTS / EOF 仍无 PTS | 等待有时间基准的 PES / 明确 ParserException | 无时间基准时不提交帧；有效 PTS 到来后恢复；永远无 PTS 时不假成功 |
| PGS 无时间戳或集合中途才有 PTS | 整个未知集合不写入下游，下一集合重新建立时间 | 2000 个小集合的输出字节及样本数均为 0；随后有 PTS 的集合只输出自身数据 |
| 已确认 192 字节流，非零 Range 收到 HTTP 200、缺失/错误 Content-Range | 响应头阶段关闭并抛 IOException | 响应体延迟超过 read timeout，仍得到 Range 契约错误而非读超时 |
| 普通 188 字节 TS、初始探测、HTTP 403 | 保持已有 Media3 行为 | 普通 TS 允许原 200 行为；认证错误交给 Media3 分类 |
| ISO 预读排队、回调延迟、换块时退出 | 超时只补读一次，取消时不补读 | `BlurayIsoTest` 占满同主机异步名额，核对同步读取的字节和请求数。分别在排队和已发出请求时确认读取线程进入等待，再取消并检查唤醒。另验证晚到响应关闭 |
| M2TS 在首个 PCR 之前先扫尾 | 片头建立原点后即能复用片尾样本 | `M2tsSeekExtractorTest` 先读无 PCR 的片头、再扫尾、最后补读片头，验证回绕、插值、时钟冲突和断点 |
| 蓝光 H.264 开放 GOP，跳转后长时间没有 IDR | 直出 M2TS 和 ISO 都能识别非 IDR 的 I 帧，P 帧不能作为同步点 | `BlurayH264SeekTest` 覆盖两条蓝光路径、P 帧和普通 TS。真机在片头、片中和片尾前一分钟往返跳转，核对 READY、目标位置、新增渲染帧以及后续进度 |
| Loader 在动态数据源 `open` 前注册 TransferListener | 后续认证数据源及内存字幕源继续转接监听 | 每次建立 delegate 后收到实际传输事件；单次数据源关闭不丢掉后续重开的监听 |
| 独立 DTS Renderer 正常释放 / Renderer 释放抛错 | 同时释放自己拥有的 Sink，保留原错误 | `DtsStereoOutputTest` 两种路径均调用 Sink.release 一次；真机循环验证 FD/线程/native 内存不持续增长 |

回归命令：`./gradlew :app:testDebugUnitTest`。对应 `BlurayDtsSampleOutputTest`、`BlurayPgsReaderTest`、`M2tsRangeTest`、`M2tsPacketReaderTest` 与 `androidx.media3.extractor.ts.BlurayTimestampSearchTest`；动态监听转接另用真实数据源和 Loader 验证。正式门禁继续执行 `:app:lintRelease :app:assembleRelease`，临时测量源码/清单/测试样本均不得进入正式 APK。

ISO 可执行契约见 `BlurayIsoTest`，覆盖目录块复用、按需消费、预读跨界、跳转取消、64 位位置、尾部裁剪、错误响应、MPLS IN/OUT 总时长和章节顺序。

> **必须** 读取策略变化时，在同一设备、网络和原盘上交替测量新旧实现。记录首帧和拖动至 READY 且渲染新帧的耗时、到达该时刻前消费的响应字节、请求数及连续播放丢帧。比较中位数和慢请求，另查连续 20 次重建后的资源释放。用签名 Release 实测轨道、章节、拖动和退出，多片段样本另查边界处的画面、声音和时间轴。

### BDMV 与主片流的核验

1. 在当前服务器的 OpenAPI 中核对读取入口。比对条目详情、GET 和 POST `PlaybackInfo` 中的媒体源、播放列表、片段引用及附件。章节时间和音字幕轨道用于播放控制，原盘每段的 IN/OUT、顺序及随机访问点需要单独核对。
2. 查 `Videos/{Id}/AdditionalParts` 返回的条目及其媒体源。它描述影片分卷。即使只有一个分卷，原盘播放列表也可能引用多个片段。
3. 对直出流和 `Items/{Id}/File` 分别取首、中、尾的相同区间，核对 206、Content-Range、总长、字节和同步包间距。若详情提供文件名，可对 `Videos/{Id}/{StreamFileName}?Static=true` 做同样的抽样。区分 UDF 镜像、192 字节 M2TS 和普通 TS。
4. 只在当前账号可读的范围内核对目录、MPLS、CLPI 和各引用片段的独立读取能力。目录访问返回 403 时记录权限限制。仅有主片流时按 PCR 定位，另找有片段清单的样本验证跨片段衔接。

### 直出 M2TS 的定位实验

当前使用方案 C。基线为 Media3 的 1 MiB PCR 搜索。对照实验在同一台 Android API 36 ARM64 真机、同一条 H.264 直出流上运行。

> **必须**
>
> - 每个直出 M2TS 媒体源单独持有 `M2tsPcrIndex`。以流首连续读取的第一个 PCR 为原点，处理 33 位回绕。先扫尾时按逻辑位置暂存原始 PCR，预留一个原点名额，原点确定后统一转换并校验。索引地址是剥离 4 字节前缀后的逻辑位置。保留首尾点，满载时轮换中间旧点。
> - 仅在零起点的 PTS 偏移已建立、PCR 首尾跨度与 Media3 时长匹配时使用索引。PCR PID 改变、时钟不连续或位置矛盾时停用该索引。时间缺失、校正无进展或达到上限时沿用 Media3 搜索。HTTP 错误仍交由原读取链路处理。
> - 每次跳转清除上一次校正。升级 Media3 时核对 `TsExtractor.seek` 的时钟与二分搜索状态，尤其是搜索中途返回片头。用 `M2tsSeekExtractorTest` 覆盖地址、时钟、容量、取消、校正和回退，用 `BlurayTimestampSearchTest` 覆盖底层搜索。

- **会话索引**随读取记录 PCR 和包位置，最多 8192 个点。命中目标前 100 ms 内的 PCR 时直接定位，未命中时走基线。
- **按需插值**在未命中时用目标两侧的已知点估算偏移，再读取约 1 MiB 校正，最多尝试 4 次后回到基线。SeekMap 只查内存，网络读取放在 Loader。
- **提前采样**在按需插值的基础上，首帧后按文件字节长度分成 17 等份，串行读取 16 个内部分界点，每个点读取 5461 个 192 字节包。

每轮重建播放会话，依次跳到片尾前 60 秒、开头后 60 秒、片中、3000 秒和 9000 秒，再按原顺序重复，最后跳到片尾前 59.4 秒和开头。以发出 Seek 到 READY 且渲染计数增加为恢复时间，同时核对播放器报告位置、后续进度及抽样画面。统计该时段内的媒体请求和已消费的响应体，单独记录提前采样的耗时和流量。

按 ABBA、CDDC、ACCA 顺序对照。下表均为中位数，跳转列依次列出恢复时间、请求数、读取量。每轮首次、重复各 5 个位置，末尾两次操作只纳入正确性检查。

| 方案 | 轮数 | 首帧 | 首次跳到目标 | 重复跳到目标 |
| --- | ---: | ---: | --- | --- |
| A 基线 | 4 | 629 ms | 1370 ms · 5 次 · 11.46 MiB | 1339 ms · 5 次 · 11.68 MiB |
| B 会话索引 | 2 | 602 ms | 1323 ms · 5 次 · 11.37 MiB | 466 ms · 1 次 · 7.51 MiB |
| C 会话索引加按需插值 | 4 | 665 ms | 963 ms · 3 次 · 9.46 MiB | 455 ms · 1 次 · 7.39 MiB |
| D 插值前额外采样 | 2 | 609 ms | 913 ms · 3 次 · 9.89 MiB | 433 ms · 1 次 · 7.40 MiB |

四组首帧均需 4 次媒体请求。144 次跳转均渲染新帧并继续播放，恢复时播放器报告位置与目标最大相差 51 ms。D 每轮另耗 2.54–3.21 秒、16 次请求和约 16 MiB，计入后前 5 个目标共需 29 次请求，C 为 14–16 次。

原型 C 首次跳至 9000 秒时比 A 多 1 次请求，首次跳转最慢为 2525 ms，A 为 1880 ms。回归时保留这些目标和慢请求。

接入后用同一签名测量包按 ACCA 复验，基线与新实现各 24 次跳转。首次到达 5 个目标的中位数从 1405 ms、5 次请求、11.71 MiB 变为 842 ms、3 次请求、9.98 MiB。重复定位从 1322 ms、5 次、11.67 MiB 变为 350 ms、1 次、7.58 MiB。两组首帧均需 4 次请求。新实现另做 8 组连续跳转，每组以 110 ms 间隔切换 4 次再选定最后目标，核对最终画面和进度。另用同一进程连续重建播放器 20 次，其中一轮连续播放 60 秒，解码器报告 0 丢帧。

签名交付包另测实际进度条。首次点选片中到系统媒体会话恢复播放用时 6.16 秒，重新进入后两次点选和一次拖动用时 1.52、1.39 和 1.58 秒，画面与时间位置一致。此组按系统状态计时，单独记录，不与上表的渲染计时合并。

### ISO 的 HTTP 读取对照

在 Android API 36、ARM64 真机上，用同一份未加密 H.264 蓝光 ISO 交替运行整块读取和按需读取。两组各起播 40 次，其中各有 20 次在同一进程内连续重建播放器。起播从创建播放器前计到首帧，拖动从发出指令计到 READY、位置距目标不超过 1.5 秒且渲染帧数增加。字节数取到达该时刻时客户端已消费的 HTTP 响应体。

| 指标 | 整块读取 | 按需读取、单段预读与目录块复用 |
| --- | ---: | ---: |
| 首帧中位数 / P95 | 1.78 / 3.43 秒 | 1.24 / 1.93 秒 |
| 首帧前读取量中位数 | 9.25 MiB | 3.44 MiB |
| 拖动恢复中位数 / P95 | 1.16 / 1.90 秒 | 0.71 / 2.99 秒 |
| 拖动恢复前读取量中位数 | 12.01 MiB | 7.74 MiB |

拖动按相同的 10 个目标位置序列分别测了 2 轮和 3 轮。按需读取有两次恢复耗时约 3 秒，后续需在高延迟网络和多片段原盘上复测慢请求。连续重建后，两组均为 205 个文件描述符和 34 个线程。优化版另做了 60 秒连续播放，视频解码器报告 0 丢帧。

### ISO 轨道与时间轴

ISO 起播音轨回归见 `BlurayTrackMappingTest`：非连续 Emby 索引、默认/显式选择、片段 PID 改变、缺失元数据及 codec 不匹配。原始 PTS 的真实 Media3 Seek 回归见 `BlurayH264SeekTest.media3InitialAndRepeatedSeeksKeepAbsoluteBlurayPts`；在签名包上多次拖动原盘进度条，对照目标时间和实际画面。

`BlurayIsoMediaSource.kt` 的 `bindBlurayIsoStreamFormat(format, stream, audioStreams)` 只在音轨元数据匹配时调用已有绑定器；音轨列表在 Source 发现完成后过滤外部轨道一次，供所有片段复用。

| 输入 | 输出/错误 | 回归 |
| --- | --- | --- |
| 音轨序号 1，Emby 音轨依次为 index 3 / AC3、index 8 / DTS | Format.id=emby-stream:8；默认或显式选择走既有一次性 Override | isoMetadataMapsDefaultAndExplicitAudioBeforeRendererGrouping |
| 下一片段 PID 改变，逻辑序号和 Emby 元数据相同 | Format 与 Emby 索引保持一致 | isoTrackMappingIsStableAcrossClipPidChanges |
| 缺失音轨元数据或该逻辑序号越界 | 保留 bluray:1:ordinal，不推算新 Emby 索引 | isoWithoutEmbyMetadataKeepsNativeIdentityAndLanguage / isoMissingAudioOrdinalDoesNotInventAnEmbyIndex |
| Emby codec 与实际音轨 MIME 不一致 | ParserException，交给已有播放错误流程 | isoMappingRejectsMismatchingEmbyCodec |
| Emby codec=eac3，实际 MIME 为 E-AC3 或 E-AC3 JOC | M2TS 与 ISO 均保留实际 MIME、声道和采样率，绑定 Emby 索引；AC3 等不匹配格式仍拒绝 | eac3MappingPreservesPlainAndJocFormatsForM2tsAndIso / eac3MappingStillRejectsAc3 |
| 视频或已解析为 Media3 Cues 的 PGS | 保留原盘标识及 MIME/codecs，不绑定音轨索引 | isoVideoAndParsedPgsDoNotUseAudioMetadata |
