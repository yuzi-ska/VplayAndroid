# CI 与提交门禁

## 本地提交

每次克隆后，在仓库根目录安装一次 Git 钩子。需要 Python 3.9 或更新版本。

```sh
python3 scripts/privacy/check.py --install-hook
```

Windows 上可用 `python`。已有自定义钩子时，把 `python3 scripts/privacy/check.py` 加入 `pre-commit` 并传递失败退出码。

每次 `git commit` 检查暂存文件的目录、文件名和文本。命中时给出位置和类型，隐藏原值。修正后重新暂存再提交。

| 检查 | 覆盖范围 |
| --- | --- |
| 路径与邮箱 | 个人邮箱、本机绝对路径、本地指定的私密值。示例邮箱用 `example.com`，示例盘符路径用 `example.invalid` 作为根目录名。 |
| 环境变量 | 实际 `.env`、`.envrc` 和环境导出文件，脚本和 Actions 中的硬编码环境变量，环境模板中的真实值。 |
| 凭据 | 本地配置、签名文件、私钥和配置中的密码、令牌、API 密钥。提交前比对从本地环境和配置复制的私密值。 |

## GitHub Actions

| 门禁 | 检查内容 |
| --- | --- |
| Privacy check | 复查 PR 或推送涉及的各次提交，运行隐私检查测试。手动触发时检查指定分支的最新提交。 |
| Wrapper validation | 校验 Gradle Wrapper JAR。 |
| Unit tests | 运行 `:app:testDebugUnitTest`。 |
| Release lint | 运行 `:app:lintRelease`。 |
| Release build (gate) | 推送到 `main` 或手动触发时，前四项通过后构建未签名 Release APK，不需要弹幕配置。 |

本地复验 R8 或资源裁剪时，运行 `:app:testReleaseUnitTest`。

## 强制执行

> **必须**
>
> - 提交前启用 `pre-commit` 隐私检查。暂存图片、压缩包前，人工检查画面、元数据和包内文件。
> - 环境变量和凭据必须在本地或 GitHub Secrets 注入。入库的环境模板只填空值、占位符或运行时引用。
> - 仓库维护者须将前四项设为 `main` 的必需状态检查。PR 通过后才能合并，推送到 `main` 后还必须通过 Release 构建。
> - 检查失败时修正原问题并重跑。禁止使用 `--no-verify` 或 `continue-on-error` 绕过门禁。

## 安装包归位与清理

> **必须**
>
> 1. 本机只在仓库根目录的 `release/` 保留 APK。交付时将本次签名产物放到 `release/vplay-android-<versionName>-<versionCode>-release.apk`。同版本修复替换同名包，不另存备份。
> 2. 对照本次构建检查包名、版本、签名证书和 SHA-256。更新同名 `.sha256`、`SHA256SUMS`、构建记录和已有的同版本源码包。验收、性能测量和发布均使用核验后的交付包。
> 3. 构建和测试期间可临时生成 APK。确认需要交付的包已归位后，清理项目内 `release/` 以外的全部 APK，包括 `app/build/`、`build/`、`verify/` 中的 Debug、Release、Android Test、设备回读和对照样本。临时包用完即删，不移入 `release/`。
> 4. 交付前在仓库根目录复查，结果必须为空。检查包含 Git 忽略目录，保留其他文件，不跟随链接到项目外。

```sh
rg --files --hidden --no-ignore -g '*.[aA][pP][kK]' -g '!/release/**'
```

## 正式版更新

> **必须**
>
> - CI 只构建和检查。发布前核对版本、标签、对应提交、变更说明、签名和安装包校验值。
> - 每次公开发行递增 Android 版本代码，依次使用 `1.0.0`、`1.0.1` 这样的三段数字版本。公开仓库 Tag 使用 `v1.0.0` 格式，稳定版标记为最新正式 Release。
> - 客户端从 GitHub 的 `releases/latest` 读取版本和说明，草稿与预发布不提示升级。更新失败不得影响登录、浏览或播放。
> - 发布页上传一个签名 APK，文件名使用 ASCII 字母、数字、点、下划线和连字符，以字母或数字开头。确保附件 `state` 为 `uploaded`、大小不超过 256 MiB，GitHub 返回的 `digest` 为 `sha256:<64 位十六进制值>`，与本地文件一致。源码可单独作为 ZIP 附件。
> - APK 的 `versionName` 要与标签去掉前缀 `v` 后一致，`versionCode` 高于已安装版本，包名与签名证书保持一致。用上一正式版验证提示、下载、授权和系统更新。
> - 项目使用 GPL-3.0-only，根目录 `LICENSE` 由构建任务打包到 APK。发布 APK 时同步提供对应源码和第三方组件的重建材料。
> - 发布前检查待分发的源码、提交说明和第三方许可。发布内容不得包含开发环境配置、密钥或未脱敏的测试材料。
