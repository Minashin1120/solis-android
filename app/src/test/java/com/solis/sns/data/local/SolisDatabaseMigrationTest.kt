package com.solis.sns.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class SolisDatabaseMigrationTest {

    @Test
    fun `schema version 4 is covered by explicit 2-to-3 and 3-to-4 migrations`() {
        assertEquals(4, SolisDatabase.SCHEMA_VERSION)
        assertEquals(2, SolisDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, SolisDatabase.MIGRATION_2_3.endVersion)
        assertEquals(3, SolisDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, SolisDatabase.MIGRATION_3_4.endVersion)
    }
}
