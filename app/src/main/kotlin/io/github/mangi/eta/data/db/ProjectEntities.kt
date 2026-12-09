package io.github.mangi.eta.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import io.github.mangi.eta.data.model.ProjectWorkingDirKind
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "projects")
internal data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val instructions: String = "",
    @ColumnInfo(name = "working_dir_kind", defaultValue = "'none'")
    val workingDirKind: String = ProjectWorkingDirKind.NONE.wireValue,
    @ColumnInfo(name = "working_dir_path")
    val workingDirPath: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
