package dev.pockettts.android.features

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.android.ui.SettingsScreen
import dev.pockettts.android.ui.CreateVoiceDialog
import dev.pockettts.android.ui.CreateMode
import dev.pockettts.android.ui.SpeakScreen
import dev.pockettts.android.ui.VoicesScreen
import dev.pockettts.android.ui.AccessibleSwitchRow
import dev.pockettts.core.Audio
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose-level checks for this fork's voice-library and speech-generation controls.
 * No model is downloaded and no audio synthesis is invoked; an installed marker is enough to
 * render the Speak playground and exercise its accessible numeric settings.
 */
@RunWith(AndroidJUnit4::class)
class VoiceFeatureUiRegressionTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var app: PocketApp
    private val spec by lazy { Catalog.bundles.first { it.canClone } }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        app = context.applicationContext as PocketApp
        FileRoots.clear(context)
        context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
            .edit().clear().commit()
        app.prefs.showBuiltinVoices = true
        app.prefs.playgroundBundle = spec.id
        FileRoots.installMarker(context, spec.id)
    }

    @After
    fun tearDown() {
        FileRoots.clear(context)
        context.getSharedPreferences("pocket_tts", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun accessibleSwitchRowInvokesItsToggleCallbackExactlyOnce() {
        val checked = mutableStateOf(false)
        var callbackCount = 0
        val accessibleName = "Enable the isolated accessible switch test"

        compose.setContent {
            MaterialTheme {
                AccessibleSwitchRow(
                    title = "Accessible switch test",
                    description = "A diagnostic control used to verify one semantic activation.",
                    checked = checked.value,
                    accessibleDescription = accessibleName,
                    onCheckedChange = { next ->
                        callbackCount += 1
                        checked.value = next
                    },
                    testTag = "isolated-accessible-switch",
                )
            }
        }

        compose.onNode(
            hasContentDescription(accessibleName).and(isToggleable()),
        ).assertExists().performClick()
        compose.waitUntil(timeoutMillis = 1_000) { checked.value }

        assertTrue(checked.value)
        assertEquals("One activation must call the switch callback once.", 1, callbackCount)
        compose.onNodeWithTag("isolated-accessible-switch").assertIsOn()
    }

    @Test
    fun creationOptionsStayFocusedOnRecordingImportAndLibraryVoices() {
        assertEquals(
            listOf(CreateMode.RECORD, CreateMode.IMPORT, CreateMode.LIBRARY),
            CreateMode.entries,
        )
    }

    @Test
    fun voiceScreenOffersBackupImportAndShowsPresetsByDefault() {
        compose.setContent { MaterialTheme { VoicesScreen(app, openModels = {}) } }

        compose.onNodeWithText("Import voice backup").assertExists()
        compose.onNodeWithText("Built-in voices (${spec.title})").assertExists()
        compose.onNodeWithText(spec.voices.first().label).assertExists()
    }

    @Test
    fun voiceScreenHidesPresetRowsButKeepsCustomVoiceControls() {
        val customName = "UI backup fixture"
        app.voices.createCustom(
            name = customName,
            origin = VoiceOrigin.IMPORTED,
            note = "Created by the feature UI test",
            reference = Audio(FloatArray(24_000) { 0.15f }, 24_000),
            consent = true,
        )
        app.prefs.showBuiltinVoices = false
        compose.setContent { MaterialTheme { VoicesScreen(app, openModels = {}) } }

        compose.onNodeWithText("Import voice backup").assertExists()
        compose.onNodeWithText(customName).assertExists()
        compose.onNodeWithText(spec.voices.first().label).assertDoesNotExist()
        compose.onNodeWithText(
            "Built-in voices are hidden. Pocket TTS can still use an internal fallback until you add a custom voice.",
        ).assertExists()
    }

    @Test
    fun savedVoiceMenuOffersAccessibleOriginalAndProcessedAudioPreviews() {
        val samples = FloatArray(24_000) { 0.1f }
        val id = app.voices.createCustom(
            name = "Preview menu fixture",
            origin = VoiceOrigin.IMPORTED,
            note = "Audio menu test",
            reference = Audio(samples.copyOf(), 24_000),
            consent = true,
            originalRecording = Audio(samples.copyOf(), 24_000),
        )
        compose.setContent { MaterialTheme { VoicesScreen(app, openModels = {}) } }

        compose.onNode(hasContentDescription("More options for Preview menu fixture")).performClick()
        compose.onNodeWithText("Play original recording").assertExists()
        compose.onNodeWithText("Play processed reference").assertExists()
        compose.onNodeWithText("Rebuild speaker embedding").assertExists()
        compose.onNodeWithText("Reprocess from preserved original recording").assertExists()
        assertTrue(app.voices.originalRecordingFile(id).isFile)
    }

    @Test
    fun longerCloneDialogOffersAnAccessibleActionToUseTheFullSelectedDuration() {
        app.voiceSettings.setReferenceProcessingOptions(
            app.voiceSettings.referenceProcessingOptions().copy(maxReferenceSeconds = 60.0),
        )
        compose.setContent { MaterialTheme { CreateVoiceDialog(app, spec.id, CreateMode.RECORD, onDismiss = {}) } }

        compose.onNodeWithText("Use all 60 seconds for cloning").assertExists()
        compose.onNodeWithText("Use all 60 seconds for cloning").performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            app.prefs.conditioningMaxSeconds(spec.id) == 60.0
        }
        compose.waitForIdle()

        assertEquals(60.0, app.prefs.conditioningMaxSeconds(spec.id), 0.001)
        compose.onNodeWithText(
            "This model's current encoder limit covers the selected 60 seconds.",
            substring = true,
        ).assertExists()
    }

    @Test
    fun settingsAcceptsCustomTemperature() {
        compose.setContent { MaterialTheme { SettingsScreen(app) } }

        compose.onNodeWithTag("system-temperature").performTextReplacement("0.75")
        compose.waitForIdle()

        compose.onNodeWithTag("system-temperature").assertTextContains("0.75")
        assertEquals(0.75f, app.prefs.systemTemperature, 0f)
    }

    @Test
    fun settingsAcceptsLargeCustomSamplerStepCount() {
        compose.setContent { MaterialTheme { SettingsScreen(app) } }
        assertFalse(app.prefs.systemLsdStepsEnabled)

        compose.onNode(hasContentDescription("Use a custom LSD sampler step count for system speech", substring = true).and(isToggleable())).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("system-lsd-steps").performTextReplacement("9223372036854775807")
        compose.waitForIdle()

        assertTrue(app.prefs.systemLsdStepsEnabled)
        assertEquals(Long.MAX_VALUE, app.prefs.systemLsdSteps)
    }

    @Test
    fun speakScreenExposesEditableMaximumLsdInputToScreenReaders() {
        compose.setContent { MaterialTheme { SpeakScreen(app, openModels = {}) } }

        compose.onNodeWithText("Generation settings").performClick()
        compose.onNodeWithTag("speak-temperature").performTextReplacement("0.75")
        compose.waitForIdle()
        compose.onNodeWithTag("speak-temperature").assertTextContains("0.75")
        compose.onNode(hasContentDescription("Use a custom LSD sampler step count for Speak", substring = true).and(isToggleable())).performClick()
        compose.onNodeWithTag("speak-lsd-steps").performTextReplacement("9223372036854775807")
        compose.waitForIdle()

        compose.onNodeWithTag("speak-lsd-steps").assertTextContains("9223372036854775807")
    }

    @Test
    fun settingsSwitchHidesAndRestoresBuiltInVoicesPreference() {
        compose.setContent { MaterialTheme { SettingsScreen(app) } }
        compose.onNodeWithText("Show built-in voices").assertExists()

        compose.onAllNodes(isToggleable())[0].performClick()
        compose.waitForIdle()
        assertFalse(app.prefs.showBuiltinVoices)

        compose.onAllNodes(isToggleable())[0].performClick()
        compose.waitForIdle()
        assertTrue(app.prefs.showBuiltinVoices)
    }

    @Test
    fun systemSpeechAdvancedControlsAreScreenReaderReachableAndPersist() {
        compose.setContent { MaterialTheme { SettingsScreen(app) } }

        val endOfSpeechSwitch = compose.onNode(
            hasContentDescription("Use a custom end-of-speech threshold for system speech", substring = true).and(isToggleable()),
        )
        endOfSpeechSwitch.performScrollTo().performClick()
        waitForTag("system-eos-threshold")
        compose.onNodeWithTag("system-eos-threshold").performTextReplacement("-5.5")
        compose.waitForIdle()

        assertEquals(-5.5f, app.prefs.systemEosThreshold, 0f)
        compose.onNodeWithText("Changes how easily the model decides a sentence has finished.", substring = true)
            .assertExists()
    }

    @Test
    fun speakScreenExposesNoiseAndChunkControlsWithPlainLanguageHelp() {
        compose.setContent { MaterialTheme { SpeakScreen(app, openModels = {}) } }
        compose.onNodeWithText("Generation settings").performClick()

        val noiseClampSwitch = compose.onNode(
            hasContentDescription("Limit random generation noise in Speak", substring = true).and(isToggleable()),
        )
        noiseClampSwitch.assertIsOff()
        noiseClampSwitch.performScrollTo().performClick()
        waitForTag("speak-noise-clamp")
        noiseClampSwitch.assertIsOn()
        compose.onNodeWithTag("speak-noise-clamp").performTextReplacement("0.5")
        compose.onNodeWithTag("speak-min-frames-eos").performTextReplacement("8")
        compose.waitForIdle()

        compose.onNodeWithText("Restricts random starting noise. It may make speech more restrained, but very low values can flatten the voice.")
            .assertExists()
        compose.onNodeWithTag("speak-noise-clamp").assertTextContains("0.5")
        compose.onNodeWithTag("speak-min-frames-eos").assertTextContains("8")
    }

    @Test
    fun voiceProcessingSwitchesAreAccessibleAndSaveTheirOptions() {
        compose.setContent { MaterialTheme { VoicesScreen(app, openModels = {}) } }
        compose.onNodeWithText("Voice preparation and conditioning settings").performClick()

        compose.onNode(
            hasContentDescription("Reduce quiet background noise in the voice reference", substring = true).and(isToggleable()),
        ).performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            app.prefs.referenceProcessingOptions().noiseReductionEnabled
        }
        compose.waitForIdle()

        assertTrue(app.prefs.referenceProcessingOptions().noiseReductionEnabled)
        compose.onNodeWithText(
            "Uses a lightweight noise gate to turn down very quiet sections. It is not studio-quality noise removal and can soften quiet syllables if set too strongly.",
        ).assertExists()
    }

    @Test
    fun conditioningLimitRequiresApplyAndReportsModelFrames() {
        compose.setContent { MaterialTheme { VoicesScreen(app, openModels = {}) } }
        compose.onNodeWithText("Voice preparation and conditioning settings").performClick()
        compose.onNodeWithTag("conditioning-max-seconds").performScrollTo().performTextReplacement("12")
        compose.waitForIdle()

        assertEquals(16.0, app.prefs.conditioningMaxSeconds(spec.id), 0.001)
        compose.onNodeWithTag("apply-conditioning-limit").assertIsEnabled()
        compose.onNodeWithTag("apply-conditioning-limit").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            app.prefs.conditioningMaxSeconds(spec.id) == 12.0
        }
        compose.waitForIdle()

        assertEquals(12.0, app.prefs.conditioningMaxSeconds(spec.id), 0.001)
        compose.onNodeWithText("The entered limit is about 150 frames.", substring = true).assertExists()
    }

    @Test
    fun conditioningCacheToggleHasAccessibleExplanationAndPersists() {
        compose.setContent { MaterialTheme { VoicesScreen(app, openModels = {}) } }
        compose.onNodeWithText("Voice preparation and conditioning settings").performClick()

        compose.onNode(
            hasContentDescription("Save and reuse speaker embedding cache for this model", substring = true).and(isToggleable()),
        ).performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 15_000) {
            !app.prefs.conditioningCacheEnabled(spec.id)
        }
        compose.waitForIdle()

        assertFalse(app.prefs.conditioningCacheEnabled(spec.id))
    }

    private fun waitForTag(tag: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private object FileRoots {
        fun clear(context: Context) {
            context.filesDir.resolve("voices").deleteRecursively()
            context.filesDir.resolve("models").deleteRecursively()
        }

        fun installMarker(context: Context, bundle: String) {
            context.filesDir.resolve("models/$bundle/.complete").apply {
                parentFile!!.mkdirs()
                writeText("feature-test")
            }
        }
    }
}
