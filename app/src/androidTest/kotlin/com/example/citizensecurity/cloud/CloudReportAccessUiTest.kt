package com.example.citizensecurity.cloud

import android.content.Intent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.citizensecurity.account.ReportWorkspaceActivityBinding
import com.example.citizensecurity.domain.IncidentType
import com.example.citizensecurity.domain.LocalAccount
import com.example.citizensecurity.domain.NewReport
import com.example.citizensecurity.domain.Priority
import com.example.citizensecurity.domain.ReportLocation
import com.example.citizensecurity.reports.ReportsActivity
import com.example.citizensecurity.testing.ReportTestApplication
import com.example.citizensecurity.testing.ReportTestFixtureRule
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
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
            ui.onNodeWithTag("cloud_submit").assertIsNotEnabled()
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

    private fun awaitText(value: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
    }

    private fun signIn(username: String) = instrumentation.runOnMainSync {
        app.accountSession.signIn(LocalAccount(UUID.randomUUID().toString(), username))
    }

    private fun scopedIntent(activity: Class<*>, folio: String): Intent = ReportWorkspaceActivityBinding.stamp(
        Intent(app, activity).putExtra(ReportsActivity.EXTRA_FOLIO, folio), app.accountSession.capture(),
    )
}
