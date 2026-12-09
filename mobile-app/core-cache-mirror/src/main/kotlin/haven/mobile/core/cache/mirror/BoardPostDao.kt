package haven.mobile.core.cache.mirror

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface BoardPostDao {
    /**
     * Comments under one media record, oldest first — the order a reader meets a thread.
     * Keys are lowercased on both sides so a writer's casing never orphans a comment.
     */
    @Query(
        "SELECT * FROM board_posts WHERE lower(rootRef) = lower(:rootRef) " +
            "ORDER BY createdAtBlock ASC, key ASC",
    )
    fun observeForRoot(rootRef: String): Flow<List<BoardPostEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<BoardPostEntity>)

    @Query("DELETE FROM board_posts")
    suspend fun deleteAll()

    /** A refresh replaces the whole snapshot: comments expire on 7-day leases, so stale pruning is the snapshot itself. */
    @Transaction
    suspend fun replaceAll(items: List<BoardPostEntity>) {
        deleteAll()
        insertAll(items)
    }
}
