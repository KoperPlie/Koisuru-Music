# 第三方说明

本项目原创代码采用 MITNC-1.0，完整条款见根目录 `LICENSE`。本文件仅说明第三方依赖、协议参考和随 APK 分发的许可证。

本工程通过 Gradle 使用 AndroidX、Jetpack Compose、Media3、Kotlin、Kotlin Coroutines、OkHttp 和 Coil。相应版权归各项目维护者所有，依赖分发附带的许可证以对应版本为准。

玻璃效果使用 Kyant 的 Backdrop 1.0.6（Apache License 2.0）。圆角透镜着色器使用 Liquid-Glass-Android `GlassLensRenderer` 改编，增加了明暗主题的亮度调节和双向边缘高光。Liquid-Glass-Android 版权所有 © 2025–2026 pandadog，采用 MIT 许可。两份许可文本随 APK 分发，见 `assets/licenses/Apache-2.0.txt` 和 `assets/licenses/Liquid-Glass-Android-MIT.txt`。

歌词视觉研究参考 [AMLL / Apple Music-like Lyrics](https://github.com/amll-dev/applemusic-like-lyrics)，该项目采用 AGPL-3.0-only。当前 Android 歌词渲染使用原生 Compose 独立实现，采用时间驱动的逐字高亮、当前行 bloom 和邻行层级衰减思路。

网易云账号信息、推荐、歌词和封面来自用户请求的网易云服务，相关内容与商标归其权利人所有。应用不内置歌曲音频、封面或歌词。

QQ 音乐适配使用 Kotlin 直连腾讯接口。协议字段和响应结构参考 `yakult-green-tea/qq-music-api` 的 MIT 开源实现与其文档。APK 不包含该项目源码、Node.js 运行时或服务器依赖，因此运行时不需要部署该服务。该项目 README 同时写明仅供学习使用，发行者应单独核实其许可范围并保留原项目的许可证与署名信息。

酷狗协议字段、认证、云歌单加密格式和资源接口参考 MakcRe/KuGouMusicApi，固定提交为 `0837216da2e6ebeddd181455bf208becea77ecfa`，采用 MIT 许可，版权所有 © 2023 MakcRe。Android 实现使用系统 JCA 和 OkHttp 完成互操作，许可随 APK 分发，见 `assets/licenses/KuGouMusicApi-MIT.txt`。账号、推荐与歌词响应映射根据酷狗协议资料与客户端调用实现。

本机二维码绘制使用 ZXing Core 3.5.3，采用 Apache License 2.0，版权所有 © ZXing authors。Apache 许可随 APK 分发，见 `assets/licenses/Apache-2.0.txt`。
