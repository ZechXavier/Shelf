package dev.roy.applibrary.lsp.route3.catalog

import org.junit.Assert.*
import org.junit.Test

class Route3SingleIconDeliveryTest {
    private data class App(val component: String, val profile: Int)
    private class Sample { var released = 0 }
    private val app = App("notes/Main", 10)
    private fun delivery() = Route3SingleIconDelivery<App, Sample>(app) { it.released++ }

    @Test fun unrelatedComponentAndProfileCannotConsumeTheMatchingAppAttempt() {
        val delivery = delivery()
        for (other in listOf(app.copy(component = "notes/Editor"), app.copy(profile = 0))) {
            assertNull(delivery.take(other, { error("foreign authority") }, { error("foreign source") }, { false }))
        }
        val material = Sample()
        assertSame(material, delivery.take(app, { true }, { material }, { true }))
        assertEquals(0, material.released)
        assertNull(delivery.take(app, { error("replay") }, { error("replay") }, { true }))
    }

    @Test fun staleCatalogOrClosedPageDoesNotReadNativeSample() {
        val delivery = delivery()
        assertNull(delivery.take(app, { false }, { error("uncommitted read") }, { true }))
        assertNull(delivery.take(app, { true }, { error("attempt was spent") }, { true }))
    }

    @Test fun sourceChangeDuringAcquisitionReleasesOnlyTheUnpublishedSample() {
        val delivery = delivery()
        val material = Sample()
        var current = true
        assertNull(delivery.take(app, { current }, { current = false; material }, { true }))
        assertEquals(1, material.released)
        assertNull(delivery.take(app, { true }, { error("retry") }, { true }))
        assertEquals(1, material.released)
    }

    @Test fun wrongNativeIdentityOrVerificationFaultCannotLeakAcquiredMaterial() {
        for (fault in listOf(false, true)) {
            val delivery = delivery()
            val material = Sample()
            assertNull(delivery.take(app, { true }, { material }, {
                if (fault) throw NoSuchMethodError("OEM changed") else false
            }))
            assertEquals(1, material.released)
        }
    }

    @Test fun synchronousReentryCannotGetOrReplaceTheOneSample() {
        val delivery = delivery()
        val material = Sample()
        assertSame(material, delivery.take(app, {
            assertNull(delivery.take(app, { error("nested authority") }, { error("nested source") }, { true }))
            true
        }, { material }, { true }))
        assertEquals(0, material.released)
    }

    @Test fun scopeFailureAfterMatchingReleasesMaterialBeforeReturning() {
        var reads = 0
        val delivery = delivery()
        val material = Sample()
        assertNull(delivery.take(app, { if (++reads == 1) true else throw IllegalStateException("window ended") },
            { material }, { true }))
        assertEquals(1, material.released)
    }
}
