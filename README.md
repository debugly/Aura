# Aura

基于 [FSPlayer](https://github.com/debugly/fsplayer) 的跨平台媒体播放器，当前已包含 Android 端（支持 Android TV / Google TV 及手机/平板），后续将同步迁移 macOS 端。

## 功能特性（Android）

- **播放内核**：通过 Maven Central 集成 `io.github.debugly:fsplayer`，同时内置 Media3 (ExoPlayer) 作为可选播放引擎。
- **电视端 Source Hub**：适配遥控器方向键和 OK 键操作，支持点播（VOD）与直播（M3U / 直播源）聚合浏览与播放。
- **局域网扫码配置源**：内置轻量 HTTP 配置服务与二维码生成，手机扫码即可推送或管理订阅源。
- **本地与网络播放**：支持本地文件浏览、播放历史记录、`.zlist` 播放列表、外挂字幕、画中画（PiP）及端内版本更新检查。

## 系统要求

| 项目 | 要求 |
| --- | --- |
| 平台 | Android TV / Google TV、Android 手机与平板 |
| 最低版本 | **Android 7.0（API 24）**（与 `io.github.debugly:fsplayer:1.1.1` 一致） |
| 图形要求 | OpenGL ES 3.0 及以上 |
| 应用包名 | `com.debugly.aura`（本地 Debug 包为 `com.debugly.aura.debug`，可与正式版并存） |

## 安装和使用

在 GitHub 仓库的 **Releases** 页面下载签名安装包 `Aura-android-<版本>.apk`。开启设备 ADB 调试并连接后，运行：

```sh
adb install -r /path/to/Aura-android-0.1.1.apk
```

覆盖安装时，新旧正式版 APK 需使用同一签名密钥。

## 目录结构

```text
Aura/
├── android/                  # Android 客户端（Gradle 工程，通过 Maven 依赖 fsplayer）
│   ├── aura/                 # 主应用模块 (com.debugly.aura)
│   └── tests/                # APK 兼容性与渲染验证脚本
└── .github/
    ├── workflows/            # GitHub Actions 打包发布工作流
    └── scripts/              # 版本号递增与 APK 签名/清单校验脚本
```

## 本地构建与运行

环境要求：JDK 17、Android SDK Platform 36 和 Build Tools 35.0.0。

可用 Android Studio 打开 `android/` 目录，或在 `android/` 目录下直接运行 Gradle Wrapper：

```sh
cd android
./gradlew :aura:assembleDebug
adb install -r aura/build/outputs/apk/debug/aura-debug.apk
adb shell am start -n com.debugly.aura.debug/com.debugly.aura.tv.ui.SourceHubTvActivity
```

构建 Release APK（未配置签名环境变量时默认回退为 Debug 签名）：

```sh
cd android
./gradlew :aura:assembleRelease
```

## GitHub 发布

在 **Actions → aura-android → Run workflow** 手动触发发布。工作流会：

1. 自动从已有 Releases 与 Git Tags 中递增版本号（首次发布为 `0.1.1`，对应 `versionCode` `101`）。
2. 使用 `android-signature` Environment 中的签名密钥构建正式 Release APK。
3. 校验 APK 包名、版本号、`minSdkVersion`、Launcher Activity 声明以及正式签名。
4. 生成变更日志并发布 GitHub Release（标签与资产名均为 `Aura-android-<版本>`）。

工作流文件：[aura-android.yml](.github/workflows/aura-android.yml)

### 签名 Secrets 配置

在仓库 **Settings → Environments → `android-signature`** 下配置以下四个 Secrets：

| Secret | 说明 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 正式 keystore 文件的 Base64 编码 |
| `ANDROID_KEYSTORE_PASSWORD` | keystore 密码 |
| `ANDROID_KEY_ALIAS` | 签名密钥别名 |
| `ANDROID_KEY_PASSWORD` | 签名密钥密码 |

## 致谢

- [FSPlayer](https://github.com/debugly/fsplayer) — 底层音视频播放引擎（`io.github.debugly:fsplayer`）
- [AndroidX Media3](https://developer.android.com/media/media3) — 可选播放内核
- [ZXing](https://github.com/zxing/zxing) — 局域网配置二维码生成
