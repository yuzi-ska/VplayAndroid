workspace "Vplay Android" "外部服务、应用组件和本地存储" {
  model {
    viewer = person "观看者"
    emby = softwareSystem "Emby Server" "提供媒体库、播放信息、流和图片，接收播放进度"
    comments = softwareSystem "第三方弹幕服务" "用户分别填写服务地址和可选令牌"
    github = softwareSystem "GitHub Releases" "提供公开仓库的最新正式版本"
    android = softwareSystem "Android 平台" "提供系统媒体控制、编解码器和密钥管理"

    vplay = softwareSystem "Vplay Android" "Emby 客户端" {
      app = container "Android 应用" "浏览、设置和播放" "Kotlin, Compose, Media3" {
        screens = component "VplayApp 与业务页面" "导航、会话和设置"
        updates = component "ReleaseUpdateViewModel" "控制更新检查、下载进度与安装提示"
        release = component "GitHubReleaseRepository" "读取正式版，下载并校验 APK"
        screen = component "PlayerScreen" "管理播放指令、画面和播控"
        state = component "PlayerViewModel" "管理会话、队列、起播和错误状态"
        danmaku = component "PlayerDanmakuController" "管理弹幕请求、开关和切集取消"
        source = component "DanmakuSource" "按上游要求构造授权请求"
        service = component "PlaybackService" "持有 ExoPlayer 和 MediaSession"
        progress = component "PlaybackCoordinator" "上报开始、进度与停止"
        repo = component "EmbyRepositoryImpl" "通过 EmbyApi 请求数据，选择媒体源"
        settings = component "DataStoreSettingsStore" "保存弹幕地址和授权、检查时间和播放偏好"
        sessions = component "SessionDataStore" "管理账号和会话"
      }
      localState = container "本地数据" "账号、设置和媒体缓存" "DataStore, files"
    }

    viewer -> screens "浏览、配置和播放"
    screens -> updates "启动或手动检查"
    updates -> settings "预留自动检查时间"
    updates -> release "通过 ReleaseRepository 查询"
    release -> github "检查正式版，确认后下载 APK"
    release -> localState "缓存下载文件"
    release -> android "读取安装包和签名信息"
    screens -> android "通过 FileProvider 交给系统安装器"
    screens -> sessions "读取和切换账号"
    screens -> settings "修改设置"
    screens -> repo "通过 EmbyRepository 查询媒体库"
    screens -> screen "进入播放页"
    screen -> state "发起播放，观察状态"
    state -> repo "通过 EmbyRepository 请求播放会话"
    state -> danmaku "按条目控制弹幕"
    danmaku -> source "请求弹幕"
    source -> settings "读取地址和可选令牌"
    source -> comments "匹配并加载弹幕"
    screen -> service "通过 MediaController 控制播放"
    service -> emby "加载媒体流"
    service -> android "解码与系统媒体控制"
    service -> progress "按媒体项绑定上报"
    progress -> repo "通过 EmbyRepository 上报播放状态"
    repo -> emby "发送请求和播放报告"
    settings -> localState "读写设置"
    sessions -> localState "读写账号"
    sessions -> android "通过 Keystore 保护会话令牌"
    settings -> android "通过 Keystore 保护弹幕地址和授权"
  }

  views {
    systemLandscape "landscape" "系统全景" {
      include *
      autoLayout lr
    }
    systemContext vplay "context" "用户与外部服务" {
      include *
      autoLayout lr
    }
    container vplay "containers" "应用和本地数据" {
      include *
      autoLayout lr
    }
    component app "components" "播放、弹幕和更新检查" {
      include *
      autoLayout tb
    }
  }
}
