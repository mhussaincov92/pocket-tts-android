package dev.pockettts.core

/**
 * One Euler interval passed to the exported ONNX flow head.
 *
 * The model inputs are Float32, so extremely large step counts can produce repeated adjacent
 * time values through floating-point rounding. This helper deliberately preserves the same
 * Float32 arithmetic used by the ONNX tensors.
 */
internal data class LsdStepInterval(val start: Float, val end: Float)

internal object LsdStepSchedule {
    fun interval(step: Long, totalSteps: Long): LsdStepInterval {
        require(totalSteps > 0L) { "LSD steps must be a positive integer." }
        require(step >= 0L && step < totalSteps) { "LSD step index must be inside the requested schedule." }
        val stepSize = 1f / totalSteps.toFloat()
        val start = step.toFloat() * stepSize
        return LsdStepInterval(start, start + stepSize)
    }
}
