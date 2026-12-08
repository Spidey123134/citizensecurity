package com.example.citizensecurity.cloud

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.example.citizensecurity.CitizenSecurityApplication
import com.example.citizensecurity.account.ReportWorkspace
import com.example.citizensecurity.account.ReportWorkspaceActivity
import com.example.citizensecurity.account.canInteract
import com.example.citizensecurity.data.CloudDeviceAccess
import com.example.citizensecurity.data.CloudReport
import com.example.citizensecurity.data.CloudReportResult
import com.example.citizensecurity.data.CloudReportSync
import com.example.citizensecurity.domain.Report
import com.example.citizensecurity.preview.PreviewTheme
import com.example.citizensecurity.reports.ReportsActivity
import com.example.citizensecurity.screen.reports.formatReportTime
import com.example.citizensecurity.screen.reports.priorityLabel
import com.example.citizensecurity.screen.reports.typeLabel
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CloudReportsActivity : ReportWorkspaceActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val localFolio = intent.getStringExtra(ReportsActivity.EXTRA_FOLIO)
        if (!hasReportWorkspace || (localFolio != null && reportWorkspace.session.account == null)) {
            finish()
            return
        }
        val app = application as CitizenSecurityApplication
        setContent {
            PreviewTheme {
                CloudReportsScreen(app, reportWorkspace, localFolio, ::finish)
            }
        }
    }
}

private sealed interface LocalCopy {
    data object Loading : LocalCopy
    data object Missing : LocalCopy
    data object Failed : LocalCopy
    data class Ready(val report: Report) : LocalCopy
}

@Composable
private fun CloudReportsScreen(
    app: CitizenSecurityApplication,
    workspace: ReportWorkspace,
    localFolio: String?,
    onBack: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val zone = remember { ZoneId.systemDefault() }
    val sendAllowed = remember { AtomicBoolean(false) }
    val sending = localFolio != null
    var client by remember { mutableStateOf<CloudReportSync?>(null) }
    var access by remember { mutableStateOf<CloudDeviceAccess?>(null) }
    var reports by remember { mutableStateOf<List<CloudReport>?>(null) }
    var selectedFolio by remember { mutableStateOf<String?>(null) }
    var localCopy by remember { mutableStateOf<LocalCopy>(LocalCopy.Loading) }
    var localAttempt by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(workspace, localFolio, localAttempt) {
        if (localFolio == null) return@LaunchedEffect
        localCopy = LocalCopy.Loading
        localCopy = try {
            workspace.repository.findById(localFolio)?.let { LocalCopy.Ready(it) } ?: LocalCopy.Missing
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LocalCopy.Failed
        }
    }

    LaunchedEffect(workspace, lifecycle, sending, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val sync = try {
                withContext(Dispatchers.IO) { CloudInstallation.connect(app) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            client = sync
            if (sync == null) {
                access = CloudDeviceAccess.Unavailable
                return@repeatOnLifecycle
            }
            while (isActive && workspace.canInteract(lifecycle)) {
                val deviceAccess = sync.registerDevice()
                val result = if (!sending && deviceAccess == CloudDeviceAccess.Reader) {
                    sync.fetchRecentReports()
                } else null
                if (!workspace.canInteract(lifecycle)) return@repeatOnLifecycle
                access = deviceAccess
                if (!sending) {
                    reports = (result as? CloudReportResult.Success)?.value
                    if (result == CloudReportResult.Unauthenticated) access = CloudDeviceAccess.Disabled
                }
                delay(8_000)
            }
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        sendAllowed.set(false)
        request?.cancel()
        if (busy) notice = UNCERTAIN_SEND
        reports = null
    }

    fun publish(local: Report) {
        val sync = client ?: return
        if (busy || access != CloudDeviceAccess.Sender || !workspace.canInteract(lifecycle)) return
        notice = null
        busy = true
        sendAllowed.set(true)
        request = scope.launch {
            try {
                val current = workspace.repository.findById(local.id)
                if (!workspace.canInteract(lifecycle)) return@launch
                if (current != local) {
                    localAttempt++
                    notice = "El reporte cambió. Revisa la copia otra vez antes de enviarla."
                    return@launch
                }
                val result = sync.publishReport(current) {
                    sendAllowed.get() && runCatching { workspace.checkActive() }.isSuccess
                }
                if (!workspace.canInteract(lifecycle)) return@launch
                notice = when (result) {
                    is CloudReportResult.Success -> "Copia confirmada por el servicio. Folio: ${result.value.id}."
                    CloudReportResult.Unauthenticated -> "Este dispositivo perdió el permiso para enviar."
                    CloudReportResult.Conflict -> "El folio ya existe con datos distintos."
                    CloudReportResult.Invalid -> "Revisa los datos del reporte antes de enviarlo."
                    CloudReportResult.NotFound, CloudReportResult.Unavailable -> UNCERTAIN_SEND
                }
                if (result == CloudReportResult.Unauthenticated) refresh++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (workspace.canInteract(lifecycle)) notice = UNCERTAIN_SEND
            } finally {
                sendAllowed.set(false)
                busy = false
            }
        }
    }

    Surface(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 20.dp).testTag("cloud_reports"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                TextButton(onClick = { if (selectedFolio != null) selectedFolio = null else onBack() }) {
                    Text("Volver")
                }
                Text(
                    if (sending) "Revisar copia en línea" else "Reportes en línea",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
            val ready = localCopy as? LocalCopy.Ready
            val deviceAccess = access
            val onlineReports = reports
            if (sending) {
                item {
                    when (val copy = localCopy) {
                        LocalCopy.Loading -> Text("Abriendo el reporte guardado…")
                        LocalCopy.Missing -> Text("Este folio no está guardado en tu espacio local.")
                        LocalCopy.Failed -> {
                            Text("No se pudo abrir el reporte guardado.")
                            TextButton(onClick = { localAttempt++ }) { Text("Abrir nuevamente") }
                        }
                        is LocalCopy.Ready -> {
                            val report = copy.report
                            ReportCopyDetails(CloudReport(report.id, report.type, report.priority,
                                report.description, report.occurredAt, report.location), zone)
                            Text("La foto y el historial permanecen en tu teléfono.")
                        }
                    }
                }
                if (ready != null) {
                    item {
                        Button(
                            onClick = { publish(ready.report) },
                            enabled = deviceAccess == CloudDeviceAccess.Sender && !busy,
                            modifier = Modifier.fillMaxWidth().testTag("cloud_submit"),
                        ) { Text("Enviar copia al servicio") }
                        if (busy || notice != null) {
                            Text(
                                if (busy) "Enviando…" else notice.orEmpty(),
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("cloud_status"),
                            )
                        }
                    }
                }
            } else if (onlineReports != null) {
                val selected = onlineReports.firstOrNull { it.id == selectedFolio }
                if (selected != null) {
                    item { ReportCopyDetails(selected, zone) }
                } else {
                    item {
                        Text(
                            if (onlineReports.isEmpty()) "Todavía no hay reportes en línea." else "Reportes recibidos",
                            Modifier.testTag("cloud_inbox"),
                        )
                    }
                    items(onlineReports, key = { it.id }) { report ->
                        Card(
                            onClick = { selectedFolio = report.id },
                            modifier = Modifier.fillMaxWidth().testTag("cloud_report_item_" + report.id),
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("${typeLabel(report.type)} · ${priorityLabel(report.priority)}")
                                Text(report.description, maxLines = 2)
                                Text(formatReportTime(report.occurredAt, zone))
                            }
                        }
                    }
                }
            }
            if ((!sending || ready != null) && (onlineReports == null || deviceAccess != CloudDeviceAccess.Reader)) {
                item {
                    val message = when (deviceAccess) {
                        null -> "Conectando al servicio…"
                        is CloudDeviceAccess.Pending -> "Este dispositivo está pendiente de activación."
                        CloudDeviceAccess.Disabled -> "Este dispositivo aún no tiene acceso al servicio."
                        CloudDeviceAccess.Unavailable -> "No se pudo conectar. Intenta de nuevo en un momento."
                        CloudDeviceAccess.Reader -> if (sending) "Este dispositivo está autorizado para consultar." else
                            "Cargando reportes. Si la espera continúa, revisa tu conexión."
                        CloudDeviceAccess.Sender -> if (sending) null else "Este dispositivo está autorizado para enviar."
                    }
                    if (message != null) Text(message)
                    if (deviceAccess is CloudDeviceAccess.Pending) {
                        Text("Solicitud: ${deviceAccess.deviceId}", Modifier.testTag("cloud_pending_id"))
                    }
                    if (message != null && deviceAccess != null && !busy) {
                        TextButton(onClick = { refresh++ }) { Text("Actualizar") }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportCopyDetails(report: CloudReport, zone: ZoneId) {
    Card(Modifier.fillMaxWidth().testTag("cloud_report_detail")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Folio: ${report.id}", Modifier.testTag("cloud_report_folio"))
            Text("${typeLabel(report.type)} · Prioridad ${priorityLabel(report.priority)}")
            Text("Fecha del incidente: ${formatReportTime(report.occurredAt, zone)}")
            Text(report.description)
            if (report.location.reference.isNotBlank()) Text("Referencia: ${report.location.reference}")
            if (report.location.latitude != null && report.location.longitude != null) {
                Text("Coordenadas: ${report.location.latitude}, ${report.location.longitude}")
            }
        }
    }
}

private const val UNCERTAIN_SEND = "El servicio no confirmó el envío. Vuelve a intentar con el mismo reporte."
