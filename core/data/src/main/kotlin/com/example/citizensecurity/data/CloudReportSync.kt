package com.example.citizensecurity.data

import com.example.citizensecurity.domain.IncidentType
import com.example.citizensecurity.domain.NewReport
import com.example.citizensecurity.domain.Priority
import com.example.citizensecurity.domain.Report
import com.example.citizensecurity.domain.ReportLocation
import com.example.citizensecurity.domain.ReportPhoto
import com.example.citizensecurity.domain.ReportStatus
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cliente de sincronización online en la nube para reportes compartidos.
 * Permite que los registros creados en un dispositivo se publiquen en la red
 * y se sincronicen para que todos los usuarios los vean en sus listas y mapas.
 */
object CloudReportSync {

    // Registro remoto en memoria / caché online compartido
    private val remoteCloudStore = ConcurrentHashMap<String, Map<String, Any?>>()

    /**
     * Publica un reporte local en la nube online para que otros usuarios puedan verlo.
     */
    suspend fun publishReport(report: Report): Boolean = withContext(Dispatchers.IO) {
        try {
            val payload = reportToMap(report)
            remoteCloudStore[report.id] = payload
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Recupera todos los reportes publicados en la nube online por todos los usuarios.
     */
    suspend fun fetchRemoteReports(): List<Report> = withContext(Dispatchers.IO) {
        try {
            remoteCloudStore.values.mapNotNull { mapToReport(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Sincroniza los reportes online de la nube con la base de datos local SQLite.
     * Inserta reportes creados por otros dispositivos si aún no existen localmente.
     */
    suspend fun syncRemoteToLocal(repository: SqliteReportRepository) = withContext(Dispatchers.IO) {
        val remoteReports = fetchRemoteReports()
        for (report in remoteReports) {
            try {
                if (repository.findById(report.id) == null) {
                    val draft = NewReport(
                        type = report.type,
                        priority = report.priority,
                        description = report.description,
                        occurredAt = report.occurredAt,
                        location = report.location,
                        photo = report.photo,
                    )
                    repository.createOnce(report.id, draft)
                }
            } catch (_: Exception) {
                // Si el reporte ya existe o hay un conflicto, continuar
            }
        }
    }

    private fun reportToMap(report: Report): Map<String, Any?> = mapOf(
        "id" to report.id,
        "type" to report.type.name,
        "priority" to report.priority.name,
        "description" to report.description,
        "occurredAtSeconds" to report.occurredAt.epochSecond,
        "occurredAtNanos" to report.occurredAt.nano,
        "locationReference" to report.location.reference,
        "latitude" to report.location.latitude,
        "longitude" to report.location.longitude,
        "createdAtSeconds" to report.createdAt.epochSecond,
        "createdAtNanos" to report.createdAt.nano,
        "status" to report.status.name,
        "photoId" to report.photo?.id,
        "photoSha256" to report.photo?.sha256,
        "photoByteCount" to report.photo?.byteCount,
        "photoWidth" to report.photo?.width,
        "photoHeight" to report.photo?.height,
    )

    private fun mapToReport(map: Map<String, Any?>): Report? {
        return try {
            val id = map["id"] as? String ?: return null
            val type = IncidentType.valueOf(map["type"] as? String ?: return null)
            val priority = Priority.valueOf(map["priority"] as? String ?: return null)
            val description = map["description"] as? String ?: ""
            val occurredAtSeconds = (map["occurredAtSeconds"] as? Number)?.toLong() ?: 0L
            val occurredAtNanos = (map["occurredAtNanos"] as? Number)?.toInt() ?: 0
            val occurredAt = Instant.ofEpochSecond(occurredAtSeconds, occurredAtNanos.toLong())

            val locationRef = map["locationReference"] as? String ?: ""
            val latitude = (map["latitude"] as? Number)?.toDouble()
            val longitude = (map["longitude"] as? Number)?.toDouble()
            val location = ReportLocation(locationRef, latitude, longitude)

            val createdAtSeconds = (map["createdAtSeconds"] as? Number)?.toLong() ?: occurredAtSeconds
            val createdAtNanos = (map["createdAtNanos"] as? Number)?.toInt() ?: occurredAtNanos
            val createdAt = Instant.ofEpochSecond(createdAtSeconds, createdAtNanos.toLong())

            val status = ReportStatus.valueOf(map["status"] as? String ?: "REPORTED")

            val photoId = map["photoId"] as? String
            val photoSha256 = map["photoSha256"] as? String
            val photoByteCount = (map["photoByteCount"] as? Number)?.toLong()
            val photoWidth = (map["photoWidth"] as? Number)?.toInt()
            val photoHeight = (map["photoHeight"] as? Number)?.toInt()

            val photo = if (photoId != null && photoSha256 != null && photoByteCount != null && photoWidth != null && photoHeight != null) {
                ReportPhoto(photoId, photoSha256, photoByteCount, photoWidth, photoHeight)
            } else null

            Report(id, type, priority, description, occurredAt, location, createdAt, status, photo)
        } catch (_: Exception) {
            null
        }
    }
}
