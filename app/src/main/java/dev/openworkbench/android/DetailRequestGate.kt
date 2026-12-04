package dev.openworkbench.android

/**
 * Identifies a single detail read. Tokens are deliberately never reusable: after
 * A -> B -> A, the first A token is still stale even though its key matches.
 */
data class DetailRequestToken(
    val channel: String,
    val requestId: Long,
    val repositoryId: Long,
    val ref: String,
    val securityEpoch: Int,
    internal val generation: Long,
)

class DetailRequestGate {
    private val lock = Any()
    private var generation = 0L
    private var nextRequestId = 0L
    private val current = mutableMapOf<String, DetailRequestToken>()

    fun begin(channel: String, repositoryId: Long, ref: String, securityEpoch: Int): DetailRequestToken = synchronized(lock) {
        val token = DetailRequestToken(channel, ++nextRequestId, repositoryId, ref, securityEpoch, generation)
        current[channel] = token
        token
    }

    /** Invalidates every detail channel, used when repository or branch context changes. */
    fun invalidateAll() = synchronized(lock) {
        generation++
        current.clear()
    }

    fun invalidate(channel: String) = synchronized(lock) { current.remove(channel) }

    fun isCurrent(token: DetailRequestToken): Boolean = synchronized(lock) {
        token.generation == generation && current[token.channel] == token
    }

    /** Checks both request identity and the detail context observed by the caller. */
    fun isCurrent(token: DetailRequestToken, repositoryId: Long, ref: String, securityEpoch: Int): Boolean = synchronized(lock) {
        token.generation == generation && current[token.channel] == token &&
            token.repositoryId == repositoryId && token.ref == ref && token.securityEpoch == securityEpoch
    }

    /** Useful for a pagination cursor that belongs to a context, not a request. */
    fun isGenerationCurrent(token: DetailRequestToken): Boolean = synchronized(lock) {
        token.generation == generation
    }
}
