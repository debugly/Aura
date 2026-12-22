# Aura

基于 [FSPlayer](https://github.com/debugly/fsplayer) 的跨平台媒体播放器，包含 **Android**（Android TV /手机/平板）和 **macOS** 两个客户端。

<p align="center">
  <p>mac端</p>
  <img width="720" alt="Aura 影视库" src="https://github.com/user-attachments/assets/55c50c16-e499-4972-9cfe-383bcc5590ff" />
  <p>手机端</p>
  <img width="938" height="1454" alt="20261203131653" src="https://github.com/user-attachments/assets/18796ba3-ffca-4c48-b2c8-12e920745a62" />
</p>

## 功能特性

- **影视库 / Source Hub**：支持 TVBox 单仓/多仓 JSON、点播（VOD）与直播（M3U / lives）聚合浏览与播放。
- **局域网扫码配置源（Android）**：内置轻量 HTTP 配置服务与二维码生成，手机扫码即可远程推送订阅源。
- **本地与网络万能播放器**：支持本地文件浏览、拖拽播放、外挂字幕、画中画（PiP）等能力。
- 新增下载功能： 支持缓存到本地，网络不好时继续观看。
- 新增远程控制功能： 可以把本地下载的视频投送到手机控制 Mac/TV 端观看，可以把手机上的apk发送到TV端安装，可以把手机上的音视频发送过去观看。

## 系统要求


| 平台          | 最低版本                | 包名 / Bundle ID          | 说明                                                |
| ----------- | ------------------- | ----------------------- | ------------------------------------------------- |
| **Android** | Android 5.0（API 21） | `com.debugly.aura`      | 支持 Android TV 和手机平板 |
| **macOS**   | macOS 12.0          | `cn.debugly.AuraPlayer` | 支持 Apple Silicon（arm64）与 Intel（x86\_64）           |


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

> \[!NOTE\]
> 由于当前版本未进行 Apple 开发者签名，首次打开时可能会被 macOS Gatekeeper 拦截，提示「无法打开“AuraPlayer”，因为它来自身份不明的开发者」。请在终端执行以下命令解除拦截：
>
> ```sh
> sudo xattr -r -d com.apple.quarantine /Applications/AuraPlayer.app
> ```

## 本地构建与发布

Android 与 macOS 的本地编译、运行调试以及 GitHub Actions 打包发布配置请查看：[doc/build.md](doc/build.md)。

## 致谢

- [FSPlayer](https://github.com/debugly/fsplayer) — 底层跨平台音视频播放引擎
- [AndroidX Media3](https://developer.android.com/media/media3) — Android 可选播放内核
- [ZXing](https://github.com/zxing/zxing) — Android 局域网配置二维码生成

