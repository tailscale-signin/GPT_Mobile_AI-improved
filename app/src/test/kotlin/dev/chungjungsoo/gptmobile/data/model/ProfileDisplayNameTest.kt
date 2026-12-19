package dev.chungjungsoo.gptmobile.data.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileDisplayNameTest {
    @Test fun displayNamesRetainTheUsersNameWithoutTechnicalFallbacks() {
        assertEquals("Writing partner", aiProfileDisplayName("Writing partner"))
        assertEquals("Unnamed profile", aiProfileDisplayName(""))
        assertEquals("Unnamed profile", aiProfileDisplayName("   "))
    }

    @Test fun betaDisplayMetadataDoesNotChangeTheRawName() {
        val name = "GitHub"
        assertEquals("GitHub (BETA)", FeatureMaturity.BETA.displayTitle(name))
        assertEquals("GitHub", name)
        assertEquals("Voice Chat", FeatureMaturity.STABLE.displayTitle("Voice Chat"))
    }
}
