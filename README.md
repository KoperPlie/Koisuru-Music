# Koisuru Music

[![Release](https://img.shields.io/github/v/release/KoperPlie/Koisuru-Music?display_name=tag&style=flat-square)](https://github.com/KoperPlie/Koisuru-Music/releases)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red?style=flat-square)](LICENSE)

一款原生 Android 音乐播放器，提供多平台搜索、歌单、歌词和播放能力。

**0.1.54 (55)** · Android 8.0+ · Kotlin · Jetpack Compose · Media3

## 功能

- 四个平台统一搜索和切换
- 推荐歌单、每日歌曲、个人歌单和最近播放
- 歌单创建、改名、删除、收藏、添加和移除歌曲
- LRC、YRC、QRC、KRC 解析，支持翻译、罗马音和逐字高亮
- 音质选择、播放队列、顺序播放、循环播放和随机播放
- 锁屏控制、媒体通知、耳机断开暂停和后台播放
- 壁纸取色、暗色模式和玻璃质感界面
- 封面页在大图下方展示曲目信息，点击封面或左下角按钮可在大图与歌词页缩略图之间切换

## Koisuru 音乐插件

同一 APK 支持从桌面独立运行，也支持从 Koisuru 聊天页面的“音乐”入口打开插件。插件与独立模式共用界面、账号、歌单和播放器。在插件首页使用系统返回手势或返回键可回到聊天。此阶段仅接入插件入口，“一起听歌”图标仍是未开放占位，没有跨应用播放状态同步或角色联动。

插件 Activity 为 `com.ai.assistance.koisuru.musicdemo.MusicPluginActivity`，只接受 Koisuru 通过 Activity Result 发起的显式请求。action 为 `com.ai.assistance.koisuru.music.action.OPEN_PLUGIN`，整数 extra `com.ai.assistance.koisuru.music.extra.PROTOCOL_VERSION` 为 `1`。Activity metadata `com.ai.assistance.koisuru.music.PLUGIN_API_VERSION` 为 `1`，成功返回时回传协议版本，不接收角色、聊天内容或账号凭据。

从插件发起的 QQ 外部授权回传会尝试恢复原插件页面，保留系统返回聊天的路径。若原插件 Activity 已被系统销毁，回传会沿用独立音乐应用入口，避免新建缺少宿主返回关系的插件页面。

## 平台

| 平台 | 登录 | 主要能力 |
| --- | --- | --- |
| 网易云音乐 | 官方网页 Cookie | 推荐、日推、歌单、搜索、音源和歌词 |
| QQ 音乐 | 官方 OAuth、QQ 扫码和微信 OAuth | 推荐、歌单、搜索、音源和逐字歌词 |
| 汽水音乐 | 车机版或桌面版官方扫码 | 账号、歌单、搜索、播放和歌词 |
| 酷狗音乐 | 官方二维码、手机号或账号密码 | 推荐、歌单、搜索、音质、播放和 KRC 歌词 |

协议实现与请求边界见 [API_INTEGRATIONS.md](API_INTEGRATIONS.md)。

## 构建

```bash
git clone https://github.com/KoperPlie/Koisuru-Music.git
cd Koisuru-Music
./gradlew :app:assembleRelease --offline
```

Release 构建不启用 R8 混淆或代码缩减。仓库不包含签名文件。配置 `.signing/signing.properties` 和 `.signing/music-demo.jks` 后会生成已签名 APK，未配置时会生成 `app-release-unsigned.apk`。

## Release

[下载已发布版本](https://github.com/KoperPlie/Koisuru-Music/releases)

## 许可

本项目原创内容采用 [MITNC-1.0](LICENSE)。该协议是基于 MIT 的自定义 source-available 许可，完整限制与授权范围以 `LICENSE` 为准。

第三方依赖和随 APK 分发的资源保留各自许可，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `app/src/main/assets/licenses/`。

歌曲、封面、歌词和账号数据由用户通过对应平台请求，应用不内置音乐资源。
