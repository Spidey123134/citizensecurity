package com.example.citizensecurity.data

import com.example.citizensecurity.domain.IncidentType
import com.example.citizensecurity.domain.NewReport
import com.example.citizensecurity.domain.Priority
import com.example.citizensecurity.domain.Report
import com.example.citizensecurity.domain.ReportLocation
import com.example.citizensecurity.domain.ReportValidator
import com.google.gson.GsonBuilder
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.time.DateTimeException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** La copia en línea representa el incidente. El historial y la evidencia pertenecen al dispositivo. */
data class CloudReport(
    val id: String,
    val type: IncidentType,
    val priority: Priority,
    val description: String,
    val occurredAt: Instant,
    val location: ReportLocation,
)

sealed interface CloudReportResult<out T> {
    data class Success<T>(val value: T) : CloudReportResult<T>
    data object Unauthenticated : CloudReportResult<Nothing>
    data object NotFound : CloudReportResult<Nothing>
    data object Conflict : CloudReportResult<Nothing>
    data object Invalid : CloudReportResult<Nothing>
    data object Unavailable : CloudReportResult<Nothing>
}

sealed interface CloudDeviceAccess {
    data object Sender : CloudDeviceAccess
    data object Reader : CloudDeviceAccess
    data class Pending(val deviceId: String) : CloudDeviceAccess
    data object Disabled : CloudDeviceAccess
    data object Unavailable : CloudDeviceAccess
}

/** Cliente autenticado de reportes. Las peticiones no escriben en SQLite local. */
class CloudReportSync private constructor(
    private val base: URI,
    private val accessCode: String,
) {
    constructor(endpoint: String, accessCode: String) :
        this(endpointUri(endpoint), checkedAccessCode(accessCode))

    /** El servidor conserva el UUID local al repetir una solicitud después de una respuesta incierta. */
    suspend fun publishReport(
        report: Report,
        canSend: () -> Boolean = { true },
    ): CloudReportResult<CloudReport> {
        val copy = CloudReport(
            report.id,
            report.type,
            report.priority,
            report.description,
            report.occurredAt,
            report.location,
        )
        if (!canonicalFolio(copy.id) || !copy.hasValidFields()) return CloudReportResult.Invalid
        val result = request(copy.id, fields(copy), canSend)
        return if (result is CloudReportResult.Success && result.value != copy) {
            CloudReportResult.Unavailable
        } else {
            result
        }
    }

    suspend fun fetchReport(id: String): CloudReportResult<CloudReport> =
        if (canonicalFolio(id)) request(id) else CloudReportResult.Invalid

    suspend fun registerDevice(): CloudDeviceAccess = exchange(
        "/api/v1/dispositivos", "POST", fallback = CloudDeviceAccess.Unavailable,
    ) { connection, status ->
        when (status) {
            HttpURLConnection.HTTP_OK -> {
                val device = connection.readJson(RESPONSE_LIMIT)
                if (device?.get("status")?.asString != "active") {
                    CloudDeviceAccess.Unavailable
                } else when (device.get("role")?.asString) {
                    "sender" -> CloudDeviceAccess.Sender
                    "reader" -> CloudDeviceAccess.Reader
                    else -> CloudDeviceAccess.Unavailable
                }
            }
            HttpURLConnection.HTTP_ACCEPTED -> {
                val device = connection.readJson(RESPONSE_LIMIT)
                val id = device?.get("deviceId")?.asString
                if (device?.get("status")?.asString == "pending" && id != null && canonicalFolio(id)) {
                    CloudDeviceAccess.Pending(id)
                } else {
                    CloudDeviceAccess.Unavailable
                }
            }
            HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> CloudDeviceAccess.Disabled
            else -> CloudDeviceAccess.Unavailable
        }
    }

    suspend fun fetchRecentReports(): CloudReportResult<List<CloudReport>> = exchange(
        "/api/v1/reportes", "GET", fallback = CloudReportResult.Unavailable,
    ) { connection, status ->
        when (status) {
            HttpURLConnection.HTTP_OK -> {
                val rows = connection.readJson(512 * 1024)?.getAsJsonArray("reports")
                if (rows == null || rows.size() > 50) return@exchange CloudReportResult.Unavailable
                val reports = rows.map { readReport(it.asJsonObject, expectedId = null) }
                if (reports.any { it == null }) return@exchange CloudReportResult.Unavailable
                val validReports = reports.filterNotNull()
                if (validReports.distinctBy { it.id }.size != validReports.size) {
                    CloudReportResult.Unavailable
                } else {
                    CloudReportResult.Success(validReports)
                }
            }
            HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> CloudReportResult.Unauthenticated
            else -> CloudReportResult.Unavailable
        }
    }

    private suspend fun request(
        id: String,
        payload: JsonObject? = null,
        canSend: () -> Boolean = { true },
    ): CloudReportResult<CloudReport> = exchange(
        "/api/v1/reportes/$id", if (payload == null) "GET" else "PUT",
        CloudReportResult.Unavailable, payload, canSend,
    ) { connection, status ->
        when (status) {
            HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_CREATED ->
                connection.readJson(RESPONSE_LIMIT)?.let { readReport(it, id) }
                    ?.let { CloudReportResult.Success(it) } ?: CloudReportResult.Unavailable
            HttpURLConnection.HTTP_BAD_REQUEST,
            HttpURLConnection.HTTP_ENTITY_TOO_LARGE,
            HttpURLConnection.HTTP_UNSUPPORTED_TYPE, 422 -> CloudReportResult.Invalid
            HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN -> CloudReportResult.Unauthenticated
            HttpURLConnection.HTTP_NOT_FOUND -> CloudReportResult.NotFound
            HttpURLConnection.HTTP_CONFLICT -> CloudReportResult.Conflict
            else -> CloudReportResult.Unavailable
        }
    }

    private suspend fun <T> exchange(
        path: String,
        method: String,
        fallback: T,
        payload: JsonObject? = null,
        canSend: () -> Boolean = { true },
        read: (HttpURLConnection, Int) -> T,
    ): T = withContext(Dispatchers.IO) {
        ensureActive()
        if (!canSend()) return@withContext fallback
        val connection = try {
            base.resolve(path).toURL().openConnection() as HttpURLConnection
        } catch (_: IOException) {
            return@withContext fallback
        }
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 4_000
            connection.readTimeout = 5_000
            connection.requestMethod = method
            connection.setRequestProperty("Authorization", "Bearer " + accessCode)
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            if (payload != null) {
                val bytes = gson.toJson(payload).toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setFixedLengthStreamingMode(bytes.size)
                ensureActive()
                if (!canSend()) return@withContext fallback
                connection.outputStream.use { it.write(bytes) }
            }
            val responseCode = connection.responseCode
            ensureActive()
            read(connection, responseCode)
        } catch (_: IOException) {
            fallback
        } catch (_: JsonParseException) {
            fallback
        } catch (error: IllegalStateException) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            fallback
        } catch (_: IllegalArgumentException) {
            fallback
        } catch (_: ArithmeticException) {
            fallback
        } catch (_: DateTimeException) {
            fallback
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val RESPONSE_LIMIT = 16_384
        private val codePattern = Regex("[A-Za-z0-9_-]{43}")
        private val gson = GsonBuilder().setStrictness(Strictness.STRICT).serializeNulls().create()
        private val validator = ReportValidator()

        internal fun forLoopbackTest(endpoint: String, accessCode: String): CloudReportSync =
            CloudReportSync(endpointUri(endpoint, allowLoopback = true), checkedAccessCode(accessCode))

        private fun endpointUri(endpoint: String, allowLoopback: Boolean = false): URI {
            val uri = try {
                URI(endpoint.trim())
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("Dirección del servicio inválida.")
            }
            val permittedScheme = uri.scheme.equals("https", ignoreCase = true) ||
                (allowLoopback && uri.scheme == "http" && uri.host == "127.0.0.1")
            require(
                permittedScheme && uri.host != null && uri.rawUserInfo == null &&
                    uri.rawQuery == null && uri.rawFragment == null &&
                    uri.rawPath in setOf("", "/") && (uri.port == -1 || uri.port in 1..65_535),
            ) { "Usa la dirección HTTPS principal del servicio." }
            return uri
        }

        private fun checkedAccessCode(accessCode: String): String = accessCode.trim().also {
            require(codePattern.matches(it)) { "Código de acceso inválido." }
        }

        private fun canonicalFolio(value: String): Boolean = value.length == 36 &&
            runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

        private fun CloudReport.hasValidFields(): Boolean = validator.validate(
            NewReport(type, priority, description, occurredAt, location),
            Instant.now(),
        ).isValid

        private fun fields(report: CloudReport): JsonObject = JsonObject().apply {
            addProperty("type", report.type.name)
            addProperty("priority", report.priority.name)
            addProperty("description", report.description)
            addProperty("occurredAtSeconds", report.occurredAt.epochSecond)
            addProperty("occurredAtNanos", report.occurredAt.nano)
            addProperty("locationReference", report.location.reference)
            add("latitude", report.location.latitude?.let { JsonPrimitive(it) } ?: JsonNull.INSTANCE)
            add("longitude", report.location.longitude?.let { JsonPrimitive(it) } ?: JsonNull.INSTANCE)
        }

        private fun HttpURLConnection.readJson(limit: Int): JsonObject? {
            val contentType = contentType?.substringBefore(';')?.trim()
            if (!"application/json".equals(contentType, ignoreCase = true)) return null
            val text = inputStream.use { it.readBounded(limit) } ?: return null
            return gson.fromJson(text, JsonObject::class.java)
        }

        private fun readReport(item: JsonObject, expectedId: String?): CloudReport? {
                val id = item.scalar("id").requireString()
                if (!canonicalFolio(id) || (expectedId != null && id != expectedId)) return null
                val seconds = item.scalar("occurredAtSeconds").requireNumber().asBigDecimal.longValueExact()
                val nanos = item.scalar("occurredAtNanos").requireNumber().asBigDecimal.intValueExact()
                require(nanos in 0..999_999_999)
                return CloudReport(
                    id,
                    IncidentType.valueOf(item.scalar("type").requireString()),
                    Priority.valueOf(item.scalar("priority").requireString()),
                    item.scalar("description").requireString(),
                    Instant.ofEpochSecond(seconds, nanos.toLong()),
                    ReportLocation(
                        item.scalar("locationReference").requireString(),
                        item.coordinate("latitude"),
                        item.coordinate("longitude"),
                    ),
                ).takeIf { it.hasValidFields() }
        }

        private fun JsonObject.scalar(name: String): JsonPrimitive =
            requireNotNull(get(name) as? JsonPrimitive)

        private fun JsonPrimitive.requireString(): String {
            require(isString)
            return asString
        }

        private fun JsonPrimitive.requireNumber(): JsonPrimitive {
            require(isNumber)
            return this
        }

        private fun JsonObject.coordinate(name: String): Double? {
            val value = requireNotNull(get(name))
            return if (value.isJsonNull) null else scalar(name).requireNumber().asDouble
        }

        private fun InputStream.readBounded(limit: Int): String? {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(2_048)
            while (true) {
                val size = read(buffer)
                if (size == -1) break
                if (output.size() + size > limit) return null
                output.write(buffer, 0, size)
            }
            return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(output.toByteArray())).toString()
        }
    }
}
