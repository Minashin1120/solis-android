package com.solis.sns.domain.simulation

import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.data.local.prefs.SpiceMode
import org.junit.Assert.assertEquals
import org.junit.Test

class SimulationEngineTest {

    @Test
    fun `PersonaArchetypes AUTO_POPULATION scales spice probability smoothly by resident count`() {
        val settings = SolisSettings(spiceMode = SpiceMode.AUTO_POPULATION)

        // 0..5 residents -> 0% (peaceful start)
        assertEquals(0.0, PersonaArchetypes.computeSpiceProbability(0, settings), 1e-9)
        assertEquals(0.0, PersonaArchetypes.computeSpiceProbability(5, settings), 1e-9)

        // 6..14 residents -> 8%
        assertEquals(0.08, PersonaArchetypes.computeSpiceProbability(6, settings), 1e-9)
        assertEquals(0.08, PersonaArchetypes.computeSpiceProbability(14, settings), 1e-9)

        // 15..29 residents -> 15%
        assertEquals(0.15, PersonaArchetypes.computeSpiceProbability(15, settings), 1e-9)
        assertEquals(0.15, PersonaArchetypes.computeSpiceProbability(29, settings), 1e-9)

        // 30+ residents -> 22%
        assertEquals(0.22, PersonaArchetypes.computeSpiceProbability(30, settings), 1e-9)
        assertEquals(0.22, PersonaArchetypes.computeSpiceProbability(50, settings), 1e-9)
    }

    @Test
    fun `PersonaArchetypes returns 0 when spice is OFF or all archetypes unchecked`() {
        assertEquals(
            0.0,
            PersonaArchetypes.computeSpiceProbability(40, SolisSettings(spiceMode = SpiceMode.OFF)),
            1e-9,
        )
        assertEquals(
            0.0,
            PersonaArchetypes.computeSpiceProbability(
                40,
                SolisSettings(spiceMode = SpiceMode.CHAOS_30, enabledSpiceArchetypes = emptySet()),
            ),
            1e-9,
        )
        assertEquals(
            0.25,
            PersonaArchetypes.computeSpiceProbability(
                2,
                SolisSettings(spiceMode = SpiceMode.CUSTOM, customSpicePercent = 25),
            ),
            1e-9,
        )
    }
}
