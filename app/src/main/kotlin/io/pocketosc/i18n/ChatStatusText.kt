package io.pocketosc.i18n

internal fun StatusMessages.chatMessages() {
    text("中文", "Chinese", "中国語", "중국어")
    text("英语", "English", "英語", "영어")
    text("日语", "Japanese", "日本語", "일본어")
    text("韩语", "Korean", "韓国語", "한국어")
    text("心率", "Heart rate", "心拍数", "심박수")
    text("默认模板", "Default", "標準", "기본")
    text("精简模板", "Compact", "簡易", "간단히")
    text("只显示心率", "Heart rate only", "心拍数のみ", "심박수만")
    text("心率和负载", "Heart rate + usage", "心拍数と負荷", "심박수와 사용량")
    text("全部显示", "All readings", "すべて表示", "모두 표시")
    text("请连接心率设备，等待实时读数。", "Connect a heart rate sensor and wait for a reading.",
        "心拍センサーを接続し、測定値をお待ちください。", "심박 센서를 연결하고 측정값을 기다리세요.")
    text("机型", "Model", "機種", "기기 모델")
    text("芯片", "Chip", "チップ", "칩셋")
    text("显卡", "Graphics", "グラフィックス", "그래픽")
    text("核心数", "CPU cores", "コア数", "코어 수")
    text("系统", "OS", "OS", "운영체제")
    text("内存", "RAM", "メモリ", "메모리")
    text("内存用量", "RAM used", "メモリ使用量", "메모리 사용량")
    text("编辑框最多容纳 # 个字符，本次输入未写入。", "The editor holds up to # characters. This edit wasn't applied.",
        "入力は # 文字までです。今回の変更は反映されませんでした。", "최대 #자까지 입력할 수 있어요. 이번 변경은 적용하지 않았어요.")
    text("文字中含无效字符，本次输入未写入。", "Invalid character. This edit wasn't applied.",
        "無効な文字があるため、変更は反映されませんでした。", "잘못된 문자가 있어 변경을 적용하지 않았어요.")
    text("请输入要发送的文字。", "Enter a message.", "送信するメッセージを入力してください。", "보낼 메시지를 입력해 주세요.")
    text("文字中含无效字符。", "The text contains invalid characters.", "無効な文字が含まれています。", "잘못된 문자가 있어요.")
    text("文字中含不完整的字符，请重新输入。", "A character is incomplete. Enter it again.",
        "文字が欠けています。もう一度入力してください。", "불완전한 문자가 있어요. 다시 입력해 주세요.")
    text("超出 # 个字符，请缩短内容。", "Over the character limit by #. Shorten the message.",
        "# 文字超えています。メッセージを短くしてください。", "#자 초과했어요. 메시지를 줄여 주세요.")
    text("聊天框最多显示 # 行，请减少换行。", "The chatbox fits # lines. Remove some line breaks.",
        "チャットボックスは # 行までです。改行を減らしてください。", "채팅창에는 최대 #줄까지 표시돼요. 줄바꿈을 줄여 주세요.")
    text("最多可以保存 # 条常用语。", "You can save up to # phrases.",
        "定型文は # 件まで保存できます。", "자주 쓰는 문구는 최대 #개까지 저장할 수 있어요.")
    text("这条常用语已经保存。", "This phrase is already saved.", "この定型文は保存済みです。", "이미 저장한 문구예요.")
    text("语种不能为空。", "Choose a language.", "言語を選んでください。", "언어를 선택해 주세요.")
    text("无效的 BCP 47 语种。", "Invalid BCP 47 language tag.", "無効な BCP 47 言語タグです。", "잘못된 BCP 47 언어 태그예요.")
    text("没有有效的翻译内容。", "No usable translation.", "有効な訳文がありません。", "사용할 수 있는 번역이 없어요.")
    text("单个字素和必要标记无法放入聊天框。", "A character and its required labels won't fit in the chatbox.",
        "文字と必要なラベルがチャットボックスに収まりません。", "한 글자와 필수 표시가 채팅창에 들어가지 않아요.")
    text("连接 Android 设备后即可发送性能数据。", "Connect an Android device to send performance data.",
        "Android 端末に接続すると動作状況を送信できます。", "Android 기기에 연결하면 성능 정보를 보낼 수 있어요.")
    text("等待新的设备数据。", "Waiting for fresh device data.", "端末の最新データを待っています。", "기기의 새 데이터를 기다리는 중이에요.")
    text("离线翻译不可用，请检查模型。", "Offline translation is unavailable. Check the model.",
        "オフライン翻訳を利用できません。モデルを確認してください。", "오프라인 번역을 사용할 수 없어요. 모델을 확인해 주세요.")
    text("实时只更新末页 · 其他玩家可见", "Live on the last page only · Visible to others",
        "最終ページのみライブ更新 · 他のプレイヤーに公開", "마지막 페이지만 실시간 표시 · 다른 플레이어에게 공개")
    text("实时显示中 · 其他玩家可见", "Live · Visible to others", "ライブ表示中 · 他のプレイヤーに公開", "실시간 표시 중 · 다른 플레이어에게 공개")
    text("实时翻译或发送失败。", "Live translation or delivery failed.",
        "ライブ翻訳または送信に失敗しました。", "실시간 번역 또는 전송에 실패했어요.")
    text("正在本机翻译…", "Translating on device…", "端末で翻訳中…", "기기에서 번역 중…")
    text("正在发送…", "Sending…", "送信中…", "전송 중…")
    text("正在发送第 #/# 页…", "Sending page #/#…", "#/# ページを送信中…", "#/#페이지 전송 중…")
    text("已显示本次语音，请在游戏里查看。", "Voice caption sent. Check in the game.",
        "音声字幕を送信しました。ゲーム内で確認してください。", "음성 자막을 보냈어요. 게임에서 확인해 주세요.")
    text("已发出全部 # 页。", "Sent all # pages.", "全 # ページを送信しました。", "총 #페이지를 모두 보냈어요.")
    text("已发送一次，请在游戏里查看。", "Sent. Check in the game.", "送信しました。ゲーム内で確認してください。", "보냈어요. 게임에서 확인해 주세요.")
    text("已发出填入请求，请在游戏里确认。", "Draft requested. Confirm in the game.",
        "下書きの入力をリクエストしました。ゲーム内で確認してください。", "초안 입력을 요청했어요. 게임에서 확인해 주세요.")
    text(" 已保留语音草稿。", " Voice draft kept.", " 音声の下書きは残っています。", " 음성 초안을 유지했어요.")
    text("离线翻译或排版失败，未发送。", "Offline translation or formatting failed. Nothing was sent.",
        "オフライン翻訳またはレイアウトに失敗しました。送信していません。", "오프라인 번역 또는 서식 지정에 실패해 보내지 않았어요.")
    text("第 #/# 页发送失败，已停止，不会自动重发。", "Page #/# failed. Sending stopped without retrying.",
        "#/# ページの送信に失敗しました。自動再送せずに停止しました。", "#/#페이지 전송에 실패해 중지했어요. 자동으로 다시 보내지 않아요.")
    text("采样中断，已暂停发送。", "Sampling interrupted. Sending paused.",
        "データ取得が途切れたため送信を一時停止しました。", "측정이 끊겨 전송을 일시 중지했어요.")
    text("正在发送第 #/# 轮 · 第 #/# 页…", "Cycle #/# · Sending page #/#…",
        "#/# 周目・#/# ページを送信中…", "#/#회차 · #/#페이지 전송 중…")
    text("不支持的分页间隔或轮数。", "Invalid page duration or cycle count.",
        "ページの表示時間または繰り返し回数が無効です。", "페이지 표시 시간 또는 반복 횟수가 잘못됐어요.")
    text("每 # 秒广播 · 后台继续发送", "Broadcasting every # s · Continues in the background",
        "# 秒ごとに配信 · バックグラウンドでも継続", "#초마다 방송 · 백그라운드에서도 계속 전송")
    text("文字处理或发送失败，请检查网络和 OSC 目标。", "Couldn't process or send the text. Check the network and OSC target.",
        "処理または送信に失敗しました。ネットワークと OSC 送信先を確認してください。", "텍스트 처리 또는 전송에 실패했어요. 네트워크와 OSC 대상을 확인해 주세요.")
    text("数据来源中断，监控广播已停止。恢复连接后请手动开启。", "Data source disconnected. Restart the performance broadcast after reconnecting.",
        "接続が切れたため配信を停止しました。端末に再接続してから配信を再開してください。",
        "기기 연결이 끊겨 성능 방송을 중지했어요. 다시 연결한 뒤 방송을 시작해 주세요.")
    text("数据来源中断，请重新确认发送结果。", "Data source disconnected. Check whether the message appeared.",
        "接続が切れました。ゲーム内で送信結果を確認してください。", "기기 연결이 끊겼어요. 전송 결과를 확인해 주세요.")
    text("未得到有效译文，没有发送。", "No usable translation. Nothing was sent.",
        "有効な訳文が得られなかったため送信していません。", "유효한 번역이 없어 보내지 않았어요.")
    text("文字含无效字符或单个字素太长，无法安全拆分。", "An invalid or oversized character prevents safe splitting.",
        "無効な文字または長すぎる文字があり、安全に分割できません。", "잘못된 문자나 너무 긴 글자가 있어 안전하게 나눌 수 없어요.")
    text("没有可发送的内容。", "Nothing to send.", "送信する内容がありません。", "보낼 내용이 없어요.")
    text("内容超过 144 单元或 9 行，请开启智能拆分。", "Over 144 UTF-16 units or 9 lines. Turn on smart splitting.",
        "144 UTF-16 単位または 9 行を超えています。自動分割をオンにしてください。", "UTF-16 144단위 또는 9줄을 초과했어요. 스마트 분할을 켜 주세요.")
    text("实时仅更新末页，发送时依次发出全部 # 页。", "Only the last page is live. Send will post all # pages in order.",
        "最終ページのみライブ表示します。送信すると全 # ページを順番に送ります。", "마지막 페이지만 실시간 표시돼요. 보내면 총 #페이지를 순서대로 전송해요.")
    text("实时翻译或发送失败，未改发原文。", "Live translation or delivery failed. The original wasn't sent.",
        "ライブ翻訳または送信に失敗しました。原文は送信していません。", "실시간 번역 또는 전송에 실패했어요. 원문은 보내지 않았어요.")
}
