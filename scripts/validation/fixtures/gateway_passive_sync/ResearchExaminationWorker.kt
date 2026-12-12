package dev.chungjungsoo.gptmobile.data.research.work

import android.content.Context
import dev.chungjungsoo.gptmobile.data.research.feature.ResearchArchiveRepository

object ResearchExaminationWorker {
    suspend fun reconcile(context: Context, archive: ResearchArchiveRepository, reconsider: Boolean) = Unit
}
