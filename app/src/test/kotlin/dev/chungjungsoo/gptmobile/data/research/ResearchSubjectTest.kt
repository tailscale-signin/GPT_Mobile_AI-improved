package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.research.academic.AcademicNativeClient
import dev.chungjungsoo.gptmobile.data.research.delivery.ResearchDeliveryPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResearchSubjectTest {
    private val task = "Benefits of hydrogen inhalation"
    private val questions = suggestResearchQuestions(task)

    @Test fun suggestedQuestionsSearchForTheSubjectInsteadOfTheReviewWording() {
        val plan = ReviewedResearchPlan.approve(task, questions, "Full report").contract(task)
        assertEquals(
            listOf(
                "hydrogen inhalation randomized controlled trial",
                "hydrogen inhalation systematic review",
                "hydrogen inhalation safety adverse effects"
            ),
            plan.queries.map { it.text }
        )
        // The reader still sees the question that was approved.
        assertEquals(questions.map { it.text }, plan.questions.map { it.text })
        assertTrue(plan.queries.none { "disagree" in it.text || "strongest" in it.text })
    }

    @Test fun nonMedicalSubjectsKeepNeutralSearchTerms() {
        val request = "Rust adoption in embedded firmware"
        val queries = suggestResearchQuestions(request).map { ResearchSubject.searchText(it.text) }
        assertEquals(listOf(request, "$request conflicting findings", "$request limitations"), queries)
    }

    @Test fun writtenQuestionsAreSentUnchanged() {
        val question = "Does it help after liver surgery — and in whom?"
        assertEquals(question, ResearchSubject.searchText(question))
        assertEquals(question, ResearchSubject.of(question))
    }

    @Test fun gapSearchesDropTheReviewWordingToo() {
        val queries = researchGapQueries(questions, questions.map { it.id }.toSet(), emptyList(), emptyList())
        assertEquals(listOf("$task primary evidence", "$task research findings"), queries)
    }

    @Test fun papersThatOnlyShareReviewWordsOrOneSubjectWordAreRejected() {
        fun accepted(title: String, abstract: String = "") = ResearchDeliveryPacket.onSubject(task, questions.map { it.text }, title, abstract)
        // Titles returned by the failed run on 28 December 2026.
        for (title in listOf(
            "Where Historians Disagree",
            "Where to Find Compensation and Benefits Sources on the Web",
            "Testing ER = EPR with Hydrogen",
            "Elastocapillary network model of inhalation",
            "In-vitro and Particle Image Velocimetry Studies of Dry Powder Inhalers",
            "Oxidation-resilient structural modifications in Nickel-functionalized 3D-graphene for hydrogen storage applications",
            "Do funding applications where peer reviewers disagree have higher citations? A cross-sectional study"
        )) {
            assertFalse(title, accepted(title))
        }
        assertTrue(accepted("Effect of Inhalation of Hydrogen Gas on Postoperative Recovery After Hepatectomy: A Randomized, Double-Blind, Placebo-Controlled Trial"))
        assertTrue(accepted("Molecular hydrogen therapy in musculoskeletal conditions", "Hydrogen was given by inhalation or as hydrogen-rich water."))
    }

    @Test fun aWrittenQuestionCanStillAdmitItsOwnWording() {
        assertTrue(ResearchDeliveryPacket.onSubject("Compare VR headsets", listOf("Which has the lowest motion-to-photon latency?"), "Measuring motion-to-photon latency", ""))
    }

    @Test fun arxivRequiresEverySubjectWord() {
        assertEquals("all:hydrogen AND all:inhalation", AcademicNativeClient.arxivQuery("hydrogen inhalation randomized controlled trial"))
        assertEquals("all:ti:\"hydrogen inhalation\"", AcademicNativeClient.arxivQuery("ti:\"hydrogen inhalation\""))
    }

    @Test fun titlesAboutTheWholeSubjectAreReadFirst() {
        fun lead(id: String, title: String) = ResearchSource(id, "https://example.org/$id", title, status = "Metadata only", paperId = "doi:$id")
        val sulfide = lead("S1", "Hydrogen Sulfide in Balneology: Physiology, Evidence, and Clinical Translation")
        val trial = lead("S2", "Effect of Inhalation of Hydrogen Gas on Postoperative Recovery After Hepatectomy")
        val ranked = ResearchSourceDiversity.prioritizeForQuestions(
            listOf(sulfide, trial),
            emptyList(),
            questions,
            questions.map { it.id }.toSet(),
            false,
            task,
            dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort.BALANCED,
            2026
        )
        assertEquals(listOf("S2", "S1"), ranked.map { it.id })
    }
}
