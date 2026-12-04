package com.example.citizensecurity.cloud

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.citizensecurity.account.ReportWorkspace
import com.example.citizensecurity.account.ReportWorkspaceActivity
import com.example.citizensecurity.account.canInteract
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
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class CloudReportsActivity : ReportWorkspaceActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!hasReportWorkspace || reportWorkspace.session.account == null) {
            finish()
            return
        }
        val localFolio = intent.getStringExtra(ReportsActivity.EXTRA_FOLIO)
        setContent {
            PreviewTheme {
                CloudReportsScreen(reportWorkspace, localFolio, ::finish)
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
private fun CloudReportsScreen(workspace: ReportWorkspace, localFolio: String?, onBack: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val zone = remember { ZoneId.systemDefault() }
    var endpoint by remember { mutableStateOf("") }
    var accessCode by remember { mutableStateOf("") }
    var folio by remember { mutableStateOf("") }
    var localCopy by remember { mutableStateOf<LocalCopy>(LocalCopy.Loading) }
    var localAttempt by remember { mutableIntStateOf(0) }
    var onlineReport by remember { mutableStateOf<CloudReport?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf<Job?>(null) }
    val sendAllowed = remember { AtomicBoolean(false) }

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

    DisposableEffect(sendAllowed) { onDispose { sendAllowed.set(false) } }

    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        sendAllowed.set(false)
        request?.cancel()
        if (busy && localFolio != null) notice = UNCERTAIN_SEND
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        accessCode = ""
        onlineReport = null
    }

    fun requestReport(local: Report?) {
        if (busy || !workspace.canInteract(lifecycle)) return
        focus.clearFocus()
        notice = null
        onlineReport = null
        val queryFolio = if (local == null) canonicalFolio(folio) else local.id
        if (queryFolio == null) {
            notice = "Escribe el folio completo de 36 caracteres."
            return
        }
        val client = try {
            CloudReportSync(endpoint.trim(), accessCode.trim())
        } catch (_: IllegalArgumentException) {
            notice = "Verifica la dirección HTTPS y el código de acceso."
            return
        }
        busy = true
        sendAllowed.set(local != null)
        request = scope.launch {
            try {
                if (!workspace.canInteract(lifecycle)) return@launch
                val result = if (local == null) {
                    client.fetchReport(queryFolio)
                } else {
                    val current = workspace.repository.findById(local.id)
                    if (!workspace.canInteract(lifecycle)) return@launch
                    if (current == null || current != local) {
                        localAttempt++
                        notice = "El reporte cambió. Revisa la copia otra vez antes de enviarla."
                        return@launch
                    }
                    client.publishReport(current) {
                        sendAllowed.get() && runCatching { workspace.checkActive() }.isSuccess
                    }
                }
                if (!workspace.canInteract(lifecycle)) return@launch
                notice = when (result) {
                    is CloudReportResult.Success -> {
                        onlineReport = result.value.takeIf { local == null }
                        if (local == null) null else "Copia confirmada por el servicio. Folio: ${result.value.id}."
                    }
                    CloudReportResult.Unauthenticated -> "El servicio rechazó el código de acceso."
                    CloudReportResult.NotFound -> "No se encontró el folio en el espacio de este código."
                    CloudReportResult.Conflict -> "El folio ya existe con datos distintos en este espacio."
                    CloudReportResult.Invalid -> "El servicio rechazó los datos de la solicitud."
                    CloudReportResult.Unavailable -> if (local == null) {
                        "No se pudo consultar el servicio. Verifica la conexión y vuelve a intentar."
                    } else UNCERTAIN_SEND
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (workspace.canInteract(lifecycle)) {
                    notice = "No se pudo completar la operación. Vuelve a intentar desde esta pantalla."
                }
            } finally {
                sendAllowed.set(false)
                busy = false
            }
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
                .verticalScroll(rememberScrollState()).padding(20.dp).testTag("cloud_reports"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TextButton(onClick = onBack) { Text("Volver") }
            Text(
                if (localFolio == null) "Reportes en línea" else "Revisar copia en línea",
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
            )
            if (localFolio == null) {
                Text("Consulta por folio los reportes guardados en el espacio de tu código.")
            } else {
                when (val copy = localCopy) {
                    LocalCopy.Loading -> Text("Abriendo el reporte guardado…")
                    LocalCopy.Missing -> Text("Este folio no está guardado en tu espacio local.")
                    LocalCopy.Failed -> {
                        Text("No se pudo abrir el reporte guardado.")
                        TextButton(onClick = { localAttempt++ }) { Text("Abrir nuevamente") }
                    }
                    is LocalCopy.Ready -> {
                        Text("Revisa los datos que compartirá esta copia.")
                        ReportCopyDetails(CloudReport(copy.report.id, copy.report.type, copy.report.priority,
                            copy.report.description, copy.report.occurredAt, copy.report.location), zone)
                        Text("La foto y el historial permanecen en el teléfono. La copia queda en el espacio del servicio.")
                    }
                }
            }

            if (localFolio == null || localCopy is LocalCopy.Ready) {
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it.take(2048); onlineReport = null; notice = null },
                    label = { Text("Dirección base del servicio HTTPS") },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().testTag("cloud_endpoint"),
                )
                OutlinedTextField(
                    value = accessCode,
                    onValueChange = { accessCode = it.take(128); onlineReport = null; notice = null },
                    label = { Text("Código de acceso") },
                    singleLine = true,
                    enabled = !busy,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().testTag("cloud_access_code"),
                )
                if (localFolio == null) {
                    OutlinedTextField(
                        value = folio,
                        onValueChange = { folio = it.take(64); onlineReport = null; notice = null },
                        label = { Text("Folio completo") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("cloud_folio"),
                    )
                }
                Button(
                    onClick = {
                        val source = (localCopy as? LocalCopy.Ready)?.report
                        if (localFolio == null || source != null) requestReport(source)
                    },
                    enabled = !busy && endpoint.isNotBlank() && accessCode.isNotBlank() &&
                        (localFolio != null || folio.isNotBlank()),
                    modifier = Modifier.fillMaxWidth().testTag("cloud_submit"),
                ) {
                    Text(if (localFolio == null) "Consultar folio en línea" else "Enviar copia al servicio")
                }
            }

            if (busy || notice != null) Text(
                if (busy) "Conectando con el servicio…" else notice.orEmpty(),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("cloud_status"),
            )
            onlineReport?.let { ReportCopyDetails(it, zone) }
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
            val location = report.location
            if (location.reference.isNotBlank()) Text("Referencia: ${location.reference}")
            if (location.latitude != null && location.longitude != null) {
                Text("Coordenadas: ${location.latitude}, ${location.longitude}")
            }
        }
    }
}

private fun canonicalFolio(value: String): String? {
    val normalized = value.trim().lowercase(Locale.ROOT)
    return normalized.takeIf {
        runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
    }
}

private const val UNCERTAIN_SEND =
    "El envío quedó sin confirmar. Consulta el folio o vuelve a intentar con el mismo servicio."
