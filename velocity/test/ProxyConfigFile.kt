import mc.xalitoria.chat.velocity.LogDatabase
import mc.xalitoria.chat.velocity.ProxyConfig
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ProxyConfigFile {
    @Test
    fun `a first start writes the defaults and a file that is there is never written`() {
        val folder = Files.createTempDirectory("proxy-config")
        try {
            val file = folder.resolve("config.yml")
            ProxyConfig.load(file)
            val written = file.readText()
            assertTrue(written.isNotBlank())
            assertTrue("postgresql:" in written)
            val mine = "# a note of the admin's\n{}\n"
            file.writeText(mine)
            ProxyConfig.load(file)
            assertEquals(mine, file.readText())
        } finally {
            folder.toFile().deleteRecursively()
        }
    }

    @Test
    fun `LogDatabase configures read-only PostgreSQL pools and validates inputs`() {
        val folder = Files.createTempDirectory("proxy-pg-config")
        try {
            val pg = ProxyConfig.Database.Postgresql(
                host = "pg.example.com",
                port = 5432,
                database = "xalichat",
                username = "xalichat_ro",
                password = "secret",
                useSsl = true,
                poolSize = 4,
            )
            val config = LogDatabase.poolConfig(ProxyConfig.Database(type = "postgresql", postgresql = pg), folder)
            assertEquals("XaliChat-Logs", config.poolName)
            assertEquals("jdbc:postgresql://pg.example.com:5432/xalichat?sslmode=verify-full", config.jdbcUrl)
            assertEquals("org.postgresql.Driver", config.driverClassName)
            assertEquals("xalichat_ro", config.username)
            assertEquals("secret", config.password)
            assertEquals(4, config.maximumPoolSize)
            assertTrue(config.isReadOnly)
            assertEquals("org.postgresql.Driver", Class.forName(config.driverClassName).name)

            val aliasConfig = LogDatabase.poolConfig(ProxyConfig.Database(type = "postgres", postgresql = pg.copy(useSsl = false)), folder)
            assertEquals("jdbc:postgresql://pg.example.com:5432/xalichat?sslmode=disable", aliasConfig.jdbcUrl)

            assertFailsWith<IllegalArgumentException> {
                LogDatabase.poolConfig(ProxyConfig.Database(type = "postgresql", postgresql = pg.copy(port = 0)), folder)
            }
            assertFailsWith<IllegalArgumentException> {
                LogDatabase.poolConfig(ProxyConfig.Database(type = "postgresql", postgresql = pg.copy(host = "bad/host")), folder)
            }
            assertFailsWith<IllegalArgumentException> {
                LogDatabase.poolConfig(ProxyConfig.Database(type = "postgresql", postgresql = pg.copy(database = "bad?db")), folder)
            }
            val unknown = assertFailsWith<IllegalArgumentException> {
                LogDatabase.poolConfig(ProxyConfig.Database(type = "oracle"), folder)
            }
            assertTrue("postgresql" in (unknown.message ?: ""))
        } finally {
            folder.toFile().deleteRecursively()
        }
    }
}
