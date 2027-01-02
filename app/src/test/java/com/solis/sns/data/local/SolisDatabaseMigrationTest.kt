package com.solis.sns.data.local

import org.junit.Assert.assertEquals
import org.junit.Test

class SolisDatabaseMigrationTest {

    @Test
    fun `schema version 16 is covered by explicit migrations`() {
        assertEquals(16, SolisDatabase.SCHEMA_VERSION)
        assertEquals(1, SolisDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, SolisDatabase.MIGRATION_1_2.endVersion)
        assertEquals(2, SolisDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, SolisDatabase.MIGRATION_2_3.endVersion)
        assertEquals(3, SolisDatabase.MIGRATION_3_4.startVersion)
        assertEquals(4, SolisDatabase.MIGRATION_3_4.endVersion)
        assertEquals(4, SolisDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, SolisDatabase.MIGRATION_4_5.endVersion)
        assertEquals(5, SolisDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, SolisDatabase.MIGRATION_5_6.endVersion)
        assertEquals(6, SolisDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, SolisDatabase.MIGRATION_6_7.endVersion)
        assertEquals(7, SolisDatabase.MIGRATION_7_8.startVersion)
        assertEquals(8, SolisDatabase.MIGRATION_7_8.endVersion)
        assertEquals(8, SolisDatabase.MIGRATION_8_9.startVersion)
        assertEquals(9, SolisDatabase.MIGRATION_8_9.endVersion)
        assertEquals(9, SolisDatabase.MIGRATION_9_10.startVersion)
        assertEquals(10, SolisDatabase.MIGRATION_9_10.endVersion)
        assertEquals(10, SolisDatabase.MIGRATION_10_11.startVersion)
        assertEquals(11, SolisDatabase.MIGRATION_10_11.endVersion)
        assertEquals(11, SolisDatabase.MIGRATION_11_12.startVersion)
        assertEquals(12, SolisDatabase.MIGRATION_11_12.endVersion)
        assertEquals(12, SolisDatabase.MIGRATION_12_13.startVersion)
        assertEquals(13, SolisDatabase.MIGRATION_12_13.endVersion)
        assertEquals(13, SolisDatabase.MIGRATION_13_14.startVersion)
        assertEquals(14, SolisDatabase.MIGRATION_13_14.endVersion)
        assertEquals(14, SolisDatabase.MIGRATION_14_15.startVersion)
        assertEquals(15, SolisDatabase.MIGRATION_14_15.endVersion)
        assertEquals(15, SolisDatabase.MIGRATION_15_16.startVersion)
        assertEquals(16, SolisDatabase.MIGRATION_15_16.endVersion)
    }
}
