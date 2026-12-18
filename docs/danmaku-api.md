# 弹幕取数接口契约（Vplay ↔ 弹弹play 兼容服务）

本文件定义 Vplay 客户端**依赖的接口子集**，以及任何兼容实现（官方弹弹play、自建 `danmu_api`、自研代理）**必须保证的行为**。
契约以代码为准：`app/src/main/java/com/vplay/android/data/danmaku/`（`DandanplayDanmakuSource`、`DandanplayProtocol`），
契约回归测试在 `app/src/test/java/com/vplay/android/data/danmaku/`。

## 0. 服务地址和授权

在「设置 → 弹幕 → Dandan API」分别填写服务地址和可选的用户令牌。地址可以包含反向代理子目录。操作步骤见[配置和隐私说明](usage/setup.md)。

下文的 `{base}` 表示发送请求时 `/api/v2` 之前的部分。以部署在 `https://example.com/dm` 下的服务为例。

| 服务要求 | 用户令牌 | 实际匹配请求 |
| --- | --- | --- |
| 免授权 | 留空 | `POST https://example.com/dm/api/v2/match` |
| `danmu_api` 自定义 TOKEN | 填写用户令牌 | `POST https://example.com/dm/<用户令牌>/api/v2/match` |

[上游路由](https://github.com/huangxd-/danmu_api/blob/main/danmu_api/worker.js)对自定义 TOKEN 校验服务收到的首个路径段。代理先移除部署前缀。客户端由 `DanmakuSourceConfig.requestUrl` 在发送时追加编码后的令牌段。匹配、搜索、按链接或 ID 取弹幕使用同一份配置，日志仅记录固定接口路径。服务端需保护访问日志。

旧版已保存的完整地址继续沿用，`DanmakuSourceConfig.from` 处理可选的 `/api/v2` 或 `/api/v2/match` 后缀。地址为空时不发请求。

客户端仅调用匹配、搜索和评论接口，发送 JSON，不提供管理操作。第三方服务如需上游签名，请在服务端完成。APK 不内置服务地址、AppId 或 AppSecret。

## 1. 文件匹配（按文件名找弹幕库）

- **方法 / 路径**：`POST {base}/api/v2/match`
- **用途**：用实际播放文件的信息换取 `episodeId`；客户端不做本地文件哈希（流式播放拿不到文件本体），固定 `fileNameOnly`。
- **字段来源**：官方 swagger 为 `https://api.dandanplay.net/swagger/v2/swagger.json`，对应 schema `MatchRequest`（`fileName` / `fileHash` / `fileSize` / `videoDuration` / `matchMode`）与 `MatchMode` 枚举（`hashAndFileName` / `fileNameOnly` / `hashOnly`）；响应字段见 `MatchResultV2`（`episodeId` / `animeId` / `animeTitle` / `episodeTitle` / `type` / `typeDescription` / `shift` / `imageUrl`）。
- **请求体**：

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| fileName | string | 是 | 媒体源文件名（Emby `Path` 的 basename，缺失时回退媒体源 `Name`） |
| fileSize | long | 否 | 字节数；未知/非正数时不发送 |
| videoDuration | long | 否 | 秒；未知/非正数时不发送 |
| matchMode | string | 是 | 固定 `fileNameOnly` |

- **响应 200**：

```json
{
  "isMatched": true,
  "matches": [
    { "animeId": 10, "animeTitle": "作品名", "episodeId": 176170001,
      "episodeTitle": "第 1 集", "shift": -1.5, "type": "tvseries" }
  ],
  "errorCode": 0,
  "success": true
}
```

- **客户端行为**：取 `matches[0]`；`isMatched=false`、`matches` 为空或 `episodeId<=0` → 走 §2 回退。
  `shift`（秒，负数表示提前）换算成毫秒并加到该集所有弹幕时间上。
- **兼容要求**　文件名未命中时返回 `200` 和 `isMatched: false`，让客户端继续搜索。匹配接口返回 404 会终止本次加载。

## 2. 剧名 + 集号回退匹配

- **方法 / 路径**：`GET {base}/api/v2/search/episodes?anime=<剧名>&episode=<集号>`
- **用途**：文件名匹配失败时的回退；关键词优先取剧名（`seriesName`），缺省用条目名。
- **响应 200**：

```json
{
  "animes": [
    { "animeId": 9, "animeTitle": "棋魂",
      "episodes": [ { "episodeId": 777, "episodeTitle": "第 5 集", "episodeNumber": "5" } ] }
  ],
  "errorCode": 0,
  "success": true
}
```

- **客户端行为**：先选作品、再选集。
  - **季号先于作品排名**：请求有 `seasonNumber` 时，先由 `dandanplayTitleSeason()` 读取作品标题的 `第 N 季`（阿拉伯数字或零至九十九的中文数字）、`Season N`、`SNN` 标记，只保留目标季。无季后缀只允许作为第一季；非首季无法确认季号时返回 `NoMatch`，不得用第一季或其他季补位。季号缺失（电影等）保留原有排名；文件名直接匹配不受该搜索规则影响。HTTP 查询仍只发送 `anime` / `episode`，不新增协议参数。
  - 先按归一化作品名分为完全匹配、前缀匹配、其他三档。档内依次优先选择集标题包含本集名称、年份匹配的候选。前缀匹配仍并列时选较短标题，其余并列保持服务端顺序。条目名少于两个字符或等于搜索词时跳过集名判断。
  - 逐个拉取候选，命中首个非空结果即停止，详见下方错误映射。
  - 归一化只做两件事：截掉 `【` 起的内容、去掉结尾年份括号（与兼容服务自身 `extractAnimeTitle(...).split('【')[0].trim()` 的取法一致）。
  - 选集按 `episodeNumber == 集号` → `episodeTitle` 包含集号 → 该作品第一集 依次降级。`danmu_api` 在传入 `episode=` 时**服务端已按集号过滤**（`parseInt(ep.episodeNumber) === episode`），因此该端点返回的集通常已是目标集。
  - 该端点**不返回 `shift`**，回退命中时按 0 处理。
  - 集对象字段：官方 swagger 的 `SearchEpisodeDetails` 只有 `episodeId` / `episodeTitle`；`danmu_api` 会额外返回 `url`，不含 `episodeNumber`（客户端把 `episodeNumber` 当可空字段读）。
- **兼容要求**：无结果时返回 `200 + animes: []`（客户端判为"未匹配到弹幕"）。

## 3. 拉取弹幕

客户端**优先用"节目链接"取弹幕**，没有链接时才用数值集 ID：

```
GET {base}/api/v2/comment?url=<源站节目页链接>&format=json    # 首选（链接来自 §1/§2 响应里的 url 字段）
GET {base}/api/v2/comment/{episodeId}?chConvert=0&withRelated=true&format=json   # 回退
```

- **为什么优先链接**：数值集 ID 由兼容服务按响应生成、依赖它自己的内存缓存，实例重启或
  多实例部署下会丢映射（表现为 404 或空）；节目链接是源站页地址，不受那层缓存影响。
- **链接校验**：只接受 `http(s)`、有 host、无凭据、长度 ≤ 2048 的地址（`dandanplayCommentUrl`），
  不合法就当作没有链接。
- **参数**：`format=json`（链接路径只传它）；`chConvert=0`（不转换简繁）、`withRelated=true`
  只在 ID 路径附带——它们是官方参数、`danmu_api` 会忽略。
- **响应 200**：

```json
{
  "count": 2,
  "comments": [
    { "cid": 1, "p": "12.34,1,16777215,user-1", "m": "弹幕文本" },
    { "cid": 2, "p": "15.00,5,16711680,user-2", "m": "顶部弹幕" }
  ]
}
```

- **`p` 字段格式**：`出现时间秒(保留两位小数),模式,颜色,用户ID`
  - 模式：`1` 滚动 / `4` 底部 / `5` 顶部（其它值该条丢弃）
  - 颜色：`R*65536 + G*256 + B`（客户端补 `0xFF` 不透明通道）
- **客户端解析规则**（`DandanplayProtocol.parseDandanplayComment`）：
  1. 段数不足 4、时间/颜色非法、模式不支持、文本为空 → **丢弃该条**；
  2. 文本截断到 200 字符；时间应用 `shift` 后夹到 `>= 0`；
  3. 按时间升序排序；超过 12000 条按时间桶**均匀降采样**（保序、覆盖全片）。
- **体积上限**　单次响应最多 8 MiB，超限时丢弃整份响应。

## 4. 错误语义与客户端映射

| 条件 | 面板提示 | 处理 |
| --- | --- | --- |
| 有可用弹幕 | 已匹配：作品 · 剧集 | 显示首个非空结果 |
| 文件名和标题均未找到候选 | 未匹配到弹幕 | 结束匹配 |
| 评论为空或评论接口返回 404 | 继续查找 | 跳过相同集 ID，最多尝试 5 个候选 |
| 尝试结束，只有空结果或空结果与 404 并存 | 该集暂无弹幕 | 保留首个成功返回空列表的候选 |
| 所尝试的评论请求全部返回 404 | 弹幕加载失败 | 显示 HTTP 状态码 |
| 匹配或搜索接口返回非 2xx、评论请求出现其他 HTTP 错误 | 弹幕加载失败 | 立即停止，显示 HTTP 状态码 |
| 网络异常、响应超限、解析失败 | 弹幕加载失败 | 显示异常类型，视频继续播放 |

匹配和搜索接口的 HTTP 200 响应按匹配字段和候选列表处理。客户端不单独判断 `success`，也不展示或记录服务端的 `errorMessage`。服务端需用 HTTP 错误状态表示请求失败。

## 5. 请求边界

- 每次加载最多调用一次文件名匹配、一次标题搜索和五次评论接口。缺少文件名时直接搜索。评论为空或返回 404 时换候选，其他错误结束本次加载。
- 单次调用超时为 60 秒。退出播放或切集时取消在途请求，覆盖等待响应头和读取响应体两个阶段。
- 弹幕仅保存在当前播放器内存中。服务端可按单次加载的请求量安排缓存与限流。

## 6. 部署与隐私

> **必须**
>
> - 使用部署前缀构造请求，不自动跟随重定向。用户修改地址时清空旧令牌。服务轮换令牌时，只需更新授权栏。
> - 请求只携带匹配所需的媒体信息，不附加 Emby 认证头。日志不得包含地址、路径令牌和原始响应。
> - 管理接口和上游签名密钥由服务端保管。客户端只读取弹幕。

## 7. OpenAPI 3.0（消费子集，作为兼容实现的验收基准）

```yaml
openapi: 3.0.3
info:
  title: Vplay Danmaku Access Contract
  version: "1.0.0"
  description: >
    Vplay 客户端消费的弹弹play 兼容接口子集。兼容实现需按本文件保证请求/响应字段与错误语义；
    新增字段允许，既有字段语义不得改变。
servers:
  - url: https://example.com
    description: 免授权服务
  - url: https://example.com/{token}
    description: danmu_api 自定义令牌，发送请求时由客户端追加
    variables:
      token:
        default: sample-token
        description: 用户令牌
paths:
  /api/v2/match:
    post:
      summary: 按文件名匹配弹幕库
      requestBody:
        required: true
        content:
          application/json:
            schema: { $ref: '#/components/schemas/MatchRequest' }
      responses:
        '200':
          description: 匹配结果（未命中返回 isMatched=false，不要用 404 表示未命中）
          content:
            application/json:
              schema: { $ref: '#/components/schemas/MatchResponse' }
  /api/v2/search/episodes:
    get:
      summary: 剧名 + 集号回退匹配
      parameters:
        - { name: anime, in: query, required: true, schema: { type: string } }
        - { name: episode, in: query, required: false, schema: { type: string } }
      responses:
        '200':
          description: 无结果时返回空 animes 数组
          content:
            application/json:
              schema: { $ref: '#/components/schemas/SearchEpisodesResponse' }
  /api/v2/comment:
    get:
      summary: 按节目链接拉取弹幕
      parameters:
        - { name: url, in: query, required: true, schema: { type: string, format: uri, maxLength: 2048 } }
        - { name: format, in: query, required: true, schema: { type: string, enum: [json] } }
      responses:
        '200':
          description: 对应节目链接的弹幕列表
          content:
            application/json:
              schema: { $ref: '#/components/schemas/CommentResponse' }
        '404': { description: 节目链接失效 }
        '429': { description: 触发限流 }
  /api/v2/comment/{episodeId}:
    get:
      summary: 拉取指定剧集的弹幕
      parameters:
        - { name: episodeId, in: path, required: true, schema: { type: integer, format: int64 } }
        - { name: chConvert, in: query, required: false, schema: { type: integer, default: 0 } }
        - { name: withRelated, in: query, required: false, schema: { type: boolean, default: true } }
        - { name: format, in: query, required: false, schema: { type: string, default: json } }
      responses:
        '200':
          description: 对应集 ID 的弹幕列表
          content:
            application/json:
              schema: { $ref: '#/components/schemas/CommentResponse' }
        '404': { description: 弹幕库不存在 }
        '429': { description: 触发限流（客户端不自动重试） }
components:
  schemas:
    MatchRequest:
      type: object
      required: [fileName, matchMode]
      properties:
        fileName: { type: string }
        fileSize: { type: integer, format: int64 }
        videoDuration: { type: integer, format: int64, description: 秒 }
        matchMode: { type: string, enum: [fileNameOnly] }
    MatchResponse:
      type: object
      required: [isMatched, matches, success]
      properties:
        isMatched: { type: boolean }
        matches:
          type: array
          items:
            type: object
            properties:
              animeId: { type: integer, format: int64 }
              animeTitle: { type: string }
              episodeId: { type: integer, format: int64 }
              episodeTitle: { type: string }
              url: { type: string, nullable: true, description: 源站节目页链接 }
              shift: { type: number, description: 弹幕整体偏移秒数，负数表示提前 }
              type: { type: string }
        success: { type: boolean }
        errorCode: { type: integer }
        errorMessage: { type: string, nullable: true }
    SearchEpisodesResponse:
      type: object
      properties:
        animes:
          type: array
          items:
            type: object
            properties:
              animeId: { type: integer, format: int64 }
              animeTitle: { type: string }
              episodes:
                type: array
                items:
                  type: object
                  properties:
                    episodeId: { type: integer, format: int64 }
                    episodeTitle: { type: string }
                    url: { type: string, nullable: true, description: 源站节目页链接 }
                    episodeNumber: { type: string, nullable: true }
        success: { type: boolean }
        errorCode: { type: integer }
        errorMessage: { type: string, nullable: true }
    CommentResponse:
      type: object
      required: [count, comments]
      properties:
        count: { type: integer }
        comments:
          type: array
          items:
            type: object
            required: [cid, p, m]
            properties:
              cid: { type: integer, format: int64 }
              p: { type: string, description: '出现时间秒(两位小数),模式(1滚动/4底部/5顶部),颜色(R*65536+G*256+B),用户ID' }
              m: { type: string, description: 弹幕文本，客户端截断到 200 字符 }
```

## 8. 契约变更管理

- 解析与请求形状的唯一实现：`data/danmaku/DandanplayProtocol.kt`（纯函数）、`data/danmaku/DandanplayDanmakuSource.kt`（编排）。
- 契约回归测试：`DandanplayDanmakuSourceTest`（请求形状、参数、两级回退、错误分类、`shift`、体积上限）、`DandanplayProtocolTest`（`p` 串解析、脏数据丢弃、降采样）。
- 季号与取消回归：S02E01 搜索同时返回无后缀第一季与第二季时必须取第二季；目标季缺失或弹幕为空不得顺延其他季；响应头未到、响应体已开始读取两阶段取消都必须取消 Call 并及时结束，不能等服务端延迟结束。
> **必须** 接口变化时同步正文、请求样例、OpenAPI 和回归测试。分别检查免授权、独立令牌和旧版地址，确保授权段及版本路径各自只出现一次。覆盖链接和 ID 两种路径，分别检查无匹配、空列表、全部 404、空列表与 404 混合、其他错误。
