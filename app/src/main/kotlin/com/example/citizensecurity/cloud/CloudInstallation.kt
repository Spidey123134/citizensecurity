package com.example.citizensecurity.cloud

import android.content.Context
import android.util.AtomicFile
import com.example.citizensecurity.CitizenSecurityApplication
import com.example.citizensecurity.data.CloudReportSync
import java.io.File
import java.io.FileNotFoundException
import java.security.SecureRandom
import java.util.Base64

internal object CloudInstallation {
    fun connect(application: CitizenSecurityApplication): CloudReportSync? {
        val endpoint = application.cloudReportsEndpoint
        if (endpoint.isBlank()) return null
        return CloudReportSync(endpoint, credential(application))
    }

    @Synchronized
    private fun credential(context: Context): String {
        val file = AtomicFile(File(context.noBackupFilesDir, "cloud-installation"))
        return try {
            file.readFully().toString(Charsets.US_ASCII)
        } catch (_: FileNotFoundException) {
            val randomBytes = ByteArray(32).also(SecureRandom()::nextBytes)
            val secret = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes)
            val output = file.startWrite()
            try {
                output.write(secret.toByteArray(Charsets.US_ASCII))
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
            secret
        }
    }
}
