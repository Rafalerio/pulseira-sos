package br.edu.pulseirasos.android.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import br.edu.pulseirasos.android.data.local.entity.EmergencyContactEntity
import br.edu.pulseirasos.android.data.local.entity.EmergencySessionEntity
import br.edu.pulseirasos.android.data.local.entity.PairedDeviceEntity
import br.edu.pulseirasos.android.data.local.entity.PendingOperationEntity
import br.edu.pulseirasos.android.data.local.entity.SessionLocationSampleEntity
import br.edu.pulseirasos.android.data.local.entity.SosEventEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PairedDeviceDao {
    @Query("SELECT * FROM paired_devices ORDER BY isPrimary DESC, displayName ASC")
    fun observeAll(): Flow<List<PairedDeviceEntity>>

    @Query("SELECT * FROM paired_devices WHERE isPrimary = 1 LIMIT 1")
    fun observePrimary(): Flow<PairedDeviceEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: PairedDeviceEntity)

    @Query("UPDATE paired_devices SET isPrimary = 0 WHERE deviceId != :primaryDeviceId")
    suspend fun clearOtherPrimaries(primaryDeviceId: String)

    @Query("DELETE FROM paired_devices WHERE deviceId = :deviceId")
    suspend fun deleteById(deviceId: String)
}

@Dao
interface EmergencyContactDao {
    @Query("SELECT * FROM emergency_contacts ORDER BY isPrimary DESC, name ASC")
    fun observeAll(): Flow<List<EmergencyContactEntity>>

    @Query("SELECT * FROM emergency_contacts WHERE isPrimary = 1 LIMIT 1")
    fun observePrimary(): Flow<EmergencyContactEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(contact: EmergencyContactEntity)

    @Query("UPDATE emergency_contacts SET isPrimary = CASE WHEN contactId = :primaryContactId THEN 1 ELSE 0 END")
    suspend fun markPrimary(primaryContactId: String)

    @Transaction
    suspend fun upsertAndEnsurePrimary(contact: EmergencyContactEntity) {
        upsert(contact)
        if (contact.isPrimary) {
            markPrimary(contact.contactId)
        }
    }

    @Query("DELETE FROM emergency_contacts WHERE contactId = :contactId")
    suspend fun deleteById(contactId: String)
}

@Dao
interface SosEventDao {
    @Query("SELECT * FROM sos_events ORDER BY receivedAtEpochMs DESC")
    fun observeAll(): Flow<List<SosEventEntity>>

    @Query("SELECT * FROM sos_events WHERE eventId = :eventId LIMIT 1")
    suspend fun getById(eventId: String): SosEventEntity?

    @Query("SELECT MAX(deviceSequence) FROM sos_events WHERE deviceId = :deviceId")
    suspend fun maxSequenceForDevice(deviceId: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(event: SosEventEntity)
}

@Dao
interface EmergencySessionDao {
    @Query("SELECT * FROM emergency_sessions ORDER BY startedAtEpochMs DESC")
    fun observeAll(): Flow<List<EmergencySessionEntity>>

    @Query("SELECT * FROM emergency_sessions WHERE emergencyId = :emergencyId LIMIT 1")
    suspend fun getById(emergencyId: String): EmergencySessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: EmergencySessionEntity)

    @Query("DELETE FROM emergency_sessions WHERE emergencyId = :emergencyId")
    suspend fun deleteById(emergencyId: String)
}

@Dao
interface SessionLocationSampleDao {
    @Query(
        """
        SELECT * FROM session_location_samples
        WHERE emergencyId = :emergencyId
          AND (retainUntilEpochMs IS NULL OR :nowEpochMs < retainUntilEpochMs)
        ORDER BY sequence ASC
        """,
    )
    suspend fun getReadableSamplesForSession(emergencyId: String, nowEpochMs: Long): List<SessionLocationSampleEntity>

    @Query(
        """
        SELECT * FROM session_location_samples
        WHERE eventId = :eventId
          AND syncStatus = 'PENDING_BACKEND'
        ORDER BY sequence ASC
        """,
    )
    suspend fun getPendingSamplesForEvent(eventId: String): List<SessionLocationSampleEntity>

    @Query(
        """
        UPDATE session_location_samples
        SET syncStatus = :syncStatus
        WHERE sampleId = :sampleId
        """,
    )
    suspend fun updateSyncStatus(sampleId: String, syncStatus: String)

    @Query(
        """
        UPDATE session_location_samples
        SET emergencyId = :remoteEmergencyId
        WHERE emergencyId = :localEmergencyId
        """,
    )
    suspend fun reassignEmergencyId(localEmergencyId: String, remoteEmergencyId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(sample: SessionLocationSampleEntity)

    @Query(
        """
        UPDATE session_location_samples
        SET retainUntilEpochMs = :retainUntilEpochMs
        WHERE emergencyId = :emergencyId
        """,
    )
    suspend fun assignRetentionDeadline(emergencyId: String, retainUntilEpochMs: Long)

    @Query(
        """
        DELETE FROM session_location_samples
        WHERE retainUntilEpochMs IS NOT NULL AND retainUntilEpochMs <= :nowEpochMs
        """,
    )
    suspend fun deleteExpiredSamples(nowEpochMs: Long): Int
}

@Dao
interface PendingOperationDao {
    @Query("SELECT * FROM pending_operations ORDER BY createdAtEpochMs DESC")
    fun observeAll(): Flow<List<PendingOperationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(operation: PendingOperationEntity)

    @Query(
        """
        UPDATE pending_operations
        SET status = 'COMPLETED'
        WHERE idempotencyKey = :idempotencyKey
        """,
    )
    suspend fun completeByIdempotencyKey(idempotencyKey: String): Int

    @Query(
        """
        UPDATE pending_operations
        SET status = 'CANCELLED'
        WHERE operationType = 'PUBLISH_PHONE_LOCATION'
          AND status = 'PENDING'
          AND payloadReference LIKE :sessionPrefix
        """,
    )
    suspend fun cancelPendingLocationUploadsForSession(sessionPrefix: String): Int
}
