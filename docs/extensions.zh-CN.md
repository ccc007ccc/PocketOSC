# 扩展中心开发计划

[使用指南](guide.zh-CN.md#扩展中心) · [基线审查与修复记录](extension-audit.zh-CN.md) · [设备复验](validation.zh-CN.md#扩展中心) · [扩展源码](https://github.com/ccc007ccc/PocketOSC-extensions) · [正式索引](https://github.com/ccc007ccc/PocketOSC-extension-index)

## 目标

让用户按需安装、更新和移除来自不同来源的语音识别和文字翻译扩展。识别和翻译可以选择不同渠道。扩展可使用独立云端账号、本机模型或另一台设备提供的服务。现有模型、运行库和在线账号继续由模型中心管理。

## 当前实现状态

本地开发版本为 **0.6.8，版本码 23**。0.6.7 不包含扩展中心。已建立三个职责独立的仓库。

| 仓库 | 内容 | 发布单位 |
| --- | --- | --- |
| PocketOSC | 用户界面、导入和验证、路由、录音分帧、IPC 与局域网客户端、协议规范与示例 | 主应用 APK |
| [PocketOSC-extensions](https://github.com/ccc007ccc/PocketOSC-extensions) | 多个独立 Android 应用和共用的协议、服务、账号、局域网模块 | 每款扩展各有包名、签名配置和版本，单独生成 `.pocketoscx` |
| [PocketOSC-extension-index](https://github.com/ccc007ccc/PocketOSC-extension-index) | 目录、频道、Schema、收录规范、校验脚本和 GitHub Actions | 静态 JSON 和检查报告 |

三个频道目前均为空。扩展源码可构建，尚无正式发布包。发布前要用长期保存的签名身份构建，核实真实服务、许可和设备兼容性，发布对应资产，再将元数据提交至索引。示例、隔离验证包和临时签名产物不进入正式目录。

## 阶段计划

保留 `43e24e5` 的五阶段目标。审查基线为 `304525b`，当时的故障与改动逐项记录在[审查文档](extension-audit.zh-CN.md)。

| 阶段 | 已实现 | 继续验收 |
| --- | --- | --- |
| 一，基础接口和路由 | 识别和翻译分别选择。聊天、字幕、模型预热、网页限制共用实际选择。启动与进程恢复已复验 | 升级真实已发布的主应用并核实用户原配置 |
| 二，适配器验证 | 采集开始后按语音边界送帧，区分预览与最终结果。百度短语音、DeepL 翻译和 Vosk 离线识别均在独立仓库 | 用有权调用的账号核实百度、DeepL 的服务权限、计费与响应 |
| 三，独立扩展服务 | 本地导入、按目录下载、安装确认、启停、同签名更新、删除、重装及跨进程取消。每个 APK 独立维护配置和文件 | 用正式签名和系统安装器逐屏完成首次安装与升级，核实不同厂商的后台启动限制 |
| 四，局域网扩展 | 独立 DNS-SD 服务、语音和文字客户端、Vosk Android 共享端、JDK 翻译示例。手机内回环已验证 | 两台真机的发现、换网、锁屏及断线，Quest、PICO 和实际麦克风 |
| 五，索引和发布 | 公开目录、Schema、PR 检查、每周检查、应用缓存、版本筛选和更新红点。已复验空目录和本地含签名包的目录 | 真实发布资产、首条正式记录、应用从公开下载地址完成安装与更新 |

## 用户界面

设置和模型中心都可打开同一个独立窗口。**已安装** 管理文件导入、扩展配置、任务选择、后台权限、启停与卸载。**目录** 支持添加指定的公开目录或其他 HTTPS 地址，按识别、翻译、组合及运行方式筛选。条目详情展示作者、许可、来源、语言、版本、摘要、证书和声明的实测平台。**局域网** 搜索并选择附近的服务。

目录通过用户操作添加和刷新。设置页的通知聚合器观察已安装记录以及目录缓存变化。只有兼容当前主程序、签名连续、版本更高且尚未归档的记录会产生更新红点。读缓存不会额外联网。移除目录不卸载 APK。切换到模型中心的选择、安装另一版本或停用扩展都需要用户明确操作。

## 分层架构

```text
PocketSession
  ├─ ModelRouting.current(识别或翻译)
  │   ├─ 模型中心的本机、在线或共享引擎
  │   └─ ExtensionRouting → ExtensionHost
  │       ├─ ExtensionInstallations → ExtensionServiceClient → 外部 Android 服务
  │       └─ LanExtensionDiscovery → LanExtensionClient → 选定的局域网提供方
  ├─ VoiceDictation / VoiceTranslation → ExtensionRecognizerAdapter
  └─ ChatSession / VoiceTranslation → ExtensionTranslatorAdapter
```

宿主用 `selectedSpeech`、`selectedText` 管理在线选择，用 `extensionSpeechRoute`、`extensionTranslationRoute` 保存扩展选择。每个任务只解析一个生效渠道。即使所选扩展缺失、被停用或掉线，仍保留对应选择并提示不可用。用户明确重选后才可换到其他渠道。扩展无法访问宿主存储的在线账号。网页不开放扩展安装、选择、录音或推理调用。

`ExtensionRegistry` 维护已核实的 APK 与实时发现记录。只有 APK 记录写入安装清单。宿主不直接加载扩展 DEX、模型或原生库。扩展进程有自己的 Android UID、存储和权限，卸载由 Android 删除该应用私有数据。

### 扩展能力接口

[接口定义](../app/src/main/kotlin/io/pocketosc/extensions/ExtensionModels.kt)包含 `ExtensionRecognizer.open`、`RecognitionSession` 与 `ExtensionTranslator.translate`。一个服务可实现一种或两种能力。音频为 16 kHz、单声道 PCM16LE，每帧最多 20 ms，即 320 个采样、640 字节。采集线程在确认语音起始后排队，保留前导帧和静音边界。推理与传输在独立工作线程执行。队列有上限，消费、丢弃或取消时清除音频缓冲。

`partial` 只用于本机预览。完成分段并收到 `final` 后才允许转交翻译和发送。取消、异常、超时、掉线不能把预览升格为成稿。扩展按实际识别语种回报源语言，同语种目标跳过翻译。百度短语音按段返回最终文字，Vosk 支持实时预览。

### 独立引擎

- [Vosk](https://github.com/ccc007ccc/PocketOSC-extensions/tree/main/vosk) 支持普通话和美式英语。通过 Alpha Cephei 下载指定小模型，核对长度与摘要后解压。每个进程最多加载一份模型，IPC 与共享服务串行使用，空闲约 90 秒释放。
- [百度智能云短语音](https://github.com/ccc007ccc/PocketOSC-extensions/tree/main/baidu) 按[百度短语音示例](https://github.com/Baidu-AIP/speech-demo/blob/602bae9f40d2ecd2b1273acc3ba86caf3129d55d/rest-api-asr/python/asr_json.py)构造 16 kHz 单声道请求，使用 HTTPS 和普通话模型 `1537`。在用户配置 API Key 与 Secret Key 后，将普通话语音片段发往百度。只在结束分段后发起请求。
- [DeepL](https://github.com/ccc007ccc/PocketOSC-extensions/tree/main/deepl) 按[官方 OpenAPI 规范](https://github.com/DeepLcom/openapi/blob/2b5e50f83888960923bf7c842e75ef2dbf309e96/openapi.json)使用独立 API Free 或 Pro 账号，支持中英日韩翻译。两个云端扩展只连接各自固定的 HTTPS 地址，凭据分别由 Android Keystore 保护，均可能产生费用。
- [VoiceKey](https://github.com/anyshu/voicekey/tree/55a023969d5184af94d31608595e5ff8dc3813df) 是音频帧、独立引擎和工作进程的设计参考。该版本的云端渠道依赖输入法客户端协议。离线微信引擎面向 macOS 和 Windows，离线豆包引擎面向 Apple 芯片 Mac。未移植依赖输入法私有接口的客户端或重新分发专有模型。今后引入具体渠道时单独核对接口授权、平台支持、模型许可及数据处理范围。

### Android 服务 IPC

扩展声明带 `io.pocketosc.extension.BIND` action 的导出服务。扩展清单的 `serviceClass` 必须指向它。独立扩展工程将设置页与推理服务置于同一 `:engine` 进程，共用状态。耗时工作放在后台线程。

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
| 4 | 取消当前识别或翻译请求 | 无附加字段 |
| 5 | 翻译 | `text`、可空的 `sourceLanguage`、`targetLanguage` |

服务用请求中的 `replyTo` Messenger 回发事件。101 表示 partial，102 表示 final，103 表示错误，104 表示翻译结果。结果文本放在 `text`。识别结果可附 `language` 和 `confidence`，错误附 `code` 和 `message`。翻译结果必须带匹配的 `targetLanguage`，可以附 `sourceLanguage`。所有回复回显扩展 ID、API 版本及请求编号。宿主核对发送方 UID 和这些字段，拒绝过期或不匹配的结果。

每项任务使用独立绑定，绑定等待最多 6 秒，通用请求上限 30 秒，字幕和听写还会另行限制有效期。4 号消息 `CANCEL_REQUEST` 取消指定请求，原 `CANCEL_RECOGNITION` 名称保留为兼容别名。服务处理客户端死亡，关闭请求时释放工作线程、音频队列和绑定。正式扩展会核对调用方包名和 PocketOSC 的签名证书。开发者可参考[协议源码](../extension-protocol/src/main/java/io/pocketosc/extensions/ExtensionServiceProtocol.java)与[独立 APK 示例](../examples/extension-demo/README.zh-CN.md)。

## 扩展包格式

扩展包是后缀为 `.pocketoscx` 的 ZIP。必需文件为 `manifest.json`、`extension.apk` 和 `checksums.json`，可附 `icon.webp` 和 `licenses/`。每项普通文件都在校验表中登记 SHA-256，校验表自身除外。归档和解压后总量分别限制为 128 MiB，单个 APK 至多 120 MiB，两个 JSON 各至多 64 KiB。包内使用未加密的存储或 Deflate 压缩。模型由扩展另行下载管理。

示例清单供格式说明。分发时填写真实项目来源、作者、许可、最低版本和能力。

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
  "author": "Example",
  "sourceUrl": "https://example.org/extension",
  "license": "MIT"
}
```

宿主用 64 KiB 缓冲流式保存和校验，按固定文件名暂存 APK。下载包只允许 HTTPS，最多跟随五次重定向，支持分发服务器的临时签名链接。下载时核对索引中的长度、摘要、清单和 APK 证书。导入和下载共用路径、重名、大小、JSON、文件摘要、包名、服务、版本和原生库检查。含原生库时须支持 ARM64，核对 ELF 可加载段 16 KiB 对齐。发行流程还要运行 APK 签名、二进制清单及 ZIP 对齐检查。APK 的 `versionName` 与清单 `version` 完全相同。更新必须保持扩展 ID、包名、签名，且 SemVer 和 Android `versionCode` 均递增。同版本重新关联要求与已记载的 APK 一致。

Android 安装器负责最终安装确认。应用声明 `REQUEST_INSTALL_PACKAGES` 和 `REQUEST_DELETE_PACKAGES`，用户自行批准安装来源和系统操作。若通过应用商店发行，需要核实商店的权限要求。宿主在挂起操作恢复或系统页面返回后重新查询包管理器，确认 APK、签名、服务和版本，再提交安装记录。停用状态会保留。对系统外部移除或替换的应用，先显示不可用，允许在扩展中心移除记录或重新导入。

## 局域网发现与 TCP 协议

局域网扩展使用独立 DNS-SD 类型 `_pocketosc-ext._tcp.`，服务名以 `PocketOSC-EXT-` 开头。TXT 字段为 `id`、`name`、`version`、`api`、`caps`、`runtime`，可选 `langs` 与 `device`。Vosk 共享当前语言和每次安装持久化的 UUID，端口变化后可以找回选择。没有 `device` 的旧服务按地址和端口区分。UUID 只用于匹配选择，不能证明设备归属。

共享端由用户开启，在 Wi-Fi 或以太网的私有 IPv4 上监听动态端口，显示前台服务通知，离开所选网络时停止。仅接受同一子网的连接。选择的扩展离线时保留不可用状态。页面搜索和当前任务都无需发现时停止扫描。传输使用明文 TCP，无需配对，请仅在可信网络使用。模型中心自带的 `_pocketosc-ml._tcp.` 服务和 TLS 协议保持独立。

每个识别或翻译请求单独建立连接。握手依次写入大端序 32 位 `POXE` 魔数、协议版本 1、扩展 API 版本、长度前缀 UTF-8 扩展 ID。后续每个包为大端序 32 位长度、1 字节消息类型和负载。长度包含类型，最多 128 KiB。字符串带 32 位 UTF-8 字节数前缀。详情见[共享编解码](../extension-protocol/src/main/java/io/pocketosc/extensions/LanExtensionWire.java)。

类型 1 开始识别，带可空语言及最多 64 个提示。类型 2 携带一帧音频。3 结束输入，4 取消，5 翻译。101 和 102 带文本与可选置信度。单语种共享端从 DNS-SD 的 `langs` 确定源语言。103 带错误代码和消息。104 带译文、可空源语言及目标语言。连接开启 TCP 保活，取消和断开会关闭套接字。可参考 [JDK 词典服务](../examples/lan-extension-server/README.zh-CN.md)和 [Android 语音共享端](https://github.com/ccc007ccc/PocketOSC-extensions/tree/main/lan)。

## 索引仓库

正式根地址为 `https://raw.githubusercontent.com/ccc007ccc/PocketOSC-extension-index/main/index.json`。[索引模板](../extension-index-template/README.zh-CN.md)保留结构、Schema、校验脚本和工作流。一个目录最多收录同一扩展 ID 或包名的一条记录。稳定频道只收正式版本，试用频道展示单独标记，归档只保留记录。目录可以来自不同的公开 HTTPS 服务。

应用允许添加最多八个目录。根文件固定引用 `channels/stable.json`、`channels/experimental.json`、`channels/archived.json`。根文件上限 32 KiB，每个频道上限 512 KiB。每份文件独立保存 ETag 和 Last-Modified。即使根文件返回 304，也会继续核对三个频道。所有响应成功且跨频道检查通过后才原子写入缓存，刷新失败保留上次完整内容。

### GitHub Actions 和正式收录

索引仓库会在相关推送、PR 和手动触发时跑测试与 Schema 检查，再下载活跃条目。每周一的健康检查对网络错误最多尝试三次。结构、摘要或签名错误直接报告。附件 `extension-health/health-report.json` 中的 `reviewRequired` 供人工处理，单次失败不会自动下架，当前工作流不会代为创建 Issue。

1. 在扩展仓库独立构建、签名，验证账号或模型、首次安装、重启、升级、卸载和数据流向。核实目标设备的后台限制。只记录真实完成的平台。
2. 发布经过验证的资产，取得无需登录的 HTTPS 地址、整个包的字节数和 SHA-256、APK 签名证书 SHA-256。索引条目的 `manifest` 与包内一致。填写 `verifiedAt` 及 `verifiedDevices`，支持 `android`、`quest`、`pico`。
3. 按[收录说明](https://github.com/ccc007ccc/PocketOSC-extension-index/blob/main/docs/submission.zh-CN.md)提交到相应频道。通过工具检查和人工审查后，再在主应用内按目录下载、安装和更新。

在索引仓库中使用 Python 3.11 以上、`jsonschema==4.25.1` 和 Android SDK Build-Tools 35 以上复验。校验器核对路径、摘要、清单、APK 服务与签名、ARM64 和 16 KiB 对齐。空目录的成功结果只表示索引结构正常，实际下载验证数量为零。

```sh
python3 -m unittest discover -s tests -v
python3 scripts/validate_index.py --schemas --verify-downloads
```

## 复验要求

每次改变协议或安装流程，同步核对宿主、两个联调示例、独立扩展和正式索引。按[设备复验](validation.zh-CN.md#扩展中心)分开记录 JVM 测试、真机 IPC、回环网络、真实跨机、云端账号和头显结果。未经测试的平台不标记为通过。
