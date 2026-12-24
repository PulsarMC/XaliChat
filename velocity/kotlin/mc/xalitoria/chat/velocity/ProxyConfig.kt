package mc.xalitoria.chat.velocity

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlComment
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlInput
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNull
import com.xalitoria.util.config.DatabaseConfig
import com.xalitoria.util.config.DatabaseSettings
import com.xalitoria.util.redis.RedisConfig
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.buildSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import mc.xalitoria.chat.velocity.ProxyConfig.Database

/** `plugins/xalichat/config.yml` on the proxy. */
@Serializable
data class ProxyConfig(
    @YamlComment("Log what the relay does in more detail.")
    val debug: Boolean = false,
    @SerialName("tab-completion")
    @YamlComment("The player names every server tab-completes for /msg, taken from everyone on the proxy.")
    val tabCompletion: TabCompletion = TabCompletion(),
    @SerialName("cross-server-messages")
    @YamlComment("/msg and /reply between players on different servers.")
    val crossServerMessages: CrossServerMessages = CrossServerMessages(),
    @YamlComment("Where announcements are shared with the servers. The same host and prefix as theirs. Reconnects on /xalichatv reload.")
    val redis: RedisConfig = RedisConfig(prefix = "xalichat"),
    @YamlComment("Tells the servers when this proxy's log page has something new to read, and hears the same from them. Needs redis.enable.")
    @SerialName("log-pings")
    val logPings: Boolean = true,
    @YamlComment("The chat log page in Plan, when Plan's web server runs on this proxy.")
    val plan: Plan = Plan(),
    @YamlComment("What XaliChat tells XaliStaff's search about the past, when XaliStaff is on this proxy.")
    val staff: Staff = Staff(),
    @YamlComment(
        "The database the servers write their logs to, which the log page reads. The same settings as the servers' config.yml",
        "(not their server-name). It is only read from, so a user that may only SELECT will do. A restart is needed for a new prefix; the rest is read again by /xalichatv reload.",
    )
    val database: Database = Database(),
) {
    /** Plan web-dashboard log page toggles on Velocity. */
    @Serializable
    data class Plan(
        @YamlComment("Serves the searchable log page at /xalichat on Plan's web server and puts it in XaliChat's card on Plan's plugin pages. Plan's login must be on, and a Plan user needs the xalichat.log permission.")
        val page: Boolean = true,
        @YamlComment("Whether Plan users with xalichat.messages may read private messages. Only servers with logging.messages.enable log them.")
        val messages: Boolean = true,
    )

    /** XaliStaff chat-history search provider toggles on Velocity. */
    @Serializable
    data class Staff(
        @YamlComment("Lets staff with the staff tools search the chat and command log from the mod's chat search (the same database as the log page). They need xalichat.log on the proxy to be shown it.")
        val history: Boolean = true,
        @YamlComment("Whether private messages are in it too, for staff with xalichat.messages. Only servers with logging.messages.enable log them.")
        val messages: Boolean = true,
    )

    /** Read-only database connection settings for querying shared chat/command/message logs from Velocity. */
    @Serializable(with = ProxyDatabaseSerializer::class)
    data class Database(
        override val type: String = "mariadb",
        override val tablePrefix: String = "xalichat_",
        override val sqlite: DatabaseConfig.Sqlite = DatabaseConfig.Sqlite("xalichat.db"),
        override val remote: DatabaseConfig.Remote = DatabaseConfig.Remote(database = "xalichat", poolSize = 3),
    ) : DatabaseSettings

    /** Cross-server `/msg` and `/reply` relay rules. */
    @Serializable
    data class CrossServerMessages(
        @YamlComment("false stops them for every server. A server's own config.yml can switch them off for just that server.")
        val enable: Boolean = true,
        @YamlComment(
            "Servers that take part: names as in velocity.toml, with * and ? wildcards (skyblock-*).",
            "Empty means every server. A message needs both the sender's server and the receiver's to be listed.",
        )
        val servers: List<String> = [],
    )

    /** Proxy-wide player-list broadcast and debounce settings for `/msg` tab completion. */
    @Serializable
    data class TabCompletion(
        @YamlComment("false stops sending the player list.")
        val enable: Boolean = true,
        @YamlComment("Milliseconds to wait after a join, leave or vanish before sending, so a burst of them sends one list.")
        val debounce: Long = 500,
    )

    companion object {
        private val yaml = Yaml(configuration = YamlConfiguration(strictMode = false, encodeDefaults = true))

        /**
         * Reads [file]; one that is not there is written with the defaults, and one that is there is never written, so what the admin put in it stays.
         * A file that doesn't parse is left as it is, and the defaults are used.
         */
        fun load(file: Path): ProxyConfig {
            val config = try {
                if (file.exists()) yaml.decodeFromString(serializer(), file.readText()) else ProxyConfig()
            } catch (e: Exception) {
                throw IllegalStateException("config.yml doesn't parse, so the defaults are used", e)
            }
            if (!file.exists()) file.writeText(yaml.encodeToString(serializer(), config))
            return config
        }
    }
}

@Serializable
private data class ProxyDatabaseEncode(
    @YamlComment(
        "Database types: sqlite, mariadb, mysql or postgresql (postgres). Use mariadb for MariaDB: it has its own driver. Servers sharing a network use one of the remote types; sqlite is a file next to the proxy.",
    )
    val type: String = "mariadb",
    @SerialName("table-prefix")
    @YamlComment("As on the servers: letters, digits and underscores.")
    val tablePrefix: String = "xalichat_",
    val sqlite: DatabaseConfig.Sqlite = DatabaseConfig.Sqlite("xalichat.db"),
    @YamlComment("Remote database connection settings (MariaDB, MySQL or PostgreSQL).")
    val remote: ProxyRemoteEncode = ProxyRemoteEncode(),
) {
    @Serializable
    data class ProxyRemoteEncode(
        val host: String = "localhost",
        @YamlComment("Default ports: 3306 for MariaDB/MySQL, 5432 for PostgreSQL.")
        val port: Int = 3306,
        val database: String = "xalichat",
        @YamlComment("Typical defaults: root for MariaDB/MySQL, postgres for PostgreSQL.")
        val username: String = "root",
        val password: String = "",
        @SerialName("use-ssl")
        val useSsl: Boolean = false,
        @SerialName("pool-size")
        @YamlComment("Connections kept open for the log page; a few are plenty.")
        val poolSize: Int = 3,
    )
}

@Serializable
private data class ProxyDatabaseDecode(
    val type: String = "mariadb",
    @SerialName("table-prefix")
    val tablePrefix: String = "xalichat_",
    val sqlite: DatabaseConfig.Sqlite = DatabaseConfig.Sqlite("xalichat.db"),
    val remote: ProxyRemoteDecode? = null,
    // Legacy XaliChat 1.x fallback keys (configs written before `database.remote` used `mysql:` or `postgresql:`).
    val mysql: ProxyRemoteDecode? = null,
    val postgresql: ProxyPostgresqlDecode? = null,
) {
    @Serializable
    data class ProxyRemoteDecode(
        val host: String = "localhost",
        val port: Int = 3306,
        val database: String = "xalichat",
        val username: String = "root",
        val password: String = "",
        @SerialName("use-ssl")
        val useSsl: Boolean = false,
        @SerialName("pool-size")
        val poolSize: Int = 3,
    ) {
        fun toRemote(): DatabaseConfig.Remote =
            DatabaseConfig.Remote(
                host = host,
                port = port,
                database = database,
                username = username,
                password = password,
                useSsl = useSsl,
                poolSize = poolSize,
            )
    }

    @Serializable
    data class ProxyPostgresqlDecode(
        val host: String = "localhost",
        val port: Int = 5432,
        val database: String = "xalichat",
        val username: String = "postgres",
        val password: String = "",
        @SerialName("use-ssl")
        val useSsl: Boolean = false,
        @SerialName("pool-size")
        val poolSize: Int = 3,
    ) {
        fun toRemote(): DatabaseConfig.Remote =
            DatabaseConfig.Remote(
                host = host,
                port = port,
                database = database,
                username = username,
                password = password,
                useSsl = useSsl,
                poolSize = poolSize,
            )
    }
}

/**
 * Serializer for [Database] that writes `remote:` on encode while accepting legacy XaliChat `1.x` `mysql:` and
 * `postgresql:` keys on decode.
 */
@OptIn(InternalSerializationApi::class)
object ProxyDatabaseSerializer : KSerializer<Database> {
    private val encodeSerializer = ProxyDatabaseEncode.serializer()
    private val decodeSerializer = ProxyDatabaseDecode.serializer()
    override val descriptor: SerialDescriptor = buildSerialDescriptor("ProxyConfigDatabase", SerialKind.CONTEXTUAL)

    override fun serialize(encoder: Encoder, value: Database) {
        val remote = value.remote
        encodeSerializer.serialize(
            encoder,
            ProxyDatabaseEncode(
                type = value.type,
                tablePrefix = value.tablePrefix,
                sqlite = value.sqlite,
                remote =
                    ProxyDatabaseEncode.ProxyRemoteEncode(
                        host = remote.host,
                        port = remote.port,
                        database = remote.database,
                        username = remote.username,
                        password = remote.password,
                        useSsl = remote.useSsl,
                        poolSize = remote.poolSize,
                    ),
            ),
        )
    }

    override fun deserialize(decoder: Decoder): Database =
        when (decoder) {
            is YamlInput ->
                when (val node = decoder.node) {
                    is YamlNull -> Database()
                    is YamlMap -> fromDecode(decoder.yaml.decodeFromYamlNode(decodeSerializer, node))
                    else -> throw SerializationException("database must be a mapping of database settings")
                }
            else -> fromDecode(decodeSerializer.deserialize(decoder))
        }

    private fun fromDecode(decoded: ProxyDatabaseDecode): Database {
        val normalized = decoded.type.trim()
        val isPg = normalized.equals("postgresql", ignoreCase = true) || normalized.equals("postgres", ignoreCase = true)
        val remote =
            decoded.remote?.toRemote()
                ?: (if (isPg) decoded.postgresql?.toRemote() else null)
                ?: decoded.mysql?.toRemote()
                ?: decoded.postgresql?.toRemote()
                ?: DatabaseConfig.Remote(database = "xalichat", poolSize = 3)
        return Database(
            type = decoded.type,
            tablePrefix = decoded.tablePrefix,
            sqlite = decoded.sqlite,
            remote = remote,
        )
    }
}
