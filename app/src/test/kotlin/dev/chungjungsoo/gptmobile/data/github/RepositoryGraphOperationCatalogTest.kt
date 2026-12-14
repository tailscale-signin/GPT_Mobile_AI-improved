package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositoryGraphOperationCatalogTest {
    @Test fun boundedSourceRetrievalIsAReadWhileIndexNotesAndProviderKeepTheirAuthority() {
        val bundle = requireNotNull(RepositoryGraphOperationCatalog.find("task_context_bundle"))
        assertTrue(bundle.readOnly)
        assertTrue(bundle.replayableRead)
        assertEquals(RepositoryGraphOperationCatalog.Effect.SOURCE_READ_WITH_CACHE, bundle.effect)
        assertEquals(RepositoryGraphOperationCatalog.Authority.SELECTED_REPOSITORY_READ, bundle.authority)
        for (name in listOf("index", "note", "provider")) {
            val operation = requireNotNull(RepositoryGraphOperationCatalog.find(name))
            assertFalse(name, operation.readOnly)
            assertFalse(name, operation.replayableRead)
            assertFalse(name, operation.authority == RepositoryGraphOperationCatalog.Authority.SELECTED_REPOSITORY_READ)
        }
        val federated = requireNotNull(RepositoryGraphOperationCatalog.find("federated"))
        assertTrue(federated.readOnly)
        assertFalse(federated.replayableRead)
        assertEquals(RepositoryGraphOperationCatalog.Authority.EACH_REPOSITORY_READ, federated.authority)
    }

    @Test fun onlyExactNativeActionsHaveAnIdentity() {
        assertEquals(RepositoryGraphOperationCatalog.operations.size, RepositoryGraphOperationCatalog.actions.size)
        for (name in listOf("task_context_bundle", "unreachable", "notes")) assertTrue(requireNotNull(RepositoryGraphOperationCatalog.find(name)).replayableRead)
        for (name in listOf("", "Task_Context_Bundle", "query:delete", "note\nquery", "status__external", "unknown")) assertNull(name, RepositoryGraphOperationCatalog.find(name))
    }
}
