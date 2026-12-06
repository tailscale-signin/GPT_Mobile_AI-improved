package dev.chungjungsoo.gptmobile.data.diagnostics
object IssueReportCodes { fun known(code: String?): String? = code }
object IssueReportContext { fun identifierHash(namespace: String, value: String?): String = "host-reporting-port" }
