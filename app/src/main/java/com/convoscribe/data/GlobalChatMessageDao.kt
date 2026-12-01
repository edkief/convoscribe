package com.convoscribe.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Room access for the *Ask across sessions* history (issue #49). */
@Dao
interface GlobalChatMessageDao {
    @Insert
    suspend fun insert(entity: GlobalChatMessageEntity): Long

    /** The whole history, oldest first; ties replay in insertion order. */
    @Query("SELECT * FROM global_chat_messages ORDER BY createdAt ASC, id ASC")
    fun observe(): Flow<List<GlobalChatMessageEntity>>

    /** Set or clear (`null`) a question's [GlobalChatMessageEntity.pendingAnswer] (issue #179). */
    @Query("UPDATE global_chat_messages SET pendingAnswer = :pending WHERE id = :id")
    suspend fun setPending(id: Long, pending: String?)

    @Query("DELETE FROM global_chat_messages")
    suspend fun deleteAll()
}
