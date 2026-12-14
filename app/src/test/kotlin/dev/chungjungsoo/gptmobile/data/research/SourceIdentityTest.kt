package dev.chungjungsoo.gptmobile.data.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceIdentityTest {
    @Test fun canonicalUrlDropsTrackingAndDefaultPortButKeepsMeaningfulQuery() {
        assertEquals(
            "https://example.org/article?id=4",
            SourceIdentity.canonicalResearchUrl("HTTPS://WWW.Example.org:443/article?utm_source=search&id=4#section")
        )
        assertNotEquals(
            SourceIdentity.canonicalResearchUrl("https://example.org/article?id=4"),
            SourceIdentity.canonicalResearchUrl("https://example.org/article?id=5")
        )
    }

    @Test fun doiAndPubmedIdentitiesAreNormalizedAndTakePrecedence() {
        val doi = SourceIdentity.create("https://publisher.example/item", doi = "https://doi.org/10.1234/ABC.XY")
        assertEquals("doi:10.1234/abc.xy", doi.equivalenceKey)
        assertEquals("pmid:12345", SourceIdentity.create("https://pubmed.ncbi.nlm.nih.gov/12345", pmid = "12345").equivalenceKey)
    }

    @Test fun unsafeOrInvalidIdentifiersAreIgnored() {
        val identity = SourceIdentity.create("file:///etc/passwd", doi = "not-a-doi", pmid = "1 OR 1=1")
        assertEquals("", identity.canonicalUrl)
        assertEquals("", identity.doi)
        assertEquals("", identity.pmid)
        assertTrue(identity.equivalenceKey.isEmpty())
    }

    @Test fun doiResolverUrlsShareTheExplicitDoiIdentity() {
        for (url in listOf("https://doi.org/10.1234/ABC.XY", "https://dx.doi.org/10.1234/ABC.XY")) {
            assertEquals("doi:10.1234/abc.xy", SourceIdentity.create(url).equivalenceKey)
        }
    }

    @Test fun frontiersRepresentationIsNotPartOfItsDoiButArbitraryDoiSlashesRemain() {
        val stem = "https://www.frontiersin.org/journals/cardiovascular-medicine/articles/10.3389/fcvm.2024.1391282"
        for (representation in listOf("full", "abstract", "pdf", "epub", "xml")) {
            assertEquals("10.3389/fcvm.2024.1391282", SourceIdentity.create("$stem/$representation?utm_source=search").doi)
        }
        assertEquals("10.1234/path/full", SourceIdentity.create("https://doi.org/10.1234/path/full").doi)
        assertEquals("10.1234/path/full", SourceIdentity.normalizeDoi("10.1234/path/full"))
        assertEquals("10.1234/path/full", SourceIdentity.create("https://publisher.example/article/10.1234/path/full").doi)
    }

    @Test fun revisionAndSourceQueryParametersRetainDocumentMeaning() {
        val main = SourceIdentity.canonicalResearchUrl("https://example.org/article?ref=main&source=original&utm_campaign=ads")
        val corrected = SourceIdentity.canonicalResearchUrl("https://example.org/article?source=corrected&ref=release")
        assertEquals("https://example.org/article?ref=main&source=original", main)
        assertNotEquals(main, corrected)
    }

    @Test fun observedBibliographicAliasesRemainAvailableAlongsideThePreferredIdentity() {
        val identity = SourceIdentity.create("https://pmc.ncbi.nlm.nih.gov/articles/PMC12345/", doi = "10.1234/Study", pmid = "67890")
        assertEquals("doi:10.1234/study", identity.equivalenceKey)
        assertTrue(identity.workAliases.containsAll(setOf("doi:10.1234/study", "pmid:67890", "pmcid:PMC12345", "url:https://pmc.ncbi.nlm.nih.gov/articles/PMC12345/")))
    }
}
