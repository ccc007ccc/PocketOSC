# 扩展中心开发计划

## 目标

为 PocketOSC 增加一个独立的扩展中心，用来安装和管理来自不同来源的语音识别、文字翻译以及局域网推理服务。

扩展中心与现有的官方在线服务、官方离线模型和官方运行库保持边界清晰。扩展失效时不能自动切换到付费服务，也不能静默替换当前使用的官方模型。

## 当前实现状态

第一阶段已经开始实现，当前版本包含以下基础能力。

- `extensions` 包内提供扩展清单、能力、运行方式、状态和独立路由领域模型
- 语音识别接口使用 16 kHz、单声道、PCM16LE 音频帧，并区分 partial、final 和错误事件
- 扩展清单支持 JSON 解析、API 版本、SemVer、能力枚举、运行方式枚举和 HTTPS 来源校验
- `ExtensionRegistry` 负责已安装扩展的注册、状态变更和能力查询
- `ExtensionRouting` 使用独立的 `extensionSpeechRoute` 与 `extensionTranslationRoute` 偏好键
- 设置页已经有扩展中心入口，扩展中心暂时显示空状态和第一阶段能力说明
- 官方 `ModelRouting`、离线模型和局域网模型共享逻辑没有被扩展路由覆盖
- 第二阶段已增加扩展适配器注册表，以及把流式识别和文字翻译适配到现有分段接口的桥接层
- 第三阶段已增加 `.pocketoscx` 包的 ZIP 结构、路径安全、清单和 SHA-256 校验器，以及独立服务的消息常量，尚未接入系统 APK 安装器
- 第五阶段的清单和索引 JSON Schema，以及本地索引条目模型已经建立，尚未连接远程索引仓库

当前还没有接入外部 APK、`.pocketoscx` 导入、真实云端适配器或局域网扩展服务。扩展中心会明确显示这些能力处于后续阶段，避免用户误以为已经可以安装或调用未知扩展。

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
  "apiVersion": 1,
  "capabilities": ["speech_recognition", "translation"],
  "runtime": ["cloud", "offline", "lan"],
  "languages": ["zh-CN", "en-US"],
  "minAppVersion": "0.6.8",
  "license": "MIT"
}
```

导入时检查包结构、路径安全、API 版本、清单一致性、文件大小、SHA-256、APK 清单、ABI、16 KiB 对齐和扩展服务声明。扩展拥有的模型和运行库由扩展自己管理，删除扩展时一并清理。

## 索引仓库

扩展目录与主程序分开管理。推荐建立 `PocketOSC-extension-index` 仓库，只保存静态索引、Schema、提交规范和校验工作流，不把所有扩展源码复制到索引仓库。

```text
PocketOSC-extension-index/
├─ index.json
├─ channels/stable.json
├─ channels/experimental.json
├─ channels/archived.json
├─ blocked.json
├─ schema/extension-manifest.schema.json
└─ docs/submission.zh-CN.md
```

应用读取静态 JSON 并缓存结果。应用不逐项调用 GitHub REST API。索引中的下载地址可以指向 GitHub、GitLab、对象存储、自建服务器或其他 HTTPS 地址。

索引分为 stable、experimental 和 archived。定时检查发现失效地址时只创建 Issue 或标记待复核，不自动删除或替换条目。

## 路由和持久化

官方路由和扩展路由使用不同的偏好键。

```text
officialSpeechRoute
officialTranslationRoute
extensionSpeechRoute
extensionTranslationRoute
```

识别和翻译可以分别选择扩展。扩展不可用时保留选择并显示不可用状态，等待用户明确切换。扩展不会自动降级到付费在线服务。

## GitHub Actions

索引仓库必须启用以下自动检查。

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

完整计划分为五个阶段。阶段一和阶段二的基础代码已经开始落地，阶段三至阶段五会在适配器协议稳定后继续实现。

### 阶段一，基础接口和路由

- 新增扩展领域模型和 API 版本
- 新增独立扩展路由状态
- 增加扩展中心入口和空状态页面
- 为官方 `Recognizer` 和 `Translator` 保留现有调用路径
- 增加单元测试和持久化测试

### 阶段二，内置适配器验证

- 接入第一批云端语音识别适配器
- 接入第一批本机离线识别适配器
- 接入文字翻译适配器
- 完成 partial、final、取消和超时处理
- 复用 16 kHz PCM16LE 音频帧标准

### 阶段三，独立扩展服务

- 定义扩展 APK 服务和本地通信协议
- 增加 `.pocketoscx` 导入、安装、删除和更新
- 扩展在独立进程中运行
- 增加扩展资源和模型清理

### 阶段四，局域网扩展

- 增加独立扩展服务发现类型
- 支持局域网识别和翻译扩展
- 增加音频分帧、partial、final、取消和保活
- 与现有官方局域网模型保持独立路由和独立页面

### 阶段五，索引仓库和发布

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
