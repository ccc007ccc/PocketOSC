# 扩展中心开发计划

## 目标

为 PocketOSC 增加一个独立的扩展中心，用来安装和管理来自不同来源的语音识别、文字翻译以及局域网推理服务。

扩展中心与现有的官方在线服务、官方离线模型和官方运行库保持边界清晰。扩展失效时不能自动切换到付费服务，也不能静默替换当前使用的官方模型。

## 当前实现状态

**截至 `304525b`，扩展中心尚不能发布。** [逐提交审查与手机复验](extension-audit.zh-CN.md)记录了会话启动崩溃、错误调用官方翻译、网页授权判断遗漏和索引首次收录失败。以下是已经存在的代码。其余章节描述目标和验收要求。

- `extensions` 包内提供扩展清单、能力、运行方式、状态和独立路由领域模型
- 语音识别接口使用 16 kHz、单声道、PCM16LE 音频帧，并区分 partial、final 和错误事件
- 扩展清单支持 JSON 解析、API 版本、SemVer、能力枚举、运行方式枚举和 HTTPS 来源校验
- `ExtensionRegistry` 负责已安装扩展的注册、状态变更和能力查询
- `ExtensionRouting` 使用独立的 `extensionSpeechRoute` 与 `extensionTranslationRoute` 偏好键
- 设置页已提供独立扩展中心，显示已安装服务、索引目录、手动导入、路由选择和局域网发现入口，与官方模型页分开
- 第二阶段将原有云端账号和本机模型封装为主程序内置适配器，验证了分段音频与扩展接口的桥接。目前没有可以单独获取的新增云端或本机离线引擎
- 第三阶段已接入 `.pocketoscx` 选择、ZIP 路径和大小限制、完整文件 SHA-256、APK ZIP 结构与 ARM64 原生库检查
- 导入包会检查 APK 包名、版本名和导出服务声明，再由 Android 系统安装器完成安装。Android 的“允许安装未知应用”授权由用户在系统页面确认
- 已安装扩展清单会持久化。识别和翻译可分别选择，卸载清理和跨进程恢复仍需修复与实测
- 外部服务通过显式组件绑定和 Messenger IPC 独立进程通信，协议支持识别会话、音频帧、partial、final、错误、取消和翻译结果
- 局域网发现、选择、TCP 客户端和独立 JDK/JmDNS 服务端示例已接入，双方已经有 loopback 协议测试
- 根工程的 `extension-protocol` 纯 JVM 模块统一维护 LAN 握手、长度前缀 packet、UTF-8 字段和 API 常量，Android 客户端直接依赖该模块
- 第五阶段已有索引模板、Schema、本地校验器、应用读取和缓存。公开索引仓库 `ccc007ccc/PocketOSC-extension-index` 已创建，PR 结构校验和每周下载健康检查工作流已推送

优先修复启动和请求分派，确保用户选择的渠道、界面提示、网页授权和实际调用一致。独立扩展的安装、启动、升级、停用、卸载、重装以及进程恢复都需要设备验收。Quest 和 Pico 尚未用扩展包实机验证。

## 用户界面

扩展中心使用独立页面或独立大弹窗。模型中心只提供进入扩展中心的入口，官方模型分页不显示扩展包内容。

扩展中心包含以下分类。

- 语音识别
- 文字翻译
- 语音识别与翻译组合
- 已安装扩展
- 导入扩展包

扩展的显示名称描述能力和运行方式，例如“云端语音识别”“本机离线语音识别”和“局域网文字翻译”。来源项目、作者、源码地址、许可证、版本和最后验证时间放在详情页。

## 分层架构

```text
官方服务与官方模型
          ├─ 现有 ModelRouting / OfflineModels
          │
扩展中心 ──┼─ ExtensionRegistry
          ├─ ExtensionRouting
          ├─ ExtensionServiceClient
          └─ ExtensionRecognizer / ExtensionTranslator 适配器
                         │
                         ├─ 云端扩展
                         ├─ 本机扩展
                         └─ 局域网扩展
```

现有 `Recognizer` 和 `Translator` 接口继续服务官方引擎。扩展引擎通过适配器接入，不直接修改官方模型实现。

### 扩展能力接口

语音识别使用 16 kHz、单声道、PCM16LE。采集帧标准为 20 ms。识别会话返回实时 partial、最终 final 和错误事件。

```kotlin
interface ExtensionRecognizer {
    suspend fun open(request: RecognitionRequest): RecognitionSession
}

interface RecognitionSession {
    val events: Flow<RecognitionEvent>
    suspend fun pushAudio(frame: AudioFrame)
    suspend fun finish()
    suspend fun cancel()
}
```

文字翻译使用独立的文本请求接口。一个扩展可以只提供识别、只提供翻译，也可以同时提供两项能力。

### 进程边界

外部扩展使用独立 APK 和独立服务进程。PocketOSC 主进程只负责生命周期、路由和 UI，不直接加载扩展的 DEX 或 native 库。扩展崩溃、模型占用过高或网络协议失效时，主程序仍能保留官方功能。

第一阶段可以在应用内按相同接口实现适配器，用来验证音频管线和路由。接口稳定后再拆成独立扩展包，不改变上层业务接口。

#### Android 服务 IPC

扩展 APK 需要声明带有 `io.pocketosc.extension.BIND` action 的 `exported` Service，manifest 的 `serviceClass` 必须指向该服务。建议服务使用 `android:process=":engine"`，避免推理阻塞扩展 APK 的 UI 进程。当前 Android 客户端通过显式组件和 `Messenger` 绑定，并在没有识别或翻译任务时解绑。

```xml
<service
    android:name=".ExtensionService"
    android:exported="true"
    android:process=":engine">
    <intent-filter>
        <action android:name="io.pocketosc.extension.BIND" />
    </intent-filter>
</service>
```

PocketOSC 发往服务的 `Message.what` 值如下。所有请求都带 `io.pocketosc.extension.ID`、`io.pocketosc.extension.API_VERSION` 和 `io.pocketosc.extension.REQUEST_ID`。

| what | 含义 | `Message.data` 字段 |
| --- | --- | --- |
| 1 | 打开识别 | `language` 字符串，可空；`hints` 字符串列表 |
| 2 | 发送音频 | `pcm16le` 字节数组；`sampleRateHz` 固定 16000；`channels` 固定 1 |
| 3 | 结束识别 | 无附加字段 |
| 4 | 取消识别 | 无附加字段 |
| 5 | 翻译 | `text`、可空的 `sourceLanguage`、`targetLanguage` |

服务用请求中的 `replyTo` Messenger 回发事件。101 表示 partial，102 表示 final，103 表示错误，104 表示翻译结果。结果文本放在 `text`。识别结果可附 `confidence` 浮点数，错误附 `code` 和 `message`，翻译结果可回传 `sourceLanguage` 和 `targetLanguage`。final 或 error 结束识别会话。音频以 16 kHz 单声道 PCM16LE 发送，每帧最多 20 ms。

验收要求是 partial 仅用于临时预览，只有 final 可以进入后续翻译或发送流程。取消、超时和错误不得把 partial 当成完成结果。按住说话的实时公开发送路径仍需修正与复验。

## 扩展包格式

扩展包使用 `.pocketoscx` 后缀，外层为 ZIP，包含以下文件。

```text
manifest.json
extension.apk
icon.webp
licenses/
checksums.json
```

`manifest.json` 至少包含以下字段。

```json
{
  "id": "org.example.extension",
  "packageName": "org.example.extension",
  "serviceClass": "org.example.extension.ExtensionService",
  "name": "示例扩展",
  "version": "1.0.0",
  "apiVersion": 1,
  "capabilities": ["speech_recognition", "translation"],
  "runtime": ["cloud", "offline", "lan"],
  "languages": ["zh-CN", "en-US"],
  "minAppVersion": "0.6.8",
  "license": "MIT"
}
```

导入时检查包结构、路径安全、API 版本、清单与 APK 包名和版本一致性、文件大小、每个文件的 SHA-256、APK 清单、ABI 和扩展服务声明。Android 安装器负责最终签名和平台包完整性检查。扩展拥有的模型和运行库由扩展自己管理，删除扩展时一并清理。

当前导入器把 `.pocketoscx` 解包数据限制为 128 MiB，单个文件限制为 120 MiB。扩展模型不放入该包，应由扩展自身在安装后下载或管理。

APK 的 `versionName` 必须与清单 `version` 完全相同，Android 包名必须符合平台格式。导入端会交叉核对清单和 APK。Android 系统安装器仍负责最终签名和包完整性验证。

由于 APK 扩展需要调用 Android 系统安装器，当前应用声明了 `REQUEST_INSTALL_PACKAGES`。用户必须在 Android 系统设置中允许 PocketOSC 安装未知应用。通过应用商店发行时，需要单独核对商店对该权限的政策。

## 索引仓库

扩展目录与主程序分开管理。正式公开仓库为 [PocketOSC-extension-index](https://github.com/ccc007ccc/PocketOSC-extension-index)，根项目中的 `extension-index-template/` 保留可复现的初始模板。正式仓库只保存静态索引、Schema、提交规范和校验器，不把所有扩展源码复制到索引仓库。

```text
PocketOSC-extension-index/
├─ index.json
├─ channels/stable.json
├─ channels/experimental.json
├─ channels/archived.json
├─ schema/extension-index.schema.json
├─ schema/extension-channel.schema.json
├─ schema/extension-index-entry.schema.json
├─ schema/extension-manifest.schema.json
├─ scripts/validate_index.py
└─ docs/submission.zh-CN.md
```

`index.json` 指向三个频道文件，每个扩展 ID 在索引中只能出现一次。模板验证器在 Python 标准库内检查字段、SemVer、HTTPS、ID 唯一性、扩展包 SHA-256、ZIP 路径、清单一致性、内部 checksums 和 APK 容器 ABI。命令为 `python3 -m unittest discover -s tests -v`、`python3 scripts/validate_index.py`，以及联网复核用的 `python3 scripts/validate_index.py --verify-downloads`。它不会解析 APK 二进制清单或替代 Android 安装校验。

扩展中心允许用户添加最多八个 HTTPS 索引根地址。应用按根文件中固定的三个相对频道路径读取 JSON，并把解析后的条目缓存在本机。应用不逐项调用 GitHub REST API。用户点选安装时，PocketOSC 下载条目指定的 HTTPS 包，检查字节数、SHA-256、包内清单和 checksums，再交给 Android 系统安装器。索引中的下载地址可以指向 GitHub、GitLab、对象存储、自建服务器或其他 HTTPS 地址。

正式索引根地址为 `https://raw.githubusercontent.com/ccc007ccc/PocketOSC-extension-index/main/index.json`。目前保留用户手动添加索引地址的流程，避免未经用户选择就启用新目录。正式仓库初始频道为空，后续扩展通过 Pull Request 加入。

索引分为 stable、experimental 和 archived。当前定时检查失败只报告工作流失败，由维护者复核。连续失败后创建 Issue 或标记待复核仍是计划项。

## 路由和持久化

官方在线账号通过 `AndroidOnlineStorage.kt` 中的 `Preferences` 记录选择，扩展通过 `ExtensionRouting` 记录选择。实际偏好键依次为以下四项。

```text
selectedSpeech
selectedText
extensionSpeechRoute
extensionTranslationRoute
```

识别和翻译可以分别选择扩展。请求必须遵循用户当前的选择。扩展不可用时应保留选择、显示不可用并等待用户明确切换，禁止自动改用付费在线服务。

## GitHub Actions 目标设计

正式索引仓库已启用 PR 校验和每周下载健康检查工作流。应用侧读取和缓存已经接入。

### Pull Request 检查

- JSON Schema 和字段枚举
- 扩展 ID 唯一性
- SemVer 版本号
- HTTPS 地址
- 下载大小和 SHA-256
- `.pocketoscx` 解压结构
- manifest 与索引条目一致
- API 版本兼容性
- APK ABI、服务声明和 16 KiB 对齐

### 定时有效性检查

每天或每周检查下载地址、包大小、摘要和扩展包结构。网络失败需要重试，单次失败不能直接下架。连续失败后创建 Issue 并把条目标记为待复核。

### 扩展发布检查

扩展自己的仓库负责构建 `.pocketoscx`、生成摘要、上传 Release 并输出索引条目。索引仓库通过 Pull Request 接收条目，不自动把未知仓库加入目录。

GitHub Actions 只能验证索引、包结构和下载完整性。Quest、Pico、真实麦克风和识别质量仍需人工设备复验，并在索引中记录验证状态。

## 阶段计划

完整计划分为五个阶段。源代码已覆盖阶段一的基础架构和阶段三的导入、安装、IPC骨架。下面仍列出剩余交付和验收工作。

### 阶段一，基础接口和路由

基础代码和单元测试已有，路由切换、实际分派和网页控制仍需联调。

- 新增扩展领域模型和 API 版本
- 新增独立扩展路由状态
- 增加扩展中心入口和空状态页面
- 为官方 `Recognizer` 和 `Translator` 保留现有调用路径
- 增加单元测试和持久化测试

### 阶段二，内置适配器验证

现有内置适配器使用主程序的账号和模型。统一接口按 20 ms 处理 PCM 帧，批量识别后端在 `finish` 后发出 final。仍需按下列目标复验调用边界。

- 云端适配器按已保存的服务商、任务、模型和加密账号分别登记，只在用户显式选择扩展路由并执行任务时发送请求
- 离线适配器按可用的 Qwen、QNN、SenseVoice 与 Hy-MT3 模型分别登记，扩展引擎独立实例管理资源，但复用已验证的模型组件文件
- 识别和翻译路由分别选择。启用扩展后暂停对应官方本机模型预热，取消扩展后按官方路由恢复
- 扩展服务不可用时保留原扩展选择并显示不可用，不自动切到官方在线、离线或局域网服务
- 待真实云端账号、模型缺失、取消与安装变化组合的 Android 设备验收
- 复用 16 kHz PCM16LE 音频帧标准

### 阶段三，独立扩展服务

状态，包导入、系统安装器入口、注册持久化、系统卸载入口和 Messenger 客户端已接入。新增了[可构建的独立翻译扩展示例](../examples/extension-demo/README.zh-CN.md)，用于验证 APK 服务声明、独立进程 IPC 和 `.pocketoscx` 打包。该词典只用于联调，不是正式翻译引擎。完整状态恢复和 Quest/Pico 实机验证仍待完成。

- 定义扩展 APK 服务和本地通信协议
- 增加 `.pocketoscx` 导入、安装、删除和更新
- 扩展在独立进程中运行
- 增加扩展资源和模型清理

### 阶段四，局域网扩展

状态，PocketOSC 端的 DNS-SD 搜索、能力显示、显式选择、流式音频客户端和翻译客户端已接入。新增了[独立 LAN 服务端参考实现](../examples/lan-extension-server/README.zh-CN.md)，包括 JmDNS 服务发布，并通过 loopback 回环测试握手、TXT 记录和翻译响应。它是词典联调服务，不是正式引擎。Android 扩展 APK 端的服务发布与 Quest/Pico 实机网络测试仍待完成。

- 增加独立扩展服务发现类型
- 支持局域网识别和翻译扩展
- 增加音频分帧、partial、final、取消和保活
- 与现有官方局域网模型保持独立路由和独立页面

#### 局域网发现与 TCP 协议

局域网扩展使用独立 DNS-SD 类型 `_pocketosc-ext._tcp.`。服务名以 `PocketOSC-EXT-` 开头，TXT 字段为 `id`、`name`、`version`、`api`、`caps`、`runtime` 和可选的 `langs`。枚举值与扩展清单一致。设备必须由用户在扩展中心明确选择，选择后才会发送内容。

Android 扩展提供方可以参考 `LanExtensionAnnouncement.serviceInfo(manifest, port, network)` 构造 DNS-SD 记录，再用 `NsdManager.registerService` 发布。提供方需要自行启动对应 TCP 服务并实现下方协议。独立的 [JDK TCP 服务端示例](../examples/lan-extension-server/README.zh-CN.md)默认绑定回环地址，指定非回环地址时通过 JmDNS 发布记录。

连接使用明文 TCP。每个识别或翻译请求单独建立一条连接，连接握手依次为大端序 32 位 `POXE` 魔数、协议版本 1、扩展 API 版本、长度前缀 UTF-8 扩展 ID。后续每个 packet 为大端序 32 位长度（包含 1 字节消息类型），再跟消息类型和 payload。单个 packet 最大 128 KiB。

识别请求用类型 1 开始，payload 是可空语言字符串和最多 64 个提示字符串。音频类型 2 直接携带一帧 PCM16LE。类型 3 结束，类型 4 取消。翻译类型 5 带文本、可空源语言和目标语言。响应类型 101 和 102 带识别文本及可选 confidence，103 带错误代码和消息，104 带翻译文本、可空源语言和目标语言。字符串使用大端序 32 位 UTF-8 字节数前缀。一个 TCP 连接只处理一个请求，因此无需额外请求 ID。

选择 LAN 扩展后，音频和待译文字不得自动切换到官方服务。当前 LAN 扩展传输没有加密或身份认证，扩展中心会明确提示明文传输，只应连接可信网络中的设备。

### 阶段五，索引仓库和发布

独立索引仓库已托管，PR 结构检查及每周下载检查已启用。应用支持手动添加目录、缓存和发起安装。三个频道尚无条目，首条目测试、正式包检查和设备验证记录仍待完成。

- 建立 `PocketOSC-extension-index`
- 发布 Schema 和提交流程
- 添加 Pull Request 校验
- 添加定时健康检查
- 应用读取索引并缓存
- 增加稳定性和设备验证状态

## 复验要求

- 核心 API 单元测试
- 扩展清单和索引 Schema 测试
- 包导入、损坏、取消、删除和重新安装测试
- 官方路由与扩展路由互不覆盖
- 扩展失败不会触发隐藏的付费请求
- partial 和 final 顺序正确
- 设备暂停、后台恢复和进程崩溃后资源正确释放
- Quest 和 Pico 的兼容性分别记录，未知设备不能伪装成已验证
