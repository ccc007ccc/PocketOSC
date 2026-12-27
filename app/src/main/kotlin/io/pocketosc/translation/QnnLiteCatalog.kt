package io.pocketosc.translation

internal const val ASR_QNN_LITE_COMPONENT = "qwen3-asr-0.6b-qnn-sm8750"
internal val ASR_QNN_LITE_SOURCE get() = qnnSource(lite = true, soc = "SM8750")

internal val qnnLiteRelease = QnnRelease(
    model = "Qwen3-ASR-0.6B",
    revision = "6968a5bdc14af87311f00682f1800619e0b64304",
    scales = QnnFile(607_744L,
        "acce138a5f06f1233faa4a8a359903b3c303efc0ce37818ad8cf0f9be11fc9b3"),
    embeddings = QnnFile(155_582_464L,
        "9ec07c97a15cb9defb675656edeed0370bc3e7b2c478d1eefe6f948fc6516513"),
    notice = QnnFile(683L,
        "ad04b35e137fb96f7115bd22f9a186a8af61e0c9627bc2a8f2b38053f4bfa754"),
) { target ->
    when (target) {
        QnnTarget.SM8650 -> QnnGraphs(
            cnn = QnnFile(15_574_104L,
                "36cb3bdbcd88fa8b0882a35a5e6fe7026742fbfdf554255313c34df469acee86"),
            window = QnnFile(180_327_080L,
                "ddf9ea7b99fc1c2ceaca2e62454c701d335f0babd3a90907ae8f650f1febfc5d"),
            decoder = QnnFile(610_791_424L,
                "33e268ace8a0f78c557037d7a02b6d6bbf11aa26cd2a4245936db4d4bcd23f47"),
        )
        QnnTarget.SM8750 -> QnnGraphs(
            cnn = QnnFile(15_574_104L,
                "808c2ee0a62e86049317190c20ed67b8ea2b2424cf11841f366627f9ed4fa219"),
            window = QnnFile(180_322_984L,
                "7bd58a1897fa87307936a084a4456b2f6205685309c5367451ef6d95b2b76963"),
            decoder = QnnFile(610_811_904L,
                "3d82a6dd9d609904b69c6fbb380710ac9f30ad82dc2f9945dec608f41ad3067f"),
        )
        QnnTarget.SM8850 -> QnnGraphs(
            cnn = QnnFile(15_578_200L,
                "84c4c9b16ddc7dd28b5acee05350200fb7536417dbece43c857c6dec5758bbae"),
            window = QnnFile(180_458_152L,
                "5683bbd5470eae5fd335ddfc9cfbad158a3caa707e5aca5a39a4bd849489db66"),
            decoder = QnnFile(612_970_496L,
                "613c988f8e0490dc7aa691d99d6f8ae18e87c51db6c0700623ce189760958d17"),
        )
        QnnTarget.SM8950 -> QnnGraphs(
            cnn = QnnFile(15_589_376L,
                "48554b4413045669ec15d2d9d76bb08b357512a0175aa08a1812ef22c5293507"),
            window = QnnFile(180_461_568L,
                "a37b6923a7391a15f02f6344dac8065175c4300ccd0ce33204e83257e974080c"),
            decoder = QnnFile(613_060_608L,
                "99f4cdd29595dbd2d87a67f038be22015ec08a5a8528b217c7b7642762258115"),
        )
        QnnTarget.SM8975 -> QnnGraphs(
            cnn = QnnFile(15_577_088L,
                "5fbedd1b1b5aac7d2763423d5672cad261d6f7920a7e39ab16a51e5469ad52e5"),
            window = QnnFile(180_408_320L,
                "ae2dd9f457c2107cede6a252110a03936b0d23456fc21298ccfe00c25ad6016e"),
            decoder = QnnFile(613_318_656L,
                "b8a30679a243eff8b93f12f97e18841694c8e9fce286d42a989fde37401325ab"),
        )
    }
}
