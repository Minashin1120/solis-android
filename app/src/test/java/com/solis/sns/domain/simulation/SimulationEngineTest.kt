package com.solis.sns.domain.simulation

import com.solis.sns.data.local.prefs.SolisSettings
import com.solis.sns.data.local.prefs.SpiceMode
import org.junit.Assert.assertEquals
import org.junit.Test

class SimulationEngineTest {

    @Test
    fun `PersonaArchetypes AUTO_POPULATION scales spice probability smoothly by resident count`() {
        val settings = SolisSettings(spiceMode = SpiceMode.AUTO_POPULATION)

        // Early floor: spice exists from the first residents (not 0%)
        assertEquals(0.10, PersonaArchetypes.computeSpiceProbability(0, settings), 1e-9)
        assertEquals(0.10, PersonaArchetypes.computeSpiceProbability(5, settings), 1e-9)

        assertEquals(0.15, PersonaArchetypes.computeSpiceProbability(6, settings), 1e-9)
        assertEquals(0.15, PersonaArchetypes.computeSpiceProbability(14, settings), 1e-9)

        assertEquals(0.20, PersonaArchetypes.computeSpiceProbability(15, settings), 1e-9)
        assertEquals(0.20, PersonaArchetypes.computeSpiceProbability(29, settings), 1e-9)

        assertEquals(0.25, PersonaArchetypes.computeSpiceProbability(30, settings), 1e-9)
        assertEquals(0.25, PersonaArchetypes.computeSpiceProbability(50, settings), 1e-9)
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
