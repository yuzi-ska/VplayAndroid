# 从本机现成 H.264 素材生成 >=40 秒、>=5 分片的 HLS，供 scripts/fake-emby/server.py 使用。
#
# 为什么不重新编码：本机 ffmpeg 8.1.2 的构建配置没有 --enable-libx264（也没有 h264_mf/nvenc/qsv），
# 无法生成 H.264。这里只用 -c copy 切片，因此不依赖任何视频编码器。
#
# 输出目录默认是仓库内 build/fake-emby/（build/ 已被 gitignore），不污染工作区。
#
# 用法：pwsh -File scripts/fake-emby/generate-hls.ps1 -Source <H.264.mp4> [-Loop 5] [-OutDir <dir>]
#
# -Source 是必填项：仓库不携带样例视频（verify/ 已在 .gitignore 内），必须给本机一段 H.264 mp4。
#
# 脚本只做 -c copy 切片，不依赖任何视频编码器，因此 ffmpeg / ffprobe 都必须已在 PATH。

param(
    [int]$Loop = 5,
    [string]$Source = "",
    [string]$OutDir = ""
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path

if (-not $Source) {
    throw '缺少 -Source：需要一段本机 H.264 mp4 源素材（仓库不携带样例视频）。'
}
if (-not (Test-Path -LiteralPath $Source -PathType Leaf)) {
    throw "源素材不存在：$Source（需要一段 H.264 mp4）"
}
$Source = (Resolve-Path -LiteralPath $Source).Path

if (-not $OutDir) {
    $OutDir = Join-Path $repoRoot 'build\fake-emby'
}

foreach ($tool in 'ffmpeg', 'ffprobe') {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        throw "未找到 $tool；请安装 ffmpeg（含 ffprobe）并加入 PATH。"
    }
}

$codec = & ffprobe -v error -select_streams v:0 -show_entries stream=codec_name -of default=nw=1:nk=1 $Source
if ($codec.Trim() -ne 'h264') {
    throw "源素材不是 H.264（$codec），无法用 -c copy 生成可播放的 HLS。"
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$longMp4 = Join-Path $OutDir 'long.mp4'

# -stream_loop 让短素材循环成 >=40 秒，仍然只做封装不重编码
& ffmpeg -hide_banner -loglevel error -y -stream_loop ($Loop - 1) -i $Source -c copy $longMp4
if ($LASTEXITCODE -ne 0) { throw '生成长子素材失败' }

& ffmpeg -hide_banner -loglevel error -y -i $longMp4 -c copy -f hls -hls_time 2 -hls_list_size 0 `
    -hls_segment_filename (Join-Path $OutDir 'seg%03d.ts') (Join-Path $OutDir 'video.m3u8')
if ($LASTEXITCODE -ne 0) { throw '切片生成 HLS 失败' }

$duration = & ffprobe -v error -show_entries format=duration -of default=nw=1:nk=1 $longMp4
$segments = Get-ChildItem $OutDir -Filter 'seg*.ts'
Write-Host ("HLS 就绪：{0} 个分片，总时长 {1:N1}s，目录 {2}" -f $segments.Count, [double]$duration, $OutDir)
