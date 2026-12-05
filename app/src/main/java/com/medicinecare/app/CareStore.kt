package com.medicinecare.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Insert
import androidx.room.Transaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual
import java.math.BigDecimal
import java.io.OutputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

private fun <T : Any> textSerializer(name: String, read: (String) -> T) = object : KSerializer<T> {
    override val descriptor = PrimitiveSerialDescriptor(name, PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: T) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): T = read(decoder.decodeString())
}

internal val careJson = Json {
    ignoreUnknownKeys = true
    serializersModule = SerializersModule {
        contextual(BigDecimal::class, textSerializer("Decimal") { text ->
            require(text.length <= 64)
            BigDecimal(text).also { require(it.scale() in -20..16) }
        })
        contextual(LocalDate::class, textSerializer("Date", LocalDate::parse))
        contextual(LocalDateTime::class, textSerializer("DateTime", LocalDateTime::parse))
        contextual(LocalTime::class, textSerializer("Time", LocalTime::parse))
        contextual(DayOfWeek::class, textSerializer("Weekday", DayOfWeek::valueOf))
    }
}

@Entity(tableName = "care_snapshot")
internal data class CareSnapshot(@PrimaryKey val position: Int, val contents: ByteArray)

@Dao
internal abstract class CareDao {
    @Query("SELECT * FROM care_snapshot ORDER BY position")
    abstract suspend fun read(): List<CareSnapshot>

    @Query("DELETE FROM care_snapshot")
    abstract suspend fun discard()

    @Insert
    abstract suspend fun write(snapshots: List<CareSnapshot>)

    @Transaction
    open suspend fun replace(snapshots: List<CareSnapshot>) {
        discard()
        write(snapshots)
    }
}

@Database(entities = [CareSnapshot::class], version = 1, exportSchema = false)
internal abstract class CareDatabase : RoomDatabase() {
    abstract fun care(): CareDao
}

// Records, stock and inventory history commit together as one revision of the local data.
internal class CareStore private constructor(private val context: Context) {
    private val dao = Room.databaseBuilder(context, CareDatabase::class.java, "medicine-care.db").build().care()
    private val lock = Mutex()
    private var draftSweepDone = false
    private val current = MutableStateFlow<CareState?>(null)
    val state = current.asStateFlow()

    suspend fun load(): CareState = lock.withLock { read() }

    suspend fun update(transform: (CareState) -> CareState): CareState = lock.withLock {
        val before = read()
        val after = transform(before).freezeLegacyPillBoxes(java.time.LocalDate.now().plusDays(1))
        if (after == before) return@withLock before
        persist(after)
        current.value = after
        val active = after.attachments().mapNotNull { it.path }.toSet()
        val removed = before.attachments().filter { it.path != null && it.path !in active }
        if (removed.isNotEmpty()) withContext(Dispatchers.IO) {
            removed.forEach { runCatching { it.localFile(context)?.delete() } }
        }
        runCatching { ReminderScheduler.refresh(context, after) }
        runCatching { ReminderScheduler.notifyLowStock(context, before, after) }
        after
    }

    suspend fun clearOldDrafts() = lock.withLock {
        if (draftSweepDone) return@withLock
        draftSweepDone = true
        val saved = read().attachments().mapNotNull { it.path }.toSet()
        withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() - 24 * 60 * 60 * 1000
            runCatching {
                attachmentDirectory(context).listFiles().orEmpty().filter { file ->
                    file.isFile && file.name !in saved && file.lastModified() in 1 until deadline
                }.forEach { it.delete() }
            }
        }
    }

    suspend fun exportBackup(uri: Uri) = lock.withLock {
        CareBackup.export(context, uri, read())
    }

    suspend fun writeBackup(output: OutputStream) = lock.withLock {
        val snapshot = read()
        withContext(Dispatchers.IO) {
            val job = kotlin.coroutines.coroutineContext
            CareBackup.write(context, output, snapshot, job::ensureActive)
        }
    }

    suspend fun refreshReminders() = lock.withLock {
        ReminderScheduler.resume(context, read())
    }

    suspend fun deliverReminders(at: Long) = lock.withLock {
        ReminderScheduler.fire(context, read(), at)
    }

    suspend fun resetReminders() = lock.withLock {
        ReminderScheduler.refresh(context, read(), replaceOverdue = true)
    }

    private suspend fun persist(state: CareState) {
        val encoded = careJson.encodeToString(CareState.serializer(), state).toByteArray(Charsets.UTF_8)
        val snapshots = encoded.indices.step(128 * 1024).mapIndexed { index, start ->
            CareSnapshot(index, encoded.copyOfRange(start, minOf(encoded.size, start + 128 * 1024)))
        }
        dao.replace(snapshots)
    }

    private suspend fun read(): CareState {
        current.value?.let { return it }
        val chunks = dao.read()
        val stored = if (chunks.isEmpty()) CareState() else {
            val output = java.io.ByteArrayOutputStream()
            chunks.forEach { output.write(it.contents) }
            careJson.decodeFromString(CareState.serializer(), output.toString(Charsets.UTF_8.name()))
        }
        val migrated = stored.discardEarlySnoozes().freezeLegacyPillBoxes(java.time.LocalDate.now().plusDays(1))
        if (migrated != stored) persist(migrated)
        current.value = migrated
        return migrated
    }

    companion object {
        // The singleton receives only the application context.
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance: CareStore? = null

        fun get(context: Context): CareStore =
            instance ?: synchronized(this) { instance ?: CareStore(context.applicationContext).also { instance = it } }
    }
}
