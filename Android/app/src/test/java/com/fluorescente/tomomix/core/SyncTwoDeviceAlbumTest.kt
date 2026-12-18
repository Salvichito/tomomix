package com.fluorescente.tomomix.core

import com.fluorescente.tomomix.tomomix.TomoCharacter
import com.fluorescente.tomomix.tomomix.TomomixAlbum
import com.fluorescente.tomomix.tomomix.TomomixStore
import com.fluorescente.tomomix.tomomix.TomomixTransfer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Tomomix album through Sync, as an iPhone and an Android phone pass it back and forth
 * (the real TomomixTransfer conversion and the real album rules). Seen on the phones: after a
 * few syncs the iPhone's album showed every grown-up twice, plus a child that had died in the
 * Android phone's own, unrelated Tomomix.
 */
class SyncTwoDeviceAlbumTest {
    private val entries = ListSerializer(TomomixAlbum.Entry.serializer())

    /** An iPhone export with this album (dates as iOS writes them: seconds since 2001, fractions). */
    private fun iosExport(album: String) = """{"format":"tomomix-save","save":{"brain":{"clock":787000000.5}},"album":[$album]}"""
    private fun iosEntry(id: Double, who: String, to: Double) =
        """{"id":$id,"character":"$who","name":"Mochi","from":$id,"to":$to,"ageYears":7,"farewell":"newStar"}"""

    private fun albumOf(export: String) =
        TomomixStore.json.decodeFromString(entries, TomomixStore.json.parseToJsonElement(export).jsonObject["album"].toString())

    /** iPhone → Android → iPhone: the same grown-up comes back a fraction of a second off. The
     *  album used to tell them apart by the exact time, so it was kept twice; now it's one. */
    @Test fun sameTomomixAfterARoundTripIsKeptOnce() {
        val fromIphone = iosExport(iosEntry(786000000.123456, "adult2B", 786500000.654321))
        val onAndroid = albumOf(TomomixTransfer.fromAny(fromIphone))
        val back = TomomixTransfer.toIos(
            TomomixStore.json.encodeToString(entries, onAndroid).let { """{"save":{"brain":{"clock":1}},"album":$it}""" })
        val idBack = TomomixStore.json.parseToJsonElement(back).jsonObject["album"].toString()
        assertTrue("the round trip changes the time a little (why it showed twice)", !idBack.contains("786000000.123456"))
        // Back on the iPhone, the old copy and the returned one meet: the same tomomix.
        val returned = albumOf(TomomixTransfer.fromAny(iosExport(iosEntry(786000000.123, "adult2B", 786500000.654))))
        val original = albumOf(TomomixTransfer.fromAny(fromIphone))
        assertEquals("kept once", 1, TomomixAlbum.merged(original, returned, null).size)
        assertEquals("kept once", 1, TomomixAlbum.deduped(original + returned).size)
    }

    /** The Android phone had its own Tomomix, whose child died; then it joined Sync and got the
     *  iPhone's grown Tomomix. Its album must become the iPhone one's, not both mixed. */
    @Test fun syncedTomomixBringsItsOwnAlbumOnly() {
        val androidOwn = listOf(TomomixAlbum.Entry(1_700_000_000_000, TomoCharacter.childBad, "", 1_700_000_000_000,
            1_700_100_000_000, 1, TomomixAlbum.Entry.Farewell.ending))
        val synced = albumOf(TomomixTransfer.fromAny(iosExport(iosEntry(786000000.25, "adult1A", 786400000.0))))
        val old = TomomixAlbum.merged(androidOwn, synced, null)
        assertTrue("the old merge mixed the Android child in", old.any { it.character == TomoCharacter.childBad })
        val now = TomomixAlbum.replaced(synced, null)
        assertEquals("only the synced Tomomix's album", listOf(TomoCharacter.adult1A), now.map { it.character })
    }

    /** The Tomomix that's alive isn't in its own album, even if an old copy had it there. */
    @Test fun livingTomomixIsNotInTheAlbum() {
        val synced = albumOf(TomomixTransfer.fromAny(iosExport(iosEntry(786000000.25, "adult1A", 786400000.0))))
        val bornMs = synced[0].id + 300   // the living one's birth, as a slightly rounded time
        assertEquals(0, TomomixAlbum.replaced(synced, bornMs).size)
    }
}
