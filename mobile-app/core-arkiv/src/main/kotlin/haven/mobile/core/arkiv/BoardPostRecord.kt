package haven.mobile.core.arkiv

/**
 * One `haven.board.post` comment, as read from Arkiv (see `redhaven/arkiv/schema.md`):
 * a comment under a thread (root = thread key) or under a media record of the same gate
 * (root = media entity key). Read-only here — this app never writes board records.
 *
 * Parsed defensively, mirroring Songbook's `BoardRecords`: redhaven's code was written
 * without being run, so records in the wild may not match the schema. Anything that does
 * not parse is skipped by the reader, a missing field is a missing field, nothing throws.
 */
data class BoardPostRecord(
    /** Entity key, lowercased. */
    val key: String,
    /** What the comment is under: a thread's key or a media record's key, lowercased. */
    val rootRef: String,
    /** The comment being answered, for nesting; null for a top-level comment. */
    val parentRef: String?,
    /** The writing address, lowercased. */
    val author: String,
    /** Clear text, capped at parse; null when the body is sealed or absent. */
    val text: String?,
    /** True when the body is sealed to members and [text] is therefore null. */
    val sealed: Boolean,
    /** The comment carries a media attachment. This app does not open it; it says so. */
    val hasMedia: Boolean,
    val createdAtBlock: Long?,
)
