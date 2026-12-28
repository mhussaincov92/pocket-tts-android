package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SynthesisParamsTest {
    @Test
    fun defaultLeavesSamplerStepsToSelectedModel() {
        assertNull(SynthesisParams().lsdSteps)
    }

    @Test
    fun largestPositiveIntegerIsAcceptedAsCustomSamplerSteps() {
        assertEquals(Long.MAX_VALUE, SynthesisParams(lsdSteps = Long.MAX_VALUE).lsdSteps)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroCustomSamplerStepsAreRejected() {
        SynthesisParams(lsdSteps = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeCustomSamplerStepsAreRejected() {
        SynthesisParams(lsdSteps = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeTemperatureIsRejected() {
        SynthesisParams(temperature = -0.1f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun nanTemperatureIsRejected() {
        SynthesisParams(temperature = Float.NaN)
    }

    @Test(expected = IllegalArgumentException::class)
    fun infiniteTemperatureIsRejected() {
        SynthesisParams(temperature = Float.POSITIVE_INFINITY)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeNoiseClampIsRejected() {
        SynthesisParams(noiseClamp = -0.1f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun infiniteEndOfSpeechThresholdIsRejected() {
        SynthesisParams(eosThreshold = Float.POSITIVE_INFINITY)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeFramesAfterEndOfSpeechAreRejected() {
        SynthesisParams(framesAfterEos = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun negativeMinimumFramesBeforeEndOfSpeechAreRejected() {
        SynthesisParams(minFramesBeforeEos = -1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroTextChunkLimitIsRejected() {
        SynthesisParams(maxTokensPerChunk = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroFirstPacketFramesAreRejected() {
        SynthesisParams(firstChunkFrames = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroDecoderBatchFramesAreRejected() {
        SynthesisParams(maxChunkFrames = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidPlaybackRateIsRejected() {
        SynthesisParams(playbackRate = Float.NaN)
    }

    @Test(expected = IllegalArgumentException::class)
    fun firstPacketCannotExceedDecoderBatch() {
        SynthesisParams(firstChunkFrames = 4, maxChunkFrames = 2)
    }

    @Test
    fun twentySecondVoicePromptReducesChunkSizeWhenTheCacheCannotFitTheDefaultChunk() {
        // 251 positions include a 250-frame (20-second) reference plus its BOS frame.
        assertEquals(45, maxTokensForVoiceCache(50, 251, 512, 12.5))
    }

    @Test
    fun largerTwentySecondCacheKeepsTheNormalFiftyTokenChunk() {
        assertEquals(50, maxTokensForVoiceCache(50, 251, 537, 12.5))
    }

    @Test
    fun normalSixteenSecondVoiceKeepsTheNormalChunkSize() {
        assertEquals(50, maxTokensForVoiceCache(50, 201, 512, 12.5))
    }

    @Test
    fun sixtySecondPromptFitsNativeCacheWithSmallerTextChunks() {
        // 751 includes a 750-frame (60-second) reference plus its BOS frame.
        assertEquals(42, maxTokensForVoiceCache(50, 751, 1000, 12.5))
    }

    @Test
    fun fortyFiveSecondPromptKeepsTheNormalChunkSizeWithAResizedCache() {
        assertEquals(50, maxTokensForVoiceCache(50, 564, 850, 12.5))
    }

    @Test
    fun cacheTargetGrowsOnlyAsFarAsTheModelExportAllows() {
        assertEquals(512, kvCacheLengthForVoicePrompt(1000, 200, 1, 50, 12.5))
        assertEquals(537, kvCacheLengthForVoicePrompt(1000, 250, 1, 50, 12.5))
        assertEquals(662, kvCacheLengthForVoicePrompt(1000, 375, 1, 50, 12.5))
        assertEquals(850, kvCacheLengthForVoicePrompt(1000, 563, 1, 50, 12.5))
        assertEquals(1000, kvCacheLengthForVoicePrompt(1000, 750, 1, 50, 12.5))
        assertEquals(900, kvCacheLengthForVoicePrompt(900, 750, 1, 50, 12.5))
    }

    @Test
    fun impossibleVoicePromptIsReportedWithoutAnInvalidNegativeChunkSize() {
        assertEquals(0, maxTokensForVoiceCache(50, 510, 512, 12.5))
    }

    @Test
    fun bundleAcceptsMaximumPositiveIntegerAsItsDefault() {
        val config = BundleConfig.parse(
            """{"bundle_name":"fixture","lsd_steps":9223372036854775807}""",
        )
        assertEquals(Long.MAX_VALUE, config.lsdSteps)
    }

    @Test(expected = IllegalArgumentException::class)
    fun bundleRejectsZeroSamplerSteps() {
        BundleConfig.parse("""{"bundle_name":"fixture","lsd_steps":0}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun bundleRejectsNegativeSamplerSteps() {
        BundleConfig.parse("""{"bundle_name":"fixture","lsd_steps":-1}""")
    }
}
