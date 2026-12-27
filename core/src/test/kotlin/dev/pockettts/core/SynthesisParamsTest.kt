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
        assertEquals(Int.MAX_VALUE, SynthesisParams(lsdSteps = Int.MAX_VALUE).lsdSteps)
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

    @Test
    fun bundleAcceptsMaximumPositiveIntegerAsItsDefault() {
        val config = BundleConfig.parse(
            """{"bundle_name":"fixture","lsd_steps":2147483647}""",
        )
        assertEquals(Int.MAX_VALUE, config.lsdSteps)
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
