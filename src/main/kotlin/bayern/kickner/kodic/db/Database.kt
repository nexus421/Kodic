package bayern.kickner.kodic.db

import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection

/**
 * Opens (and creates if needed) the SQLite database at [file] and creates missing tables.
 *
 * Every new connection switches on foreign keys (SQLite has them off per connection), WAL mode (readers do not
 * block the writer) and a busy timeout (a second writer waits instead of failing at once). SQLite only supports
 * serializable transactions, which Exposed needs to know.
 */
fun openDatabase(file: Path): Database {
    file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
    val database = Database.connect(
        url = "jdbc:sqlite:${file.toAbsolutePath()}",
        driver = "org.sqlite.JDBC",
        setupConnection = { connection ->
            connection.createStatement().use { statement ->
                statement.execute("PRAGMA foreign_keys = ON")
                statement.execute("PRAGMA journal_mode = WAL")
                statement.execute("PRAGMA busy_timeout = 5000")
            }
        },
        databaseConfig = DatabaseConfig {
            defaultIsolationLevel = Connection.TRANSACTION_SERIALIZABLE
        }
    )
    transaction(database) {
        SchemaUtils.create(*allTables)
    }
    return database
}
