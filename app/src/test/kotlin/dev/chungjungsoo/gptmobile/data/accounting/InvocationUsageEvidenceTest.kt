package dev.chungjungsoo.gptmobile.data.accounting

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class InvocationUsageEvidenceTest {
    @Test fun interimUsageNeverBecomesAReportedFinalOrAnEstimate() {
        val evidence = invocationUsageEvidence(Json.parseToJsonElement("""{"id":"invocation","inputTokens":8079,"observedInputTokens":5063,"inputTokenSource":"provider_reported_interim","outputTokens":2000,"outputTokenSource":"estimated"}""").jsonObject)
        assertEquals(JsonPrimitive(8079), evidence["input_accounted_or_reserved"])
        assertEquals(JsonPrimitive(5063), evidence["input_interim_reported"])
        assertEquals(JsonNull, evidence["input_final_reported"])
        assertEquals(JsonNull, evidence["input_estimate"])
        assertEquals(JsonPrimitive(2000), evidence["output_estimate"])
        assertEquals(JsonNull, evidence["output_final_reported"])
    }

    @Test fun immutableProviderLaneIsIndependentOfTheAccountedReservationLabel() {
        val usage = """{"invocation_id":"invocation","input":{"source":"provider_reported_interim"},"cost_confirmed":false}"""
        val row = kotlinx.serialization.json.JsonObject(Json.parseToJsonElement("""{"id":"invocation","inputTokens":11736,"observedInputTokens":8838,"inputTokenSource":"estimated","costMicros":500}""").jsonObject + ("usageEvidenceJson" to JsonPrimitive(usage)))
        val evidence = invocationUsageEvidence(row)
        assertEquals(JsonPrimitive(8838), evidence["input_interim_reported"])
        assertEquals(JsonPrimitive(11736), evidence["input_accounted_or_reserved"])
        assertEquals(JsonPrimitive("estimate_or_reservation_floor"), evidence["input_accounting_source"])
        assertEquals(JsonNull, evidence["cost_final"])
        assertEquals(JsonNull, evidence["input_final_reported"])
    }

    @Test fun legacyMeasuredTokenPriceIsNotAnObservedFinalCharge() {
        val row = Json.parseToJsonElement("""{"id":"invocation","status":"COMPLETED","costMicros":500,"usageEvidenceJson":"{\"invocation_id\":\"invocation\",\"cost_confirmed\":true}"}""").jsonObject
        val evidence = invocationUsageEvidence(row)
        assertEquals(JsonPrimitive(false), evidence["cost_confirmed"])
        assertEquals(JsonNull, evidence["cost_final"])
        assertEquals(JsonNull, evidence["provider_reported_cost_final"])
        assertEquals(JsonPrimitive(500), evidence["cost_accounted_or_reserved"])
    }

    @Test fun exactReportedDecimalIsExportedSeparatelyFromPriceMicros() {
        val charges = """{"status":"COMPLETE","currency":"USD","policy":"invocation-provider-reported-charges-v1","captureTruncated":false,"exclusions":{},"completeTotal":"0.000000012345678901"}"""
        val retained = Json.parseToJsonElement("""{"invocation_id":"invocation","cost_confirmed":false,"provider_reported_cost_confirmed":true,"provider_reported_charges":$charges}""")
        val row = kotlinx.serialization.json.JsonObject(Json.parseToJsonElement("""{"id":"invocation","status":"COMPLETED","costMicros":500}""").jsonObject + ("usageEvidenceJson" to JsonPrimitive(retained.toString())))
        val evidence = invocationUsageEvidence(row)
        assertEquals(JsonPrimitive("0.000000012345678901"), evidence["provider_reported_cost_final"])
        assertEquals(JsonPrimitive("USD"), evidence["provider_reported_currency"])
        assertEquals(JsonPrimitive(true), evidence["provider_reported_cost_confirmed"])
        assertEquals(JsonNull, evidence["cost_final"])
        val incomplete = row + ("usageEvidenceJson" to JsonPrimitive(retained.toString().replace("COMPLETE", "PARTIAL")))
        assertEquals(JsonNull, invocationUsageEvidence(kotlinx.serialization.json.JsonObject(incomplete))["provider_reported_cost_final"])
    }

    @Test fun explicitUnsentZeroRequiresTheSettledInvocationState() {
        val retained = """{"invocation_id":"invocation","cost_confirmed":true,"cost_basis":"not_dispatched"}"""
        val row = kotlinx.serialization.json.JsonObject(Json.parseToJsonElement("""{"id":"invocation","status":"NOT_DISPATCHED","costMicros":0}""").jsonObject + ("usageEvidenceJson" to JsonPrimitive(retained)))
        assertEquals(JsonPrimitive(0), invocationUsageEvidence(row)["cost_final"])
        assertEquals(JsonNull, invocationUsageEvidence(kotlinx.serialization.json.JsonObject(row + ("status" to JsonPrimitive("RUNNING"))))["cost_final"])
    }
}
