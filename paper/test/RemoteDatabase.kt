import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.xalitoria.chat.logs.LogFilter
import com.xalitoria.chat.logs.LogKind
import com.xalitoria.chat.logs.LogRepository
import com.xalitoria.util.config.DatabaseConfig
import com.xalitoria.util.config.DatabaseType
import com.xalitoria.util.config.databaseType
import com.xalitoria.util.database.Databases
import java.io.File
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mc.xalitoria.chat.paper.data.config.MainConfig
import mc.xalitoria.chat.paper.data.db.DatabaseManager
import mc.xalitoria.chat.paper.data.db.repository.ChatLogRepository
import mc.xalitoria.chat.paper.data.db.repository.SettingRepository
import mc.xalitoria.chat.paper.data.db.tables.Setting
import mc.xalitoria.chat.paper.data.log.ChatLogEntry
import org.junit.Assume.assumeTrue

/**
 * Sets the schema up on a real MariaDB, MySQL, or PostgreSQL server, and runs the log page's
 * queries on it, which a plain SQLite run can't show. Set `XALI_MARIADB_TEST`, `XALI_MYSQL_TEST`,
 * and `XALI_POSTGRESQL_TEST` to `host:port` of servers with an empty `xalichat` database and
 * `XALI_DB_PASSWORD`, reachable over TLS; each is skipped when unset.
 */
class RemoteDatabase {
    private fun check(type: String, variable: String, defaultUser: String = "root") {
        val address = System.getenv(variable)
        assumeTrue("$variable is not set", address != null)
        val [host, port] = address.split(":")
        val remote =
            DatabaseConfig.Remote(
                database = "xalichat",
                host = host,
                port = port.toInt(),
                username = System.getenv("XALI_DB_USER") ?: defaultUser,
                password = System.getenv("XALI_DB_PASSWORD") ?: "",
                useSsl = true,
                poolSize = 2,
            )
        val settings = DatabaseConfig(type = type, remote = remote)
        val source =
            Databases.openPool("test-remote", File(System.getProperty("java.io.tmpdir")), settings)
        try {
            DatabaseManager.attach(
                source,
                MainConfig.Database(type = type, serverName = "survival"),
            )
            assertTrue(DatabaseManager.serverId > 0)
            assertEquals([], runBlocking { LogRepository.search(LogFilter(), 10) })
            // The queries the log page relies on, which differ between SQL dialects:
            // timeline grouping by `timestamp - timestamp % size`, LIKE with escaped `%`,
            // upsert, and newest-first order.
            val hour = 3_600_000L
            val base = 1_700_000_000_000L / hour * hour
            val player = UUID.randomUUID()
            runBlocking {
                ChatLogRepository.insertAll(
                    [
                        ChatLogEntry(base + 1_000, player, "Steve", "50% off"),
                        ChatLogEntry(base + 2_000, player, "Steve", "plain"),
                        ChatLogEntry(base + 5 * hour, player, "Steve", "later"),
                    ],
                )
                assertEquals(
                    ["later", "plain", "50% off"],
                    LogRepository.search(LogFilter(), 10).map { it.text },
                )
                assertEquals(
                    ["50% off"],
                    LogRepository.search(LogFilter(text = "50%"), 10).map { it.text },
                )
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

    @Test fun `MariaDB schema and log queries`() = check("mariadb", "XALI_MARIADB_TEST")

    @Test fun `MySQL schema and log queries`() = check("mysql", "XALI_MYSQL_TEST")

    @Test
    fun `PostgreSQL schema and log queries`() =
        check("postgresql", "XALI_POSTGRESQL_TEST", defaultUser = "postgres")

    @Test
    fun `MainConfig decodes remote and legacy mysql or postgresql sections`() {
        val yaml =
            Yaml(configuration = YamlConfiguration(strictMode = false, encodeDefaults = true))

        val encoded = yaml.encodeToString(MainConfig.serializer(), MainConfig())
        assertTrue("remote:" in encoded)
        assertFalse("  mysql:" in encoded)
        assertFalse("  postgresql:" in encoded)

        val legacyMysql =
            yaml.decodeFromString(
                MainConfig.serializer(),
                """
                database:
                  type: "mariadb"
                  table-prefix: "xalichat_"
                  server-name: "survival"
                  mysql:
                    host: "10.0.0.4"
                    port: 3307
                    database: "chat_legacy"
                    username: "chat_user"
                    password: "pw"
                    use-ssl: true
                    pool-size: 12
                """
                    .trimIndent(),
            )
        assertEquals(DatabaseType.MARIADB, legacyMysql.database.databaseType)
        assertEquals("10.0.0.4", legacyMysql.database.remote.host)
        assertEquals(3307, legacyMysql.database.remote.port)
        assertEquals("chat_legacy", legacyMysql.database.remote.database)
        assertEquals("chat_user", legacyMysql.database.remote.username)
        assertTrue(legacyMysql.database.remote.useSsl)
        assertEquals(12, legacyMysql.database.remote.poolSize)

        val legacyPg =
            yaml.decodeFromString(
                MainConfig.serializer(),
                """
                database:
                  type: "postgres"
                  server-name: "bedwars"
                  postgresql:
                    host: "10.0.0.5"
                    database: "pulsar_chat"
                    password: "pw"
                """
                    .trimIndent(),
            )
        assertEquals(DatabaseType.POSTGRESQL, legacyPg.database.databaseType)
        assertTrue(legacyPg.database.databaseType.isRemote)
        assertEquals("10.0.0.5", legacyPg.database.remote.host)
        assertEquals(5432, legacyPg.database.remote.port)
        assertEquals("postgres", legacyPg.database.remote.username)
        assertEquals("pulsar_chat", legacyPg.database.remote.database)

        val unified =
            yaml.decodeFromString(
                MainConfig.serializer(),
                """
                database:
                  type: "postgresql"
                  server-name: "skyblock"
                  remote:
                    host: "pg.example.com"
                    port: 5433
                    database: "xalichat"
                    username: "xalichat"
                    password: "secret"
                    use-ssl: true
                    pool-size: 8
                """
                    .trimIndent(),
            )
        val hikari =
            Databases.poolConfig(
                "XaliChat-DB",
                File(System.getProperty("java.io.tmpdir")),
                unified.database,
            )
        assertEquals("org.postgresql.Driver", hikari.driverClassName)
        assertEquals(
            "jdbc:postgresql://pg.example.com:5433/xalichat?sslmode=verify-full",
            hikari.jdbcUrl,
        )
        assertEquals("true", hikari.dataSourceProperties.getProperty("reWriteBatchedInserts"))
        assertEquals(8, hikari.maximumPoolSize)
        assertEquals("org.postgresql.Driver", Class.forName(hikari.driverClassName).name)

        assertFailsWith<IllegalArgumentException> {
            Databases.poolConfig(
                "XaliChat-DB",
                File(System.getProperty("java.io.tmpdir")),
                unified.database.copy(
                    remote = unified.database.remote.copy(host = "pg.example.com/evil"),
                ),
            )
        }
    }
}
