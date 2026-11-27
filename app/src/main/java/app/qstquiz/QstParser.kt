package app.qstquiz

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class Answer(val text: String, val correct: Boolean)

data class Question(val text: String, val image: String?, val answers: List<Answer>) {
    val correctIndices: Set<Int> get() = answers.indices.filter { answers[it].correct }.toSet()
    val multi: Boolean get() = correctIndices.size > 1
}

data class ParsedTest(val title: String?, val questions: List<Question>)

/**
 * Формат qst:
 *  ?  начало вопроса (текст может продолжаться на следующих строках)
 *  +  правильный ответ
 *  -  неправильный ответ
 *  !  комментарий (игнорируется)
 *  @  путь к картинке
 * Строки без маркера до первого "?" — заголовок теста (берётся первая).
 */
object QstParser {

    /** UTF-8 (строго, с учётом BOM), иначе windows-1251. */
    fun decode(bytes: ByteArray): String {
        var start = 0
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) start = 3
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, start, bytes.size - start))
                .toString()
        } catch (e: CharacterCodingException) {
            String(bytes, start, bytes.size - start, Charset.forName("windows-1251"))
        }
    }

    fun parse(bytes: ByteArray): ParsedTest = parseText(decode(bytes))

    fun parseText(text: String): ParsedTest {
        var title: String? = null
        val questions = mutableListOf<Question>()

        var qText: StringBuilder? = null
        var qImage: String? = null
        var answers = mutableListOf<Answer>()
        var inAnswers = false

        fun flush() {
            val t = qText?.toString()?.trim().orEmpty()
            if (qText != null && t.isNotEmpty() && answers.isNotEmpty() && answers.any { it.correct }) {
                questions.add(Question(t, qImage, answers.toList()))
            }
            qText = null
            qImage = null
            answers = mutableListOf()
            inAnswers = false
        }

        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when (line[0]) {
                '?' -> {
                    flush()
                    qText = StringBuilder(line.substring(1).trim())
                }
                '!' -> Unit
                '@' -> if (qText != null) qImage = line.substring(1).trim()
                '+', '-' -> if (qText != null) {
                    answers.add(Answer(line.substring(1).trim(), line[0] == '+'))
                    inAnswers = true
                }
                else -> when {
                    qText == null -> if (title == null) title = line
                    !inAnswers -> {
                        if (qText!!.isNotEmpty()) qText!!.append('\n')
                        qText!!.append(line)
                    }
                    else -> {
                        val last = answers.last()
                        answers[answers.size - 1] = last.copy(text = last.text + " " + line)
                    }
                }
            }
        }
        flush()
        return ParsedTest(title, questions)
    }
}
