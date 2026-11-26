package dev.roy.applibrary.lsp.route2

import org.junit.Assert.assertEquals
import org.junit.Test
import dev.roy.applibrary.lsp.route2.Route2StoredCandidate.Result

class Route2StoredCandidateTest {
    private fun scan(rows: List<List<Pair<String, Int>>>, store: Set<Pair<String, Int>> = setOf("A" to 0)) =
        Route2StoredCandidate.inspect(rows, { it }, { it in store })

    @Test fun decorationOnlyIsNotRealContent() { assertEquals(Result.NoRealItems,scan(listOf(emptyList(),emptyList()))) }
    @Test fun anotherProfileOrRemovedItemDoesNotMatch() { assertEquals(Result.StaleOrRestricted,scan(listOf(listOf("A" to 10, "B" to 0)))) }
    @Test fun sameUserAndComponentIsOneCandidateNotACompleteList() { assertEquals(Result.Present,scan(listOf(emptyList(),listOf("A" to 0)))) }
    @Test fun boundedPartialScanIsUnknownNotEmpty() { assertEquals(Result.Unknown,scan(List(80){emptyList()})); assertEquals(Result.Unknown,scan(listOf(List(80){"B" to 0}))) }
    @Test fun failingHostLookupIsUnknown() { assertEquals(Result.Unknown,Route2StoredCandidate.inspect(listOf(1),{listOf(it)},{error("window changed")})) }
}
