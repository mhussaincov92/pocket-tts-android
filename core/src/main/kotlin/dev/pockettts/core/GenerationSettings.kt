package dev.pockettts.core

/**
 * Immutable, validated snapshot of every option for one speech-generation request.
 *
 * This is the application-facing name for the engine's synthesis parameter contract. The alias
 * keeps compatibility with existing callers while making the settings boundary explicit.
 */
typealias GenerationSettings = SynthesisParams
