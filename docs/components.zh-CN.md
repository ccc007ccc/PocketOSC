# PocketOSC 组件管理

下载、安装和加载分别由独立模块负责。手机与网页只提交预先注册的组件 ID，不能指定下载地址、文件路径或需要加载的库名。组件装好后可离线使用，监控、聊天框与网页服务无需先安装任何模型。

## 从选择到使用

| 层次 | 职责 |
| --- | --- |
| [AppComponents](../app/src/main/kotlin/io/pocketosc/AppComponents.kt) | 读取随 APK 提供的运行库清单，验证签名，合并各工具的模型，标记设备不支持的组件。清单验证失败时停用依赖它的模型。 |
| [Catalog](../app/src/main/kotlin/io/pocketosc/components/Catalog.kt) | 检查重复 ID、缺失依赖和环，生成依赖在前且不重复的安装顺序。 |
| [ComponentLibrary](../app/src/main/kotlin/io/pocketosc/components/ComponentLibrary.kt) 和 [ComponentQueue](../app/src/main/kotlin/io/pocketosc/components/ComponentQueue.kt) | 手机、网页和通知共享一份状态。最多并发下载两个组件，每个组件只有一个写入者。 |
| [Transfer](../app/src/main/kotlin/io/pocketosc/components/Transfer.kt) | 只处理 HTTPS 传输、范围校验、取消和进度。模型可直接下载，原生库只取 AAR 中的指定区间。 |
| [ComponentStore](../app/src/main/kotlin/io/pocketosc/components/ComponentStore.kt) | 按版本和文件摘要隔离目录，恢复部分下载、解压、校验、设为只读，最后原子移动完整目录。 |
| [ComponentRepository](../app/src/main/kotlin/io/pocketosc/components/ComponentRepository.kt) | 在打开前重新核对文件集合及摘要。使用期间持有模型和全部依赖，最后一个使用者关闭后释放。 |
| [PoseEngine](../app/src/main/kotlin/io/pocketosc/pose/PoseEngine.kt) | 打开姿态模型，按顺序载入已验证的本机库，映射权重并创建估计器。相机和解算器看不到下载过程。 |

## 依赖与空间

- [Full 与 Lite](../app/src/main/kotlin/io/pocketosc/pose/PoseCatalog.kt) 依赖 MediaPipe，后者依赖 LiteRT。Fit1 还依赖 QNN HTP V79 和 ONNX Runtime，另带检测器、主图和身体图。
- 全部姿态组件需从网络获取约 179.6 MiB，解压后组件文件合计约 287.25 MiB。临时文件、应用、缓存以及旧版本副本另占空间。进度按传输字节计，磁盘占用按实际文件计，不能把各个模型的首次下载量相加。
- 离线翻译模型独立于姿态组件。Hy-MT3 权重约 1.26 GiB，手动输入与语音预览共用。Qwen3-ASR 主文件和音频投影合计约 2.35 GiB，经校验后一同安装。两者均由手机的组件队列管理。
- 一个请求暂停后，其他请求仍需要的共享下载会继续。取消会清理独占的未完成数据。已装好的依赖会保留，可以在没有使用者时单独移除。系统结束进程后，打开应用并点 **继续** 即可从保留的文件恢复。临时网络故障最多自动重试三次。
- 旧开发版下载的独立模型文件可以迁移。旧正式版随 APK 内置的权重会在覆盖升级时消失，需要重新选择模型。更新失败时保留原有版本目录，应用只会打开当前清单指定的版本。不会自动改用不兼容的旧库。

## 新工具如何接入

1. 为每个模型分配稳定的组件 ID，登记版本、文件名、URL、长度、SHA-256 和所需运行库。在应用组装入口合并目录。复用已有运行库时引用相同的 ID。
2. 如果引入新运行库，先在 [runtime-catalog.py](../tools/runtime-catalog.py) 固定来源和归档摘要，在运行库目录里登记名称、依赖和由第三方自行打开的文件。核对相关许可，更新 APK 资源检查和对应测试。
3. 工具提供自己的加载适配器，按组件 ID 调用 `acquire`，持有返回的 `ComponentFiles` 直到推理会话关闭，包括初始化失败和任务取消路径。不要从界面直接打开下载文件。
4. 通过通用组件库显示下载状态和操作，再提供适合该功能的入口。手动离线翻译可由网页使用，模型管理与私有语音预览仅在手机上进行。

## 版本维护

构建后运行 `python3 tools/runtime-catalog.py`。脚本根据固定的上游 AAR 还原压缩区间及解压后摘要，再检查随源码提交的签名。日常构建无需私钥。维护者更新运行库时，使用 `--sign` 并指定仓库外的 P-256 私钥，复核清单、公钥和签名的差异。运行库清单密钥与 Android 发布签名分开保存。

应用只信任已安装 APK 内的清单。每段压缩数据和解压后的文件均有固定摘要。原生文件放在应用私有、禁止备份的目录中。Android 可能在进程退出前保留已加载的本机库，切换不同内容的同名库需要重启应用。

构建与真机复验见[中文说明](../README.zh-CN.md#从源码构建)和[验收记录](validation.zh-CN.md#复验)。
