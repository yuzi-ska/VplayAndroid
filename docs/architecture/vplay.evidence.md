# 源码与回归入口

生产代码位于 `app/src/main/java/com/vplay/android/`。JVM 测试位于 `app/src/test/`，设备测试位于 `app/src/androidTest/`。按类名或函数名查找，测试类可能与其他用例共用文件。

| 行为 | 源码入口 | 回归测试 |
| --- | --- | --- |
| 启动路由与账号切换 | `resolveStartupState`、`AccountViewModel`、`SessionRepositoryImpl` | `MainActivityStartupTest`、`AccountViewModelTest` |
| 会话失效及凭据保护 | `SessionDataStore`、`handleAuthExpiry`、`redactSecrets` | `SessionExpiryDecisionTest`、`SessionClearDecisionTest`、`SessionTokenCipherTest`、`LoggerRedactionTest` |
| 内网探测与地址映射 | `AppContainer.scheduleServerAddressRefresh`、`ServerAddressResolver`、`ServerAddressRegistry` | `ServerAddressResolverTest`、`ServerAddressRegistryTest` |
| 页面快照与缓存清理 | `FileContentCacheStore`、`CoilImageCacheManager`、`SettingsViewModel.clearCache` | `ContentCacheStoreTest`、`HomeViewModelCacheTest`、`SettingsViewModelTest` |
| 版本显示与请求头 | `formatAppVersionLabel`、`EmbyUrlBuilder.buildMediaBrowserAuthHeader` | `SettingsVersionTest`、`EmbyUrlBuilderTest`、`EmbyApiTest` |
| 正式版检查、下载、取消和发布页回退 | `ReleaseUpdateViewModel`、`GitHubReleaseRepository`、`AppRelease.isNewerThan`、`ReleaseDialog` | `GitHubReleaseRepositoryTest`、`SettingsViewModelTest`、`ReleaseDialogTest` |
| 安装包校验及系统安装 | `verifyUpdatePackage`、`installIntent`、`ReleaseDialog` | `UpdatePackageTest`、设备上的 `UpdateInstallerTest` |
| 更新间隔与弹幕授权 | `DataStoreSettingsStore.reserveAutomaticUpdateCheck`、`SettingsViewModel.saveDanmakuService` | `ServiceSettingsTest`、`SettingsViewModelTest`、`DanmakuServiceRowTest` |
| 弹幕取数、切集和开关 | `DandanplayDanmakuSource`、`PlayerDanmakuController` | `DandanplayDanmakuSourceTest`、`PlayerViewModelDanmakuTest`、`SettingsViewModelDanmakuTest` |
| 两页弹幕设置同步 | `DanmakuControls`、`DanmakuPreferenceEditor`、`DataStoreSettingsStore.updateDanmakuPreferences` | `ServiceSettingsTest`、`SettingsViewModelDanmakuTest`、`PlayerViewModelDanmakuTest` |
| 弹幕显示区域、字号与轨道 | `VplaySlider`、`DanmakuControls`、`clampDanmakuPreferences`、`DanmakuView.rebuildLayout`、`danmakuLaneCount` | `VplaySliderGestureTest`、`DanmakuPreferencesCodecTest`、`DanmakuViewTest`、`DanmakuLayoutTest` |
| 首页续看和媒体库筛选 | `HomeViewModel`、`resolvePlaybackPositionTicks` | `HomeViewModelTest`、`HomeViewModelCacheTest` |
| 首页续播入口和自适应导航 | `HomeResumeLead`、`BottomNavBar`、`SideNavRail` | `DetailInteractionTest`、`NavigationBarUiTest`、`AdaptiveLayoutTest` |
| 令牌刷新、HLS 分片、跨域跳转和拖动预览 | `ServerAddressRegistry.isTrustedRedirect`、`EmbyUrlBuilder.resolvePlaybackCredentials`、`PlaybackSessionRegistry.request`、`EmbyAuthInterceptor.RedirectGuard`、`PlayerViewModel.loadSeekThumbnails` | `EmbyNetworkSafetyTest`、`PlaybackServiceCoordinatorBindingTest`、`BlurayIsoTest`、`PlayerViewModelTest` |
| 媒体源与外链鉴权 | `EmbyRepositoryImpl.startPlayback`、`EmbyUrlBuilder.buildStreamUrl`、`EmbyMediaSourceFactory` | `EmbyUrlBuilderTest`、`EmbyMediaSourceFactoryTest` |
| 搜索会话、防抖和过滤 | `SearchTerm`、`SearchViewModel`、`librarySearchQuery` | `SearchViewModelTest`、`LibrarySearchTest` |
| 批量读取设置与保存竞态 | `DataStoreSettingsStore.settingsSnapshot`、`homeSources`、`playbackPreferences`、`SettingsViewModel.refresh`、`saveSetting` | `ServiceSettingsTest`、`SettingsViewModelTest` |
| 详情快照补写 | `DetailViewModel.load` | `DetailViewModelCacheTest` |
| 起播预选与章节、同季列表 | `PlaybackOptions`、`PlaybackMediaEffects`、`loadPlaybackItem`、`loadEpisodePlaylist` | `PlaybackRuntimeRegistriesTest`、`PlayerViewModelTest`、`StateRecoveryRegressionTest` |
| 起播、恢复和切集 | `PlayerViewModel.onMediaItemTransition`、`switchToInternal`、`rememberPlaybackConnection`、`PlaybackSessionRegistry` | `PlayerViewModelTest`、`PlayerScreenResumeTest` |
| 连播与手动队列 | `onPlaybackEnded`、`neighborIndex`、`PlaybackPlaylistSeed.currentIndex`、`isQueueCommandAllowed` | `AutoNextEpisodeTest`、`PlayerQueueCommandsTest`、`AutoPlayNextSettingTest` |
| 页面进度、缓冲与后台恢复 | `rememberPlayerPlaybackSnapshot`、`shouldPauseOnBackground` | `PlayerOptionSheetUiTest`、`PlayerScreenResumeTest` |
| 进度、重播与会话切换 | `PlaybackCoordinator`、`PlaybackBinding`、`PlaybackService`、`stopPlaybackForSessionEnd` | `PlaybackCoordinatorTest`、`PlaybackServiceCoordinatorBindingTest` |
| 折叠屏、片尾切屏、自动旋转和分屏防误触 | `resolvePlayerFoldableMode`、`rememberPlayerOrientationOverride`、`FollowRotationAfterManualTurn`、`resolvePlayerRequestedOrientation`、`setPlayerOrientationPolicy`、`PlayerFullscreenControls` | `MainActivityStartupTest`、`PlayerFoldablePostureTest`、`PlayerOrientationOverrideTest`、`PlayerOptionSheetUiTest` |
| 字幕选择、跳转和渲染 | `resolvePreferredSubtitleOption`、`ExternalSubtitleParserFactory`、`renderSubtitleCues` | `PlayerTrackOptionsTest`、`ExternalSubtitleParserTest`、设备上的 `SubtitleCueLayoutTest` |
| 杜比视界判定与播放错误 | `blockedDolbyVision`、`onVideoPathFailure`、`playbackErrorOf` | `VideoTrackDiagnosticTest`、`PlayerViewModelTest` |
| ISO 目录缓存、按需读取、预读超时与取消 | `BlurayIsoMediaSource`、`BlurayIsoSession`、`BlurayRangeReader` | `BlurayIsoTest` 的排队、晚到响应和阻塞取消用例、[原盘实测步骤](../spec/frontend/bluray-playback-guidelines.md#读取与时间轴回归契约) |
| 直出 M2TS 与 ISO 片段的跳转、同步帧和轨道映射 | `M2tsDataSource`、`BlurayTsPayloadReaderFactory`、`BlurayClipExtractor`、`bindBlurayIsoStreamFormat` | `M2tsRangeTest`、`BlurayH264SeekTest`、`BlurayTrackMappingTest` |
| Emby 蓝光条目的文件可读性与主片定位 | `EmbyMediaSourceFactory`、`M2tsPacketReader`、`M2tsPcrIndex`、`M2tsSeekExtractor` | [原盘接口核验](../spec/frontend/bluray-playback-guidelines.md#bdmv-与主片流的核验)、`M2tsSeekExtractorTest`、`BlurayTimestampSearchTest`、[定位实验](../spec/frontend/bluray-playback-guidelines.md#直出-m2ts-的定位实验) |

## 复验

```sh
./gradlew :app:testDebugUnitTest --tests "*SettingsViewModelTest" --tests "*ServiceSettingsTest"
```

> **必须** 修改表中行为时，核对源符号、测试类和断言。跟随真实设备验收步骤检查[连播](../spec/frontend/auto-next-acceptance.md)、[字幕](../spec/frontend/subtitle-guidelines.md)或[蓝光](../spec/frontend/bluray-playback-guidelines.md)。当次结果写入对应的验收记录。
