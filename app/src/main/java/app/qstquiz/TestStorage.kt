package app.qstquiz

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class ImportException(message: String) : Exception(message)

data class ExamRecord(
    val time: Long,
    val name: String,
    val total: Int,
    val right: Int,
    val passed: Boolean
)

fun formatDate(ms: Long): String =
    SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ms))

data class TestInfo(val id: String, val title: String, val count: Int, val dir: File) {
    val qstFile: File get() = File(dir, "test.qst")
}

/** Тест, подготовленный во временной папке, но ещё не добавленный в список. */
class Staged(val dir: File, val title: String, val count: Int)

class ZipItem(val name: String, val entry: ZipEntry)

/** Открытый архив qsz, в котором несколько qst — ждём выбора пользователя. */
class PendingZip(
    val file: File,
    val zip: ZipFile,
    val items: List<ZipItem>,
    val qsts: List<String>,
    val baseTitle: String
) {
    fun close() {
        try { zip.close() } catch (_: Exception) {}
        file.delete()
    }
}

class TestStorage(private val ctx: Context) {

    private val root = File(ctx.filesDir, "tests").apply { mkdirs() }

    companion object {
        const val MAX_QST = 20L * 1024 * 1024
        const val MAX_ZIP_FILE = 200L * 1024 * 1024
        const val MAX_UNPACKED = 200L * 1024 * 1024
        const val MAX_IMAGE = 10L * 1024 * 1024
        val IMAGE_EXT = setOf("jpg", "jpeg", "png")
    }

    init {
        // остатки прерванных импортов
        root.listFiles { f -> f.name.startsWith(".tmp_") }?.forEach { it.deleteRecursively() }
    }

    // ---------- список ----------

    fun list(): List<TestInfo> =
        root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            ?.mapNotNull { readInfo(it) }
            ?.sortedBy { it.title.lowercase() }
            ?: emptyList()

    private fun readInfo(dir: File): TestInfo? {
        val meta = File(dir, "meta.txt")
        if (!meta.isFile || !File(dir, "test.qst").isFile) return null
        val lines = meta.readLines()
        if (lines.size < 2) return null
        return TestInfo(dir.name, lines[0], lines[1].toIntOrNull() ?: 0, dir)
    }

    private fun writeMeta(dir: File, title: String, count: Int) {
        File(dir, "meta.txt").writeText(title + "\n" + count + "\n")
    }

    fun delete(t: TestInfo) {
        t.dir.deleteRecursively()
    }

    fun rename(t: TestInfo, newTitle: String) {
        writeMeta(t.dir, newTitle.trim(), t.count)
    }

    // ---------- импорт qst ----------

    fun stageQst(uri: Uri, baseTitle: String): Staged {
        val bytes = readLimited(uri, MAX_QST)
        return finishStage(newStageDir(), bytes, baseTitle)
    }

    private fun newStageDir(): File = File(root, ".tmp_" + System.nanoTime()).apply { mkdirs() }

    private fun finishStage(dir: File, qstBytes: ByteArray, baseTitle: String): Staged {
        val parsed = QstParser.parse(qstBytes)
        if (parsed.questions.isEmpty()) {
            dir.deleteRecursively()
            throw ImportException("В файле не найдено ни одного вопроса")
        }
        File(dir, "test.qst").writeBytes(qstBytes)
        // Заголовок из файла слишком общий («Тест») — предпочитаем имя файла, если оно есть
        val title = baseTitle.ifBlank { parsed.title ?: "Тест" }
        writeMeta(dir, title, parsed.questions.size)
        return Staged(dir, title, parsed.questions.size)
    }

    // ---------- импорт qsz ----------

    fun openZip(uri: Uri, baseTitle: String): PendingZip {
        val tmp = File(ctx.cacheDir, "import_" + System.nanoTime() + ".zip")
        try {
            val input = ctx.contentResolver.openInputStream(uri)
                ?: throw ImportException("Не удалось открыть файл")
            input.use { inp -> tmp.outputStream().use { copyLimited(inp, it, MAX_ZIP_FILE) } }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }

        val zip = try {
            // ISO_8859_1 сохраняет байты имён без потерь, кодировку определяем сами (fixName)
            ZipFile(tmp, Charsets.ISO_8859_1)
        } catch (e: Exception) {
            tmp.delete()
            throw ImportException("Не удалось открыть архив")
        }

        val items = ArrayList<ZipItem>()
        val en = zip.entries()
        while (en.hasMoreElements()) {
            val e = en.nextElement()
            if (e.isDirectory) continue
            items.add(ZipItem(fixName(e.name).replace('\\', '/'), e))
        }
        val qsts = items.map { it.name }.filter {
            it.lowercase().endsWith(".qst") &&
                !it.startsWith("__MACOSX/") &&
                !it.substringAfterLast('/').startsWith("._")
        }
        val pending = PendingZip(tmp, zip, items, qsts, baseTitle)
        if (qsts.isEmpty()) {
            pending.close()
            throw ImportException("В архиве нет файлов .qst")
        }
        return pending
    }

    /** Имена в zip: UTF-8, иначе cp866 (так пишет Windows). */
    private fun fixName(n: String): String {
        if (n.any { it.code > 255 }) return n // уже корректный UTF-8
        val bytes = n.toByteArray(Charsets.ISO_8859_1)
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("IBM866"))
        }
    }

    /**
     * Копирует выбранный qst и картинки jpg/png, лежащие рядом с ним
     * или в его подпапках первого уровня. Остальное пропускается.
     * Архив закрывается в любом случае.
     */
    fun extract(p: PendingZip, qstName: String): Staged {
        val dir = newStageDir()
        try {
            val qstItem = p.items.first { it.name == qstName }
            if (qstItem.entry.size > MAX_QST) throw ImportException("Файл qst слишком большой")
            val qstBytes = p.zip.getInputStream(qstItem.entry).use { readAll(it, MAX_QST) }

            val baseDir = qstName.substringBeforeLast('/', "")
            val prefix = if (baseDir.isEmpty()) "" else "$baseDir/"
            val dirCanon = dir.canonicalPath + File.separator
            var remaining = MAX_UNPACKED

            for (item in p.items) {
                if (item === qstItem) continue
                if (!item.name.startsWith(prefix)) continue
                val rel = item.name.substring(prefix.length)
                val parts = rel.split('/')
                if (parts.size > 2) continue // второй уровень и глубже — пропускаем
                if (parts.any { it.isEmpty() || it == "." || it == ".." }) continue
                val ext = rel.substringAfterLast('.', "").lowercase()
                if (ext !in IMAGE_EXT) continue
                if (item.entry.size > MAX_IMAGE) continue

                val out = File(dir, rel)
                if (!out.canonicalPath.startsWith(dirCanon)) continue // защита от Zip Slip
                out.parentFile?.mkdirs()
                val written = p.zip.getInputStream(item.entry).use { inp ->
                    out.outputStream().use { copyLimited(inp, it, minOf(MAX_IMAGE, remaining)) }
                }
                remaining -= written
            }
            return finishStage(dir, qstBytes, p.baseTitle)
        } catch (e: Exception) {
            dir.deleteRecursively()
            throw e
        } finally {
            p.close()
        }
    }

    // ---------- добавление в список ----------

    /** Переносит подготовленный тест в хранилище. replaceId — тест, который нужно заменить. */
    fun commit(st: Staged, replaceId: String?, title: String): TestInfo {
        if (replaceId != null) File(root, replaceId).deleteRecursively()
        var id = "t" + System.currentTimeMillis()
        while (File(root, id).exists()) id += "x"
        val target = File(root, id)
        writeMeta(st.dir, title, st.count)
        if (!st.dir.renameTo(target)) {
            st.dir.deleteRecursively()
            throw ImportException("Не удалось сохранить тест")
        }
        return TestInfo(id, title, st.count, target)
    }

    fun discard(st: Staged) {
        st.dir.deleteRecursively()
    }

    // ---------- картинки ----------

    /** Ищет файл по ссылке из qst: относительно папки теста, без учёта регистра, с запасным поиском по имени. */
    fun resolveImage(t: TestInfo, ref: String): File? {
        val parts = ref.replace('\\', '/').trim()
            .split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
        if (parts.isEmpty()) return null
        var cur: File? = t.dir
        for (p in parts) {
            cur = cur?.listFiles()?.firstOrNull { it.name.equals(p, ignoreCase = true) }
            if (cur == null) break
        }
        if (cur != null && cur.isFile) return cur
        val name = parts.last()
        return t.dir.walkTopDown().firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }
    }

    // ---------- статистика экзаменов ----------

    private fun examFile(t: TestInfo) = File(t.dir, "exams.txt")

    fun addExam(t: TestInfo, r: ExamRecord) {
        val name = r.name.replace(Regex("[\\t\\r\\n]+"), " ").trim()
        examFile(t).appendText(
            "${r.time}\t${r.total}\t${r.right}\t${if (r.passed) 1 else 0}\t$name\n",
            Charsets.UTF_8
        )
    }

    /** Записи экзаменов, новые сверху. */
    fun readExams(t: TestInfo): List<ExamRecord> {
        val f = examFile(t)
        if (!f.isFile) return emptyList()
        return f.readLines(Charsets.UTF_8).mapNotNull { line ->
            val p = line.split('\t', limit = 5)
            if (p.size < 5) return@mapNotNull null
            ExamRecord(
                time = p[0].toLongOrNull() ?: return@mapNotNull null,
                total = p[1].toIntOrNull() ?: return@mapNotNull null,
                right = p[2].toIntOrNull() ?: return@mapNotNull null,
                passed = p[3] == "1",
                name = p[4]
            )
        }.sortedByDescending { it.time }
    }

    fun clearExams(t: TestInfo) {
        examFile(t).delete()
    }

    /** CSV с разделителем «;», UTF-8 с BOM (чтобы Excel правильно показал кириллицу). */
    fun exportCsv(t: TestInfo, records: List<ExamRecord>): File {
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val stamp = SimpleDateFormat("ddMMyyyy-HHmm", Locale.US).format(Date())
        val safe = t.title.replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), "_").trim().ifEmpty { "test" }
        val f = File(dir, "$safe-$stamp.csv")
        val sb = StringBuilder("﻿")
        sb.append("Дата и время;Фамилия Имя;Количество вопросов;Правильных ответов;Результат\r\n")
        for (r in records.sortedBy { it.time }) {
            sb.append(csvCell(formatDate(r.time))).append(';')
                .append(csvCell(r.name)).append(';')
                .append(r.total).append(';')
                .append(r.right).append(';')
                .append(if (r.passed) "экзамен сдан" else "экзамен не сдан")
                .append("\r\n")
        }
        f.writeText(sb.toString(), Charsets.UTF_8)
        return f
    }

    private fun csvCell(s: String): String {
        var v = s
        // защита от формул в Excel
        if (v.isNotEmpty() && v[0] in "=+-@") v = "'$v"
        return if (v.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) {
            "\"" + v.replace("\"", "\"\"") + "\""
        } else v
    }

    // ---------- утилиты ----------

    private fun readLimited(uri: Uri, limit: Long): ByteArray {
        val input = ctx.contentResolver.openInputStream(uri)
            ?: throw ImportException("Не удалось открыть файл")
        return input.use { readAll(it, limit) }
    }

    private fun readAll(input: InputStream, limit: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        copyLimited(input, bos, limit)
        return bos.toByteArray()
    }

    private fun copyLimited(input: InputStream, out: OutputStream, limit: Long): Long {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) throw ImportException("Файл слишком большой")
            out.write(buf, 0, n)
        }
        return total
    }
}
