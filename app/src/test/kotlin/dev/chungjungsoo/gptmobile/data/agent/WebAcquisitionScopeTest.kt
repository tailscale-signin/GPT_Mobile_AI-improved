package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAcquisitionScopeTest {
    @Test fun explicitRestrictionsOverrideFreshnessAndSearchKeywords() {
        for (request in listOf(
            "Avoid web search. Latest news in Toronto?",
            "Don’t use the internet. Search for current weather.",
            "No web_search. Latest prices?",
            "Do not use any external tools. Search for headlines.",
            "Look it up without using the web.",
            "Never search online for this.",
            "Please use only the attached documents. Latest headlines?",
            "Only use the attached documents. Latest headlines?",
            "Only use the supplied text. Search for today's headlines.",
            "Offline only. Test websearch and crawler."
        )) {
            assertEquals(request, WebAcquisitionScope(false, false, false), WebAcquisitionScope.from(request))
            assertFalse(request, SourceAcquisitionIntent.from(request).required)
        }
    }

    @Test fun aSharedNegationAppliesToBothAlternatives() {
        for (request in listOf(
            "Don't browse or search for news.",
            "Don’t search or read https://example.org",
            "Do not search the web or open the supplied links.",
            "Find the date without crawling or searching online."
        )) {
            assertEquals(request, WebAcquisitionScope(false, false, false), WebAcquisitionScope.from(request))
            assertFalse(request, SourceAcquisitionIntent.from(request).required)
        }
    }

    @Test fun localTargetDoesNotRequestPublicSearch() {
        for (request in listOf(
            "Search my saved chats for latest news.",
            "Search for Orion in my notes.",
            "Search my notes for web search examples.",
            "Search my saved docs for current prices.",
            "Search the attached documents for weather reports.",
            "Search this repository for login errors.",
            "Search our GitHub issues for this exception.",
            "Look it up in my files."
        )) {
            assertEquals(request, WebAcquisitionScope(false, false, true), WebAcquisitionScope.from(request))
            assertFalse(request, SourceAcquisitionIntent.from(request).required)
        }
    }

    @Test fun publicSubjectsAndDiagnosticsRemainAvailable() {
        for (request in listOf(
            "Search GitHub docs for Actions quotas.",
            "Search GitHub Issues API documentation.",
            "Search online for local files in Android.",
            "Search the web for GitHub issue templates.",
            "Search for open-source note apps.",
            "Test websearch and crawler."
        )) {
            assertTrue(request, WebAcquisitionScope.from(request).automatic)
            assertTrue(request, SourceAcquisitionIntent.from(request).search)
        }
    }

    @Test fun pageExclusionsAndLinkedRequestsRespectSeparateActions() {
        for (request in listOf(
            "Search for film news without crawling.",
            "Search the web, but do not follow these links.",
            "Search for articles, don't open the supplied URLs."
        )) {
            assertEquals(request, WebAcquisitionScope(true, false, false), WebAcquisitionScope.from(request))
        }
        for (link in listOf("<https://example.org/>", "[Details](https://example.org/)", "https://example.org/")) {
            assertEquals(WebAcquisitionScope(false, true, false), WebAcquisitionScope.from("Read $link without searching."))
        }
    }

    @Test fun separateInstructionsRetainOnlyTheRequestedOperation() {
        assertEquals(WebAcquisitionScope(false, true, false), WebAcquisitionScope.from("Do not search. Read the supplied URL only."))
        assertEquals(WebAcquisitionScope(false, true, false), WebAcquisitionScope.from("Do not search. Read https://example.org."))
        assertEquals(WebAcquisitionScope(true, false, false), WebAcquisitionScope.from("Do not browse. Search for titles only."))
        assertEquals(WebAcquisitionScope(true, false, false), WebAcquisitionScope.from("Do not browse, but search for news."))
        val mixed = WebAcquisitionScope.from("Search my notes for the report and search the web for the release date.")
        assertTrue(mixed.searchAllowed)
        assertFalse(mixed.automatic)
    }
}
