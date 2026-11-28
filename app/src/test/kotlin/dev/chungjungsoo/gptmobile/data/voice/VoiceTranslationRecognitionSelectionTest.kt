package dev.chungjungsoo.gptmobile.data.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceTranslationRecognitionSelectionTest {
    @Test
    fun automaticTranslationKeepsAndroidRecognitionForEveryLocalModel() {
        for (model in VoiceRecognitionModel.entries) {
            for (selected in VoiceRecognitionBackend.entries) {
                assertEquals(
                    VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
                    SpeechLanguages.translationRecognitionBackend(null, selected, model)
                )
            }
        }
    }

    @Test
    fun automaticTranslationUsesTheSelectedMultilingualLocalModelForBothLanguages() {
        for (pair in listOf(listOf("en-US", "fr-FR"), listOf("fr-CA", "en-GB"), listOf("de-DE", "pt-BR"))) {
            for (model in VoiceRecognitionModel.entries) {
                assertEquals(
                    if (model == VoiceRecognitionModel.NEMOTRON_3_5) VoiceRecognitionBackend.LOCAL_MOONSHINE else VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
                    SpeechLanguages.translationRecognitionBackend(null, VoiceRecognitionBackend.LOCAL_MOONSHINE, model, pair)
                )
                assertEquals(
                    VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
                    SpeechLanguages.translationRecognitionBackend(null, VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, model, pair)
                )
            }
        }
    }

    @Test
    fun automaticRecognitionRejectsIncompleteDuplicateMalformedAndUnsupportedPairs() {
        for (pair in listOf(
            emptyList(),
            listOf("fr-FR"),
            listOf("en-US", "fr-FR", "de-DE"),
            listOf("en-US", "en-GB"),
            listOf("fr-FR", "fr-CA"),
            listOf("en-US", "zz-ZZ"),
            listOf("en-US", "fr-FR\nprivate"),
            listOf("en-US", "und")
        )) {
            assertEquals(
                VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE,
                SpeechLanguages.translationRecognitionBackend(null, VoiceRecognitionBackend.LOCAL_MOONSHINE, VoiceRecognitionModel.NEMOTRON_3_5, pair)
            )
        }
    }

    @Test
    fun anExplicitSourceCanUseEachSelectedLocalModelsSupportedLanguages() {
        val cases = listOf(
            VoiceRecognitionModel.MOONSHINE_SMALL to "en-CA",
            VoiceRecognitionModel.ZIPFORMER_EN to "en-GB",
            VoiceRecognitionModel.ZIPFORMER_FR to "fr-CA",
            VoiceRecognitionModel.NEMOTRON_3_5 to "fr-FR",
            VoiceRecognitionModel.NEMOTRON_3_5 to "pt-PT",
            VoiceRecognitionModel.NEMOTRON_3_5 to "de-DE"
        )
        for ((model, language) in cases) {
            assertEquals(VoiceRecognitionBackend.LOCAL_MOONSHINE, SpeechLanguages.translationRecognitionBackend(language, VoiceRecognitionBackend.LOCAL_MOONSHINE, model))
        }
    }

    @Test
    fun explicitSourcesOutsideTheSelectedModelsLanguagesUseAndroid() {
        val cases = listOf(
            VoiceRecognitionModel.MOONSHINE_MEDIUM to "fr-FR",
            VoiceRecognitionModel.ZIPFORMER_EN to "fr-CA",
            VoiceRecognitionModel.ZIPFORMER_FR to "en-US",
            VoiceRecognitionModel.NEMOTRON_3_5 to "xx"
        )
        for ((model, language) in cases) {
            assertEquals(VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, SpeechLanguages.translationRecognitionBackend(language, VoiceRecognitionBackend.LOCAL_MOONSHINE, model))
        }
    }

    @Test
    fun aSavedAndroidChoiceIsNotReplacedWhenTheLocalModelAlsoSupportsTheSource() {
        for (model in VoiceRecognitionModel.entries) {
            for (language in listOf("en-US", "fr-CA", "pt-BR")) {
                assertEquals(VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, SpeechLanguages.translationRecognitionBackend(language, VoiceRecognitionBackend.ANDROID_SPEECH_SERVICE, model))
            }
        }
    }
}
