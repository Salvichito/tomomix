package com.fluorescente.tomomix.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Tamagotchi Some's Your Name: the bytes the toy itself writes at setup (2026-12-29). */
class SomeNameTest {
    private fun hex(name: String) = OwnerName.encode(name, "some-fairy").getOrThrow().joinToString("") { "%02x".format(it) }

    @Test fun hangulAndLatin() = assertEquals("b0a1b040b0c5b0610000000000000000" + "0000", hex("가a거1"))

    @Test fun fullLength() = assertEquals("bbecb9d9b5b5b8a3" + "b08b" + "b04bb045b05a" + "0000", hex("살바도르 LF%"))
}
