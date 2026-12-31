# PocketOSC 在线翻译与语音识别

[使用指南](../README.zh-CN.md) · [聊天与字幕](translation.zh-CN.md) · [离线模型管理](components.zh-CN.md)

默认使用手机上的离线模型。打开账号页面或只保存密钥，都不会上传聊天内容或录音。使用在线模型需要自己的服务商 API 账号、可用额度和相应的模型权限。

**只希望语音留在手机上时，请保持语音识别为本机模型。** 如果同时启用在线文字翻译，识别出的文字仍会交给翻译服务商。需要全部留在本机时，两项都选本机模型。

普通页面可以截图、录屏和投屏，分享时请留意草稿和聊天内容。编辑账号时，PocketOSC 仅对编辑窗口开启 Android 截屏保护。返回账号列表后恢复普通显示。离线性能测试只使用本机模型，即使日常已选在线账号，也不会调用该账号。

## 从手机添加账号

1. 在手机打开 **在线服务账号**，选择服务商。已保存的账号会排在前面。百炼的北京和新加坡是两个独立配置。
2. 核对 API 基础地址。从服务商控制台生成或复制密钥，只粘贴到 **API 密钥** 栏，去掉 `Bearer` 前缀和多余空格。请使用可信的输入法。无需通过 PocketOSC 登录服务商网页，局域网网页控制端也不能读写密钥。需要在浏览器使用时，在应用的 **网页控制** 中为本次连接开启 **允许在线服务和局域网共享**。用 HTTPS 或同机回环地址连接后，可在网页 **设置 → 识别与翻译服务** 分别选用已配置的服务。浏览器收音还需单独允许浏览器麦克风。
3. 可手填模型 ID，或点 **检查连接并获取模型**。百炼、硅基流动和 OpenRouter 的 **获取翻译模型** 与 **获取语音模型** 分开查询，每次只获取所选目录。查询会携带密钥，不发送文字或语音。可在列表中搜索模型 ID。
4. 至少配置一项功能，再点右上角 **保存**。返回后，为要使用的功能选择账号并确认发送范围。语音和翻译可分别使用不同服务商或本机模型。重启应用后保留两项选择。录音、字幕、聊天翻译和实时显示都要重新手动开启。修改账号或删除密钥时，使用该账号的任务会切回本机，其他账号的选择保持不变。要停用两项在线处理，点 **全部切回本机**。
5. 更新密钥时重新输入。只更改模型名可以将密钥栏留空。更换域名、端口或 API 路径后需重新输入密钥。一个自定义配置仅保存一套地址和密钥，保存新配置会替换旧配置。

账号页会按用途筛选已知模型。共用目录的服务只查询一次，分别列出文字模型和已知的同步语音模型。保存和实际发送前都会核对已知的任务冲突。自定义服务由你指定接口和 ID，专属部署可以手填。更新后不会改写已保存的账号。如果旧账号中某个模型不合用，另一项配置仍可使用。

目录仍可能包含用途未知的模型，也可能缺少专属部署。查询成功只表示目录接口有响应。部分目录无需认证，**不保证密钥有效、模型可调用或余额充足**。如果目录接口不可用，先按下表和服务商控制台核对 API 地址与模型 ID，不要反复提交真实录音或私密消息来试错。

**硅基流动的免费模型**适用于已开通相应权限的账号。请在服务商的模型广场分别检查识别和翻译的价格、是否需要实名认证以及限流规则。预填模型和查询结果都不保证免费。详见[硅基流动的免费模型与限流规则](https://docs.siliconflow.cn/docs/userguide/faqs/rate-limit-and-upgradation)。

## 哪些内容会发给服务商

| 操作 | 在线请求 |
| --- | --- |
| 只查看或保存账号 | 无 |
| 手动获取模型 | 使用当前输入或该地址已保存的密钥请求模型目录，不附带消息和语音 |
| 在线文字翻译 | 发送待翻译的文本和目标语言要求。不会附加设备监控读数或心率、聊天历史或其他草稿作为上下文 |
| 在线语音识别 | 将当前片段编码为 16 kHz 单声道 PCM16 WAV，按服务接口通过表单或 Base64 发送。不会附加位置、相机画面或整段聊天记录 |
| 字幕与实时显示 | 持续说话会分段处理，每个目标语言会分别翻译。在线语音识别仅提交已确定的片段。字幕使用在线翻译时不会在停顿后再提交整句复译。即使最终没有公开发送，已发出的在线请求仍可能计费 |

**开启头顶字幕后，游戏中静音不会停止手机收音。** 如果使用在线识别，手机旁其他人的话也可能传给服务商。启用[仅在 VRChat 开麦时识别](translation.zh-CN.md#仅在-vrchat-开麦时识别)后，只提交已确认开麦时的片段。关麦前已确认的最后一句即使还没识别完，也会继续识别、翻译和发送。点 **停止翻译** 才会取消未发送的字幕。私下交谈前请停止翻译。

取消请求会尝试断开连接，已经传出的内容无法撤回。服务商也能看到请求的来源 IP。部分平台可能按最低时长、输入或输出量计费。以 [Groq 的音频规则](https://console.groq.com/docs/speech-to-text) 为例，短片段也可能按每次请求的最低时长收费。聚合平台还可能把内容转交实际运行模型的供应商，请先核对数据留存、处理地区和费用。

## 连接中断和提示音

在线识别或翻译遇到连接失败、超时或服务端错误时，设备会轻响一声。音量跟随媒体音量，同一项服务连续出错时不会一直响。提示音只在本机播放。没有识别到语音、手动取消或正常停止都不会触发提示音。

- 在剩余时间内，应用只向原服务重试失败的语音片段或目标语言，最多再试两次。**即使上次的响应没有到达，每次请求也可能单独计费。** 已成功的语言和已发给游戏的消息不会因重试而重发。
- 服务端明确禁止重试、要求的等待时间超出本句时限，或已收到 HTTP 200 后读取结果超时，应用会放弃重发本次请求。关闭已完成的连接不会占用字幕剩余时间。
- 头顶字幕继续收音。识别、翻译和发送第一页字幕共用约 12 秒，过期或重试后仍失败就跳过，下一句自动继续。多语翻译可显示已完成的语种。点 **停止翻译** 可以取消待处理的请求。
- 百炼同步识别明确返回音频为空或时长不合要求时，字幕会跳过该片段并继续收音，不重试该片段。其他请求参数或模型错误仍会停止字幕。提示中的 **语音识别** 或 **文字翻译** 和 HTTP 状态码可帮助定位问题。字幕停止时会清空识别文字，仅凭没有看到原文无法判断失败发生在哪一步。
- 键盘实时显示会继续处理下一次编辑。长按听写遇到缺失片段时，松手后请核对已识别的草稿，应用会暂停这次自动发布。
- 密钥、证书、余额、限流等错误不会自动重试。此时字幕会停止，请按提示处理后重新开启。应用不会自动换账号或切到其他服务商。

## 平台、模型和接口

下表是应用提供的预填值及所依据的公开文档。服务商会调整模型、地区和权限。文末提供合成样本供本地验证，未逐个平台使用真实账号调用。

| 手机预设 | 文字翻译模型 | 语音识别 | 官方接口说明 |
| --- | --- | --- | --- |
| 阿里云百炼 · 北京 / 新加坡 | `qwen-flash` | `qwen3-asr-flash`，Chat Completions 中的 `input_audio` | [文字](https://help.aliyun.com/zh/model-studio/compatibility-of-openai-with-dashscope) · [北京语音](https://help.aliyun.com/zh/model-studio/qwen-asr-api-reference) · [新加坡语音](https://www.alibabacloud.com/help/en/model-studio/qwen-asr-api-reference) · [目录](https://help.aliyun.com/zh/model-studio/list-models) |
| 硅基流动 | `deepseek-ai/DeepSeek-V4-Flash` | `FunAudioLLM/SenseVoiceSmall`，表单 | [文字](https://docs.siliconflow.cn/cn/api-reference/chat-completions/chat-completions) · [语音](https://docs.siliconflow.cn/docs/api/audio-transcriptions-post) · [目录](https://docs.siliconflow.cn/docs/api/models-get) |
| OpenAI | `gpt-5.4-mini` | `gpt-transcribe`，表单 | [文字](https://developers.openai.com/api/docs/models/gpt-5.4-mini) · [语音](https://developers.openai.com/api/docs/guides/speech-to-text) · [目录](https://developers.openai.com/api/reference/resources/models/methods/list) |
| DeepSeek | `deepseek-flash` | 固定 `/v1/tools/asr`，只提交音频文件 | [文字](https://api-docs.deepseek.com/) · [语音](https://api-docs.deepseek.com/guides/asr/) · [目录](https://api-docs.deepseek.com/api/list-models) |
| Moonshot · Kimi | `kimi-k3.1-pro` | 该预设仅提供文字翻译 | [文字](https://platform.moonshot.cn/docs/guide/start-using-kimi-api) · [思考模式](https://platform.moonshot.cn/docs/guide/use-thinking-models) · [目录](https://platform.moonshot.cn/docs/api/list-models) |
| 智谱开放平台 | `glm-4.7-flash` | `glm-asr-2512`，表单 | [模型说明](https://docs.bigmodel.cn/cn/guide/start/model-overview) · [语音](https://docs.bigmodel.cn/cn/guide/models/sound-and-video/glm-asr-2512)。目录接口不可用时请手填 ID |
| Groq | `openai/gpt-oss-120b` | `whisper-large-v3-turbo`，表单 | [文字](https://console.groq.com/docs/quickstart) · [语音](https://console.groq.com/docs/speech-to-text) · [目录](https://console.groq.com/docs/models) |
| OpenRouter | `openai/gpt-5.4-mini` | `openai/whisper-large-v3`，JSON Base64 | [文字](https://openrouter.ai/docs/quickstart) · [语音与转写目录](https://openrouter.ai/docs/guides/overview/multimodal/stt) · [文字目录](https://openrouter.ai/docs/api-reference/list-available-models) |

### 选择可用的模型

- [Groq 下线公告](https://console.groq.com/docs/deprecations)列明，免费和开发者账号自 2026 年 8 月 16 日起不能使用 `llama-3.3-70b-versatile`。有相应承诺消费合同的企业账号不受影响。旧账号仍保留原选择，如需更改请核对费用后保存并重新选择服务。
- OpenAI 识别走[文件转写接口](https://developers.openai.com/api/docs/guides/transcription)，请使用 `gpt-transcribe` 等支持该接口的模型。`gpt-live-transcribe` 使用实时连接。翻译需要支持 Chat Completions。请按[更新公告](https://developers.openai.com/api/docs/deprecations)核对旧模型的可用时间。
- [OpenRouter](https://openrouter.ai/docs/api_reference/models) 的文字目录按 Chat Completions 接口筛选，排除异步批处理。转写目录遵循聚合平台自己的语音接口。以 `~` 开头的 [latest 别名](https://openrouter.ai/docs/quickstart)会跟随平台更新。需要固定型号时请使用对应的具体模型 ID。
- 硅基流动的 SenseVoice 若返回已知的语言、情绪或声音标签，处理时会移除这些标签。只剩标签的片段按无语音处理。
- [智谱 GLM](https://docs.bigmodel.cn/cn/guide/capabilities/thinking-mode) 会按所选模型使用允许的思考参数。支持关闭时优先关闭，部分强制思考的型号使用较低的思考强度。服务端仍可能超过字幕时限。

### 百炼的听写与字幕

应用内按住听写和自动字幕共用当前选择的识别模型。聊天翻译和字幕翻译也共用当前翻译模型，目标语言分别设置。听写可先编辑草稿，字幕按停顿分句并自动发送。若说中文且只选中文，识别结果标明中文时会跳过翻译。要发送同语种字幕，请开启 **显示原文**。

在百炼预设中填写同步识别模型 ID，应用按 ID 选择同一域名下的接口，无需另改账号地址。

- [Qwen-Audio-ASR](https://help.aliyun.com/zh/model-studio/qwen-audio-asr-http-api) 的 `qwen-audio-3.1-asr-flash`、`qwen-audio-3.0-asr-flash` 和 `qwen-audio-4-asr` 使用百炼原生 HTTP 接口。
- [Qwen3-ASR](https://help.aliyun.com/zh/model-studio/qwen-asr-api-reference) 的 `qwen3-asr-flash` 使用 OpenAI 兼容接口。请勿选择带 `-filetrans`、`-realtime`、`-streaming` 或 `-message` 的其他模式。各地域可用的模型以控制台为准。

翻译可填写专用模型 `qwen-mt-flash`、`qwen-mt-plus` 或 `qwen-mt-lite`。这三种模型使用 [Qwen-MT 专用参数](https://help.aliyun.com/zh/model-studio/qwen-mt-api)，只传一条待译文字和自动识别源语言、指定目标语言的要求。

百炼优先使用控制台列出的同区域业务空间专属地址。北京为 `https://<WorkspaceId>.cn-beijing.maas.aliyuncs.com/compatible-mode/v1`，新加坡为 `https://<WorkspaceId>.ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1`，请用真实的业务空间 ID 替换占位符。共用域名可点地址栏旁的恢复按钮取回。注意密钥的归属区域。此处使用同步语音识别，不能填写异步文件转写、实时 WebSocket 或语音合成模型。

## 自定义 HTTPS 服务

填写完整 API 基础地址，例如 `https://api.example/v1`。版本号和代理路径需要服务商明确提供。不要把密钥、查询参数、锚点或具体接口写入地址，也不要使用 HTTP、自签且系统不信任的证书或跳转链接。应用不会跟随重定向。只有确认信任这个域名和路径后再输入密钥。

| 功能 | 相对基础地址的接口 | 约定 |
| --- | --- | --- |
| 模型目录 | `GET /models` | 返回 `data[].id`，手填 ID 时可不支持目录 |
| 文字翻译 | `POST /chat/completions` | 接受 `model` 与 `messages`。需要非流式响应的 `choices[0].message.content` |
| 语音 · Transcriptions | `POST /audio/transcriptions` | `multipart/form-data`，含 `model`、`file`，返回 `text` |
| 语音 · Qwen-ASR | `POST /chat/completions` | `input_audio.data` 传 WAV 的 Base64 Data URL，返回 `choices[0].message.content` |

所有请求均通过 HTTPS 的 `Authorization: Bearer` 请求头认证。语音选 **不使用** 时只配置翻译。仅支持 Responses API、服务商专用签名、部署参数写在查询字符串中或必须流式输出的服务需要相应协议适配。自定义服务不会自动套用 DeepSeek 或 OpenRouter 的专用音频格式。

## 密钥管理与排查

- 各平台持有独立的 Android Keystore 加密密钥。API 密钥加密保存在应用私有空间，并与平台及规范化地址绑定。保存后不能在 PocketOSC 中重新查看。手机上的 **删除密钥** 会保留地址和模型名，同时删除该平台的加密记录和密钥别名。要彻底停用服务商凭据，还需前往服务商控制台撤销。
- 认证被拒时，检查地区、密钥类型、模型授权和余额。若出现证书或重定向提示，核对服务商给出的最终 HTTPS 地址和手机时间。不要为排错关闭证书验证或粘贴密钥到聊天框。
- 返回内容截断、拒答、只包含推理字段或夹有推理标记时，应用会丢弃异常结果。请选支持非流式 Chat Completions、响应及时的文本模型。识别接口未返回可靠语种时，应用无法保证自动跳过同语种翻译。
- 请求格式不匹配时，请检查接口类型与模型 ID。认证失败先核对密钥、地域和模型权限。提示计费受限时请核对账单、余额、项目和密钥消费上限。遇到限流请等待，或减少字幕的目标语言数量。
- 相同的 HTTP 状态在各平台含义可能不同。[智谱](https://docs.bigmodel.cn/cn/api/api-code)、[OpenAI](https://developers.openai.com/api/docs/guides/error-codes) 和 [Kimi](https://platform.kimi.com/docs/api/errors) 的 429 也可能是欠费或额度用尽。应用按服务商、状态码和已知错误字段区分原因。提示中不显示密钥、原始服务端错误或音频。

[账号和接口定义](../app/src/main/kotlin/io/pocketosc/online/OnlineProfile.kt) · [合成协议样本](../app/src/test/kotlin/io/pocketosc/online/OnlineProtocolTest.kt) · [模拟 HTTPS 检查](../app/src/test/kotlin/io/pocketosc/online/OnlineHttpTest.kt) · [本地密钥隔离检查](../app/src/test/kotlin/io/pocketosc/online/OnlineVaultTest.kt)
