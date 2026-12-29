package io.pocketosc.i18n

internal fun StatusMessages.deviceMessages() {
    text("未设置", "Not set", "未設定", "설정 안 됨")
    text("需要局域网地址", "Enter a local network address.", "LAN 内のアドレスを入力してください。", "로컬 네트워크 주소를 입력해 주세요.")
    text("操作或参数无效，请检查设置。", "Invalid action or value. Check the settings.",
        "操作または値が無効です。設定を確認してください。", "동작 또는 값이 잘못됐어요. 설정을 확인해 주세요.")
    text("请先停止语音翻译，再修改目标。", "Stop voice translation before changing the target.",
        "送信先を変更するには音声翻訳を停止してください。", "대상을 변경하려면 음성 번역을 중지해 주세요.")
    text("请结束语音输入，再修改目标。", "Finish dictation before changing the target.",
        "送信先を変更するには音声入力を終了してください。", "대상을 변경하려면 음성 입력을 마쳐 주세요.")
    text("请先关闭实时显示，再修改目标。", "Turn off live display before changing the target.",
        "送信先を変更するにはライブ表示をオフにしてください。", "대상을 변경하려면 실시간 표시를 꺼 주세요.")
    text("请先结束当前发送，再修改目标。", "Finish sending before changing the target.",
        "送信が完了してから送信先を変更してください。", "전송을 마친 뒤 대상을 변경해 주세요.")
    text("请先停止追踪和广播，再修改目标。", "Stop tracking and broadcasting before changing the target.",
        "送信先を変更するにはトラッキングと配信を停止してください。", "대상을 변경하려면 트래킹과 방송을 중지해 주세요.")
    text("无法启动后台服务，请在手机前台重新开启。", "Couldn't start the service. Open the phone app and try again.",
        "サービスを開始できません。スマートフォンでアプリを開いて再試行してください。", "서비스를 시작할 수 없어요. 휴대폰에서 앱을 열고 다시 시도해 주세요.")
    text("请填写 Quest 的局域网 IPv4 和有效的 ADB 端口。", "Enter the Quest's local IPv4 address and a valid ADB port.",
        "Quest の LAN 内の IPv4 アドレスと有効な ADB ポートを入力してください。", "Quest의 로컬 IPv4 주소와 유효한 ADB 포트를 입력해 주세요.")
    text("请先在手机上完成设备选择或配对。", "Finish selecting or pairing the device on the phone first.",
        "先にスマートフォンで端末の選択またはペア設定を完了してください。", "먼저 휴대폰에서 기기 선택이나 페어링을 완료해 주세요.")
    text("头显连接已变化，请重新确认。", "The headset connection changed. Check it and try again.",
        "ヘッドセットの接続が変わりました。もう一度確認してください。", "헤드셋 연결이 변경됐어요. 다시 확인해 주세요.")
    text("无线调试连接失败。请重新查找设备或核对连接端口。若设备已取消授权，请重新配对。",
        "Wireless debugging failed. Find the device again or check the connection port. Pair again if authorization was revoked.",
        "ワイヤレス デバッグに接続できません。端末を再検索するか接続ポートを確認し、承認が取り消された場合は再ペアリングしてください。",
        "무선 디버깅 연결에 실패했어요. 기기를 다시 찾거나 연결 포트를 확인하세요. 승인이 해제된 경우 다시 페어링하세요.")
    text("重连失败，请检查头显、Wi-Fi 和手机后台耗电设置。", "Couldn't reconnect. Check the headset, Wi-Fi and background battery settings.",
        "再接続できません。ヘッドセット、Wi-Fi、端末のバックグラウンド電池設定を確認してください。", "다시 연결할 수 없어요. 헤드셋과 Wi-Fi, 휴대폰의 백그라운드 배터리 설정을 확인해 주세요.")
    text("连接失败。请检查 IP、网络 ADB 端口，并在头显内允许调试。", "Connection failed. Check the IP and network ADB port, then allow debugging in the headset.",
        "接続に失敗しました。IP とネットワーク ADB ポートを確認し、ヘッドセットでデバッグを許可してください。", "연결에 실패했어요. IP와 네트워크 ADB 포트를 확인한 뒤 헤드셋에서 디버깅을 허용해 주세요.")

    text("请选择 3、5 或 6 点", "Choose 3, 5 or 6 trackers.", "3、5、6 点から選んでください。", "트래커를 3개, 5개, 6개 중에서 선택해 주세요.")
    text("身高应在 50 到 300 厘米之间", "Enter a height between 50 and 300 cm.",
        "身長は 50～300 cm で入力してください。", "키를 50~300 cm로 입력해 주세요.")
    text("端口应在 1 到 65535 之间", "Enter a port from 1 to 65535.",
        "ポートは 1～65535 で入力してください。", "포트는 1~65535 사이로 입력해 주세요.")
    text("请输入有效的单播 IPv4 地址，或留空仅在本机追踪", "Enter a valid unicast IPv4 address or leave blank to track locally.",
        "有効なユニキャスト IPv4 アドレスを入力してください。空欄なら端末内のみで追跡します。", "유효한 유니캐스트 IPv4 주소를 입력하세요. 이 기기에서만 추적하려면 비워 두세요.")
    text("Fit1 或 NPU 不可用，请切换到 MediaPipe Full 或 Lite。", "Fit1 or the NPU is unavailable. Switch to MediaPipe Full or Lite.",
        "Fit1 または NPU を利用できません。MediaPipe Full または Lite に切り替えてください。", "Fit1 또는 NPU를 사용할 수 없어요. MediaPipe Full 또는 Lite로 전환해 주세요.")
    text("模型运行失败，请切换模型或重新打开相机", "The model failed. Switch models or reopen the camera.",
        "モデルの実行に失敗しました。モデルを変更するかカメラを開き直してください。", "모델 실행에 실패했어요. 모델을 바꾸거나 카메라를 다시 열어 주세요.")
    text("相机初始化中断", "Camera startup interrupted", "カメラの初期化が中断しました", "카메라 초기화가 중단됐어요")
    text("无法初始化相机，请检查相机权限或重试", "Can't start the camera. Check permission and try again.",
        "カメラを起動できません。権限を確認して再試行してください。", "카메라를 켤 수 없어요. 권한을 확인하고 다시 시도해 주세요.")
    text("上次镜头不可用", "Previous lens unavailable", "前回のレンズを利用できません", "이전 렌즈를 사용할 수 없어요")
    text("没有可用的相机，请检查权限与占用情况", "No camera available. Check permission and whether another app is using it.",
        "カメラを利用できません。権限と他のアプリでの使用状況を確認してください。", "카메라를 사용할 수 없어요. 권한과 다른 앱에서 사용 중인지 확인해 주세요.")
    text("该镜头不支持预览与分析", "This lens can't preview and analyze at once", "このレンズではプレビューと解析を併用できません", "이 렌즈는 미리보기와 분석을 동시에 지원하지 않아요")
    text("相机没有返回画面", "No camera frames received", "カメラ映像が届きません", "카메라 영상이 들어오지 않아요")
    text("变焦中断", "Zoom interrupted", "ズームが中断しました", "줌이 중단됐어요")
    text("系统变焦不可用", "System zoom unavailable", "システムズームを利用できません", "시스템 줌을 사용할 수 없어요")
    text("相机被占用，正在等待释放", "Camera in use. Waiting for access…", "カメラが使用中です。解放待ち…", "카메라가 사용 중이에요. 대기 중…")
    pattern("""相机错误 (-?\d+)""", "Camera error #", "カメラエラー #", "카메라 오류 #")
    text("系统已切换镜头，请重新校准", "The system changed lenses. Recalibrate.",
        "システムがレンズを切り替えました。再調整してください。", "시스템이 렌즈를 전환했어요. 다시 보정해 주세요.")
    pattern("""后置超广角 · (.+)""", "Rear ultra-wide · #", "背面超広角 · #", "후면 초광각 · #")
    pattern("""后置 (\d+(?:\.\d+)?)× · 系统变焦""", "Rear #× · System zoom", "背面 #× · システムズーム", "후면 #× · 시스템 줌")
    text("后置 1×", "Rear 1×", "背面 1×", "후면 1×")
    pattern("""后置镜头 · (.+)""", "Rear lens · #", "背面レンズ · #", "후면 렌즈 · #")
    pattern("""前置镜头 · (.+)""", "Front lens · #", "前面レンズ · #", "전면 렌즈 · #")
    pattern("""相机 · (.+)""", "Camera · #", "カメラ · #", "카메라 · #")
    text("恢复自动选镜", "Reset to auto", "自動選択に戻す", "자동 선택으로 복원")
}
