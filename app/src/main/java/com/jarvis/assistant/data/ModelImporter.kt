package com.jarvis.assistant.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Resultado de uma importação: caminho real (memória interna) + nome para exibir. */
data class ImportedModel(val path: String, val displayName: String)

/** Erro com mensagem pronta para mostrar ao usuário. */
class ImportException(message: String) : Exception(message)

/**
 * O seletor de documentos do Android devolve URIs `content://`, mas o llama.cpp e o Vosk
 * precisam de caminhos de arquivo reais. Este objeto copia os modelos escolhidos para a
 * memória interna do app (filesDir), com progresso.
 *
 * Progresso: 0f..1f, ou -1f quando o tamanho total é desconhecido. O callback é chamado
 * fora da thread principal.
 */
object ModelImporter {

    private const val BUFFER_SIZE = 1 shl 20                    // 1 MiB
    private const val SAFETY_MARGIN = 300L * 1024 * 1024        // folga de espaço livre
    private const val MAX_UNZIPPED = 600L * 1024 * 1024         // proteção contra zip bomb
    private val GGUF_MAGIC = byteArrayOf('G'.code.toByte(), 'G'.code.toByte(), 'U'.code.toByte(), 'F'.code.toByte())

    // ------------------------------------------------------------------
    // Utilitários (também úteis para o seletor de MP3)
    // ------------------------------------------------------------------
    fun displayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i)?.let { return it }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "arquivo"
    }

    fun fileSize(context: Context, uri: Uri): Long {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.SIZE)
            if (i >= 0 && c.moveToFirst() && !c.isNull(i)) return c.getLong(i)
        }
        return -1L
    }

    // ------------------------------------------------------------------
    // 1) Modelo de IA (.gguf)
    // ------------------------------------------------------------------
    suspend fun importGguf(
        context: Context,
        uri: Uri,
        onProgress: (Float) -> Unit,
    ): ImportedModel = withContext(Dispatchers.IO) {
        val total = fileSize(context, uri)
        val dir = File(context.filesDir, "models").apply { mkdirs() }

        if (total > 0 && dir.usableSpace < total + SAFETY_MARGIN) {
            throw ImportException(
                "Espaço insuficiente: o modelo precisa de ${total / (1024 * 1024)} MB livres na memória do celular."
            )
        }

        var name = displayName(context, uri).replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (!name.endsWith(".gguf", ignoreCase = true)) name += ".gguf"

        val dest = File(dir, name)
        val part = File(dir, "$name.part")

        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw ImportException("Não foi possível abrir o arquivo selecionado.")

            input.use { stream ->
                val magic = ByteArray(4)
                var read = 0
                while (read < 4) {
                    val n = stream.read(magic, read, 4 - read)
                    if (n < 0) break
                    read += n
                }
                if (read < 4 || !magic.contentEquals(GGUF_MAGIC)) {
                    throw ImportException("Este arquivo não é um modelo GGUF válido.")
                }

                FileOutputStream(part).use { out ->
                    out.write(magic)
                    copyWithProgress(stream, out, 4L, total, onProgress)
                }
            }

            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw ImportException("Falha ao finalizar a cópia do modelo.")
        } catch (t: Throwable) {
            part.delete()
            throw t
        }

        // Mantém só o modelo atual (cada .gguf ocupa gigabytes).
        dir.listFiles()?.forEach { f ->
            if (f != dest && (f.name.endsWith(".gguf", true) || f.name.endsWith(".part", true))) f.delete()
        }

        onProgress(1f)
        ImportedModel(dest.absolutePath, name)
    }

    // ------------------------------------------------------------------
    // 2a) Modelo Vosk a partir de uma PASTA (ACTION_OPEN_DOCUMENT_TREE)
    // ------------------------------------------------------------------
    suspend fun importVoskFolder(
        context: Context,
        treeUri: Uri,
        onProgress: (Float) -> Unit,
    ): ImportedModel = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw ImportException("Não foi possível abrir a pasta selecionada.")

        val modelRoot = findVoskRoot(root, 0)
            ?: throw ImportException(
                "A pasta escolhida não parece um modelo Vosk (deve conter am/final.mdl). " +
                    "Escolha a pasta vosk-model-small-pt-0.3."
            )

        val files = ArrayList<Pair<DocumentFile, String>>()
        collectFiles(modelRoot, "", files)
        val total = files.sumOf { it.first.length() }

        val tmp = File(context.filesDir, "vosk-model.tmp")
        val dest = File(context.filesDir, "vosk-model")
        tmp.deleteRecursively()
        tmp.mkdirs()

        try {
            if (total > 0 && tmp.usableSpace < total + SAFETY_MARGIN) {
                throw ImportException("Espaço insuficiente para copiar o modelo Vosk.")
            }
            var copied = 0L
            for ((doc, relative) in files) {
                currentCoroutineContext().ensureActive()
                val target = safeChild(tmp, relative)
                target.parentFile?.mkdirs()
                val input = context.contentResolver.openInputStream(doc.uri)
                    ?: throw ImportException("Não foi possível ler $relative.")
                input.use { stream ->
                    FileOutputStream(target).use { out ->
                        copied += copyWithProgress(stream, out, copied, total, onProgress)
                    }
                }
            }
            dest.deleteRecursively()
            if (!tmp.renameTo(dest)) throw ImportException("Falha ao finalizar a cópia do modelo Vosk.")
        } catch (t: Throwable) {
            tmp.deleteRecursively()
            throw t
        }

        onProgress(1f)
        ImportedModel(dest.absolutePath, modelRoot.name ?: "vosk-model")
    }

    // ------------------------------------------------------------------
    // 2b) Modelo Vosk a partir do .ZIP (mais fácil no celular: não precisa descompactar)
    // ------------------------------------------------------------------
    suspend fun importVoskZip(
        context: Context,
        zipUri: Uri,
        onProgress: (Float) -> Unit,
    ): ImportedModel = withContext(Dispatchers.IO) {
        val zipSize = fileSize(context, zipUri)
        val tmp = File(context.filesDir, "vosk-model.tmp")
        val dest = File(context.filesDir, "vosk-model")
        tmp.deleteRecursively()
        tmp.mkdirs()

        try {
            val raw = context.contentResolver.openInputStream(zipUri)
                ?: throw ImportException("Não foi possível abrir o arquivo selecionado.")
            val counting = CountingInputStream(BufferedInputStream(raw, BUFFER_SIZE))
            var unzipped = 0L
            var lastReported = -1f

            ZipInputStream(counting).use { zip ->
                val buffer = ByteArray(BUFFER_SIZE)
                var entry = zip.nextEntry
                while (entry != null) {
                    currentCoroutineContext().ensureActive()
                    val target = safeChild(tmp, entry.name)
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out ->
                            while (true) {
                                val n = zip.read(buffer)
                                if (n < 0) break
                                unzipped += n
                                if (unzipped > MAX_UNZIPPED) throw ImportException("Arquivo ZIP grande demais para ser um modelo Vosk pequeno.")
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    if (zipSize > 0) {
                        val p = (counting.count.toFloat() / zipSize).coerceIn(0f, 0.99f)
                        if (p - lastReported >= 0.01f) {
                            lastReported = p
                            onProgress(p)
                        }
                    } else {
                        onProgress(-1f)
                    }
                    entry = zip.nextEntry
                }
            }

            val modelRoot = findVoskRoot(tmp, 0)
                ?: throw ImportException("O ZIP não contém um modelo Vosk válido (am/final.mdl não encontrado).")

            dest.deleteRecursively()
            if (!modelRoot.renameTo(dest)) throw ImportException("Falha ao finalizar a extração do modelo Vosk.")
        } catch (t: Throwable) {
            dest.takeIf { !File(it, "am/final.mdl").exists() }?.deleteRecursively()
            throw t
        } finally {
            tmp.deleteRecursively()
        }

        onProgress(1f)
        ImportedModel(dest.absolutePath, displayName(context, zipUri).removeSuffix(".zip"))
    }

    // ------------------------------------------------------------------
    // Internos
    // ------------------------------------------------------------------

    /** Copia `input` -> `out`, reportando progresso. Retorna quantos bytes foram copiados. */
    private suspend fun copyWithProgress(
        input: InputStream,
        out: FileOutputStream,
        alreadyCopied: Long,
        total: Long,
        onProgress: (Float) -> Unit,
    ): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        var copied = 0L
        var lastReported = -1f
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            copied += n
            if (total > 0) {
                val p = ((alreadyCopied + copied).toFloat() / total).coerceIn(0f, 0.99f)
                if (p - lastReported >= 0.005f) {
                    lastReported = p
                    onProgress(p)
                }
            } else {
                onProgress(-1f)
            }
        }
        return copied
    }

    private fun isVoskRoot(dir: File) = File(dir, "am/final.mdl").isFile
    private fun isVoskRoot(dir: DocumentFile) = dir.findFile("am")?.findFile("final.mdl") != null

    /** Procura a pasta do modelo (que contém am/final.mdl) até 2 níveis abaixo. */
    private fun findVoskRoot(dir: File, depth: Int): File? {
        if (isVoskRoot(dir)) return dir
        if (depth >= 2) return null
        dir.listFiles()?.filter { it.isDirectory }?.forEach { child ->
            findVoskRoot(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun findVoskRoot(dir: DocumentFile, depth: Int): DocumentFile? {
        if (isVoskRoot(dir)) return dir
        if (depth >= 2) return null
        dir.listFiles().filter { it.isDirectory }.forEach { child ->
            findVoskRoot(child, depth + 1)?.let { return it }
        }
        return null
    }

    private fun collectFiles(dir: DocumentFile, prefix: String, out: MutableList<Pair<DocumentFile, String>>) {
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            val relative = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) collectFiles(child, relative, out) else out.add(child to relative)
        }
    }

    /** Resolve `relative` dentro de `base` e recusa caminhos que escapem dele (zip-slip). */
    private fun safeChild(base: File, relative: String): File {
        val target = File(base, relative)
        val basePath = base.canonicalPath + File.separator
        if (!target.canonicalPath.startsWith(basePath)) {
            throw ImportException("Arquivo com caminho inseguro: $relative")
        }
        return target
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) count += it }
    }
}
