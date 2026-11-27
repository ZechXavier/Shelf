package dev.roy.applibrary.lsp.route3.ui

import org.junit.Assert.*
import org.junit.Test

class Route3OwnedIconTest {
    private class Candidate(val type: String)
    private class Fixture {
        val calls = mutableListOf<String>()
        var current: Candidate? = null
        val slot = Route3IconSlot<Candidate> { value -> current = value; calls += value?.type ?: "clear" }
        fun own(icon: Candidate) = Route3OwnedIcon(icon) { value, published -> calls += "release:${value.type}:$published" }
    }

    @Test fun displaysTheExactNativeObjectWithoutCloningOrTypeConversion() {
        val f = Fixture()
        val icon = Candidate("OEM")
        val owned = f.own(icon)
        f.slot.deliver(owned)
        assertSame(icon, f.current)
        f.slot.clear(); f.slot.clear(); owned.close()
        assertNull(f.current)
        assertEquals(1, f.calls.count { it == "release:OEM:true" })
    }

    @Test fun staleResultsAreDiscardedWithoutPublishing() {
        val f = Fixture()
        val stale = f.own(Candidate("stale"))
        stale.close(); stale.close()
        assertEquals(listOf("release:stale:false"), f.calls)
    }

    @Test fun replacementDetachesOldBeforeReleasingAndPreservesNewIdentity() {
        val f = Fixture()
        val old = Candidate("old"); val fresh = Candidate("new")
        f.slot.deliver(f.own(old)); f.slot.deliver(f.own(fresh))
        assertSame(fresh, f.current)
        assertTrue(f.calls.indexOf("clear") < f.calls.indexOf("release:old:true"))
        f.slot.clear()
        assertEquals(1, f.calls.count { it == "release:new:true" })
    }

    @Test fun reentrantClearCannotOverwriteTheNewerIcon() {
        val log = mutableListOf<String>()
        val newIcon = Candidate("newer")
        val newer = Route3OwnedIcon(newIcon) { _, published -> log += "newer:$published" }
        val stale = Route3OwnedIcon(Candidate("stale")) { _, published -> log += "stale:$published" }
        var shown: Candidate? = null
        var reenter = false
        lateinit var slot: Route3IconSlot<Candidate>
        slot = Route3IconSlot { value ->
            shown = value
            if (value == null && reenter) {
                reenter = false
                slot.deliver(newer)
            }
        }
        reenter = true
        slot.deliver(stale)
        assertSame(newIcon, shown)
        assertEquals(listOf("stale:false"), log)
        slot.clear()
        assertEquals(listOf("stale:false", "newer:true"), log)
    }

    @Test fun cancelledMaterialCannotBePublishedEvenIfDeliveredLate() {
        val f = Fixture()
        val owned = f.own(Candidate("late"))
        owned.close()
        assertTrue(runCatching { f.slot.deliver(owned) }.isFailure)
        assertNull(f.current)
        assertEquals(1, f.calls.count { it == "release:late:false" })
    }

    @Test fun viewAssignmentFailureStillDropsOwnedResource() {
        val events = mutableListOf<String>()
        val icon = Candidate("x")
        val slot = Route3IconSlot<Candidate> { if (it != null) error("partially attached") }
        val owned = Route3OwnedIcon(icon) { _, published -> events += "released:$published" }
        assertTrue(runCatching { slot.deliver(owned) }.isFailure)
        owned.close()
        assertEquals(listOf("released:true"), events)
    }
}
