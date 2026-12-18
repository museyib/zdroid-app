package az.inci.zdroid.data.local

import com.google.gson.JsonParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The hand-written migration must create the tables exactly as Room's schema file describes them. */
class MigrationSqlTest {

    @Test
    fun migration1To2MatchesSchema2() =
        assertEquals(expected(2, setOf("sales_doc", "sales_line")), ZDroidDatabase.MIGRATION_1_2_SQL)

    @Test
    fun migration2To3MatchesSchema3() =
        assertEquals(expected(3, setOf("payment", "payment_invoice")), ZDroidDatabase.MIGRATION_2_3_SQL)

    @Test
    fun migration3To4MatchesSchema4() = assertEquals(
        expected(4, setOf("stock_count", "stock_count_line", "whs_transfer", "whs_transfer_line")),
        ZDroidDatabase.MIGRATION_3_4_SQL,
    )

    /** Version 5 only adds the nullable booking-unit columns, which ALTER TABLE adds the same way. */
    @Test
    fun migration4To5AddsTheBookingUnitColumns() {
        fun columns(v: Int) = entities(v).associate { e ->
            e["tableName"].asString to e["fields"].asJsonArray.associate {
                val f = it.asJsonObject
                f["columnName"].asString to (f["affinity"].asString to (f["notNull"]?.asBoolean ?: false))
            }
        }
        val v4 = columns(4)
        val v5 = columns(5)
        assertEquals(v4.keys, v5.keys)
        val added = mapOf("sales_doc" to setOf("bookUnitCode", "bookUnitName"), "payment" to setOf("bookUnitCode", "bookUnitName"))
        for ((table, cols) in v5) {
            val extra = added[table].orEmpty()
            assertEquals(table, v4[table], cols.filterKeys { it !in extra })
            extra.forEach { assertEquals("$table.$it", "TEXT" to false, cols[it]) }
        }
        assertEquals(
            added.flatMap { (table, cols) -> cols.map { "ALTER TABLE `$table` ADD COLUMN `$it` TEXT" } }.toSet(),
            ZDroidDatabase.MIGRATION_4_5_SQL.toSet(),
        )
    }

    /** Each version keeps every table of the one before unchanged (the migrations only add tables). */
    @Test
    fun earlierTablesAreUnchanged() {
        for (v in 2..3) {
            val before = entities(v).associate { it["tableName"].asString to it["createSql"].asString }
            val after = entities(v + 1).associate { it["tableName"].asString to it["createSql"].asString }
            before.forEach { (table, sql) -> assertEquals("$table in v${v + 1}", sql, after[table]) }
        }
    }

    private fun entities(version: Int) =
        JsonParser.parseString(File("schemas/az.inci.zdroid.data.local.ZDroidDatabase/$version.json").readText())
            .asJsonObject["database"].asJsonObject["entities"].asJsonArray.map { it.asJsonObject }

    private fun expected(version: Int, tables: Set<String>): List<String> {
        return entities(version)
            .filter { it["tableName"].asString in tables }
            .flatMap { e ->
                val table = e["tableName"].asString
                val indices = e["indices"]?.asJsonArray?.map { it.asJsonObject["createSql"].asString } ?: emptyList()
                (listOf(e["createSql"].asString) + indices).map { it.replace("\${TABLE_NAME}", table) }
            }
    }
}
