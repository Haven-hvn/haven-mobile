package haven.mobile.core.cache.mirror

import androidx.room.Entity
import androidx.room.PrimaryKey
import haven.mobile.core.arkiv.BoardPostRecord

/**
 * One read-only board comment (`haven.board.post`) under a media record, mirrored from the
 * last refresh's board walk. Derived from Arkiv like every row here — dropped and rebuilt
 * on schema change, never migrated.
 */
@Entity(tableName = "board_posts")
data class BoardPostEntity(
    /** Entity key, lowercased. */
    @PrimaryKey val key: String,
    /** The media record (or thread) the comment is under, lowercased. */
    val rootRef: String,
    /** The comment being answered; null for a top-level comment. */
    val parentRef: String?,
    /** The writing address, lowercased. */
    val author: String,
    /** Clear text; null when the body is sealed to members or absent. */
    val text: String?,
    /** True when the body is sealed and [text] is therefore null. */
    val sealed: Boolean,
    /** The comment carries a media attachment this app does not open. */
    val hasMedia: Boolean,
    val createdAtBlock: Long?,
)

/** A board comment as the watch screen reads it, mirror-local so this module needs no UI types. */
data class BoardComment(
    val key: String,
    val parentRef: String?,
    val author: String,
    val text: String?,
    val sealed: Boolean,
    val hasMedia: Boolean,
    val createdAtBlock: Long?,
)

fun BoardPostEntity.toBoardComment(): BoardComment = BoardComment(
    key = key,
    parentRef = parentRef,
    author = author,
    text = text,
    sealed = sealed,
    hasMedia = hasMedia,
    createdAtBlock = createdAtBlock,
)

fun BoardPostRecord.toBoardPostEntity(): BoardPostEntity = BoardPostEntity(
    key = key,
    rootRef = rootRef,
    parentRef = parentRef,
    author = author,
    text = text,
    sealed = sealed,
    hasMedia = hasMedia,
    createdAtBlock = createdAtBlock,
)
