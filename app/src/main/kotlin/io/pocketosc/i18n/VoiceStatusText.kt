package io.pocketosc.i18n

internal fun StatusMessages.voiceMessages() {
    text("语音识别", "Speech recognition", "音声認識", "음성 인식")
    text("文字翻译", "Text translation", "テキスト翻訳", "텍스트 번역")
    text("语音 → 文字 → 翻译", "Speech → text → translation", "音声 → テキスト → 翻訳", "음성 → 텍스트 → 번역")
    text("等待游戏回传", "Waiting for game status", "ゲームの応答待ち", "게임 상태 대기 중")
    text("OSC 事件", "OSC events", "OSC イベント", "OSC 이벤트")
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
    text("已识别前 # 秒。", "Transcribed the first # seconds.", "最初の # 秒を文字にしました。", "처음 #초를 텍스트로 변환했어요.")
    text("离线语音识别未完成，请检查模型状态后重试。", "Speech recognition didn't finish. Check the model and try again.",
        "音声認識が完了しませんでした。モデルの状態を確認して再試行してください。", "음성 인식을 완료하지 못했어요. 모델 상태를 확인하고 다시 시도해 주세요.")
    text("录音已中断或输入设备已变化，请重新启动。", "Recording stopped or the input device changed. Start again.",
        "録音が中断したか入力機器が変わりました。もう一度開始してください。", "녹음이 중단됐거나 입력 기기가 바뀌었어요. 다시 시작해 주세요.")
    text("手机麦克风不可用，请检查权限和系统麦克风开关。", "Phone mic unavailable. Check permission and system mic access.",
        "スマートフォンのマイクを利用できません。権限とシステム設定を確認してください。", "휴대폰 마이크를 사용할 수 없어요. 권한과 시스템 마이크 설정을 확인해 주세요.")
    text("手机来不及处理音频，已停止录音并丢弃积压。", "The phone couldn't keep up. Recording stopped and queued audio was discarded.",
        "処理が追いつかないため、録音を停止して未処理の音声を破棄しました。", "휴대폰이 음성을 제때 처리하지 못해 녹음을 중지하고 대기 중인 음성을 삭제했어요.")
    text("识别文字包含过长的单个字符，本句未发送。", "A recognized character was too long. This sentence wasn't sent.",
        "認識結果に長すぎる文字が含まれるため、この文は送信していません。", "인식된 글자 하나가 너무 길어 이 문장을 보내지 않았어요.")
    text("正在离线识别…", "Transcribing on device…", "端末で音声認識中…", "기기에서 음성 인식 중…")
    text("未识别出语音，或识别超时。", "No speech recognized or recognition timed out.",
        "音声を認識できなかったか、時間切れになりました。", "음성을 인식하지 못했거나 시간이 초과됐어요.")
    text("等待下一句…", "Waiting for the next phrase…", "次の発話を待っています…", "다음 문구 대기 중…")
    text("没有识别出有效文字。", "No speech recognized.", "音声を認識できませんでした。", "음성을 인식하지 못했어요.")
    text("正在按上下文复译…", "Refining with context…", "文脈に合わせて再翻訳中…", "문맥에 맞게 다시 번역 중…")
    text("正在离线翻译…", "Translating on device…", "端末で翻訳中…", "기기에서 번역 중…")
    text("正在启动手机麦克风…", "Starting the phone mic…", "スマートフォンのマイクを起動中…", "휴대폰 마이크 시작 중…")
    text("游戏麦克风状态待确认，已暂停字幕。", "Captions paused until the game confirms its mic status.",
        "ゲームのマイク状態を確認するまで字幕を一時停止します。", "게임 마이크 상태가 확인될 때까지 자막을 일시 중지해요.")

    text("目标与手机不在同一可用的 Wi-Fi 或以太网子网。", "The target and phone must share a Wi-Fi or Ethernet subnet.",
        "送信先と端末を同じ Wi-Fi または有線 LAN のサブネットに接続してください。", "대상과 휴대폰을 같은 Wi-Fi 또는 이더넷 서브넷에 연결해 주세요.")
    text("开麦回传过于频繁，已停止录音。", "Too many mic events. Recording stopped.",
        "マイクの更新が多すぎるため録音を停止しました。", "마이크 상태 신호가 너무 잦아 녹음을 중지했어요.")
    text("监听中断，请重新检查。", "Mic status listener interrupted. Try again.",
        "マイク状態の受信が中断しました。再試行してください。", "마이크 상태 수신이 중단됐어요. 다시 확인해 주세요.")
    text("正在连接 VRChat 并读取麦克风状态…", "Reading mic status from VRChat…",
        "VRChat のマイク状態を確認中…", "VRChat 마이크 상태 확인 중…")
    text("未发现麦克风状态。请在游戏中开启 OSC，确认手机和游戏在同一局域网，优先选择自动发现的 VRChat 设备。",
        "No mic status yet. Enable OSC in VRChat, connect both devices to the same network and select the discovered game device.",
        "マイク状態が届きません。ゲームで OSC をオンにし、両方の端末を同じ LAN に接続して、自動検出された VRChat 端末を選んでください。",
        "마이크 상태를 찾지 못했어요. 게임에서 OSC를 켜고 두 기기를 같은 네트워크에 연결한 다음 자동으로 감지된 VRChat 기기를 선택해 주세요.")
    text("已找到游戏，但读不到麦克风状态。请确认 VRChat 已开启 OSC，且允许局域网通信。",
        "Found the game but can't read mic status. Enable OSC in VRChat and allow local network access.",
        "ゲームを検出しましたがマイク状態を取得できません。VRChat の OSC と LAN 通信を許可してください。",
        "게임을 찾았지만 마이크 상태를 읽을 수 없어요. VRChat에서 OSC를 켜고 로컬 네트워크 통신을 허용해 주세요.")
    text("本机回环地址仅用于测试。", "Loopback is for testing only.", "ループバックはテスト専用です。", "루프백은 테스트 전용이에요.")
    text("无法启动局域网监听，请检查权限和网络。", "Can't listen on the local network. Check permissions and connectivity.",
        "LAN で受信できません。権限とネットワークを確認してください。", "로컬 네트워크 수신을 시작할 수 없어요. 권한과 네트워크를 확인해 주세요.")
    text("已选游戏设备已离线或地址已变化，请重新开启头顶字幕。", "The game device went offline or changed address. Restart overhead captions.",
        "ゲーム端末の接続が切れたか、アドレスが変わりました。頭上字幕を再開してください。", "게임 기기 연결이 끊겼거나 주소가 바뀌었어요. 머리 위 자막을 다시 시작해 주세요.")
    text("回传过多，已丢弃，请重新切换游戏麦克风。", "Excess updates dropped. Toggle the in-game mic again.",
        "更新が多すぎるため破棄しました。ゲームのマイクをもう一度切り替えてください。", "상태 신호가 너무 많아 무시했어요. 게임 마이크를 다시 전환해 주세요.")
    text("局域网连接已断开，请重新检查。", "Local network disconnected. Check the connection.",
        "LAN 接続が切れました。接続を確認してください。", "로컬 네트워크 연결이 끊겼어요. 연결을 확인해 주세요.")
    text("手机局域网地址已变化，请重新检查。", "The phone's local address changed. Check the connection.",
        "端末の LAN アドレスが変わりました。接続を確認してください。", "휴대폰의 로컬 주소가 바뀌었어요. 연결을 확인해 주세요.")
    text("接收器已发布，等待游戏回传。", "Receiver ready. Waiting for the game.",
        "受信準備ができました。ゲームの応答待ちです。", "수신 준비가 됐어요. 게임의 응답을 기다리는 중이에요.")
    pattern("""无法发布 ([_A-Za-z0-9.]+)（错误 (-?\d+)），请检查局域网权限。""",
        "Can't advertise # (error #). Check local network permission.",
        "# を公開できません（エラー #）。LAN の権限を確認してください。", "# 등록에 실패했어요(오류 #). 로컬 네트워크 권한을 확인해 주세요.")

    text("已失去局域网权限，录音已停止。", "Local network permission lost. Recording stopped.",
        "LAN の権限が失われたため録音を停止しました。", "로컬 네트워크 권한이 없어 녹음을 중지했어요.")
    text("请结束当前发送、实时显示或测速，并确认 VRChat 目标后重试。",
        "Finish sending, live display or benchmarking, then check the VRChat target and try again.",
        "送信、ライブ表示、速度テストを終了し、VRChat の送信先を確認して再試行してください。",
        "전송, 실시간 표시 또는 성능 테스트를 마친 뒤 VRChat 대상을 확인하고 다시 시도해 주세요.")
    text("无法开始录音，请检查录音和局域网权限，并安装两个离线模型。",
        "Can't record. Check mic and local network permissions and install both offline models.",
        "録音できません。マイクと LAN の権限を確認し、両方のオフラインモデルをインストールしてください。",
        "녹음을 시작할 수 없어요. 마이크와 로컬 네트워크 권한을 확인하고 두 오프라인 모델을 설치해 주세요.")
    text("发往 VRChat 的 OSC 消息失败，已停止翻译。请检查连接后重试。",
        "Couldn't send OSC to VRChat. Translation stopped. Check the connection and try again.",
        "VRChat への OSC 送信に失敗し、翻訳を停止しました。接続を確認して再試行してください。",
        "VRChat으로 OSC 전송에 실패해 번역을 중지했어요. 연결을 확인하고 다시 시도해 주세요.")
    text("正在启动麦克风服务…", "Starting mic service…", "マイクサービスを起動中…", "마이크 서비스 시작 중…")
    text("无法启动游戏开麦监听。", "Can't start listening for game mic status.",
        "ゲームのマイク状態の受信を開始できません。", "게임 마이크 상태 수신을 시작할 수 없어요.")
    text("麦克风服务未能启动。", "Mic service failed to start.", "マイクサービスを起動できませんでした。", "마이크 서비스를 시작하지 못했어요.")
    text("无法启动麦克风服务，请在手机前台重新开启。", "Couldn't start the mic service. Open the phone app and try again.",
        "マイクサービスを開始できません。端末でアプリを開いて再試行してください。", "마이크 서비스를 시작할 수 없어요. 휴대폰에서 앱을 열고 다시 시도해 주세요.")
    text("无法启动麦克风后台服务，请在手机前台检查权限后重试。", "Couldn't start the mic service. Open the phone app, check permissions and try again.",
        "マイクサービスを開始できません。端末でアプリを開いて権限を確認し、再試行してください。", "마이크 서비스를 시작할 수 없어요. 휴대폰에서 앱을 열고 권한을 확인한 뒤 다시 시도해 주세요.")
}
