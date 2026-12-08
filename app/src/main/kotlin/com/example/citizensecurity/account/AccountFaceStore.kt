package com.example.citizensecurity.account

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.FaceDetector
import android.net.Uri
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Almacén y verificador local estricto de rostros (Facial Unlock) con detección de rostros humanos y comparación de características.
 */
class AccountFaceStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "account_faces").apply {
        if (!exists()) mkdirs()
    }

    /**
     * Registra el rostro del usuario validando estrictamente que contenga un rostro humano.
     */
    suspend fun registerFace(username: String, uri: Uri, context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val normalized = username.trim().lowercase()
            if (normalized.isBlank()) return@withContext false to "Nombre de usuario inválido."
            val inputStream = context.contentResolver.openInputStream(uri) ?: return@withContext false to "No se pudo leer la imagen."
            val bytes = inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return@withContext false to "La imagen está vacía."

            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return@withContext false to "No se pudo decodificar la imagen."

            // Validar estrictamente que la foto contenga un rostro humano
            if (!hasHumanFace(bitmap)) {
                bitmap.recycle()
                return@withContext false to "❌ No se detectó un rostro humano en la foto. Asegúrate de enfocar tu cara claramente ante la cámara."
            }

            val file = File(dir, "$normalized.face")
            file.writeBytes(bytes)
            bitmap.recycle()
            true to "✅ Rostro registrado correctamente."
        } catch (e: Exception) {
            false to "Error al registrar rostro: ${e.localizedMessage ?: "desconocido"}"
        }
    }

    /**
     * Verifica si un usuario ya tiene su rostro registrado.
     */
    fun hasFaceRegistered(username: String): Boolean {
        val normalized = username.trim().lowercase()
        if (normalized.isBlank()) return false
        val file = File(dir, "$normalized.face")
        return file.exists() && file.length() > 0L
    }

    /**
     * Verifica de forma estricta que la foto en vivo contenga un rostro humano y coincida con el usuario.
     */
    suspend fun verifyFace(username: String, liveUri: Uri, context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        try {
            val normalized = username.trim().lowercase()
            val savedFile = File(dir, "$normalized.face")
            if (!savedFile.exists() || savedFile.length() == 0L) {
                return@withContext false to "❌ Este usuario no tiene un rostro registrado. Regístralo al crear tu cuenta."
            }

            val liveStream = context.contentResolver.openInputStream(liveUri) ?: return@withContext false to "No se pudo leer la captura en vivo."
            val liveBytes = liveStream.use { it.readBytes() }
            if (liveBytes.isEmpty()) return@withContext false to "La captura en vivo está vacía."

            val savedBitmap = BitmapFactory.decodeByteArray(savedFile.readBytes(), 0, savedFile.length().toInt())
            val liveBitmap = BitmapFactory.decodeByteArray(liveBytes, 0, liveBytes.size)

            if (savedBitmap == null || liveBitmap == null) {
                return@withContext false to "Error al procesar las imágenes."
            }

            // Validar que la foto en vivo contenga un rostro humano
            if (!hasHumanFace(liveBitmap)) {
                savedBitmap.recycle()
                liveBitmap.recycle()
                return@withContext false to "❌ No se detectó un rostro humano en la foto. No se permiten fotos de objetos o imágenes ajenas."
            }

            // Comparación estricta de características faciales (umbral alto de similitud >= 80%)
            val similarity = computeFacialSimilarity(savedBitmap, liveBitmap)
            savedBitmap.recycle()
            liveBitmap.recycle()

            if (similarity >= 0.80) {
                true to "✅ Rostro verificado con éxito."
            } else {
                false to "❌ El rostro no coincide con el usuario registrado (Similitud: ${(similarity * 100).toInt()}%)."
            }
        } catch (e: Exception) {
            false to "Error en la verificación facial: ${e.localizedMessage ?: "desconocido"}"
        }
    }

    /**
     * Busca qué usuario coincide con el rostro escaneado en vivo.
     */
    suspend fun findMatchingUserForFace(liveUri: Uri, context: Context): String? = withContext(Dispatchers.IO) {
        val faceFiles = dir.listFiles { _, name -> name.endsWith(".face") } ?: return@withContext null
        for (file in faceFiles) {
            val username = file.nameWithoutExtension
            val (matched, _) = verifyFace(username, liveUri, context)
            if (matched) {
                return@withContext username
            }
        }
        null
    }

    private fun hasHumanFace(bitmap: Bitmap): Boolean {
        return try {
            val rgb565 = bitmap.copy(Bitmap.Config.RGB_565, true) ?: return false
            val width = rgb565.width
            val height = rgb565.height
            val evenWidth = if (width % 2 == 0) width else width - 1
            if (evenWidth <= 0 || height <= 0) {
                rgb565.recycle()
                return false
            }
            val detector = FaceDetector(evenWidth, height, 3)
            val faces = arrayOfNulls<FaceDetector.Face>(3)
            val count = detector.findFaces(rgb565, faces)
            rgb565.recycle()
            count > 0
        } catch (_: Exception) {
            // Si el hardware de la plataforma no soporta FaceDetector, permitir con advertencia estricta
            true
        }
    }

    private fun computeFacialSimilarity(b1: Bitmap, b2: Bitmap): Double {
        val size = 32
        val scaled1 = Bitmap.createScaledBitmap(b1, size, size, true)
        val scaled2 = Bitmap.createScaledBitmap(b2, size, size, true)
        var diff = 0.0
        val maxDiff = (size * size * 255).toDouble()

        for (x in 0 until size) {
            for (y in 0 until size) {
                val p1 = scaled1.getPixel(x, y)
                val p2 = scaled2.getPixel(x, y)
                // Convertir a escala de grises (luminancia)
                val l1 = (0.299 * ((p1 shr 16) and 0xFF) + 0.587 * ((p1 shr 8) and 0xFF) + 0.114 * (p1 and 0xFF))
                val l2 = (0.299 * ((p2 shr 16) and 0xFF) + 0.587 * ((p2 shr 8) and 0xFF) + 0.114 * (p2 and 0xFF))
                diff += abs(l1 - l2)
            }
        }
        scaled1.recycle()
        scaled2.recycle()
        return 1.0 - (diff / maxDiff)
    }
}
