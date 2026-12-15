# JdcrHttp

面向 Android 和 iOS 的 Kotlin Multiplatform 网络库。请求、登录态、SSE、WebSocket 和文件传输使用共享代码。Android 使用 CIO，iOS 使用 Darwin。

| 接入需求 | 选择模块 | 入口 |
| --- | --- | --- |
| 普通请求、认证、SSE | `jdcrhttp-core` | `JdcrHttpSession` |
| 上传、下载、传输队列 | `jdcrtransfer` | `JdcrTransferClient`、`JdcrTransferQueue` |
| 迁移旧项目，保留 HTTP 和传输入口 | `jdcrhttp` | `JdcrHttpManager` |
| WebSocket | `jdcrwebsocket` | `JdcrWebSocketManager` |

从[使用指南](docs/使用指南.md)开始。需要修改代码时，先看[架构设计与演进](docs/架构设计与演进.md)和[维护与验证](docs/维护与验证.md)。[旧版资料](docs/历史版本/)保留 Ktor 2 时期的背景，仅供追溯。

本分支使用 [Ktor 3.6.2](https://ktor.io/docs/releases.html)。涉及 Ktor 插件或引擎的旧项目需要重新编译。发布版本号由构建参数指定。

[升级与行为变更](docs/升级与行为变更.md) · [自测与覆盖清单](docs/自测与覆盖清单.md)
