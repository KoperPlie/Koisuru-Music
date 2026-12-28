# 第三方依赖与许可

本文件记录 Koisuru Music 使用的开源依赖、协议参考和随 APK 分发的许可证。各项目保留其原有版权与许可。

## 项目许可

项目原创代码采用 [MITNC-1.0](LICENSE)。该许可证基于 MIT 并附带自定义条款，授权范围以 `LICENSE` 全文为准。

## 随应用使用的开源组件

| 组件 | 用途 | 许可与说明 |
| --- | --- | --- |
| AndroidX、Jetpack Compose、Material、Media3 | Android 界面、生命周期与媒体播放 | Apache License 2.0 |
| Kotlin 与 Kotlin Coroutines | 应用语言和协程 | Apache License 2.0 |
| OkHttp | HTTP 请求 | Apache License 2.0 |
| Coil | 网络图片加载 | Apache License 2.0 |
| ZXing Core 3.5.3 | 本机二维码绘制 | Apache License 2.0，版权归 ZXing authors |
| Kyant Backdrop 1.0.6 | 玻璃质感背景 | Apache License 2.0 |
| Liquid-Glass-Android `GlassLensRenderer` | 圆角透镜着色器 | MIT，版权 © 2025–2026 pandadog；本项目增加了明暗主题亮度调节和双向边缘高光 |
| React 与 React DOM 生产构建 | 汽水官方网页登录的 WebView 运行时 | MIT 许可声明保留在对应资源文件头部 |

Apache License 2.0 文本位于 `app/src/main/assets/licenses/Apache-2.0.txt`。Liquid-Glass-Android 与酷狗协议参考的 MIT 许可分别位于 `app/src/main/assets/licenses/Liquid-Glass-Android-MIT.txt` 和 `app/src/main/assets/licenses/KuGouMusicApi-MIT.txt`。

## 协议与视觉参考

- QQ 音乐协议字段与响应结构参考 `yakult-green-tea/qq-music-api` 的 MIT 开源实现及其文档。项目 README 将其定位为学习用途，发行者应自行核实适用范围并保留许可与署名信息。Koisuru Music 使用 Kotlin 直接请求平台接口，不包含该项目源码、Node.js 运行时或服务器依赖。
- 酷狗协议字段、认证、云歌单格式和资源接口参考 MakcRe/KuGouMusicApi，固定提交 `0837216da2e6ebeddd181455bf208becea77ecfa`。该项目采用 MIT 许可，版权 © 2023 MakcRe。Android 实现通过系统 JCA 与 OkHttp 完成协议互操作。
- 歌词动画的视觉概念参考 AMLL / Apple Music-like Lyrics。该项目采用 AGPL-3.0-only。Koisuru Music 使用独立的原生 Compose 实现，没有复用其源码。

## 音乐平台内容

歌曲、封面、歌词和账号信息由用户通过对应平台请求。相关内容及商标归各自权利人所有。应用不内置歌曲音频、封面或歌词。
