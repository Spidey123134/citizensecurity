package com.example.citizensecurity.data

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.citizensecurity.domain.IncidentType
import com.example.citizensecurity.domain.Priority
import com.example.citizensecurity.domain.Report
import com.example.citizensecurity.domain.ReportLocation
import com.example.citizensecurity.domain.ReportStatus
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Fixture de aceptación para dos emuladores. La confianza adicional vive solo en este proceso de prueba. */
@RunWith(AndroidJUnit4::class)
class CloudReportServiceAcceptanceTest {
    @Test fun publishFromFirstDevice() = runBlocking {
        withServer { settings ->
            val expected = report(settings.folio)
            val client = CloudReportSync(settings.endpoint, settings.accessCode)
            assertEquals(CloudReportResult.Success(expected), client.publishReport(localReport(expected)))
            assertEquals(CloudReportResult.Success(expected), client.publishReport(localReport(expected)))
        }
    }

    @Test fun recoverFromSecondDeviceAndIsolateAnotherWorkspace() = runBlocking {
        withServer { settings ->
            val expected = report(settings.folio)
            val client = CloudReportSync(settings.endpoint, settings.accessCode)
            val other = CloudReportSync(settings.endpoint, settings.otherAccessCode)
            assertEquals(CloudReportResult.Success(expected), client.fetchReport(settings.folio))
            assertEquals(CloudReportResult.NotFound, other.fetchReport(settings.folio))
        }
    }

    private suspend fun withServer(run: suspend (TestServer) -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("La ejecución requiere dos AVD y un certificado de la prueba.", args.getString("cloudAcceptance") == "true")
        val certificateBytes = Base64.decode(requireNotNull(args.getString("cloudCertificate")), Base64.NO_WRAP)
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(certificateBytes.inputStream())
        val pinned = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("cloud-acceptance", certificate)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(pinned)
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
        val previous = HttpsURLConnection.getDefaultSSLSocketFactory()
        HttpsURLConnection.setDefaultSSLSocketFactory(ssl.socketFactory)
        try {
            run(TestServer(
                endpoint = requireNotNull(args.getString("cloudEndpoint")),
                accessCode = requireNotNull(args.getString("cloudAccessCode")),
                otherAccessCode = args.getString("cloudOtherAccessCode").orEmpty(),
                folio = requireNotNull(args.getString("cloudFolio")),
            ))
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous)
        }
    }

    private fun report(folio: String) = CloudReport(
        id = folio,
        type = IncidentType.RISK,
        priority = Priority.MEDIUM,
        description = "Reporte sintético para comprobar la consulta entre dos emuladores.",
        occurredAt = Instant.ofEpochSecond(1_730_000_000, 807_060_504),
        location = ReportLocation("Ubicación controlada", 19.4326, -99.1332),
    )

    private fun localReport(report: CloudReport) = Report(
        id = report.id,
        type = report.type,
        priority = report.priority,
        description = report.description,
        occurredAt = report.occurredAt,
        location = report.location,
        createdAt = report.occurredAt.plusSeconds(1),
        status = ReportStatus.REPORTED,
    )

    private class TestServer(
        val endpoint: String,
        val accessCode: String,
        val otherAccessCode: String,
        val folio: String,
    )
}
