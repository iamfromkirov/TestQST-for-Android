package app.qstquiz

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Mode { REVIEW, TEST, EXAM }

data class ModeSettings(val count: Int, val wrong: Int, val shuffle: Boolean)

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun get(m: Mode): ModeSettings {
        val def = if (m == Mode.EXAM) ModeSettings(20, 2, true) else ModeSettings(10, 2, true)
        val count = sp.getInt("${m.name}_count", def.count).coerceIn(5, 50)
        val wrong = sp.getInt("${m.name}_wrong", def.wrong).coerceIn(0, count)
        return ModeSettings(count, wrong, sp.getBoolean("${m.name}_shuffle", def.shuffle))
    }

    fun set(m: Mode, s: ModeSettings) {
        sp.edit()
            .putInt("${m.name}_count", s.count)
            .putInt("${m.name}_wrong", s.wrong)
            .putBoolean("${m.name}_shuffle", s.shuffle)
            .apply()
    }
}

/** Один вопрос в сессии. selected — индексы ответов в исходном порядке вопроса. */
class QuizItem(val q: Question, val order: List<Int>) {
    var selected by mutableStateOf(setOf<Int>())
    var answered by mutableStateOf(false)
    val isCorrect: Boolean get() = answered && selected == q.correctIndices
}

class Session(
    val test: TestInfo,
    val mode: Mode,
    val items: List<QuizItem>,
    val allowedWrong: Int,
    val examName: String = ""
) {
    var index by mutableStateOf(0)
    var recorded = false
}

sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    class Review(val test: TestInfo, val questions: List<Question>) : Screen
    class Quiz(val session: Session) : Screen
    class Result(val session: Session) : Screen
    class Stats(val test: TestInfo, val records: List<ExamRecord>) : Screen
}

class Dup(val staged: Staged, val existing: TestInfo)

class QuizViewModel(app: Application) : AndroidViewModel(app) {

    val storage = TestStorage(app)
    private val prefs = Prefs(app)
    private val resolver = app.contentResolver

    var tests by mutableStateOf(emptyList<TestInfo>())
        private set
    var screen by mutableStateOf<Screen>(Screen.Home)
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var zipChoice by mutableStateOf<PendingZip?>(null)
    var duplicate by mutableStateOf<Dup?>(null)

    var testSettings by mutableStateOf(prefs.get(Mode.TEST))
        private set
    var examSettings by mutableStateOf(prefs.get(Mode.EXAM))
        private set

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            tests = withContext(Dispatchers.IO) { storage.list() }
        }
    }

    // ---------- добавление тестов ----------

    private fun displayName(uri: Uri): String {
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val n = c.getString(0)
                    if (!n.isNullOrBlank()) return n
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "test"
    }

    fun onPicked(uri: Uri) {
        viewModelScope.launch {
            busy = true
            try {
                val result: Any = withContext(Dispatchers.IO) {
                    val name = displayName(uri)
                    val base = name.substringBeforeLast('.', name).trim()
                    when (name.substringAfterLast('.', "").lowercase()) {
                        "qst" -> storage.stageQst(uri, base)
                        "qsz", "zip" -> {
                            val p = storage.openZip(uri, base)
                            if (p.qsts.size == 1) storage.extract(p, p.qsts[0]) else p
                        }
                        else -> throw ImportException("Выберите файл .qst или .qsz")
                    }
                }
                when (result) {
                    is Staged -> onStaged(result)
                    is PendingZip -> zipChoice = result
                }
            } catch (e: Exception) {
                message = e.message ?: "Ошибка при добавлении теста"
            } finally {
                busy = false
            }
        }
    }

    fun chooseZipQst(name: String) {
        val p = zipChoice ?: return
        zipChoice = null
        viewModelScope.launch {
            busy = true
            try {
                val st = withContext(Dispatchers.IO) { storage.extract(p, name) }
                onStaged(st)
            } catch (e: Exception) {
                message = e.message ?: "Ошибка при добавлении теста"
            } finally {
                busy = false
            }
        }
    }

    fun cancelZipChoice() {
        val p = zipChoice ?: return
        zipChoice = null
        viewModelScope.launch(Dispatchers.IO) { p.close() }
    }

    private fun onStaged(st: Staged) {
        val existing = tests.firstOrNull { it.title.equals(st.title, ignoreCase = true) }
        if (existing == null) commit(st, null, st.title) else duplicate = Dup(st, existing)
    }

    fun resolveDuplicate(replace: Boolean?) {
        val d = duplicate ?: return
        duplicate = null
        when (replace) {
            true -> commit(d.staged, d.existing.id, d.staged.title)
            false -> commit(d.staged, null, uniqueTitle(d.staged.title))
            null -> viewModelScope.launch(Dispatchers.IO) { storage.discard(d.staged) }
        }
    }

    private fun uniqueTitle(base: String): String {
        var n = 2
        while (tests.any { it.title.equals("$base ($n)", ignoreCase = true) }) n++
        return "$base ($n)"
    }

    private fun commit(st: Staged, replaceId: String?, title: String) {
        viewModelScope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { storage.commit(st, replaceId, title) }
                tests = withContext(Dispatchers.IO) { storage.list() }
            } catch (e: Exception) {
                message = e.message ?: "Не удалось сохранить тест"
            } finally {
                busy = false
            }
        }
    }

    fun deleteTest(t: TestInfo) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { storage.delete(t) }
            refresh()
        }
    }

    fun renameTest(t: TestInfo, title: String) {
        if (title.isBlank()) return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { storage.rename(t, title) }
            refresh()
        }
    }

    // ---------- запуск режимов ----------

    fun open(test: TestInfo, mode: Mode, examName: String = "") {
        viewModelScope.launch {
            busy = true
            try {
                val qs = withContext(Dispatchers.IO) {
                    QstParser.parse(test.qstFile.readBytes()).questions
                }
                if (qs.isEmpty()) {
                    message = "В тесте нет вопросов"
                    return@launch
                }
                screen = when (mode) {
                    Mode.REVIEW -> Screen.Review(test, qs)
                    Mode.TEST -> Screen.Quiz(newSession(test, mode, qs, testSettings, ""))
                    Mode.EXAM -> Screen.Quiz(newSession(test, mode, qs, examSettings, examName.trim()))
                }
            } catch (e: Exception) {
                message = "Не удалось открыть тест: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    /** Вопросы выбираются случайно, повторы допустимы. */
    private fun newSession(
        test: TestInfo, mode: Mode, qs: List<Question>, st: ModeSettings, examName: String
    ): Session {
        val items = List(st.count) {
            val q = qs.random()
            val idx = q.answers.indices.toList()
            QuizItem(q, if (st.shuffle) idx.shuffled() else idx)
        }
        return Session(test, mode, items, st.wrong, examName)
    }

    /** Показ результатов; для экзамена результат один раз записывается в статистику. */
    private fun showResult(s: Session) {
        screen = Screen.Result(s)
        if (s.mode == Mode.EXAM && !s.recorded) {
            s.recorded = true
            val total = s.items.size
            val right = s.items.count { it.isCorrect }
            val rec = ExamRecord(System.currentTimeMillis(), s.examName, total, right, total - right <= s.allowedWrong)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    storage.addExam(s.test, rec)
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) { message = "Не удалось записать результат экзамена" }
                }
            }
        }
    }

    // ---------- статистика экзаменов ----------

    fun openStats(t: TestInfo) {
        viewModelScope.launch {
            val recs = withContext(Dispatchers.IO) { storage.readExams(t) }
            screen = Screen.Stats(t, recs)
        }
    }

    fun clearStats(t: TestInfo) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { storage.clearExams(t) }
            screen = Screen.Stats(t, emptyList())
        }
    }

    /** Создаёт CSV и передаёт готовый Intent выбора приложения для отправки. */
    fun exportStats(t: TestInfo, onReady: (Intent) -> Unit) {
        viewModelScope.launch {
            try {
                val file = withContext(Dispatchers.IO) { storage.exportCsv(t, storage.readExams(t)) }
                val app = getApplication<Application>()
                val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                    clipData = ClipData.newRawUri(file.name, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(send, "Отправить статистику")
                chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                onReady(chooser)
            } catch (e: Exception) {
                message = "Не удалось подготовить файл: ${e.message}"
            }
        }
    }

    private fun currentSession(): Session? = (screen as? Screen.Quiz)?.session

    fun toggle(item: QuizItem, answerIndex: Int) {
        if (item.answered) return
        item.selected = if (item.q.multi) {
            if (answerIndex in item.selected) item.selected - answerIndex else item.selected + answerIndex
        } else {
            setOf(answerIndex)
        }
    }

    fun answer() {
        val s = currentSession() ?: return
        val item = s.items[s.index]
        if (item.selected.isNotEmpty()) item.answered = true
    }

    fun next() {
        val s = currentSession() ?: return
        if (s.index < s.items.size - 1) s.index++ else showResult(s)
    }

    /** Досрочное завершение: неотвеченные вопросы считаются неверными. */
    fun finishEarly() {
        val s = currentSession() ?: return
        showResult(s)
    }

    fun goHome() {
        screen = Screen.Home
    }

    // ---------- настройки ----------

    fun updateSettings(mode: Mode, s: ModeSettings) {
        val fixed = s.copy(wrong = s.wrong.coerceIn(0, s.count))
        prefs.set(mode, fixed)
        if (mode == Mode.TEST) testSettings = fixed else examSettings = fixed
    }
}
