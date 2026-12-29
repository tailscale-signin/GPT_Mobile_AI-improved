package dev.chungjungsoo.gptmobile.data.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import kotlinx.coroutines.flow.Flow

data class EnabledPlatformRoute(val compatibleType: ClientType, val apiUrl: String)

@Dao
interface PlatformV2Dao {

    @Query("SELECT EXISTS(SELECT 1 FROM platform_v2)")
    suspend fun hasPlatforms(): Boolean

    // The unified Free connection owns many distinct endpoints. Keep each profile's
    // own route there, while legacy connections still supply their effective URL.
    @Query(
        """SELECT p.compatible_type AS compatibleType,
            CASE WHEN p.compatible_type = 'FREE' AND c.connection_uid = :freeConnectionUid
                THEN p.api_url ELSE COALESCE(c.api_url, p.api_url) END AS apiUrl
            FROM platform_v2 p LEFT JOIN provider_connections c ON c.connection_uid = p.provider_connection_uid
            WHERE p.enabled = 1"""
    )
    suspend fun enabledPlatformRoutes(freeConnectionUid: String): List<EnabledPlatformRoute>

    @Query("SELECT * FROM platform_v2 WHERE token IS NOT NULL ORDER BY platform_id ASC")
    suspend fun platformsWithLegacyTokens(): List<PlatformV2>

    @Query("SELECT * FROM platform_v2 WHERE enabled = 1 ORDER BY platform_id ASC")
    suspend fun enabledPlatforms(): List<PlatformV2>

    @Query("SELECT * FROM platform_v2 ORDER BY platform_id ASC")
    suspend fun getPlatforms(): List<PlatformV2>

    @Query("SELECT * FROM platform_v2 ORDER BY platform_id ASC")
    fun observePlatforms(): Flow<List<PlatformV2>>

    @Query("SELECT * FROM platform_v2 WHERE platform_id = :id")
    suspend fun getPlatform(id: Int): PlatformV2?

    @Query("SELECT * FROM platform_v2 WHERE uid = :uid")
    suspend fun getPlatformByUid(uid: String): PlatformV2?

    @Query("SELECT * FROM platform_v2 WHERE uid = :uid")
    fun observePlatformByUid(uid: String): Flow<PlatformV2?>

    @Insert
    suspend fun addPlatform(platform: PlatformV2): Long

    @Update
    suspend fun editPlatform(platform: PlatformV2)

    @Query("UPDATE platform_v2 SET is_favorite = :isFavorite WHERE platform_id = :platformId")
    suspend fun updateFavorite(platformId: Int, isFavorite: Boolean)

    @Query("UPDATE platform_v2 SET labels = :labels WHERE platform_id = :platformId")
    suspend fun updateLabels(platformId: Int, labels: String?)

    @Transaction
    suspend fun deletePlatform(platform: PlatformV2) {
        deleteBindingsByProfileUid(platform.uid)
        deletePlatformRow(platform)
    }

    @Query("DELETE FROM agent_tool_bindings WHERE profile_uid = :profileUid")
    suspend fun deleteBindingsByProfileUid(profileUid: String)

    @Delete
    suspend fun deletePlatformRow(platform: PlatformV2)
}
