# Koisuru Music

[![Latest release](https://img.shields.io/github/v/release/KoperPlie/Koisuru-Music?display_name=tag&style=flat-square)](https://github.com/KoperPlie/Koisuru-Music/releases)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#构建)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-9B59B6?style=flat-square)](LICENSE)

> 一款原生 Android 音乐播放器，把多个音乐平台、同步歌词和一起听体验放在同一个界面里。

| 当前源码 | Android | 技术栈 |
| --- | --- | --- |
| `0.1.101` · `108` | Android 8.0+ · API 26+ | Kotlin · Jetpack Compose · Media3 |

## 目录

- [功能](#功能)
- [支持音源](#支持音源)
- [一起听与外部入口](#一起听与外部入口)
- [构建](#构建)
- [项目文档](#项目文档)
- [许可](#许可)

## 功能

### 多平台音乐库

- 在网易云音乐、QQ 音乐、汽水音乐和酷狗音乐之间切换
- 搜索歌曲、歌手和专辑，浏览推荐、每日内容、歌单和播放记录
- 管理喜欢的歌曲与个人歌单，支持创建、改名、删除、收藏、添加和移除歌曲
- 按平台账号权限和歌曲可用性请求音源，并显示实际播放音质和试听片段

### 播放体验

- 播放队列、顺序播放、单曲循环和随机播放
- 无缝衔接选项、音质选择和跨进程播放位置恢复
- Media3 后台播放、媒体通知、锁屏控制和耳机断开暂停
- 音频频谱动画、专辑封面取色、壁纸背景和深色主题

### 同步歌词

- 解析 LRC、YRC、QRC 和 KRC 歌词
- 显示逐字高亮、译文与罗马音，并随播放进度自动滚动
- 可调歌词字号，支持状态栏歌词、显示位置和译文顺序设置

### 一起听与外部入口

- 提供独立播放器，也提供带版本校验的 Android 插件入口
- 在兼容的宿主环境中邀请联系人一起听，同步当前歌曲、播放位置、队列和可选歌词
- 提供房间状态、互动消息与聊天面板，支持暂停、恢复、跳转、切歌、点播和收藏等互动
- 按房间设置选择共同歌曲记录与本地或平台角色歌单
- 支持消息字号和气泡尺寸调整

联系人邀请和房间互动需要宿主环境提供对应接口。独立播放器、平台账号和音乐库可单独使用。

### 个性化设置

- 调整全局 DPI、歌词字号、聊天字号与气泡大小
- 选择壁纸、暗色模式、强调色和状态栏歌词样式
- 设置是否允许与其他应用同时播放，并控制无缝播放

## 支持音源

| 音源 | 登录方式 | 主要能力 |
| --- | --- | --- |
| 网易云音乐 | 官方网页登录 | 推荐、每日推荐、搜索、歌单、播放记录、YRC/LRC 歌词 |
| QQ 音乐 | 官方 OAuth、QQ 扫码或微信 OAuth | 推荐、搜索、歌单、音源、QRC 逐字歌词 |
| 汽水音乐 | 官方车机或桌面扫码 | 账号、歌单、搜索、播放和歌词 |
| 酷狗音乐 | 官方二维码、手机号或账号密码 | 推荐、歌单、搜索、音质、播放和 KRC 歌词 |

音乐版权、地区、账号等级和平台接口策略会影响歌曲的可用音质及功能范围。账号凭据保存在设备端并使用 Android Keystore 加密。

## 构建

### 环境

- JDK 17
- Android SDK 36
- Android SDK Platform 36

### 常用命令

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleRelease
```

Release 构建默认不启用 R8 混淆或代码缩减。仓库不包含签名文件。配置 `.signing/signing.properties` 和 `.signing/music-demo.jks` 后会生成已签名 APK，未配置时会生成未签名 APK。

## 项目文档

- [平台接口与架构](API_INTEGRATIONS.md)
- [第三方依赖与许可](THIRD_PARTY_NOTICES.md)
- [版本下载](https://github.com/KoperPlie/Koisuru-Music/releases)

## 许可

项目原创代码采用 [MITNC-1.0](LICENSE)。这是基于 MIT 的自定义 source-available 许可，具体授权和限制以许可证全文为准。

第三方依赖、协议参考和随 APK 分发的资源保留各自许可，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `app/src/main/assets/licenses/`。

应用不内置歌曲音频、封面或歌词。相关内容由用户通过相应音乐平台获取。
