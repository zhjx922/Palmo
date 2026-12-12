package io.github.zhjx922.palmo.mouse

import org.junit.Assert.assertEquals
import org.junit.Test

class MouseSkinTest {
    @Test
    fun storedNamesRoundTrip() {
        for (skin in MouseSkin.entries) assertEquals(skin, MouseSkin.fromName(skin.name))
    }

    @Test
    fun unknownOrMissingNamesFallBackToTheDefault() {
        assertEquals(MouseSkin.OBSIDIAN, MouseSkin.DEFAULT)
        assertEquals(MouseSkin.DEFAULT, MouseSkin.fromName(null))
        assertEquals(MouseSkin.DEFAULT, MouseSkin.fromName("GOLD"))
        assertEquals(MouseSkin.DEFAULT, MouseSkin.fromName(""))
    }

    @Test
    fun onlyTheNeonSkinGlows() {
        assertEquals(listOf(MouseSkin.NEON), MouseSkin.entries.filter { it.glows })
    }
}
