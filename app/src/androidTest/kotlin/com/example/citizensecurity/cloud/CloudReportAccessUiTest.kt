package com.example.citizensecurity.cloud

import android.content.Intent
import android.os.Bundle
import android.util.Base64
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.citizensecurity.MainActivity
import com.example.citizensecurity.account.ReportWorkspaceActivityBinding
import com.example.citizensecurity.domain.IncidentType
import com.example.citizensecurity.domain.LocalAccount
import com.example.citizensecurity.domain.NewReport
import com.example.citizensecurity.domain.Priority
import com.example.citizensecurity.domain.ReportLocation
import com.example.citizensecurity.reports.ReportsActivity
import com.example.citizensecurity.testing.ReportTestApplication
import com.example.citizensecurity.testing.ReportTestFixtureRule
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.Instant
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudReportAccessUiTest {
    @get:Rule(order = 0) val fixtureRule = ReportTestFixtureRule()
    @get:Rule(order = 1) val ui = createEmptyComposeRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as ReportTestApplication

    @After fun signOut() {
        instrumentation.runOnMainSync { app.accountSession.signOut() }
    }

    @Test fun localDetailOnlyPreparesCopyForTheSignedInOwner() {
        val fix = fixtureRule.fixture.publishFreshFix()
        signIn("ensayo_primero")
        val workspace = app.openReportWorkspace(app.accountSession.capture())
        val report = try {
            runBlocking {
                workspace.repository.create(NewReport(
                    IncidentType.RISK, Priority.MEDIUM, "Descripción aislada para revisar la copia.",
                    Instant.now().minusSeconds(30),
                    ReportLocation("Frente a la biblioteca escolar", fix.latitude, fix.longitude),
                ))
            }
        } finally {
            workspace.close()
        }
        ActivityScenario.launch<ReportsActivity>(scopedIntent(ReportsActivity::class.java, report.id)).use {
            ui.waitUntil(10_000) {
                ui.onAllNodesWithText("Detalle del reporte").fetchSemanticsNodes().isNotEmpty() &&
                    ui.onAllNodesWithText("Folio", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithTag("report_detail_cloud_copy").performScrollTo().performClick()
            awaitText("Revisar copia en línea")
            ui.waitUntil(10_000) {
                ui.onAllNodesWithTag("cloud_report_folio").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithTag("cloud_report_folio").assertTextContains(report.id, substring = true)
            assertTrue("Sin un dispositivo autorizado no se puede enviar.", !canSend())
            assertNoManualSettings()
            ui.onNodeWithText("Volver").performScrollTo().performClick()
            ui.waitUntil(10_000) {
                ui.onAllNodesWithTag("report_detail").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithTag("report_detail").performScrollToIndex(0)
            awaitText("Detalle del reporte")
            ui.onNodeWithTag("report_folio").assertTextContains(report.id)
        }

        signIn("ensayo_segundo")
        ActivityScenario.launch<CloudReportsActivity>(scopedIntent(CloudReportsActivity::class.java, report.id)).use {
            awaitText("Este folio no está guardado en tu espacio local.")
            ui.onNodeWithTag("cloud_report_folio").assertDoesNotExist()
            ui.onNodeWithTag("cloud_submit").assertDoesNotExist()
        }
    }


    @Test fun academicReportExplainsHowToShareAndOffersNoPublishAction() {
        val fix = fixtureRule.fixture.publishFreshFix()
        val workspace = app.openReportWorkspace(app.accountSession.capture())
        val report = try {
            runBlocking {
                workspace.repository.create(NewReport(
                    IncidentType.RISK, Priority.MEDIUM, "Descripción de prueba del espacio académico.",
                    Instant.now().minusSeconds(30),
                    ReportLocation("Frente a la biblioteca escolar", fix.latitude, fix.longitude),
                ))
            }
        } finally {
            workspace.close()
        }
        ActivityScenario.launch<ReportsActivity>(scopedIntent(ReportsActivity::class.java, report.id)).use {
            ui.waitUntil(10_000) {
                ui.onAllNodesWithTag("report_detail_cloud_account_hint").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithTag("report_detail_cloud_account_hint")
                .assertTextContains("entra con una cuenta local", substring = true)
            ui.onNodeWithTag("report_detail_cloud_copy").assertDoesNotExist()
        }
    }

    @Test fun academicLoginOpensOnlineLookup() {
        openAcademicLookup {
            ui.onNodeWithTag("cloud_reports").assertExists()
            ui.onNodeWithTag("cloud_submit").assertDoesNotExist()
            assertNoManualSettings()
        }
    }

    @Test fun localOwnerSendsCopyFromFirstDevice() = withCloudServer { folio ->
        val fix = fixtureRule.fixture.publishFreshFix()
        signIn("ensayo_envio")
        val workspace = app.openReportWorkspace(app.accountSession.capture())
        val report = try {
            runBlocking {
                workspace.repository.createOnce(folio, NewReport(
                    IncidentType.RISK, Priority.MEDIUM, ACCEPTANCE_DESCRIPTION,
                    Instant.now().minusSeconds(30),
                    ReportLocation("Frente a la biblioteca escolar", fix.latitude, fix.longitude),
                ))
            }
        } finally {
            workspace.close()
        }
        assertEquals(folio, report.id)
        ActivityScenario.launch<ReportsActivity>(scopedIntent(ReportsActivity::class.java, report.id)).use {
            awaitTag("report_detail_cloud_copy")
            ui.onNodeWithTag("report_detail_cloud_copy").performScrollTo().performClick()
            awaitText("Revisar copia en línea")
            assertNoManualSettings()
            signalPendingDevice("sender")
            ui.waitUntil(30_000) { canSend() }
            ui.onNodeWithTag("cloud_submit").performScrollTo().performClick()
            awaitText("Copia confirmada por el servicio. Folio: ${folio}.")
        }
    }

    @Test fun academicLoginRecoversSameCopyFromSecondDevice() = withCloudServer { folio ->
        openAcademicLookup {
            assertNoManualSettings()
            signalPendingDevice("reader")
            awaitTag("cloud_inbox", timeout = 30_000)
            val reportItem = "cloud_report_item_${folio}"
            awaitTag(reportItem, timeout = 30_000)
            ui.onNodeWithTag(reportItem).performScrollTo().performClick()
            ui.onNodeWithTag("cloud_report_detail").assertExists()
            ui.onNodeWithTag("cloud_submit").assertDoesNotExist()
            awaitTag("cloud_report_folio")
            ui.onNodeWithTag("cloud_report_folio").assertTextContains(folio, substring = true)
            awaitText(ACCEPTANCE_DESCRIPTION)
        }
    }

    private fun openAcademicLookup(verify: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use {
            awaitTag("user")
            ui.onNodeWithTag("user").performScrollTo().performTextReplacement("admin")
            ui.onNodeWithTag("pass").performScrollTo().performTextReplacement("admin")
            ui.onNodeWithTag("login_button").performScrollTo().performClick()
            awaitTag("home_cloud_reports")
            assertNull(app.accountSession.account)
            ui.onNodeWithTag("home_cloud_reports").performScrollTo().performClick()
            awaitText("Reportes en línea")
            verify()
        }
    }

    private fun assertNoManualSettings() {
        ui.onNodeWithTag("cloud_endpoint").assertDoesNotExist()
        ui.onNodeWithTag("cloud_access_code").assertDoesNotExist()
        ui.onNodeWithTag("cloud_folio").assertDoesNotExist()
    }

    private fun canSend(): Boolean = ui.onAllNodesWithTag("cloud_submit").fetchSemanticsNodes()
        .any { SemanticsProperties.Disabled !in it.config }

    private fun signalPendingDevice(role: String) {
        if (InstrumentationRegistry.getArguments().getString("cloudExpectPending") == "false") return
        awaitTag("cloud_pending_id", timeout = 30_000)
        val text = ui.onNodeWithTag("cloud_pending_id").fetchSemanticsNode().config[SemanticsProperties.Text]
            .joinToString("") { it.text }
        val deviceId = UUID.fromString(text.substringAfter("Solicitud: ").trim()).toString()
        instrumentation.sendStatus(0, Bundle().apply {
            putString("deviceId", deviceId)
            putString("deviceRole", role)
        })
    }

    private fun withCloudServer(run: (String) -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Se requiere un servicio HTTPS de aceptación.", args.getString("cloudAcceptance") == "true")
        val folio = requireNotNull(args.getString("cloudFolio"))
        val testCertificate = args.getString("cloudCertificate")
        if (testCertificate == null) {
            run(folio)
            return
        }
        val certificateBytes = Base64.decode(testCertificate, Base64.NO_WRAP)
        val certificate = CertificateFactory.getInstance("X.509").generateCertificate(certificateBytes.inputStream())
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
            run(folio)
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(previous)
        }
    }

    private fun awaitTag(tag: String, timeout: Long = 15_000) = ui.waitUntil(timeout) {
        ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitText(value: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
    }

    private fun signIn(username: String) = instrumentation.runOnMainSync {
        app.accountSession.signIn(LocalAccount(UUID.randomUUID().toString(), username))
    }

    private fun scopedIntent(activity: Class<*>, folio: String): Intent = ReportWorkspaceActivityBinding.stamp(
        Intent(app, activity).putExtra(ReportsActivity.EXTRA_FOLIO, folio), app.accountSession.capture(),
    )

    private companion object {
        const val ACCEPTANCE_DESCRIPTION = "Reporte sintético para verificar el mismo folio en dos dispositivos."
    }
}
