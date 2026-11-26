package dev.roy.applibrary.lsp

import dev.roy.applibrary.lsp.ShelfDebugJournal.Event
import org.junit.Assert.*
import org.junit.Test

class ShelfDebugJournalTest {
    @Test fun disabledCaptureDoesNotRecord() {
        val journal = ShelfDebugJournal()
        journal.record(1, Event.EDGE_BEGIN)
        val text = journal.snapshot(2)
        assertTrue(text.contains("capture=0 active=false events=0"))
        assertFalse(text.contains("EDGE_BEGIN"))
    }

    @Test fun bufferOverwritesOldestAndPreservesSequence() {
        val journal = ShelfDebugJournal(3)
        journal.configure(1, 100, 1_000)
        journal.record(101, Event.INPUT_CLAIMED)
        journal.record(102, Event.EDGE_BEGIN, session = 4, transaction = 5)
        journal.record(103, Event.EDGE_FINISHED)
        journal.configure(0, 104, 0)
        val text = journal.snapshot(105)
        assertTrue(text.contains("events=3 overwritten=2"))
        assertTrue(text.contains("3 2 EDGE_BEGIN 4 5 0 0 0"))
        assertTrue(text.contains("CAPTURE_STOPPED"))
        assertFalse(text.contains("INPUT_CLAIMED"))
    }

    @Test fun delayedObservationCannotWriteIntoAReplacementRecording() {
        val journal = ShelfDebugJournal()
        journal.configure(1, 100, 25)
        journal.configure(2, 101, 25)
        journal.record(102, Event.R2_NATIVE_CONTENT, expectedCapture = 1)
        journal.record(103, Event.R2_NATIVE_CONTENT, expectedCapture = 0)
        journal.record(104, Event.SNAPSHOT, expectedCapture = 2)
        val text = journal.snapshot(105)
        assertTrue(text.contains("capture=2 active=true events=2"))
        assertFalse(text.contains("R2_NATIVE_CONTENT"))
        assertTrue(text.contains("SNAPSHOT"))
    }

    @Test fun repeatedIdDoesNotExtendCaptureAndExpiredSnapshotRemains() {
        val journal = ShelfDebugJournal()
        journal.configure(7, 100, 25)
        journal.configure(7, 105, 1_000)
        journal.record(124, Event.SNAPSHOT)
        journal.record(125, Event.EDGE_BEGIN)
        val text = journal.snapshot(130)
        assertTrue(text.contains("capture=7 active=false"))
        assertTrue(text.contains("3 25 CAPTURE_EXPIRED"))
        assertFalse(text.contains("EDGE_BEGIN"))
        journal.configure(8, 131, 25)
        assertTrue(journal.snapshot(132).contains("capture=8 active=true events=1"))
    }
}
