import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.xalitoria.chat.logs.LogFilter
import com.xalitoria.chat.logs.LogKind
import com.xalitoria.chat.logs.LogRepository
import com.xalitoria.util.config.DatabaseConfig
import com.xalitoria.util.database.Databases
import kotlinx.coroutines.runBlocking
import mc.xalitoria.chat.paper.data.config.MainConfig
import mc.xalitoria.chat.paper.data.db.DatabaseManager
import mc.xalitoria.chat.paper.data.db.repository.ChatLogRepository
import mc.xalitoria.chat.paper.data.db.repository.SettingRepository
import mc.xalitoria.chat.paper.data.db.tables.Setting
import mc.xalitoria.chat.paper.data.log.ChatLogEntry
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sets the schema up on a real MariaDB, MySQL, or PostgreSQL server, and runs the log page's queries on it, which a plain SQLite run can't show. Set
 * `XALI_MARIADB_TEST`, `XALI_MYSQL_TEST`, and `XALI_POSTGRESQL_TEST` to `host:port` of servers with an empty `xalichat` database and
 * `XALI_DB_PASSWORD`, reachable over TLS; each is skipped when unset.
 */
class RemoteDatabase {
    private fun check(type: String, variable: String) {
        val address = System.getenv(variable)
        assumeTrue("$variable is not set", address != null)
        val [host, port] = address.split(":")
        val password = System.getenv("XALI_DB_PASSWORD") ?: ""
        val source = if (type == "postgresql") {
            val pg = MainConfig.Database.Postgresql(database = "xalichat", host = host, port = port.toInt(), password = password, useSsl = true, poolSize = 2)
            DatabaseManager.openPool("test-remote", File(System.getProperty("java.io.tmpdir")), MainConfig.Database(type = "postgresql", postgresql = pg))
        } else {
            val mysql = DatabaseConfig.Mysql(database = "xalichat", host = host, port = port.toInt(), password = password, useSsl = true, poolSize = 2)
            val settings = DatabaseConfig(type = type, mysql = mysql)
            Databases.openPool("test-remote", File(System.getProperty("java.io.tmpdir")), settings)
        }
        try {
            DatabaseManager.attach(source, MainConfig.Database(type = type, serverName = "survival"))
            assertTrue(DatabaseManager.serverId > 0)
            assertEquals([], runBlocking { LogRepository.search(LogFilter(), 10) })
            // The queries the log page relies on, which differ between SQL dialects: the timeline's grouping by
            // `timestamp - timestamp % size`, a LIKE with an escaped `%`, upsert, and the newest-first order.
            val hour = 3_600_000L
            val base = 1_700_000_000_000L / hour * hour
            val player = UUID.randomUUID()
            runBlocking {
                ChatLogRepository.insertAll([
                    ChatLogEntry(base + 1_000, player, "Steve", "50% off"),
                    ChatLogEntry(base + 2_000, player, "Steve", "plain"),
                    ChatLogEntry(base + 5 * hour, player, "Steve", "later"),
                ])
                assertEquals(["later", "plain", "50% off"], LogRepository.search(LogFilter(), 10).map { it.text })
                assertEquals(["50% off"], LogRepository.search(LogFilter(text = "50%"), 10).map { it.text })
                val histogram = LogRepository.histogram(LogFilter(), 3)!!
                assertEquals(base + 1_000, histogram.from)
                assertEquals(base + 5 * hour, histogram.to)
                assertEquals(3L, histogram.counts.values.sumOf { it[LogKind.CHAT] ?: 0L })
                assertEquals(2L, histogram.counts[base]?.get(LogKind.CHAT))
                SettingRepository.set(player, Setting.MUTE_PLAYERS, "true")
                SettingRepository.set(player, Setting.MUTE_PLAYERS, "false")
                assertEquals(mapOf(Setting.MUTE_PLAYERS to "false"), SettingRepository.load(player))
            }
        } finally {
            DatabaseManager.close()
        }
    }

    @Test
    fun `MariaDB schema and log queries`() = check("mariadb", "XALI_MARIADB_TEST")

    @Test
    fun `MySQL schema and log queries`() = check("mysql", "XALI_MYSQL_TEST")

    @Test
    fun `PostgreSQL schema and log queries`() = check("postgresql", "XALI_POSTGRESQL_TEST")

    @Test
    fun `PostgreSQL config builds JDBC URL, Hikari pool config, and validates inputs`() {
        assertTrue(MainConfig.Database(type = "postgresql").isPostgresql)
        assertTrue(MainConfig.Database(type = "POSTGRES").isPostgresql)
        assertTrue(MainConfig.Database(type = "postgresql").isRemote)
        assertFalse(MainConfig.Database(type = "sqlite").isPostgresql)
        assertFalse(MainConfig.Database(type = "sqlite").isRemote)
        assertTrue(MainConfig.Database(type = "mariadb").isRemote)

        val disabledSsl = MainConfig.Database.Postgresql(host = "db.example.com", port = 5432, database = "xalichat", username = "chat", password = "secret", useSsl = false, poolSize = 8)
        assertEquals("jdbc:postgresql://db.example.com:5432/xalichat?sslmode=disable", disabledSsl.jdbcUrl())

        val enabledSsl = disabledSsl.copy(useSsl = true)
        assertEquals("jdbc:postgresql://db.example.com:5432/xalichat?sslmode=verify-full", enabledSsl.jdbcUrl())

        val hikari = DatabaseManager.postgresqlPoolConfig("XaliChat-DB", enabledSsl)
        assertEquals("XaliChat-DB", hikari.poolName)
        assertEquals("org.postgresql.Driver", hikari.driverClassName)
        assertEquals("jdbc:postgresql://db.example.com:5432/xalichat?sslmode=verify-full", hikari.jdbcUrl)
        assertEquals("chat", hikari.username)
        assertEquals("secret", hikari.password)
        assertEquals(8, hikari.maximumPoolSize)
        assertEquals("true", hikari.dataSourceProperties.getProperty("reWriteBatchedInserts"))
        assertEquals("org.postgresql.Driver", Class.forName(hikari.driverClassName).name)

        assertFailsWith<IllegalArgumentException> { disabledSsl.copy(port = 0).jdbcUrl() }
        assertFailsWith<IllegalArgumentException> { disabledSsl.copy(port = 70000).jdbcUrl() }
        assertFailsWith<IllegalArgumentException> { disabledSsl.copy(host = "db.example.com/evil").jdbcUrl() }
        assertFailsWith<IllegalArgumentException> { disabledSsl.copy(host = "   ").jdbcUrl() }
        assertFailsWith<IllegalArgumentException> { disabledSsl.copy(database = "chat?sslmode=disable").jdbcUrl() }
    }

    @Test
    fun `MainConfig decodes configs with and without a postgresql section`() {
        val yaml = Yaml(configuration = YamlConfiguration(strictMode = false, encodeDefaults = true))
        val legacy = yaml.decodeFromString(
            MainConfig.serializer(),
            """
            database:
              type: "mariadb"
              table-prefix: "xalichat_"
              server-name: "survival"
            """.trimIndent(),
        )
        assertEquals("mariadb", legacy.database.type)
        assertEquals(5432, legacy.database.postgresql.port)
        assertEquals("postgres", legacy.database.postgresql.username)

        val postgres = yaml.decodeFromString(
            MainConfig.serializer(),
            """
            database:
              type: "postgresql"
              table-prefix: "xalichat_"
              server-name: "bedwars"
              postgresql:
                host: "10.0.0.5"
                port: 5433
                database: "pulsar_chat"
                username: "xalichat"
                password: "pw"
                use-ssl: true
                pool-size: 6
            """.trimIndent(),
        )
        assertTrue(postgres.database.isPostgresql)
        assertEquals("10.0.0.5", postgres.database.postgresql.host)
        assertEquals(5433, postgres.database.postgresql.port)
        assertEquals("pulsar_chat", postgres.database.postgresql.database)
        assertEquals("xalichat", postgres.database.postgresql.username)
        assertTrue(postgres.database.postgresql.useSsl)
        assertEquals(6, postgres.database.postgresql.poolSize)
    }
}
