# Koisuru Music

[![Release](https://img.shields.io/github/v/release/KoperPlie/Koisuru-Music?display_name=tag&style=flat-square)](https://github.com/KoperPlie/Koisuru-Music/releases)
[![License: MITNC-1.0](https://img.shields.io/badge/License-MITNC--1.0-red?style=flat-square)](LICENSE)

一款原生 Android 音乐播放器，提供多平台搜索、歌单、歌词和播放能力。

**0.1.52 (53)** · Android 8.0+ · Kotlin · Jetpack Compose · Media3

## 功能

- 四个平台统一搜索和切换
- 推荐歌单、每日歌曲、个人歌单和最近播放
- 歌单创建、改名、删除、收藏、添加和移除歌曲
- LRC、YRC、QRC、KRC 解析，支持翻译、罗马音和逐字高亮
- 音质选择、播放队列、顺序播放、循环播放和随机播放
- 锁屏控制、媒体通知、耳机断开暂停和后台播放
- 壁纸取色、暗色模式和玻璃质感界面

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

[下载 Koisuru Music 0.1.52](https://github.com/KoperPlie/Koisuru-Music/releases/tag/v0.1.52)

## 许可

本项目原创内容采用 [MITNC-1.0](LICENSE)。该协议是基于 MIT 的自定义 source-available 许可，完整限制与授权范围以 `LICENSE` 为准。

第三方依赖和随 APK 分发的资源保留各自许可，详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `app/src/main/assets/licenses/`。

歌曲、封面、歌词和账号数据由用户通过对应平台请求，应用不内置音乐资源。
