package com.example.citizensecurity.data

import com.example.citizensecurity.domain.IncidentType
import com.example.citizensecurity.domain.Priority
import com.example.citizensecurity.domain.Report
import com.example.citizensecurity.domain.ReportLocation
import com.example.citizensecurity.domain.ReportPhoto
import com.example.citizensecurity.domain.ReportStatus
import com.google.gson.JsonParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudReportSyncTest {
    private val token = "a".repeat(43)
    private val folio = "eba58071-c318-41c0-8e3c-fd67f88d71a1"
    private val report = Report(
        id = folio,
        type = IncidentType.RISK,
        priority = Priority.MEDIUM,
        description = "Reporte de prueba para el servicio en línea.",
        occurredAt = Instant.ofEpochSecond(1_730_654_321, 123_456_789),
        location = ReportLocation("Referencia de prueba", 19.4326, -99.1332),
        createdAt = Instant.ofEpochSecond(1_730_654_330),
        status = ReportStatus.IN_REVIEW,
        photo = ReportPhoto(UUID.randomUUID().toString(), "a".repeat(64), 1024, 800, 600),
    )

    @Test fun publishSendsOnlyReviewedFieldsAndAnotherClientReadsTheSameReport() = runBlocking {
        val stored = AtomicReference<String>()
        val observed = AtomicReference<Pair<String, String>>()
        withServer({ exchange ->
            when (exchange.requestMethod) {
                "PUT" -> {
                    val body = exchange.requestBody.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    observed.set(exchange.requestHeaders.getFirst("Authorization") to body)
                    val item = JsonParser.parseString(body).asJsonObject
                    item.addProperty("id", exchange.requestURI.path.substringAfterLast('/'))
                    val created = stored.compareAndSet(null, item.toString())
                    exchange.reply(if (created) 201 else 200, stored.get())
                }
                else -> exchange.reply(200, stored.get())
            }
        }) { endpoint ->
            val firstClient = CloudReportSync.forLoopbackTest(endpoint, token)
            val secondClient = CloudReportSync.forLoopbackTest(endpoint, "b".repeat(43))

            val first = firstClient.publishReport(report)
            assertTrue(first is CloudReportResult.Success)
            assertEquals(first, firstClient.publishReport(report))
            assertEquals(first, secondClient.fetchReport(folio))

            val (authorization, body) = observed.get()
            val keys = JsonParser.parseString(body).asJsonObject.keySet()
            assertEquals("Bearer " + token, authorization)
            assertEquals(setOf("type", "priority", "description", "occurredAtSeconds", "occurredAtNanos",
                "locationReference", "latitude", "longitude"), keys)
            assertFalse(body.contains(report.photo!!.id))
            assertEquals(report.occurredAt, (first as CloudReportResult.Success).value.occurredAt)
        }
    }

    @Test fun staleSessionAndInvalidFolioNeverReachTheService() = runBlocking {
        val requests = AtomicInteger()
        val guards = AtomicInteger()
        withServer({ exchange ->
            requests.incrementAndGet()
            exchange.reply(404)
        }) { endpoint ->
            val client = CloudReportSync.forLoopbackTest(endpoint, token)
            assertEquals(CloudReportResult.Invalid, client.fetchReport("un-folio-invalido"))
            assertEquals(CloudReportResult.Unavailable, client.publishReport(report) { guards.incrementAndGet() == 1 })
            assertEquals(2, guards.get())
            assertEquals(0, requests.get())
        }
    }

    @Test fun explicitErrorsRemainDifferentFromUnavailableAndRedirectIsNotFollowed() = runBlocking {
        val code = AtomicInteger()
        val redirected = AtomicInteger()
        withServer({ exchange ->
            if (exchange.requestURI.path.endsWith("/other")) {
                redirected.incrementAndGet()
                exchange.reply(200, "{}")
            } else {
                if (code.get() == 302) exchange.responseHeaders.add("Location", "/api/v1/reportes/other")
                exchange.reply(code.get())
            }
        }) { endpoint ->
            val client = CloudReportSync.forLoopbackTest(endpoint, token)
            code.set(401)
            assertEquals(CloudReportResult.Unauthenticated, client.fetchReport(folio))
            code.set(404)
            assertEquals(CloudReportResult.NotFound, client.fetchReport(folio))
            code.set(409)
            assertEquals(CloudReportResult.Conflict, client.publishReport(report))
            code.set(302)
            assertEquals(CloudReportResult.Unavailable, client.fetchReport(folio))
            assertEquals(0, redirected.get())
        }
    }

    @Test fun malformedAndOversizedResponsesAreNeverPresentedAsReports() = runBlocking {
        val body = AtomicReference("{}")
        withServer({ exchange -> exchange.reply(200, body.get()) }) { endpoint ->
            val client = CloudReportSync.forLoopbackTest(endpoint, token)
            assertEquals(CloudReportResult.Unavailable, client.fetchReport(folio))
            body.set("x".repeat(17_000))
            assertEquals(CloudReportResult.Unavailable, client.fetchReport(folio))
        }
    }

    @Test fun productionEndpointsRequireHttpsAndDoNotAcceptCredentialsInTheUrl() {
        for (endpoint in listOf(
            "http://127.0.0.1:8765",
            "http://example.com",
            "https://account@example.com/",
            "https://example.com/other",
            "https://example.com?access=other",
            "https://example.com#fragment",
        )) assertThrows(IllegalArgumentException::class.java) { CloudReportSync(endpoint, token) }
        assertThrows(IllegalArgumentException::class.java) { CloudReportSync("https://example.com", "invalid") }
        CloudReportSync("https://example.com:9443/", token)
    }

    private suspend fun withServer(
        handler: (HttpExchange) -> Unit,
        run: suspend (String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/reportes/") { exchange ->
            try {
                handler(exchange)
            } finally {
                exchange.close()
            }
        }
        server.start()
        try {
            run("http://127.0.0.1:" + server.address.port)
        } finally {
            server.stop(0)
        }
    }

    private fun HttpExchange.reply(status: Int, response: String? = null) {
        if (response == null) {
            sendResponseHeaders(status, -1)
            return
        }
        val bytes = response.toByteArray(Charsets.UTF_8)
        responseHeaders.set("Content-Type", "application/json")
        sendResponseHeaders(status, bytes.size.toLong())
        responseBody.use { it.write(bytes) }
    }
}
