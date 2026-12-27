package io.pocketfbt.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentenceAssemblerTest {
    private val assembler = SentenceAssembler()

    @Test fun splitsInOrderKeepingPunctuationAndClosingQuotes() {
        val text = "  到了！他说：「别动？！」Really?!  行。\r\n走吧\n  在镜子前等我  "
        assertEquals(listOf("到了！", "他说：「别动？！」", "Really?!", "行。", "走吧", "在镜子前等我"),
            assembler.accept(text, 0))
        assertTrue(assembler.flush().isEmpty())
    }

    @Test fun keepsNumbersUnitsNegationAndDottedNames() {
        val text = "不要加 -3.14 kg。值是 .5 和 ３．１４！Join 192.168.0.1:9000. 找 fox.v2 和 @小.林。"
        assertEquals(listOf("不要加 -3.14 kg。", "值是 .5 和 ３．１４！", "Join 192.168.0.1:9000.",
            "找 fox.v2 和 @小.林。"), assembler.accept(text, 0))
    }

    @Test fun protectsUrlQueriesButNotTrailingPunctuation() {
        val first = "Ping @A.B."
        val second = "去 https://example.org/a.b?user=fox.v2&n=1.5。"
        val third = "Try www.foo.net/a?b=c!"
        val fourth = "Or vrchat://launch?id=wrld_123."
        assertEquals(listOf(first, second, third, fourth, "OK?"),
            assembler.accept("$first $second$third $fourth OK?", 0))
    }

    @Test fun protectsTitlesInitialsAndAbbreviationsNotOrdinaryStops() {
        val text = "Dr. Smith met J. R. Lee in the U.S.A. today. Try e.g. room No. 5. No. Stop!"
        assertEquals(listOf("Dr. Smith met J. R. Lee in the U.S.A. today.", "Try e.g. room No. 5.",
            "No.", "Stop!"), assembler.accept(text, 0))
    }

    @Test fun stripsKnownAsrAnnotationsNotPlayerNamesOrSpokenWords() {
        val text = "<|zh|><|NEUTRAL|><|Speech|><|woitn|>音乐别停！<|en|><|HAPPY|>Go [noise] now."
        assertEquals(listOf("音乐别停！", "Go now."), assembler.accept(text, 0))
        assertEquals(listOf("Don't go!"), assembler.accept("language English<asr_text>Don't go!<|im_end|>", 1))
        assertEquals(listOf("找 [VIP] 小林和 <|guild|>。"), assembler.accept("找 [VIP] 小林和 <|guild|>。", 2))
        assertEquals(listOf("Turn music on."), assembler.accept("Turn[noise]music on.", 3))
    }

    @Test fun doesNotTranslateEmptyAudioNoiseOrIsolatedPunctuation() {
        val noise = listOf("", " \r\n ", "…?!。", "♪ ♫ 🎵", "[MUSIC] （掌声） 【噪声】 [silence]",
            "<|nospeech|><|EMO_UNKNOWN|><|Event_UNK|><|withitn|>", "<|ja|><|BGM|><|Laughter|>。")
        for (text in noise) assertTrue(text, assembler.accept(text, 0).isEmpty())
        assertTrue(assembler.flush().isEmpty())
    }

    @Test fun completeShortRepliesAndDeliberateRepetitionAreImmediate() {
        for (text in listOf("嗯", "走", "好", "好", "快，快", "快，快", "No", "7", "𠀀")) {
            assertEquals(listOf(text), assembler.accept(text, 0, overlapsPrevious = true))
        }
        assertEquals(listOf("好。", "好。"), assembler.accept("好。好。", 1))
        assertTrue(assembler.tick(350).isEmpty())
    }

    @Test fun waitsOnlyForTheTrailingFragmentAndNeverRenewsOnNoise() {
        assertEquals(listOf("先走。"), assembler.accept("先走。如果你…", 100))
        assertTrue(assembler.accept("[music]", 300).isEmpty())
        assertTrue(assembler.tick(449).isEmpty())
        assertEquals(listOf("如果你…"), assembler.tick(450))
        assertTrue(assembler.tick(451).isEmpty())
        assertTrue(assembler.flush().isEmpty())
    }

    @Test fun expiredFragmentPrecedesNewTextEvenWithoutAnInterveningTick() {
        assertTrue(assembler.accept("如果你...", 20).isEmpty())
        assertEquals(listOf("如果你...", "我先走。", "再见！"), assembler.accept("我先走。再见！", 370))
    }

    @Test fun joinsOnlyFirstSentenceAndDoesNotDelayTheJoinedResultAgain() {
        assertTrue(assembler.accept("如果你", 0).isEmpty())
        assertEquals(listOf("如果你愿意，就来。", "走吧！"), assembler.accept("愿意，就来。走吧！If you", 349))
        assertEquals(listOf("If you want to..."), assembler.accept("want to...", 400))
        assertEquals(listOf("go"), assembler.accept("go", 401))
        assertTrue(assembler.flush().isEmpty())
    }

    @Test fun timelyVoiceOnsetCanPrecedeTheFinalRecognitionBySeconds() {
        assertTrue(assembler.accept("如果你…", 0).isEmpty())
        assertTrue(assembler.onSpeechStart(349).isEmpty())
        assertTrue(assembler.tick(350).isEmpty())
        assertEquals(listOf("如果你…能来就好了。"), assembler.accept("能来就好了。", 2_000))
        assertTrue(assembler.accept("因为", 2_001).isEmpty())
        assertEquals(listOf("因为"), assembler.onSpeechStart(2_351))
    }

    @Test fun repeatedOnsetsCannotExtendTheBoundForAMissingResult() {
        assertTrue(assembler.accept("如果你", 0).isEmpty())
        assertTrue(assembler.onSpeechStart(100).isEmpty())
        assertTrue(assembler.onSpeechStart(200).isEmpty())
        assertTrue(assembler.tick(13_099).isEmpty())
        assertEquals(listOf("如果你"), assembler.tick(13_100))
        assertTrue(assembler.flush().isEmpty())
    }

    @Test fun silentFollowingResultReleasesTheFragmentInsteadOfAbsorbingAnotherSegment() {
        assertTrue(assembler.accept("如果你", 0).isEmpty())
        assertTrue(assembler.onSpeechStart(100).isEmpty())
        assertEquals(listOf("如果你"), assembler.accept("<|nospeech|>", 600))
        assertEquals(listOf("走吧！"), assembler.accept("走吧！", 700))
    }

    @Test fun closeSealsOnceAndForgetsBothWaitAndOverlapHistory() {
        assertTrue(assembler.accept("如果你", 0).isEmpty())
        assertTrue(assembler.onSpeechStart(10).isEmpty())
        assertEquals(listOf("如果你"), assembler.flush())
        assertTrue(assembler.flush().isEmpty())
        assertEquals(listOf("如果你来了。"), assembler.accept("如果你来了。", 20, overlapsPrevious = true))
        assertTrue(assembler.tick(20_000).isEmpty())
    }

    @Test fun cutsOnlyTrustedAdjacentSuffixesOnKnownAudioOverlap() {
        assertEquals(listOf("先去红色门口"), assembler.accept("先去红色门口", 0))
        assertEquals(listOf("红色门口等我"), assembler.accept("红色门口等我", 1))
        assertEquals(listOf("别走。"), assembler.accept("<|zh|>门口等我，别走。", 2, overlapsPrevious = true))
        assertEquals(listOf("meet at the gate"), assembler.accept("meet at the gate", 3))
        assertEquals(listOf("not here!"), assembler.accept("the gate, not here!", 4, overlapsPrevious = true))
        assertEquals(listOf("蓝色通道"), assembler.accept("蓝色通道", 5))
        assertTrue(assembler.accept("[noise]", 6).isEmpty())
        assertEquals(listOf("蓝色通道左转"), assembler.accept("蓝色通道左转", 7, overlapsPrevious = true))
    }

    @Test fun deduplicatesBeforeJoiningThePendingFragment() {
        assertTrue(assembler.accept("如果你", 0).isEmpty())
        assertEquals(listOf("如果你想来。"), assembler.accept("如果你想来。", 100, overlapsPrevious = true))
        assertTrue(assembler.flush().isEmpty())
    }

    @Test fun uncertainOverlapCannotEraseWordsNumbersOrSeparateReplies() {
        val cases = listOf("快，快" to "快，快点。", "好" to "好啊！", "跑跑跑" to "跑跑跑快点！",
            "镜子前面" to "镜子前面。", "走到 1234" to "12345 步。", "scare me" to "are me too.",
            "we can" to "we can't go.", "wait wait" to "wait wait now.", "go home" to "go homeward.")
        for ((before, after) in cases) {
            assertEquals(listOf(before), assembler.accept(before, 0))
            assertEquals(listOf(after), assembler.accept(after, 1, overlapsPrevious = true))
            assertTrue(assembler.flush().isEmpty())
        }
    }

    @Test fun hardCutsDoNotAccumulateAnUnboundedDraft() {
        val segments = listOf("先去红色门口", "红色门口换到蓝色通道", "蓝色通道左转找到小林", "找到小林再去镜子前面")
        val stable = segments.flatMapIndexed { i, text -> assembler.accept(text, i * 8_000L, i > 0) }
        assertEquals(listOf("先去红色门口", "换到蓝色通道", "左转找到小林", "再去镜子前面"), stable)
        val longText = "继续往前走".repeat(50) + "…"
        assertEquals(listOf(longText), assembler.accept(longText, 32_000))
        assertTrue(assembler.flush().isEmpty())
    }
}
