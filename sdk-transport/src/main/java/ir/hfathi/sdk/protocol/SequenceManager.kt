package ir.hfathi.sdk.protocol

/** Independent outgoing and incoming sequence state for a single connection. */
class SequenceManager {
    private var nextSequence: UInt = 1u
    private var lastReceivedSequence: UInt? = null

    @Synchronized
    fun nextSequenceNumber(): UInt = nextSequence++

    /**
     * Accepts any first sequence. Thereafter, unsigned forward distances in 1..0x7FFFFFFF
     * are accepted, including gaps and UInt wrap. Duplicates, older values, and the
     * ambiguous half-range distance 0x80000000 are rejected without advancing state.
     * This serial-number policy requires packets to be less than half a UInt range apart.
     * Incoming validation never advances the independent outgoing counter.
     */
    @Synchronized
    fun validate(receivedSequence: UInt): Result<Unit> {
        val previous = lastReceivedSequence
        if (previous != null) {
            val distance = receivedSequence - previous
            if (distance == 0u || distance >= 0x80000000u) {
                return Result.failure(
                    IllegalArgumentException("Duplicate, stale, or ambiguous sequence: $receivedSequence after $previous")
                )
            }
        }

        lastReceivedSequence = receivedSequence
        return Result.success(Unit)
    }
}
