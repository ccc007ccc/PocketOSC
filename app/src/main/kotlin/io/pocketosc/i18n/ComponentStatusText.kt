package io.pocketosc.i18n

internal fun StatusMessages.componentMessages() {
    text("均衡 · 推荐首次使用", "Balanced · Recommended for first use",
        "バランス重視 · 初めての方におすすめ", "균형형 · 처음 사용 시 추천")
    text("轻量 · 省空间", "Lightweight · Saves space", "軽量 · 省スペース", "경량형 · 저장 공간 절약")
    text("姿态质量最佳 · 兼容性较差", "Highest pose quality · Limited compatibility",
        "高精度 · 対応端末が限定的", "높은 자세 정확도 · 일부 기기만 지원")
    text("需要高通 HTP V79，已在骁龙 8 Elite（SM8750）上验证。骁龙 8 Gen 3 等较早平台和非高通芯片建议使用 Full 或 Lite。仅限非商业使用。",
        "Requires Qualcomm HTP V79. Tested on Snapdragon 8 Elite (SM8750). Use Full or Lite on older platforms such as Snapdragon 8 Gen 3 or on other chipsets. Non-commercial use only.",
        "Qualcomm HTP V79 が必要です。Snapdragon 8 Elite（SM8750）で確認済みです。8 Gen 3 などの旧機種や他社製チップでは Full または Lite をお使いください。非商用に限ります。",
        "Qualcomm HTP V79가 필요해요. Snapdragon 8 Elite(SM8750)에서 확인했어요. 8 Gen 3 등 이전 기종이나 다른 제조사의 칩셋에서는 Full 또는 Lite를 사용해 주세요. 비상업적 용도로만 사용할 수 있어요.")
    text("此语音识别模型仅支持骁龙 8 Elite（SM8750）。", "This speech model only supports Snapdragon 8 Elite (SM8750).",
        "この音声認識モデルは Snapdragon 8 Elite（SM8750）専用です。", "이 음성 인식 모델은 Snapdragon 8 Elite(SM8750)만 지원해요.")
    text("当前应用未包含 QNN 语音识别适配器。", "This build doesn't include QNN speech recognition.",
        "このバージョンには QNN 音声認識が含まれていません。", "이 앱 버전에는 QNN 음성 인식 기능이 없어요.")
    text("离线翻译需要 ARM64 手机和 64 位应用。", "Offline translation requires an ARM64 phone and a 64-bit app.",
        "オフライン翻訳には ARM64 端末と 64 ビットアプリが必要です。", "오프라인 번역에는 ARM64 휴대폰과 64비트 앱이 필요해요.")
    text("当前运行库需要 ARM64 手机。", "This runtime requires an ARM64 phone.",
        "このランタイムには ARM64 端末が必要です。", "이 런타임에는 ARM64 휴대폰이 필요해요.")
    text("需要高通 HTP V79，请使用 Full 或 Lite。", "Qualcomm HTP V79 required. Use Full or Lite.",
        "Qualcomm HTP V79 が必要です。Full または Lite をお使いください。", "Qualcomm HTP V79가 필요해요. Full 또는 Lite를 사용해 주세요.")
    text("运行库清单验证失败，请重新安装应用。", "Runtime catalog verification failed. Reinstall the app.",
        "ランタイム一覧の検証に失敗しました。アプリを再インストールしてください。", "런타임 목록 검증에 실패했어요. 앱을 다시 설치해 주세요.")

    text("下载地址不安全，已停止。", "Download stopped. The address isn't secure.",
        "安全でないアドレスのためダウンロードを停止しました。", "안전하지 않은 주소라 다운로드를 중지했어요.")
    text("下载源不支持分段读取，请更换网络后重试。", "The server didn't honor the byte range. Try another network.",
        "範囲指定のダウンロードに対応していません。別のネットワークでお試しください。", "서버에서 구간 다운로드를 지원하지 않아요. 다른 네트워크에서 시도해 주세요.")
    text("下载范围异常，请重试。", "Unexpected download range. Try again.",
        "ダウンロード範囲が正しくありません。もう一度お試しください。", "다운로드 구간이 잘못됐어요. 다시 시도해 주세요.")
    text("下载进度已失效，请重新下载。", "The saved progress is no longer valid. Download again.",
        "保存した進捗が無効です。もう一度ダウンロードしてください。", "저장된 진행 상태가 만료됐어요. 다시 다운로드해 주세요.")
    pattern("""([A-Za-z0-9.-]+) 暂不可用（HTTP (-?\d+)）。""",
        "# is temporarily unavailable (HTTP #).", "# を利用できません（HTTP #）。", "#에 연결할 수 없어요(HTTP #).")
    text("文件大小与预期不符，请稍后重试。", "Unexpected file size. Try again later.",
        "ファイルのサイズが一致しません。しばらくしてからお試しください。", "파일 크기가 일치하지 않아요. 잠시 후 다시 시도해 주세요.")
    text("文件超出预期大小，已停止下载。", "The file was larger than expected. Download stopped.",
        "ファイルが予定のサイズを超えたためダウンロードを停止しました。", "파일이 예상보다 커서 다운로드를 중지했어요.")
    text("下载中断，可继续下载。", "Download interrupted. Resume when ready.",
        "ダウンロードが中断しました。続きから再開できます。", "다운로드가 중단됐어요. 이어받을 수 있어요.")
    text("请重试。", "Try again.", "もう一度お試しください。", "다시 시도해 주세요.")
    text("无法连接下载源，请检查网络后重试。", "Can't reach the server. Check the network and try again.",
        "配信元に接続できません。ネットワークを確認して再試行してください。", "서버에 연결할 수 없어요. 네트워크를 확인하고 다시 시도해 주세요.")
    text("操作中断，请检查网络和存储空间后重试。", "Operation interrupted. Check the network and available storage.",
        "処理が中断しました。ネットワークと空き容量を確認してください。", "작업이 중단됐어요. 네트워크와 남은 저장 공간을 확인해 주세요.")
    text("网络中断 · 重试 #/3", "Offline · Retry #/3", "接続切断 · 再試行 #/3", "연결 끊김 · 재시도 #/3")
    text("等待下载", "Queued", "ダウンロード待ち", "다운로드 대기 중")
    text("无法创建组件目录。", "Can't create the component folder.", "コンポーネントのフォルダを作成できません。", "구성 요소 폴더를 만들 수 없어요.")
    text("无法移除本地文件，请重试。", "Can't remove local files. Try again.",
        "端末のファイルを削除できません。もう一度お試しください。", "로컬 파일을 삭제할 수 없어요. 다시 시도해 주세요.")
    text("文件校验失败，已清除损坏的文件，请重试。", "Verification failed. The damaged file was removed. Try again.",
        "検証に失敗しました。破損したファイルを削除したので、再試行してください。", "파일 검증에 실패해 손상된 파일을 삭제했어요. 다시 시도해 주세요.")
    text("无法将组件设为只读。", "Can't make the component read-only.",
        "コンポーネントを読み取り専用にできません。", "구성 요소를 읽기 전용으로 설정할 수 없어요.")
    text("组件目录异常，请清除进度。", "Unexpected files in the component folder. Clear the download progress.",
        "コンポーネントのフォルダに問題があります。ダウンロードの進捗をクリアしてください。", "구성 요소 폴더에 문제가 있어요. 다운로드 진행 상태를 지워 주세요.")
    text("存储空间不足，请清理后重试。", "Not enough storage. Free up space and try again.",
        "空き容量が不足しています。空き容量を増やして再試行してください。", "저장 공간이 부족해요. 공간을 확보한 뒤 다시 시도해 주세요.")
}
