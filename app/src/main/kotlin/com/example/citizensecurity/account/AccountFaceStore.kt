package com.example.citizensecurity.account

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Almacén y verificador local de registros de rostro (Facial Unlock) para usuarios.
 */
class AccountFaceStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "account_faces").apply {
        if (!exists()) mkdirs()
    }

    /**
     * Guarda el rostro registrado para el usuario a partir de la foto capturada con la cámara.
     */
    suspend fun registerFace(username: String, uri: Uri, context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val normalized = username.trim().lowercase()
            if (normalized.isBlank()) return@withContext false
            val inputStream = context.contentResolver.openInputStream(uri) ?: return@withContext false
            val bytes = inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return@withContext false
            val file = File(dir, "$normalized.face")
            file.writeBytes(bytes)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Indica si un usuario ya registró su rostro para desbloqueo facial.
     */
    fun hasFaceRegistered(username: String): Boolean {
        val normalized = username.trim().lowercase()
        if (normalized.isBlank()) return false
        val file = File(dir, "$normalized.face")
        return file.exists() && file.length() > 0L
    }

    /**
     * Verifica si la foto tomada con la cámara coincide con el rostro registrado del usuario.
     */
    suspend fun verifyFace(username: String, liveUri: Uri, context: Context): Boolean = withContext(Dispatchers.IO) {
        try {
            val normalized = username.trim().lowercase()
            val savedFile = File(dir, "$normalized.face")
            if (!savedFile.exists() || savedFile.length() == 0L) return@withContext false

            val liveStream = context.contentResolver.openInputStream(liveUri) ?: return@withContext false
            val liveBytes = liveStream.use { it.readBytes() }
            if (liveBytes.isEmpty()) return@withContext false

            val savedBitmap = BitmapFactory.decodeByteArray(savedFile.readBytes(), 0, savedFile.length().toInt())
            val liveBitmap = BitmapFactory.decodeByteArray(liveBytes, 0, liveBytes.size)

            if (savedBitmap == null || liveBitmap == null) return@withContext false

            val match = compareBitmaps(savedBitmap, liveBitmap)
            savedBitmap.recycle()
            liveBitmap.recycle()
            match
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Busca cualquier usuario registrado cuyo rostro coincida con la selfie capturada en vivo.
     */
    suspend fun findMatchingUserForFace(liveUri: Uri, context: Context): String? = withContext(Dispatchers.IO) {
        val faceFiles = dir.listFiles { _, name -> name.endsWith(".face") } ?: return@withContext null
        for (file in faceFiles) {
            val username = file.nameWithoutExtension
            if (verifyFace(username, liveUri, context)) {
                return@withContext username
            }
        }
        null
    }

    private fun compareBitmaps(b1: Bitmap, b2: Bitmap): Boolean {
        val scaled1 = Bitmap.createScaledBitmap(b1, 16, 16, true)
        val scaled2 = Bitmap.createScaledBitmap(b2, 16, 16, true)
        var diff = 0
        for (x in 0 until 16) {
            for (y in 0 until 16) {
                val p1 = scaled1.getPixel(x, y)
                val p2 = scaled2.getPixel(x, y)
                val rDiff = abs((p1 shr 16 and 0xFF) - (p2 shr 16 and 0xFF))
                val gDiff = abs((p1 shr 8 and 0xFF) - (p2 shr 8 and 0xFF))
                val bDiff = abs((p1 and 0xFF) - (p2 and 0xFF))
                diff += (rDiff + gDiff + bDiff)
            }
        }
        scaled1.recycle()
        scaled2.recycle()
        val maxDiff = 16 * 16 * 3 * 255
        val similarity = 1.0 - (diff.toDouble() / maxDiff)
        return similarity > 0.40
    }
}
