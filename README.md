# Aura

基于 [FSPlayer](https://github.com/debugly/fsplayer) 的跨平台媒体播放器，包含 **Android**（Android TV / Google TV 及手机/平板）和 **macOS** 两个客户端。

## 功能特性

- **统一播放内核**：Android 端集成 `io.github.debugly:fsplayer`（并内置 Media3 作为可选引擎），macOS 端通过 Swift Package Manager 集成 [`fsplayer-spm`](https://github.com/debugly/fsplayer-spm)。
- **影视库 / Source Hub**：支持 TVBox 单仓/多仓 JSON、苹果 CMS、点播（VOD）与直播（M3U / lives）聚合浏览与播放。
- **局域网扫码配置源（Android）**：内置轻量 HTTP 配置服务与二维码生成，手机扫码即可远程推送订阅源。
- **本地与网络播放**：支持本地文件浏览、拖拽播放、播放历史、`.zlist` 播放列表、外挂字幕、画中画（PiP）等能力。

## 系统要求

| 平台 | 最低版本 | 包名 / Bundle ID | 说明 |
| --- | --- | --- | --- |
| **Android** | Android 5.0（API 21） | `com.debugly.aura` | 需支持 OpenGL ES 3.0；支持 Android TV / Google TV 及手机平板 |
| **macOS** | macOS 12.0 | `cn.debugly.AuraPlayer` | 支持 Apple Silicon（arm64）与 Intel（x86_64） |

## 安装

### Android

在 GitHub 仓库的 **Releases** 页面下载签名安装包 `Aura-android-<版本>.apk`。开启设备 ADB 调试并连接后，运行：

```sh
adb install -r /path/to/Aura-android-0.11.0.apk
```

覆盖安装时，新旧正式版 APK 需使用同一签名密钥。

### macOS

可通过 Homebrew 安装：

```sh
brew tap debugly/aura
brew install --cask aura
```

或在 GitHub 仓库的 **Releases** 页面下载 `Aura-macos-<版本>.zip`，解压后将 `AuraPlayer.app` 拖入「应用程序」文件夹。

## 目录结构

```text
Aura/
├── android/                  # Android 客户端（Gradle，依赖 io.github.debugly:fsplayer）
│   ├── aura/                 # 主应用模块 (com.debugly.aura)
│   └── tests/                # APK 兼容性与渲染验证脚本
├── macos/                    # macOS 客户端（Xcode，SPM 依赖 fsplayer-spm）
│   ├── AuraPlayer.xcodeproj/ # Xcode 工程
│   ├── AuraPlayer.xcworkspace/
│   └── AuraPlayer/           # Objective-C 源码与资源
├── doc/
│   └── build.md              # 本地构建、运行与发布指南
└── .github/
    ├── workflows/            # Android / macOS 打包发布工作流
    └── scripts/              # 版本号递增与 APK 签名/清单校验脚本
```

## 本地构建与发布

Android 与 macOS 的本地编译、运行调试以及 GitHub Actions 打包发布配置请查看：[doc/build.md](doc/build.md)。

## 致谢

- [FSPlayer](https://github.com/debugly/fsplayer) — 底层跨平台音视频播放引擎
- [AndroidX Media3](https://developer.android.com/media/media3) — Android 可选播放内核
- [ZXing](https://github.com/zxing/zxing) — Android 局域网配置二维码生成
