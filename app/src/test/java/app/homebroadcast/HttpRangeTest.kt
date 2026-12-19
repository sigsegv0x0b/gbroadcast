package app.homebroadcast

import app.homebroadcast.http.ByteRange
import app.homebroadcast.http.HttpRange
import app.homebroadcast.http.RangeOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

class HttpRangeTest {
    @Test
    fun noHeaderIsFull() {
        assertEquals(RangeOutcome.Full, HttpRange.parse(null, 1000))
        assertEquals(RangeOutcome.Full, HttpRange.parse("", 1000))
    }

    @Test
    fun openEndedRange() {
        assertEquals(RangeOutcome.Partial(ByteRange(0, 999)), HttpRange.parse("bytes=0-", 1000))
        assertEquals(RangeOutcome.Partial(ByteRange(500, 999)), HttpRange.parse("bytes=500-", 1000))
    }

    @Test
    fun closedRange() {
        assertEquals(RangeOutcome.Partial(ByteRange(0, 99)), HttpRange.parse("bytes=0-99", 1000))
        assertEquals(RangeOutcome.Partial(ByteRange(900, 999)), HttpRange.parse("bytes=900-2000", 1000))
    }

    @Test
    fun suffixRange() {
        assertEquals(RangeOutcome.Partial(ByteRange(900, 999)), HttpRange.parse("bytes=-100", 1000))
        assertEquals(RangeOutcome.Partial(ByteRange(0, 999)), HttpRange.parse("bytes=-5000", 1000))
    }

    @Test
    fun unsatisfiableRanges() {
        assertEquals(RangeOutcome.Unsatisfiable, HttpRange.parse("bytes=1000-", 1000))
        assertEquals(RangeOutcome.Unsatisfiable, HttpRange.parse("bytes=500-100", 1000))
        assertEquals(RangeOutcome.Unsatisfiable, HttpRange.parse("bytes=-0", 1000))
        assertEquals(RangeOutcome.Unsatisfiable, HttpRange.parse("bytes=0-", 0))
    }

    @Test
    fun malformedOrUnknownUnitsFallBackToFull() {
        assertEquals(RangeOutcome.Full, HttpRange.parse("items=0-5", 1000))
        assertEquals(RangeOutcome.Full, HttpRange.parse("bytes=abc-def", 1000))
        assertEquals(RangeOutcome.Full, HttpRange.parse("bytes=5", 1000))
    }

    @Test
    fun firstRangeWinsForMultipleRanges() {
        assertEquals(RangeOutcome.Partial(ByteRange(0, 49)), HttpRange.parse("bytes=0-49, 100-149", 1000))
    }
}
