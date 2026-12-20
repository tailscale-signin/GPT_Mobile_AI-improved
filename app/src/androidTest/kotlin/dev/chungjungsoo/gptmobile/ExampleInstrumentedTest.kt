package dev.chungjungsoo.gptmobile

import android.content.res.Configuration
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun nexusBrandRetainsInstalledAppIdentity() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val expectedId = if (BuildConfig.GENIEX_ENABLED) "dev.melo.gptmobile.improved.geniex" else "dev.melo.gptmobile.improved"
        val suffix = if (BuildConfig.BUILD_TYPE == "nativeSmoke") ".nativesmoke" else ""
        assertEquals(expectedId + suffix, app.packageName)
        assertEquals("Nexus AI", app.applicationInfo.loadLabel(app.packageManager).toString())
    }

    @Test
    fun launcherTileAndOnboardingShareTheBrandAcrossLocales() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        for (tag in listOf("en", "ar", "de", "ja", "ko-KR", "pt-BR", "ta", "zh-CN")) {
            val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
            val localized = app.createConfigurationContext(config)
            for (id in listOf(R.string.app_name, R.string.quick_settings_tile_name, R.string.onboarding_brand)) {
                assertEquals(tag, "Nexus AI", localized.getString(id))
            }
        }
    }
}
