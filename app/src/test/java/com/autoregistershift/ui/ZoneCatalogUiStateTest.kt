package com.autoregistershift.ui

import com.autoregistershift.model.PeakHourZone
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ZoneCatalogUiStateTest {
    @Test fun catalogReadFailureRemovesPreviouslyLoadedZonesAndShowsRetryError() = runBlocking {
        val zone = PeakHourZone("live:a", "live", "Quận 1", 1000)
        val states = flow {
            emit(listOf(zone))
            throw IOException("database unavailable")
        }.asZoneCatalogUiState("live").toList()
        assertTrue(states.first().isLoading)
        assertEquals(listOf(zone), states[1].zones)
        assertTrue(states.last().zones.isEmpty())
        assertFalse(states.last().isLoading)
        assertNotNull(states.last().errorMessage)
    }

    @Test fun resubscriptionAfterRetryCanRecoverWithoutInventingOrMixingCatalogEntries() = runBlocking {
        val live = PeakHourZone("live:a", "live", "Quận 1", 1000)
        val simulator = PeakHourZone("test:b", "test", "Thủ Đức", 1000)
        var attempts = 0
        val upstream = flow {
            attempts++
            if (attempts == 1) throw IOException("temporarily unavailable")
            emit(listOf(live, simulator))
        }
        assertNotNull(upstream.asZoneCatalogUiState("live").toList().last().errorMessage)
        val recovered = upstream.asZoneCatalogUiState("live").toList().last()
        assertNull(recovered.errorMessage)
        assertEquals(listOf(live), recovered.zones)
    }

    @Test fun validEmptyCatalogRemainsEmptyAndIsNotReportedAsAnError() = runBlocking {
        val state = flowOf(emptyList<PeakHourZone>()).asZoneCatalogUiState("live").toList().last()
        assertTrue(state.zones.isEmpty())
        assertNull(state.errorMessage)
        assertFalse(state.isLoading)
    }

    @Test fun cancellationIsNeverConvertedIntoARetryableDatabaseError() = runBlocking {
        try {
            flow<List<PeakHourZone>> { throw CancellationException("leaving screen") }
                .asZoneCatalogUiState("live").toList()
            fail("Cancellation must propagate")
        } catch (expected: CancellationException) {
            assertEquals("leaving screen", expected.message)
        }
    }
}
