# Aura

基于 [FSPlayer](https://github.com/debugly/fsplayer) 的跨平台媒体播放器，包含 **Android**（Android TV / Google TV 及手机/平板）和 **macOS** 两个客户端。

## 功能特性

- **统一播放内核**：Android 端通过 Maven Central 集成 `io.github.debugly:fsplayer`（并内置 Media3 作为可选引擎），macOS 端通过 Swift Package Manager 集成 [`fsplayer-spm`](https://github.com/debugly/fsplayer-spm)。
- **影视库 / Source Hub**：支持 TVBox 单仓/多仓 JSON、苹果 CMS、点播（VOD）与直播（M3U / lives）聚合浏览与播放。
- **局域网扫码配置源（Android）**：内置轻量 HTTP 配置服务与二维码生成，手机扫码即可远程推送订阅源。
- **本地与网络播放**：支持本地文件浏览、拖拽播放、播放历史、`.zlist` 播放列表、外挂字幕、画中画（PiP）等能力。

## 目录结构

```text
Aura/
├── android/                  # Android 客户端（Gradle，Maven 依赖 io.github.debugly:fsplayer）
│   ├── aura/                 # 主应用模块 (com.debugly.aura)
│   └── tests/                # APK 兼容性与渲染验证脚本
├── macos/                    # macOS 客户端（Xcode，SPM 依赖 fsplayer-spm）
│   ├── AuraPlayer.xcodeproj/ # Xcode 工程
│   ├── AuraPlayer.xcworkspace/
│   └── AuraPlayer/           # Objective-C 源码与资源
└── .github/
    ├── workflows/            # Android / macOS 打包发布工作流
    └── scripts/              # 版本号递增与 APK 签名/清单校验脚本
```

---

## Android 端

### 系统要求

| 项目 | 要求 |
| --- | --- |
| 平台 | Android TV / Google TV、Android 手机与平板 |
| 最低版本 | **Android 5.0（API 21）**（基于 `io.github.debugly:fsplayer:1.1.3`） |
| 图形要求 | OpenGL ES 3.0 及以上 |
| 应用包名 | `com.debugly.aura`（本地 Debug 包为 `com.debugly.aura.debug`，可与正式版并存） |

### 安装

在 GitHub 仓库的 **Releases** 页面下载签名安装包 `Aura-android-<版本>.apk`。开启设备 ADB 调试并连接后，运行：

```sh
adb install -r /path/to/Aura-android-0.11.0.apk
```

覆盖安装时，新旧正式版 APK 需使用同一签名密钥。

### 本地构建与运行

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

### GitHub 发布（Android）

在 **Actions → aura-android → Run workflow** 手动触发发布。工作流自动递增版本号（首次为 `0.11.0`，对应 `versionCode` `1100`），使用 `android-signature` Environment 中的签名密钥构建正式 Release APK，校验包名、版本号、`minSdkVersion`、Launcher Activity 与正式签名后发布 GitHub Release（`Aura-android-<版本>.apk`）。[Android 发布工作流](.github/workflows/aura-android.yml)

在仓库 **Settings → Environments → `android-signature`** 下配置以下四个 Secrets：

| Secret | 说明 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 正式 keystore 文件的 Base64 编码 |
| `ANDROID_KEYSTORE_PASSWORD` | keystore 密码 |
| `ANDROID_KEY_ALIAS` | 签名密钥别名 |
| `ANDROID_KEY_PASSWORD` | 签名密钥密码 |

---

## macOS 端

### 系统要求

| 项目 | 要求 |
| --- | --- |
| 平台 | Apple Silicon（arm64）与 Intel（x86_64） |
| 最低版本 | **macOS 12.0** |
| Bundle ID | `cn.debugly.AuraPlayer` |
| 播放引擎依赖 | `https://github.com/debugly/fsplayer-spm.git`（Swift Package Manager） |

### 安装

可通过 Homebrew 安装：

```sh
brew tap debugly/aura
brew install --cask aura
```

或在 GitHub 仓库的 **Releases** 页面下载 `Aura-macos-<版本>.zip`，解压后将 `AuraPlayer.app` 拖入「应用程序」文件夹。

### 本地构建与运行

用 Xcode 打开 `macos/AuraPlayer.xcodeproj`（或 `macos/AuraPlayer.xcworkspace`），等待 Swift Package Manager 自动拉取 `FSPlayer` 依赖后即可运行；也可通过命令行构建：

```sh
xcodebuild -project macos/AuraPlayer.xcodeproj \
  -scheme AuraPlayer \
  -configuration Release \
  -derivedDataPath macos/DerivedData \
  CODE_SIGN_IDENTITY="-" CODE_SIGNING_REQUIRED=NO \
  build

# 无开发者证书构建时，用同一 ad-hoc 签名重签内嵌 framework 与 app 以避免 dyld Team ID 冲突
codesign --force --sign - macos/DerivedData/Build/Products/Release/AuraPlayer.app/Contents/Frameworks/FSPlayer.framework
codesign --force --sign - macos/DerivedData/Build/Products/Release/AuraPlayer.app
```

### GitHub 发布（macOS）

在 **Actions → aura-macos → Run workflow** 手动触发发布。支持选择架构（默认 `universal`，包含 `arm64` 与 `x86_64`），自动递增版本号（`Aura-macos-<版本>`），打包并重签 `AuraPlayer.app`，先创建 Draft Release，同步更新 `debugly/homebrew-aura` 的 `Casks/aura.rb` 后再正式发布（若更新 Tap 失败会自动清理草稿与 Tag）。[macOS 发布工作流](.github/workflows/aura-macos.yml)

正式发布（`publish: true`）需要在仓库 **Settings → Environments → `workflow`** 下配置：

| Secret | 说明 |
| --- | --- |
| `HOMEBREW_DEPLOY_KEY` | `debugly/homebrew-aura` 仓库具有写权限的 Deploy Key 私钥 |

---

## 致谢

- [FSPlayer](https://github.com/debugly/fsplayer) — 底层跨平台音视频播放引擎
- [AndroidX Media3](https://developer.android.com/media/media3) — Android 可选播放内核
- [ZXing](https://github.com/zxing/zxing) — Android 局域网配置二维码生成
