# 本地构建、运行与发布指南

本文档说明如何在本地构建和运行 Aura 的 Android 与 macOS 客户端，以及如何通过 GitHub Actions 打包发布。

---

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

## Android 端

### 环境要求

- JDK 17
- Android SDK Platform 36
- Android Build Tools 35.0.0

### 本地构建与运行

可用 Android Studio 直接打开 `android/` 目录，或在 `android/` 目录下使用 Gradle Wrapper：

```sh
cd android
./gradlew :aura:assembleDebug
adb install -r aura/build/outputs/apk/debug/aura-debug.apk
adb shell am start -n com.debugly.aura.debug/com.debugly.aura.tv.ui.SourceHubTvActivity
```

本地 Debug 包使用 `com.debugly.aura.debug` 包名与 `Aura-D` 桌面名称，可与正式版 `com.debugly.aura` 共存。

构建 Release APK（未配置签名环境变量时默认回退为 Debug 签名）：

```sh
cd android
./gradlew :aura:assembleRelease
```

如需本地使用正式 keystore 签名，可设置以下四个环境变量后再执行 `:aura:assembleRelease`：

```sh
export ANDROID_KEYSTORE_FILE=/path/to/release.jks
export ANDROID_KEYSTORE_PASSWORD=***
export ANDROID_KEY_ALIAS=***
export ANDROID_KEY_PASSWORD=***
```

### 静态兼容性校验（可选）

```sh
python3 android/tests/check_apk_compat.py \
  android/aura/build/outputs/apk/release/aura-release.apk --api 21
```

### GitHub 发布（Android）

在 **Actions → aura-android → Run workflow** 手动触发发布。工作流会：

1. 自动递增版本号（从 `0.11.0` 起算，对应 `versionCode` `1100`）。
2. 使用 `android-signature` Environment 中的签名密钥构建正式 Release APK。
3. 校验 APK 包名、版本号、`minSdkVersion`（API 21）、Launcher Activity 声明以及 v1/v2 正式签名。
4. 生成变更日志并发布 GitHub Release（`Aura-android-<版本>.apk`）。

工作流文件：[aura-android.yml](../.github/workflows/aura-android.yml)

在仓库 **Settings → Environments → `android-signature`** 下配置以下四个 Secrets：


| Secret                      | 说明                        |
| --------------------------- | ------------------------- |
| `ANDROID_KEYSTORE_BASE64`   | 正式 keystore 文件的 Base64 编码 |
| `ANDROID_KEYSTORE_PASSWORD` | keystore 密码               |
| `ANDROID_KEY_ALIAS`         | 签名密钥别名                    |
| `ANDROID_KEY_PASSWORD`      | 签名密钥密码                    |


---

## macOS 端

### 环境要求

- macOS 与 Xcode（支持 Swift Package Manager，部署目标 `macOS 12.0`）

### 本地构建与运行

用 Xcode 打开 `macos/AuraPlayer.xcodeproj`（或 `macos/AuraPlayer.xcworkspace`），等待 Swift Package Manager 自动拉取 [`fsplayer-spm`](https://github.com/debugly/fsplayer-spm) 后即可运行。

也可以通过命令行构建：

```sh
xcodebuild -project macos/AuraPlayer.xcodeproj \
  -scheme AuraPlayer \
  -configuration Release \
  -derivedDataPath macos/DerivedData \
  CODE_SIGN_IDENTITY="-" CODE_SIGNING_REQUIRED=NO \
  build

# 无开发者证书构建时，用同一 ad-hoc 签名重签内嵌 framework 与 app，避免 dyld Team ID 冲突
codesign --force --sign - macos/DerivedData/Build/Products/Release/AuraPlayer.app/Contents/Frameworks/FSPlayer.framework
codesign --force --sign - macos/DerivedData/Build/Products/Release/AuraPlayer.app
```

运行打包好的应用：

```sh
open macos/DerivedData/Build/Products/Release/AuraPlayer.app
```

### GitHub 发布（macOS）

在 **Actions → aura-macos → Run workflow** 手动触发发布。支持选择架构（默认 `universal`，包含 `arm64` 与 `x86_64`），工作流会：

1. 预检 `HOMEBREW_DEPLOY_KEY` 并验证 `debugly/homebrew-aura` 的推送权限。
2. 自动递增版本号（从 `0.11.0` 起算）。
3. 构建、重签并打包 `AuraPlayer.app` 为 `Aura-macos-<版本>.zip`。
4. 先创建 Draft Release，同步更新 `debugly/homebrew-aura` 的 `Casks/aura.rb` 后再正式发布（若更新 Tap 失败会自动清理草稿与 Tag）。

工作流文件：[aura-macos.yml](../.github/workflows/aura-macos.yml)

正式发布（`publish: true`）需要在仓库 **Settings → Environments → `workflow`** 下配置：


| Secret                | 说明                                             |
| --------------------- | ---------------------------------------------- |
| `HOMEBREW_DEPLOY_KEY` | `debugly/homebrew-aura` 仓库具有写权限的 Deploy Key 私钥 |


