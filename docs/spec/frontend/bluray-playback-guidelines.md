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
- 完整 BDMV 必须先取得 MPLS、CLPI 与所引用的全部 M2TS；权限不足时停止该类实现，不用最大单文件冒充原盘。
- ISO 仅限未加密的蓝光 UDF。检查镜像字节、头中尾 Range、目录、播放列表和片段读取。
- ISO 媒体源在 Media3 Loader 中打开 libbluray 1.5.0 / libudfread 1.2.0，不在 UI 或播放线程中发现原盘；不重复引入 FFmpeg 核心。选择正片 MPLS、按 IN/OUT 精确裁剪并按顺序拼接，外挂字幕保持整部正片时钟，复用默认媒体源工厂。
- 每次 prepare 拥有独立 ISO 会话，固定 4 MiB 块缓存；发现阶段按 256 KiB 合并相邻元数据，播放阶段按批次读取。所有 Range 必须在响应头阶段校验完整镜像大小、范围起止和 206；短响应、大小变化及越界块读取必须报错。
- native 文件读取串行化，索引查询使用独立的只读锁，不等待网络，不移动文件位置。Source 释放先取消在途 Call；借用文件句柄归还后释放 UDF、title 信息和 JNI GlobalRef。失败、重试、取消不得保留被部分覆盖的缓存。
- 发现阶段缓存为固定 16 × 256 KiB 槽，循环淘汰，不因目录/MPLS/CLPI 往返重复读取命中的元数据；播放阶段复用同一 4 MiB 内存。CLPI 索引允许非 IDR 的 H.264 I 图像同步，复用 Media3 `FLAG_ALLOW_NON_IDR_KEYFRAMES`，已有 AUD 时不启用 `FLAG_DETECT_ACCESS_UNITS`。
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
| Loader 在动态数据源 `open` 前注册 TransferListener | 后续认证数据源及内存字幕源继续转接监听 | 每次建立 delegate 后收到实际传输事件；单次数据源关闭不丢掉后续重开的监听 |
| 独立 DTS Renderer 正常释放 / Renderer 释放抛错 | 同时释放自己拥有的 Sink，保留原错误 | `DtsStereoOutputTest` 两种路径均调用 Sink.release 一次；真机循环验证 FD/线程/native 内存不持续增长 |

回归命令：`./gradlew :app:testDebugUnitTest`。对应 `BlurayDtsSampleOutputTest`、`BlurayPgsReaderTest`、`M2tsRangeTest`、`M2tsPacketReaderTest` 与 `androidx.media3.extractor.ts.BlurayTimestampSearchTest`；动态监听转接另用真实数据源和 Loader 验证。正式门禁继续执行 `:app:lintRelease :app:assembleRelease`，临时测量源码/清单/测试样本均不得进入正式 APK。

ISO 可执行契约见 `BlurayIsoTest`：元数据与流批量请求、64 位位置、4 MiB 窗口、尾部裁剪、错误 Range 的头部拒绝、短响应、取消及后续请求阻止、MPLS IN/OUT 总时长和章节顺序。JNI/native 另在签名 Release 的实际 UDF ISO 上验证正片、轨道、章节、Seek、退出释放；跨片段衔接使用多片段样本，检查边界画面、声音和时间轴。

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
