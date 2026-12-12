package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.db.ClientHints
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.upsert

/**
 * Remembers what clients showed they can do. Today only one fact: a client with `pkce: false` sent a PKCE challenge
 * anyway, so the admin page can suggest switching PKCE on, like Pocket ID does.
 */
class ClientHintRepository(private val db: Database, private val clock: () -> Long = System::currentTimeMillis) {

    /** Notes that [clientId] sent a PKCE challenge now. */
    fun recordPkce(clientId: String) {
        transaction(db) {
            ClientHints.upsert {
                it[ClientHints.clientId] = clientId
                it[ClientHints.sentPkceAt] = clock()
            }
        }
    }

    /** IDs of the clients that sent a PKCE challenge at least once. */
    fun clientsSendingPkce(): Set<String> = transaction(db) {
        ClientHints.selectAll().where { ClientHints.sentPkceAt.isNotNull() }.map { it[ClientHints.clientId] }.toSet()
    }

    /** When [clientId] last sent a PKCE challenge, `null` when never. */
    fun lastPkce(clientId: String): Long? = transaction(db) {
        ClientHints.selectAll().where { ClientHints.clientId eq clientId }.singleOrNull()?.get(ClientHints.sentPkceAt)
    }
}
