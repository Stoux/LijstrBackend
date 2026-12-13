package nl.lijstr.importer.site2014

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.SimpleDriverDataSource
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

data class Site2014Data(
    val shows: List<Show2014>,
    /** Per table prefix (the person), their lines. */
    val rows: Map<String, List<Row2014>>,
    /** (person, show) to the day of their last change, where the change log has one. */
    val changed: Map<Pair<String, Int>, LocalDate>,
)

/**
 * The 2014 PHP site's MySQL dump: `serie`, one `<person>serie` table per person and `SerieChanges`.
 * Only series: its films are in old Lijstr already. Never reads `accounts` (plaintext passwords).
 */
class Site2014Dump(
    private val jdbc: JdbcClient,
) {
    constructor(url: String, user: String, password: String) :
        this(
            JdbcClient.create(
                SimpleDriverDataSource(
                    com.mysql.cj.jdbc
                        .Driver(),
                    url,
                    user,
                    password,
                ),
            ),
        )

    fun read(): Site2014Data {
        val shows =
            jdbc
                .sql("select nummer, imdblink, seasons from serie order by nummer")
                .query { rs, _ ->
                    IMDB
                        .find(
                            rs.getString("imdblink"),
                        )?.value
                        ?.let { Show2014(rs.getInt("nummer"), it, rs.getInt("seasons")) }
                }.list()
                .filterNotNull()
        val people =
            jdbc
                .sql(TABLES)
                .query { rs, _ -> rs.getString(1) }
                .list()
                .filter { it.lowercase() != "serie" && it != "SerieChanges" && PERSON.matches(it) }
        val rows = people.associate { table -> table.removeSuffix("serie").lowercase() to rows(table) }
        val changed =
            jdbc
                .sql(CHANGES)
                .query { rs, _ ->
                    val day = rs.getObject("at", LocalDateTime::class.java).atZone(AMSTERDAM).toLocalDate()
                    (rs.getString("person") to rs.getString("SerieNummer").trim().toInt()) to day
                }.list()
                .toMap()
        return Site2014Data(shows, rows, changed)
    }

    private fun rows(table: String): List<Row2014> {
        val person = table.removeSuffix("serie").lowercase()
        // The name comes from information_schema and matched PERSON, so it's safe to put in the query.
        return jdbc
            .sql("select nummer, gezien, season, rating, comment from `$table` order by nummer")
            .query { rs, _ ->
                Row2014(
                    person,
                    rs.getInt("nummer"),
                    rs.getString("gezien").trim(),
                    rs.getString("season").trim(),
                    rs.getInt("rating"),
                    rs.getString("comment"),
                )
            }.list()
    }

    private companion object {
        const val TABLES =
            "select table_name from information_schema.tables where table_schema = database() and table_name like '%serie'"
        const val CHANGES =
            "select lower(Door) person, SerieNummer, max(Datum) at from SerieChanges group by lower(Door), SerieNummer"
        val IMDB = Regex("tt\\d+")
        val PERSON = Regex("[a-z]+serie")
        val AMSTERDAM: ZoneId = ZoneId.of("Europe/Amsterdam")
    }
}
