package io.github.mangi.eta.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert

@Dao
internal interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updated_at DESC, id ASC")
    suspend fun projects(): List<ProjectEntity>

    @Query("SELECT * FROM projects WHERE id = :projectId")
    suspend fun projectById(projectId: String): ProjectEntity?

    @Upsert
    suspend fun upsert(project: ProjectEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(projects: List<ProjectEntity>)

    @Query("UPDATE projects SET updated_at = :updatedAt WHERE id = :projectId")
    suspend fun touch(projectId: String, updatedAt: Long)

    @Query("UPDATE conversations SET project_id = NULL WHERE project_id = :projectId")
    suspend fun detachConversations(projectId: String)

    @Query("DELETE FROM projects WHERE id = :projectId")
    suspend fun deleteById(projectId: String)

    @Query("DELETE FROM projects")
    suspend fun deleteAll()

    /** 删除项目时默认仅解除会话归属，保留所有历史对话与磁盘目录。 */
    @Transaction
    suspend fun deleteAndDetach(projectId: String) {
        detachConversations(projectId)
        deleteById(projectId)
    }
}
