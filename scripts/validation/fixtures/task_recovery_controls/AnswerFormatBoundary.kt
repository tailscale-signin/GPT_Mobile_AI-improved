package dev.chungjungsoo.gptmobile.data.agent

/** The real request classifier constructs this unused value; no formatting result is supplied. */
class CombinedAnswerPolicy private constructor() {
    val responseDetail: ResponseDetail get() = error("Answer formatting is not executed")

    companion object {
        fun from(request: String): CombinedAnswerPolicy = CombinedAnswerPolicy()
    }
}

class ResponseDetail private constructor() {
    fun instruction(): String = error("Answer formatting is not executed")
}
