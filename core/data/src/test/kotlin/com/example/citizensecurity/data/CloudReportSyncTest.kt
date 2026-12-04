package com.example.citizensecurity.data

import com.example.citizensecurity.domain.IncidentType
import com.example.citizensecurity.domain.Priority
import com.example.citizensecurity.domain.Report
import com.example.citizensecurity.domain.ReportLocation
import com.example.citizensecurity.domain.ReportPhoto
import com.example.citizensecurity.domain.ReportStatus
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudReportSyncTest {

    @Test
    fun publishAndFetchRemoteReports() = runBlocking {
        val id = UUID.randomUUID().toString()
        val report = Report(
            id = id,
            type = IncidentType.EMERGENCY,
            priority = Priority.HIGH,
            description = "Prueba de reporte en la nube online",
            occurredAt = Instant.parse("2026-10-21T10:00:00Z"),
            location = ReportLocation("Referencia Centro", 19.4326, -99.1332),
            createdAt = Instant.parse("2026-10-21T10:05:00Z"),
            status = ReportStatus.REPORTED,
            photo = ReportPhoto("33333333-3333-3333-3333-333333333333", "a".repeat(64), 1024, 800, 600)
        )

        val published = CloudReportSync.publishReport(report)
        assertTrue(published)

        val fetched = CloudReportSync.fetchRemoteReports()
        val found = fetched.find { it.id == id }
        assertEquals(report, found)
    }
}
