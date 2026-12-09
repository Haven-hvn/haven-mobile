package haven.mobile.core.cache.mirror

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Per-wallet metadata mirror.
 *
 * **v2** adds `durationSeconds` and `creatorHandle` — both fields `haven-dapp` reads off an entity and
 * this model was dropping.
 *
 * **v3** adds `creatorAddress` for the attestation binding check.
 *
 * **v6** adds `board_posts` — read-only discussion comments under media records, refreshed
 * alongside the catalogue and shown where present.
 *
 * There are no migrations, by design: every row here is derived from Arkiv and can be re-fetched, so
 * a schema change drops the tables and the next refresh repopulates them. Writing migrations for a
 * cache would be maintenance with no payoff — and worse, a botched one fails on a user's device where
 * a rebuild would have just worked. Anything that genuinely must survive lives in DataStore or in
 * the content cache, not here.
 */
@Database(
    entities = [MediaMirrorEntity::class, CachedChapterEntity::class, BoardPostEntity::class],
    version = 6,
    exportSchema = false,
)
abstract class HavenMirrorDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun chapterDao(): ChapterDao
    abstract fun boardPostDao(): BoardPostDao

    companion object {
        fun databaseName(walletAddress: String): String = "haven-mirror-${walletAddress.lowercase()}.db"
    }
}
