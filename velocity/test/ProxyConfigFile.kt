import com.xalitoria.util.config.DatabaseConfig
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import mc.xalitoria.chat.velocity.LogDatabase
import mc.xalitoria.chat.velocity.ProxyConfig

class ProxyConfigFile {
    @Test
    fun `a first start writes the defaults and a file that is there is never written`() {
        val folder = Files.createTempDirectory("proxy-config")
        try {
            val file = folder.resolve("config.yml")
            ProxyConfig.load(file)
            val written = file.readText()
            assertTrue(written.isNotBlank())
            assertTrue("remote:" in written)
            assertFalse("  mysql:" in written)
            val mine = "# a note of the admin's\n{}\n"
            file.writeText(mine)
            ProxyConfig.load(file)
            assertEquals(mine, file.readText())
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun `ProxyConfig decodes legacy blocks and LogDatabase configures PostgreSQL pools`() {
        val folder = Files.createTempDirectory("proxy-pg-config")
        try {
            val legacyFile = folder.resolve("legacy-mysql.yml")
            legacyFile.writeText(
                """
                database:
                  type: "mariadb"
                  mysql:
                    host: "db.example.com"
                    port: 3307
                    database: "xalichat"
                    username: "xalichat_ro"
                    password: "secret"
                    use-ssl: true
                    pool-size: 4
                """
                    .trimIndent(),
            )
            val legacy = ProxyConfig.load(legacyFile)
            assertEquals("db.example.com", legacy.database.remote.host)
            assertEquals(3307, legacy.database.remote.port)
            assertEquals("xalichat_ro", legacy.database.remote.username)
            assertEquals(4, legacy.database.remote.poolSize)
            assertTrue(legacy.database.remote.useSsl)

            val legacyPgFile = folder.resolve("legacy-pg.yml")
            legacyPgFile.writeText(
                """
                database:
                  type: "postgres"
                  postgresql:
                    host: "pg.example.com"
                    database: "xalichat"
                    password: "secret"
                """
                    .trimIndent(),
            )
            val legacyPg = ProxyConfig.load(legacyPgFile)
            assertEquals(5432, legacyPg.database.remote.port)
            assertEquals("postgres", legacyPg.database.remote.username)
            assertEquals(3, legacyPg.database.remote.poolSize)

            val remote =
                DatabaseConfig.Remote(
                    host = "pg.example.com",
                    port = 5432,
                    database = "xalichat",
                    username = "xalichat_ro",
                    password = "secret",
                    useSsl = true,
                    poolSize = 4,
                )
            val config =
                LogDatabase.poolConfig(
                    ProxyConfig.Database(type = "postgresql", remote = remote),
                    folder,
                )
            assertEquals("XaliChat-Logs", config.poolName)
            assertEquals(
                "jdbc:postgresql://pg.example.com:5432/xalichat?sslmode=verify-full",
                config.jdbcUrl,
            )
            assertEquals("org.postgresql.Driver", config.driverClassName)
            assertEquals("xalichat_ro", config.username)
            assertEquals("secret", config.password)
            assertEquals(4, config.maximumPoolSize)
            assertTrue(config.isReadOnly)
            assertEquals("true", config.dataSourceProperties.getProperty("reWriteBatchedInserts"))
            assertEquals("org.postgresql.Driver", Class.forName(config.driverClassName).name)

            val aliasConfig =
                LogDatabase.poolConfig(
                    ProxyConfig.Database(type = "postgres", remote = remote.copy(useSsl = false)),
                    folder,
                )
            assertEquals(
                "jdbc:postgresql://pg.example.com:5432/xalichat?sslmode=disable",
                aliasConfig.jdbcUrl,
            )

            assertFailsWith<IllegalArgumentException> {
                val invalid =
                    ProxyConfig.Database(type = "postgresql", remote = remote.copy(port = 0))
                LogDatabase.poolConfig(invalid, folder)
            }
            assertFailsWith<IllegalArgumentException> {
                val invalid =
                    ProxyConfig.Database(
                        type = "postgresql",
                        remote = remote.copy(host = "bad/host"),
                    )
                LogDatabase.poolConfig(invalid, folder)
            }
            assertFailsWith<IllegalArgumentException> {
                val invalid =
                    ProxyConfig.Database(
                        type = "postgresql",
                        remote = remote.copy(database = "bad?db"),
                    )
                LogDatabase.poolConfig(invalid, folder)
            }
            val unknown =
                assertFailsWith<IllegalArgumentException> {
                    LogDatabase.poolConfig(ProxyConfig.Database(type = "oracle"), folder)
                }
            assertTrue("postgresql" in unknown.message.orEmpty())
        } finally {
            folder.toFile().deleteRecursively()
        }
    }
}
