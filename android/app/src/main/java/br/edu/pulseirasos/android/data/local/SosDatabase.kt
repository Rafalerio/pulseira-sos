package br.edu.pulseirasos.android.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import br.edu.pulseirasos.android.data.local.dao.EmergencyContactDao
import br.edu.pulseirasos.android.data.local.dao.EmergencySessionDao
import br.edu.pulseirasos.android.data.local.dao.PairedDeviceDao
import br.edu.pulseirasos.android.data.local.dao.PendingOperationDao
import br.edu.pulseirasos.android.data.local.dao.SosEventDao
import br.edu.pulseirasos.android.data.local.entity.EmergencyContactEntity
import br.edu.pulseirasos.android.data.local.entity.EmergencySessionEntity
import br.edu.pulseirasos.android.data.local.entity.PairedDeviceEntity
import br.edu.pulseirasos.android.data.local.entity.PendingOperationEntity
import br.edu.pulseirasos.android.data.local.entity.SosEventEntity

@Database(
    entities = [
        PairedDeviceEntity::class,
        EmergencyContactEntity::class,
        SosEventEntity::class,
        EmergencySessionEntity::class,
        PendingOperationEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class SosDatabase : RoomDatabase() {
    abstract fun pairedDeviceDao(): PairedDeviceDao
    abstract fun emergencyContactDao(): EmergencyContactDao
    abstract fun sosEventDao(): SosEventDao
    abstract fun emergencySessionDao(): EmergencySessionDao
    abstract fun pendingOperationDao(): PendingOperationDao

    companion object {
        fun build(context: Context): SosDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                SosDatabase::class.java,
                "pulseira_sos_local.db",
            ).fallbackToDestructiveMigration(true).build()
    }
}
