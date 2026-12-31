package io.pocketosc.i18n

internal fun StatusMessages.voiceMessages() {
    text("设置或授权已变化，请刷新后重新确认。", "Settings or permissions changed. Refresh and confirm again.",
        "設定または権限が変わりました。更新してもう一度確認してください。", "설정 또는 권한이 변경되었습니다. 새로고침하고 다시 확인하세요.")
    text("请使用 HTTPS 或本机回环地址，并在应用的网页控制中授权。", "Use HTTPS or loopback and grant access in Web control in the app.",
        "HTTPS またはループバックを使い、アプリのウェブ操作で許可してください。", "HTTPS 또는 루프백을 사용하고 앱의 웹 제어에서 권한을 허용하세요.")
    text("扩展请求失败。请检查扩展账号、模型或局域网连接。", "Extension request failed. Check the extension account, model or LAN connection.",
        "拡張機能の処理に失敗しました。アカウント、モデル、LAN 接続を確認してください。", "확장 요청에 실패했습니다. 확장 계정, 모델 또는 LAN 연결을 확인하세요.")
    text("扩展识别中…", "Transcribing with the extension…", "拡張機能で音声認識中…", "확장에서 음성 인식 중…")
    text("扩展翻译中…", "Translating with the extension…", "拡張機能で翻訳中…", "확장에서 번역 중…")
    text("局域网翻译中…", "Translating on the LAN device…", "LAN 端末で翻訳中…", "LAN 기기에서 번역 중…")
    text("局域网模型已断开，请重新连接或选择其他模型。", "LAN model disconnected. Reconnect or choose another model.",
        "LAN モデルが切断されました。再接続するか別のモデルを選んでください。", "LAN 모델 연결이 끊겼습니다. 다시 연결하거나 다른 모델을 선택하세요.")
    text("局域网模型处理失败，请检查共享设备。", "LAN inference failed. Check the sharing device.",
        "LAN モデルでの処理に失敗しました。共有端末を確認してください。", "LAN 모델 처리 실패. 공유 기기를 확인하세요.")
    text("请先在「识别与翻译服务」中切回本机模型。", "Choose a local model in Speech and translation first.", "「音声認識と翻訳サービス」で端末のモデルに切り替えてください。", "먼저 음성 인식 및 번역 서비스에서 기기 내 모델로 전환하세요.")
    text("翻译尚未就绪，请检查翻译服务和模型。", "Translation is not ready. Check the translation service and model.", "翻訳の準備ができていません。翻訳サービスとモデルを確認してください。", "번역이 준비되지 않았습니다. 번역 서비스와 모델을 확인하세요.")
    text("请检查网页授权及所选的识别和翻译服务。", "Check web access and the selected speech and translation services.", "ウェブ操作の権限と、選択した音声認識と翻訳サービスを確認してください。", "웹 제어 권한과 선택한 음성 인식 및 번역 서비스를 확인하세요.")
    text("请在应用的网页控制中允许管理模型和扩展。", "Allow model and extension management in Web control in the app.", "アプリのウェブ操作でモデルと拡張機能の管理を許可してください。", "앱의 웹 제어에서 모델 및 확장 관리를 허용하세요.")
    text("模型或运行设备不可用，请检查下载与使用状态。", "The model or device is unavailable. Check downloads and active tasks.", "モデルや実行デバイスが利用できません。ダウンロードと使用状況を確認してください。", "모델 또는 실행 장치를 사용할 수 없습니다. 다운로드와 실행 상태를 확인하세요.")
    text("在线服务认证失败，请检查密钥、区域和权限。", "Online authentication failed. Check your key, region and permissions.", "オンライン認証に失敗しました。キー、リージョン、権限を確認してください。", "인증에 실패했습니다. 키, 리전, 권한을 확인하세요.")
    text("在线服务计费受限，请检查账单、余额和消费上限。", "Billing limit reached. Check your bill, credit balance and spending caps.",
        "オンラインサービスの課金が制限されました。請求状況、残高、利用金額の上限を確認してください。", "온라인 서비스 결제가 제한되었습니다. 청구 내역, 잔액 및 지출 한도를 확인하세요.")
    text("在线请求格式不匹配，请检查模型 ID 和接口类型。", "Invalid request format. Check the model ID and API type.",
        "リクエストの形式が正しくありません。モデル ID と API の種類を確認してください。", "요청 형식이 올바르지 않습니다. 모델 ID와 API 유형을 확인하세요.")
    text("语音识别请求被拒绝（HTTP #）。请检查音频格式和识别接口。",
        "Speech recognition request rejected (HTTP #). Check the audio format and speech API.",
        "音声認識のリクエストが拒否されました（HTTP #）。音声形式と認識 API を確認してください。",
        "음성 인식 요청이 거부됐어요(HTTP #). 오디오 형식과 음성 인식 API를 확인하세요.")
    text("文字翻译请求被拒绝（HTTP #）。请检查翻译模型和目标语言。",
        "Translation request rejected (HTTP #). Check the translation model and target language.",
        "翻訳のリクエストが拒否されました（HTTP #）。翻訳モデルと翻訳先の言語を確認してください。",
        "번역 요청이 거부됐어요(HTTP #). 번역 모델과 대상 언어를 확인하세요.")
    text("找不到语音识别接口或模型（HTTP #）。请核对识别模型 ID。",
        "Speech API or model not found (HTTP #). Check the speech model ID.",
        "音声認識 API またはモデルが見つかりません（HTTP #）。認識モデル ID を確認してください。",
        "음성 인식 API 또는 모델을 찾을 수 없어요(HTTP #). 음성 인식 모델 ID를 확인하세요.")
    text("找不到文字翻译接口或模型（HTTP #）。请核对翻译模型 ID。",
        "Translation API or model not found (HTTP #). Check the translation model ID.",
        "翻訳 API またはモデルが見つかりません（HTTP #）。翻訳モデル ID を確認してください。",
        "번역 API 또는 모델을 찾을 수 없어요(HTTP #). 번역 모델 ID를 확인하세요.")
    text("请检查语音识别模型 ID，并选用同步识别接口。", "Check the speech model ID and use a synchronous speech API.",
        "音声認識モデル ID を確認し、同期認識 API を選んでください。", "음성 인식 모델 ID를 확인하고 동기식 인식 API를 선택하세요.")
    text("在线请求过大，请缩短文字或语音片段。", "The request is too large. Shorten the text or audio clip.",
        "リクエストが大きすぎます。文章や音声を短くしてください。", "요청이 너무 큽니다. 텍스트나 오디오 길이를 줄이세요.")
    text("在线请求过于频繁或超出配额，请稍后重试。", "Rate limit or quota reached. Try again later.",
        "リクエスト頻度または利用枠の上限に達しました。しばらくしてからお試しください。", "요청 빈도 또는 할당량 한도에 도달했습니다. 잠시 후 다시 시도하세요.")
    text("无法确认在线服务地址，请检查域名和证书。", "Could not verify the service. Check its domain and certificate.",
        "サービスのアドレスを確認できません。ドメインと証明書を確認してください。", "서비스 주소를 확인할 수 없습니다. 도메인과 인증서를 확인하세요.")
    text("服务商拒绝了请求，请检查模型权限和内容限制。", "Request declined. Check model access and content restrictions.",
        "リクエストが拒否されました。モデルの権限とコンテンツ制限を確認してください。", "요청이 거부되었습니다. 모델 권한과 콘텐츠 제한을 확인하세요.")
    text("在线服务连接失败或超时，请稍后重试。", "The service is unreachable or timed out. Try again later.", "接続できないか、時間切れになりました。後でお試しください。", "온라인 연결에 실패했거나 시간 초과되었습니다. 나중에 다시 시도하세요.")
    text("在线服务连接不稳，正在重试…", "Connection interrupted. Retrying…",
        "接続が不安定です。再試行中…", "연결이 불안정해요. 다시 시도 중…")
    text("在线服务暂时不可用，已跳过这句。继续聆听。", "Service unavailable. Skipped this phrase. Still listening.",
        "接続できないため、この文をスキップしました。録音は続いています。", "서비스에 연결할 수 없어 이 문장을 건너뛰었어요. 계속 듣고 있어요.")
    text("找不到在线模型，请检查接口与模型 ID。", "Online model unavailable. Check the API and model ID.", "オンラインモデルが見つかりません。API とモデル ID を確認してください。", "온라인 모델을 찾을 수 없습니다. API와 모델 ID를 확인하세요.")
    text("在线服务返回异常，已停止请求。请检查地址和接口。", "Invalid service response. Requests stopped. Check the URL and API.", "応答が正しくないためリクエストを停止しました。URL と API を確認してください。", "응답이 올바르지 않아 요청을 중지했습니다. 주소와 API를 확인하세요.")
    text("云端语音识别中…", "Transcribing online…", "オンラインで音声認識中…", "온라인 음성 인식 중…")
    text("云端翻译中…", "Translating online…", "オンラインで翻訳中…", "온라인 번역 중…")
    text("在线翻译或排版失败，未发送。", "Online translation or formatting failed. Nothing was sent.",
        "オンライン翻訳または整形に失敗しました。送信していません。", "온라인 번역 또는 서식 지정에 실패해 보내지 않았어요.")
    text("此设备没有匹配的 QNN 语音识别模型。", "No QNN speech model matches this chip.", "このチップに対応する QNN 音声モデルがありません。", "일치하는 QNN 음성 모델이 없습니다.")
    text("语音识别", "Speech recognition", "音声認識", "음성 인식")
    text("文字翻译", "Text translation", "テキスト翻訳", "텍스트 번역")
    text("语音 → 文字 → 翻译", "Speech → text → translation", "音声 → テキスト → 翻訳", "음성 → 텍스트 → 번역")
    text("说的已是目标语言。开启「显示原文」可发送同语种字幕。",
        "You're speaking the target language. Enable Show original for same-language captions.",
        "選択した言語で話しています。「原文を表示」をオンにすると同じ言語の字幕を送れます。",
        "이미 대상 언어로 말하고 있어요. 같은 언어의 자막을 보내려면 원문 표시를 켜 주세요.")
    text("没有生成有效译文，本段未发送。", "No usable translation. This segment wasn't sent.",
        "有効な訳文が得られなかったため、この部分は送信していません。", "유효한 번역이 없어 이 구간을 보내지 않았어요.")
    text("部分语种未生成译文。", "Translation failed for some languages.", "一部の言語で翻訳に失敗しました。", "일부 언어의 번역에 실패했어요.")
    text("译文包含无法排版的字符，本段未发送。", "Can't format the translation. This segment wasn't sent.",
        "訳文に表示できない文字があるため、この部分は送信していません。", "번역에 표시할 수 없는 문자가 있어 이 구간을 보내지 않았어요.")
    text("麦克风不可用。请检查权限、系统麦克风开关或其他正在录音的应用。",
        "Microphone unavailable. Check permission, system mic access and other recording apps.",
        "マイクを利用できません。権限、システムのマイク設定、他の録音アプリを確認してください。",
        "마이크를 사용할 수 없어요. 권한, 시스템의 마이크 설정, 다른 녹음 앱을 확인해 주세요.")
    text("说话时间太短。请长按按钮说完一句，再松开。", "Too short. Hold the button until you finish speaking.",
        "録音が短すぎます。話し終わるまでボタンを押し続けてください。", "녹음이 너무 짧아요. 말이 끝날 때까지 버튼을 눌러 주세요.")
    text("没有听清声音。请靠近麦克风再试一次。", "Couldn't hear you. Move closer to the mic and try again.",
        "音声を聞き取れませんでした。マイクに近づいてもう一度お試しください。", "소리가 잘 들리지 않아요. 마이크에 가까이 대고 다시 시도해 주세요.")
    text("未能识别清楚，或离线识别超时。试一段较短、清晰的话。", "Recognition was unclear or timed out. Try a shorter, clearer phrase.",
        "音声が不明瞭か、認識がタイムアウトしました。短くはっきりと話してください。", "인식이 불분명하거나 시간이 초과됐어요. 짧고 또렷하게 말해 주세요.")
    text("已滚动，仅保留最近的语音文字。", "Keeping the latest speech as you continue.",
        "最新の発話を残してスクロールしました。", "계속 말하면 최근 음성만 남아요.")
    text("部分语音未能识别，已暂停公开更新。松手后请检查草稿。", "Some speech was missed. Live updates paused. Check your draft on release.",
        "一部を認識できず、ライブ更新を停止しました。離して下書きを確認してください。", "일부 음성을 인식하지 못해 실시간 공개를 멈췄어요. 손을 떼고 초안을 확인해 주세요.")
    text("离线语音识别未完成，请检查模型状态后重试。", "Speech recognition didn't finish. Check the model and try again.",
        "音声認識が完了しませんでした。モデルの状態を確認して再試行してください。", "음성 인식을 완료하지 못했어요. 모델 상태를 확인하고 다시 시도해 주세요.")
    text("录音已中断或输入设备已变化，请重新启动。", "Recording stopped or the input device changed. Start again.",
        "録音が中断したか入力機器が変わりました。もう一度開始してください。", "녹음이 중단됐거나 입력 기기가 바뀌었어요. 다시 시작해 주세요.")
    text("手机麦克风不可用，请检查权限和系统麦克风开关。", "Phone mic unavailable. Check permission and system mic access.",
        "スマートフォンのマイクを利用できません。権限とシステム設定を確認してください。", "휴대폰 마이크를 사용할 수 없어요. 권한과 시스템 마이크 설정을 확인해 주세요.")
    text("已跳过积压的语音，继续聆听。", "Skipped delayed audio. Still listening.",
        "処理が遅れた音声をスキップしました。録音は続いています。", "밀린 음성을 건너뛰었어요. 계속 듣고 있어요.")
    text("识别文字包含过长的单个字符，本句未发送。", "A recognized character was too long. This sentence wasn't sent.",
        "認識結果に長すぎる文字が含まれるため、この文は送信していません。", "인식된 글자 하나가 너무 길어 이 문장을 보내지 않았어요.")
    text("正在离线识别…", "Transcribing offline…", "オフラインで音声認識中…", "오프라인 음성 인식 중…")
    text("未识别出语音，或识别超时。", "No speech recognized or recognition timed out.",
        "音声を認識できなかったか、時間切れになりました。", "음성을 인식하지 못했거나 시간이 초과됐어요.")
    text("等待下一句…", "Waiting for the next phrase…", "次の発話を待っています…", "다음 문구 대기 중…")
    text("没有识别出有效文字。", "No speech recognized.", "音声を認識できませんでした。", "음성을 인식하지 못했어요.")
    text("正在按上下文复译…", "Refining with context…", "文脈に合わせて再翻訳中…", "문맥에 맞게 다시 번역 중…")
    text("正在离线翻译…", "Translating offline…", "オフラインで翻訳中…", "오프라인 번역 중…")
    text("正在启动手机麦克风…", "Starting the phone mic…", "スマートフォンのマイクを起動中…", "휴대폰 마이크 시작 중…")

    text("目标与手机不在同一可用的 Wi-Fi 或以太网子网。", "The target and phone must share a Wi-Fi or Ethernet subnet.",
        "送信先と端末を同じ Wi-Fi または有線 LAN のサブネットに接続してください。", "대상과 휴대폰을 같은 Wi-Fi 또는 이더넷 서브넷에 연결해 주세요.")
    text("已选游戏设备已离线或地址已变化，请重新开启头顶字幕。", "The game device went offline or changed address. Restart overhead captions.",
        "ゲーム端末の接続が切れたか、アドレスが変わりました。頭上字幕を再開してください。", "게임 기기 연결이 끊겼거나 주소가 바뀌었어요. 머리 위 자막을 다시 시작해 주세요.")
    text("局域网连接已断开，请重新检查。", "Local network disconnected. Check the connection.",
        "LAN 接続が切れました。接続を確認してください。", "로컬 네트워크 연결이 끊겼어요. 연결을 확인해 주세요.")
    text("手机局域网地址已变化，请重新检查。", "The phone's local address changed. Check the connection.",
        "端末の LAN アドレスが変わりました。接続を確認してください。", "휴대폰의 로컬 주소가 바뀌었어요. 연결을 확인해 주세요.")
    text("已失去局域网权限，录音已停止。", "Local network permission lost. Recording stopped.",
        "LAN の権限が失われたため録音を停止しました。", "로컬 네트워크 권한이 없어 녹음을 중지했어요.")
    text("请结束当前发送、实时显示或测速，并确认 VRChat 目标后重试。",
        "Finish sending, live display or benchmarking, then check the VRChat target and try again.",
        "送信、ライブ表示、速度テストを終了し、VRChat の送信先を確認して再試行してください。",
        "전송, 실시간 표시 또는 성능 테스트를 마친 뒤 VRChat 대상을 확인하고 다시 시도해 주세요.")
    text("无法开始录音，请检查录音和局域网权限，以及识别和翻译是否可用。",
        "Can't record. Check mic and local network permissions and make sure recognition and translation are available.",
        "録音できません。マイクと LAN の権限を確認し、音声認識と翻訳が利用可能か確認してください。",
        "녹음을 시작할 수 없어요. 마이크와 로컬 네트워크 권한을 확인하고 음성 인식과 번역을 사용할 수 있는지 확인해 주세요.")
    text("发往 VRChat 的 OSC 消息失败，已停止翻译。请检查连接后重试。",
        "Couldn't send OSC to VRChat. Translation stopped. Check the connection and try again.",
        "VRChat への OSC 送信に失敗し、翻訳を停止しました。接続を確認して再試行してください。",
        "VRChat으로 OSC 전송에 실패해 번역을 중지했어요. 연결을 확인하고 다시 시도해 주세요.")
    text("正在启动麦克风服务…", "Starting mic service…", "マイクサービスを起動中…", "마이크 서비스 시작 중…")
    text("麦克风服务未能启动。", "Mic service failed to start.", "マイクサービスを起動できませんでした。", "마이크 서비스를 시작하지 못했어요.")
    text("无法启动麦克风服务，请在手机前台重新开启。", "Couldn't start the mic service. Open the phone app and try again.",
        "マイクサービスを開始できません。端末でアプリを開いて再試行してください。", "마이크 서비스를 시작할 수 없어요. 휴대폰에서 앱을 열고 다시 시도해 주세요.")
    text("无法启动麦克风后台服务，请在手机前台检查权限后重试。", "Couldn't start the mic service. Open the phone app, check permissions and try again.",
        "マイクサービスを開始できません。端末でアプリを開いて権限を確認し、再試行してください。", "마이크 서비스를 시작할 수 없어요. 휴대폰에서 앱을 열고 권한을 확인한 뒤 다시 시도해 주세요.")
}
