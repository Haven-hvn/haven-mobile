package haven.mobile.core.cache.mirror

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
 * **v7** adds optional ID3 chapter metadata columns (`endMs`, `artist`, `album`, `trackNumber`)
 * to `cached_chapters`, with [MIGRATION_6_7] to preserve existing cached mirror rows.
 *
 * There are no older migrations, by design: every row here is derived from Arkiv and can be re-fetched, so
 * a schema change drops the tables and the next refresh repopulates them. Writing migrations for a
 * cache would be maintenance with no payoff — and worse, a botched one fails on a user's device where
 * a rebuild would have just worked. Anything that genuinely must survive lives in DataStore or in
 * the content cache, not here.
 */
@Database(
    entities = [MediaMirrorEntity::class, CachedChapterEntity::class, BoardPostEntity::class],
    version = 7,
    exportSchema = false,
)
abstract class HavenMirrorDatabase : RoomDatabase() {
    abstract fun mediaDao(): MediaDao
    abstract fun chapterDao(): ChapterDao
    abstract fun boardPostDao(): BoardPostDao

    companion object {
        fun databaseName(walletAddress: String): String = "haven-mirror-${walletAddress.lowercase()}.db"

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_chapters ADD COLUMN endMs INTEGER")
                db.execSQL("ALTER TABLE cached_chapters ADD COLUMN artist TEXT")
                db.execSQL("ALTER TABLE cached_chapters ADD COLUMN album TEXT")
                db.execSQL("ALTER TABLE cached_chapters ADD COLUMN trackNumber INTEGER")
            }
        }
    }
}
