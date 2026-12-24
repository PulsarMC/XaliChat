package mc.xalitoria.chat.velocity

import com.xalitoria.chat.logs.LogStorage
import com.xalitoria.util.config.DatabaseConfig
import com.xalitoria.util.database.Databases
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.nio.file.Path

/**
 * The connection to the servers' log database, for the log page. Read-only in use: the proxy never
 * creates or changes a table, so a user that may only SELECT is enough, and the tables are the
 * servers' to create (a page opened before a server has started answers that the log can't be
 * read).
 */
class LogDatabase private constructor(private val source: HikariDataSource) : AutoCloseable {
    override fun close() {
        LogStorage.clear()
        source.close()
    }

    companion object {
        internal fun poolConfig(settings: ProxyConfig.Database, folder: Path): HikariConfig {
            DatabaseConfig.checkPrefix(settings.tablePrefix)
            return Databases.poolConfig("XaliChat-Logs", folder.toFile(), settings, readOnly = true)
        }

        /**
         * Connects with [settings] and points [LogStorage] at it. Throws when the settings are
         * wrong or the database can't be reached.
         */
        fun connect(settings: ProxyConfig.Database, folder: Path): LogDatabase {
            val prefix = DatabaseConfig.checkPrefix(settings.tablePrefix)
            val source =
                Databases.openPool("XaliChat-Logs", folder.toFile(), settings, readOnly = true)
            runCatching { LogStorage.use(Databases.connect(source), prefix) }
                .onFailure { source.close() }
                .getOrThrow()
            return LogDatabase(source)
        }
    }
}
