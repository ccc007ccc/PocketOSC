# 离线词典扩展示例

该独立 Android 项目演示 PocketOSC 的扩展 APK 清单、导出服务、独立进程 Messenger 翻译请求和 `.pocketoscx` 打包流程。它只把三个英文短语映射为中文，其余文字原样返回，便于验证 IPC 和安装链路。它不是可供日常使用的翻译引擎。

保留同一工作区中的 `../../extension-protocol`。使用项目构建环境，从本目录运行以下命令。

```sh
../../gradlew --no-daemon :app:packageExtension
```

产物位于 `app/build/outputs/extension/`，可通过 PocketOSC 扩展中心导入。构建使用 Debug APK 签名，仅用于开发测试。扩展服务在 `:engine` 进程中运行，只实现文字翻译能力，遇到识别请求会返回明确错误。

如果系统拦截首次启动服务，在已安装列表点“打开扩展”，在词典提示页返回后重试。示例的启动页与服务共用 `:engine` 进程，无需修改系统策略。设备仍可能限制后续后台运行。

该示例会核验 Binder 消息发送 UID 对应的包名为 PocketOSC 正式版、默认 Debug 版或隔离检查版。它的源码、APK 和 `.pocketoscx` 不会自动进入扩展索引仓库，也不会随 PocketOSC 正式 APK 发布。
