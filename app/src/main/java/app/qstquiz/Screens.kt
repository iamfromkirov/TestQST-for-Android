@file:OptIn(ExperimentalMaterial3Api::class)

package app.qstquiz

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val Green = Color(0xFFC8E6C9)
private val Red = Color(0xFFFFCDD2)
private val Neutral = Color(0xFFF2F2F2)
private val DarkGreen = Color(0xFF2E7D32)
private val DarkRed = Color(0xFFC62828)

// =====================================================================
// Корень
// =====================================================================

@Composable
fun AppRoot(vm: QuizViewModel = viewModel()) {
    when (val s = vm.screen) {
        is Screen.Home -> HomeScreen(vm)
        is Screen.Settings -> SettingsScreen(vm)
        is Screen.Review -> ReviewScreen(vm, s)
        is Screen.Quiz -> QuizScreen(vm, s.session)
        is Screen.Result -> ResultScreen(vm, s.session)
        is Screen.Stats -> StatsScreen(vm, s)
    }

    // Общие диалоги
    if (vm.busy) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp))
                    Spacer(Modifier.width(16.dp))
                    Text("Обработка…")
                }
            }
        )
    }
    vm.message?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.message = null },
            confirmButton = { TextButton(onClick = { vm.message = null }) { Text("OK") } },
            text = { Text(msg) }
        )
    }
    vm.zipChoice?.let { p ->
        AlertDialog(
            onDismissRequest = { vm.cancelZipChoice() },
            title = { Text("В архиве несколько тестов") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    p.qsts.forEach { name ->
                        TextButton(onClick = { vm.chooseZipQst(name) }, modifier = Modifier.fillMaxWidth()) {
                            Text(name, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { vm.cancelZipChoice() }) { Text("Отмена") } }
        )
    }
    vm.duplicate?.let { d ->
        AlertDialog(
            onDismissRequest = { vm.resolveDuplicate(null) },
            title = { Text("Тест уже есть") },
            text = { Text("Тест «${d.existing.title}» уже добавлен. Заменить его или добавить копию?") },
            confirmButton = {
                Row {
                    TextButton(onClick = { vm.resolveDuplicate(false) }) { Text("Копию") }
                    TextButton(onClick = { vm.resolveDuplicate(true) }) { Text("Заменить") }
                }
            },
            dismissButton = { TextButton(onClick = { vm.resolveDuplicate(null) }) { Text("Отмена") } }
        )
    }
}

// =====================================================================
// Список тестов
// =====================================================================

@Composable
fun HomeScreen(vm: QuizViewModel) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.onPicked(uri)
    }
    var menuFor by remember { mutableStateOf<TestInfo?>(null) }
    var renameFor by remember { mutableStateOf<TestInfo?>(null) }
    var deleteFor by remember { mutableStateOf<TestInfo?>(null) }
    var examFor by remember { mutableStateOf<TestInfo?>(null) }
    var showHelp by remember { mutableStateOf(false) }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text("Синтаксис файла qst.") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        "?Вопрос1\n" +
                            "@img.jpg\n" +
                            "-неправильный ответ1\n" +
                            "-неправильный ответ2\n" +
                            "+правильный ответ3\n" +
                            "?вопрос2\n" +
                            "@img/img.png\n" +
                            "-неправильный ответ1\n" +
                            "+правильный ответ2\n" +
                            "+правильный ответ3",
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        modifier = Modifier.fillMaxWidth()
                            .background(Neutral, RoundedCornerShape(6.dp))
                            .padding(8.dp)
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        "Файл qst упаковывается вместе с картинками в zip архив и переименовывается в qsz. " +
                            "Картинки только jpg или png либо рядом с файлом qst, либо в папке не ниже одного уровня. " +
                            "Из qsz обрабатывается только один файл qst. " +
                            " " +
                            "2026, @t2kirov"
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showHelp = false }) { Text("Закрыть") } }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Тестирование") },
                actions = {
                    Box(
                        Modifier.padding(end = 16.dp).size(32.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .clickable { showHelp = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("?", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ExtendedFloatingActionButton(
                    onClick = { vm.screen = Screen.Settings },
                    modifier = Modifier.weight(1f)
                ) { Text("Настройки") }
                ExtendedFloatingActionButton(
                    onClick = { launcher.launch(arrayOf("*/*")) },
                    modifier = Modifier.weight(1f)
                ) { Text("+ Добавить тест") }
            }
        }
    ) { pad ->
        if (vm.tests.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Добавленных тестов нет. Вы можете добавить файлы тестов .qst или .qsz. " +
                        "В настройках задаются режимы сдачи тестов, количество вопросов, порог сдачи и др.",
                    color = Color.Gray
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(pad).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)
            ) {
                items(vm.tests, key = { it.id }) { t ->
                    Card(modifier = Modifier.fillMaxWidth().clickable { menuFor = t }) {
                        Column(Modifier.padding(16.dp)) {
                            Text(t.title, style = MaterialTheme.typography.titleMedium)
                            Text("Вопросов: ${t.count}", color = Color.Gray)
                        }
                    }
                }
            }
        }
    }

    menuFor?.let { t ->
        AlertDialog(
            onDismissRequest = { menuFor = null },
            title = { Text(t.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { menuFor = null; vm.open(t, Mode.REVIEW) }, modifier = Modifier.fillMaxWidth()) { Text("Просмотр") }
                    Button(onClick = { menuFor = null; vm.open(t, Mode.TEST) }, modifier = Modifier.fillMaxWidth()) { Text("Тестирование") }
                    Button(onClick = { menuFor = null; examFor = t }, modifier = Modifier.fillMaxWidth()) { Text("Экзамен") }
                    Button(onClick = { menuFor = null; vm.openStats(t) }, modifier = Modifier.fillMaxWidth()) { Text("Статистика") }
                    Button(onClick = { menuFor = null; renameFor = t }, modifier = Modifier.fillMaxWidth()) { Text("Переименовать") }
                    Button(
                        onClick = { menuFor = null; deleteFor = t },
                        colors = ButtonDefaults.buttonColors(containerColor = DarkRed, contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Удалить") }
                    Button(onClick = { menuFor = null }, modifier = Modifier.fillMaxWidth()) { Text("Закрыть") }
                }
            },
            confirmButton = {}
        )
    }

    examFor?.let { t ->
        var name by remember(t.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { examFor = null },
            title = { Text("Экзамен") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Фамилия Имя сдающего") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = { examFor = null; vm.open(t, Mode.EXAM, name) }
                ) { Text("Начать") }
            },
            dismissButton = { TextButton(onClick = { examFor = null }) { Text("Отмена") } }
        )
    }

    renameFor?.let { t ->
        var text by remember(t.id) { mutableStateOf(t.title) }
        AlertDialog(
            onDismissRequest = { renameFor = null },
            title = { Text("Переименовать") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = { vm.renameTest(t, text); renameFor = null }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { renameFor = null }) { Text("Отмена") } }
        )
    }

    deleteFor?.let { t ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            title = { Text("Удалить тест?") },
            text = { Text("«${t.title}» будет удалён вместе с картинками.") },
            confirmButton = {
                TextButton(onClick = { vm.deleteTest(t); deleteFor = null }) { Text("Удалить", color = DarkRed) }
            },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text("Отмена") } }
        )
    }
}

// =====================================================================
// Настройки
// =====================================================================

@Composable
fun SettingsScreen(vm: QuizViewModel) {
    BackHandler { vm.goHome() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Настройки") },
                actions = { TextButton(onClick = { vm.goHome() }) { Text("Назад") } }
            )
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            ModeSettingsCard("Тестирование", vm.testSettings) { vm.updateSettings(Mode.TEST, it) }
            ModeSettingsCard("Экзамен", vm.examSettings) { vm.updateSettings(Mode.EXAM, it) }
        }
    }
}

@Composable
private fun ModeSettingsCard(title: String, s: ModeSettings, onChange: (ModeSettings) -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge)

            Text("Количество вопросов: ${s.count}")
            Slider(
                value = s.count.toFloat(),
                onValueChange = { onChange(s.copy(count = (Math.round(it / 5f) * 5).coerceIn(5, 50))) },
                valueRange = 5f..50f,
                steps = 8
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Допустимо неправильных: ${s.wrong}", modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = { onChange(s.copy(wrong = (s.wrong - 1).coerceAtLeast(0))) },
                    enabled = s.wrong > 0
                ) { Text("−") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = { onChange(s.copy(wrong = (s.wrong + 1).coerceAtMost(s.count))) },
                    enabled = s.wrong < s.count
                ) { Text("+") }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Перемешивать ответы", modifier = Modifier.weight(1f))
                Switch(checked = s.shuffle, onCheckedChange = { onChange(s.copy(shuffle = it)) })
            }
        }
    }
}

// =====================================================================
// Просмотр
// =====================================================================

@Composable
fun ReviewScreen(vm: QuizViewModel, s: Screen.Review) {
    BackHandler { vm.goHome() }
    var query by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    // первый вопрос, в тексте которого или в ответах встречается строка поиска
    val found = remember(query) {
        val q = query.trim()
        if (q.isEmpty()) -1
        else s.questions.indexOfFirst { qu ->
            qu.text.contains(q, ignoreCase = true) || qu.answers.any { it.text.contains(q, ignoreCase = true) }
        }
    }
    LaunchedEffect(query, found) {
        if (found >= 0) listState.scrollToItem(found)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(s.test.title, maxLines = 1) },
                actions = { TextButton(onClick = { vm.goHome() }) { Text("Назад") } }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Поиск") },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        Text(
                            "✕",
                            modifier = Modifier.clickable { query = "" }.padding(12.dp),
                            color = Color.Gray
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
            )
            if (query.isNotBlank() && found < 0) {
                Text("Не найдено", color = DarkRed, modifier = Modifier.padding(horizontal = 16.dp))
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp)
            ) {
                itemsIndexed(s.questions) { i, q ->
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = if (i == found) Color(0xFFFFF9C4) else MaterialTheme.colorScheme.surfaceVariant
                        )
                    ) {
                        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "${i + 1}. ${q.text}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            QuestionImage(vm, s.test, q.image, maxHeight = 200)
                            q.answers.forEach { a ->
                                AnswerRow(
                                    text = a.text, multi = q.multi, selected = a.correct,
                                    bg = if (a.correct) Green else Neutral, onClick = {},
                                    compact = true
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// Тестирование / экзамен
// =====================================================================

@Composable
fun QuizScreen(vm: QuizViewModel, s: Session) {
    val item = s.items[s.index]
    val isTest = s.mode == Mode.TEST
    var confirmFinish by remember { mutableStateOf(false) }
    BackHandler { confirmFinish = true }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Вопрос ${s.index + 1} из ${s.items.size}") },
                actions = { TextButton(onClick = { confirmFinish = true }) { Text("Завершить") } }
            )
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            val done = s.index + (if (item.answered) 1 else 0)
            LinearProgressIndicator(
                progress = { done.toFloat() / s.items.size },
                modifier = Modifier.fillMaxWidth()
            )
            key(s.index) {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(item.q.text, style = MaterialTheme.typography.titleMedium)
                    QuestionImage(vm, s.test, item.q.image)
                    if (item.q.multi) {
                        Text("Выберите все правильные варианты", color = Color.Gray)
                    }
                    item.order.forEach { idx ->
                        val a = item.q.answers[idx]
                        val selected = idx in item.selected
                        val bg = when {
                            isTest && item.answered && a.correct -> Green
                            isTest && item.answered && selected && !a.correct -> Red
                            else -> Neutral
                        }
                        AnswerRow(
                            text = a.text, multi = item.q.multi, selected = selected, bg = bg,
                            onClick = { vm.toggle(item, idx) }
                        )
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!item.answered) {
                    Button(
                        onClick = { vm.answer() },
                        enabled = item.selected.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Ответить") }
                } else {
                    if (!isTest) {
                        Text("Ответ принят", color = DarkGreen, fontWeight = FontWeight.Bold)
                    }
                    Button(onClick = { vm.next() }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (s.index == s.items.size - 1) "Результаты" else "Далее")
                    }
                }
            }
        }
    }

    if (confirmFinish) {
        AlertDialog(
            onDismissRequest = { confirmFinish = false },
            title = { Text("Завершить досрочно?") },
            text = { Text("Неотвеченные вопросы будут считаться неправильными.") },
            confirmButton = {
                TextButton(onClick = { confirmFinish = false; vm.finishEarly() }) { Text("Завершить") }
            },
            dismissButton = { TextButton(onClick = { confirmFinish = false }) { Text("Продолжить") } }
        )
    }
}

// =====================================================================
// Результаты
// =====================================================================

@Composable
fun ResultScreen(vm: QuizViewModel, s: Session) {
    BackHandler { vm.goHome() }
    val total = s.items.size
    val right = s.items.count { it.isCorrect }
    val wrong = total - right
    val unanswered = s.items.count { !it.answered }
    val passed = wrong <= s.allowedWrong
    val isTest = s.mode == Mode.TEST

    Scaffold(
        topBar = { TopAppBar(title = { Text(if (isTest) "Результаты тестирования" else "Результат экзамена") }) },
        bottomBar = {
            Box(Modifier.fillMaxWidth().padding(16.dp)) {
                Button(onClick = { vm.goHome() }, modifier = Modifier.fillMaxWidth()) { Text("Завершить") }
            }
        }
    ) { pad ->
        if (!isTest) {
            Column(
                Modifier.padding(pad).fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (s.examName.isNotBlank()) {
                    Text(s.examName, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.size(16.dp))
                }
                Text("Правильных ответов", color = Color.Gray)
                Text("$right из $total", style = MaterialTheme.typography.displayMedium)
                Spacer(Modifier.size(24.dp))
                Text(
                    if (passed) "СДАЛ" else "НЕ СДАЛ",
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (passed) DarkGreen else DarkRed
                )
            }
        } else {
            LazyColumn(
                Modifier.padding(pad).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)
            ) {
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Правильно: $right из $total", style = MaterialTheme.typography.titleMedium, color = DarkGreen)
                            Text("Неправильно: $wrong" + if (unanswered > 0) " (без ответа: $unanswered)" else "", color = DarkRed)
                            Text("Процент правильных: ${if (total == 0) 0 else right * 100 / total}%")
                            Text(
                                if (passed) "Тест пройден" else "Тест не пройден",
                                fontWeight = FontWeight.Bold,
                                color = if (passed) DarkGreen else DarkRed
                            )
                        }
                    }
                }
                itemsIndexed(s.items) { i, item ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row {
                                Text("Вопрос ${i + 1}", color = Color.Gray, modifier = Modifier.weight(1f))
                                when {
                                    !item.answered -> Text("Нет ответа", color = DarkRed, fontWeight = FontWeight.Bold)
                                    item.isCorrect -> Text("Верно", color = DarkGreen, fontWeight = FontWeight.Bold)
                                    else -> Text("Неверно", color = DarkRed, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(item.q.text, style = MaterialTheme.typography.titleSmall)
                            item.order.forEach { idx ->
                                val a = item.q.answers[idx]
                                val selected = idx in item.selected
                                val bg = when {
                                    a.correct -> Green
                                    selected -> Red
                                    else -> Neutral
                                }
                                val label = when {
                                    selected && a.correct -> "✓ "
                                    selected -> "✗ "
                                    a.correct -> "✓ "
                                    else -> ""
                                }
                                Column(
                                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(bg).padding(10.dp)
                                ) {
                                    Text(label + a.text)
                                    if (selected) Text("Ваш ответ", color = Color.DarkGray, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// Статистика экзаменов
// =====================================================================

@Composable
fun StatsScreen(vm: QuizViewModel, s: Screen.Stats) {
    BackHandler { vm.goHome() }
    val ctx = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Статистика: ${s.test.title}", maxLines = 1) },
                actions = { TextButton(onClick = { vm.goHome() }) { Text("Назад") } }
            )
        },
        bottomBar = {
            Row(
                Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ExtendedFloatingActionButton(
                    onClick = { if (s.records.isNotEmpty()) confirmClear = true },
                    modifier = Modifier.weight(1f)
                ) { Text("Очистить") }
                ExtendedFloatingActionButton(
                    onClick = {
                        if (s.records.isNotEmpty()) {
                            vm.exportStats(s.test) { intent -> ctx.startActivity(intent) }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Экспорт") }
            }
        }
    ) { pad ->
        if (s.records.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text("Экзамен по этому тесту ещё никто не сдавал.", color = Color.Gray)
            }
        } else {
            LazyColumn(
                Modifier.padding(pad).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)
            ) {
                items(s.records) { r ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(r.name, style = MaterialTheme.typography.titleMedium)
                            Text(formatDate(r.time), color = Color.Gray)
                            Text("Вопросов: ${r.total}, правильных: ${r.right}")
                            Text(
                                if (r.passed) "экзамен сдан" else "экзамен не сдан",
                                fontWeight = FontWeight.Bold,
                                color = if (r.passed) DarkGreen else DarkRed
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить список?") },
            text = { Text("Вся статистика сдачи экзамена по этому тесту будет удалена.") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; vm.clearStats(s.test) }) {
                    Text("Очистить", color = DarkRed)
                }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } }
        )
    }
}

// =====================================================================
// Общие элементы
// =====================================================================

@Composable
private fun AnswerRow(
    text: String, multi: Boolean, selected: Boolean, bg: Color, onClick: () -> Unit,
    compact: Boolean = false
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 6.dp else 8.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(if (compact) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (multi) {
            if (compact) SquareMark(selected) else Checkbox(checked = selected, onCheckedChange = null)
        } else {
            RadioDot(selected, if (compact) 18.dp else 24.dp)
        }
        Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
        Text(
            text,
            modifier = Modifier.weight(1f),
            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
        )
    }
}

/** Белый круг с чёрной окантовкой; при выборе внутри чёрная точка. */
@Composable
private fun RadioDot(selected: Boolean, size: androidx.compose.ui.unit.Dp = 24.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(Color.White).border(2.dp, Color.Black, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (selected) Box(Modifier.size(size / 2).clip(CircleShape).background(Color.Black))
    }
}

/** Компактный квадратный чекбокс для режима просмотра. */
@Composable
private fun SquareMark(selected: Boolean) {
    Box(
        Modifier.size(18.dp).clip(RoundedCornerShape(3.dp))
            .background(if (selected) DarkGreen else Color.White)
            .border(2.dp, if (selected) DarkGreen else Color.Black, RoundedCornerShape(3.dp)),
        contentAlignment = Alignment.Center
    ) {
        if (selected) Text("✓", color = Color.White, style = MaterialTheme.typography.labelSmall)
    }
}

private fun decodeSampled(f: File, max: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, bounds)
    var sample = 1
    while (bounds.outWidth / sample > max || bounds.outHeight / sample > max) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(f.path, opts)?.asImageBitmap()
}

@Composable
private fun QuestionImage(vm: QuizViewModel, test: TestInfo, ref: String?, maxHeight: Int = 280) {
    if (ref.isNullOrBlank()) return
    val file = remember(test.id, ref) { vm.storage.resolveImage(test, ref) }
    if (file == null) {
        Text("[изображение не найдено: $ref]", color = Color.Gray, style = MaterialTheme.typography.labelMedium)
        return
    }
    val bmp by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { decodeSampled(file, 2048) }
    }
    var full by remember { mutableStateOf(false) }
    bmp?.let { b ->
        Image(
            bitmap = b,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().heightIn(max = maxHeight.dp).clickable { full = true }
        )
        if (full) {
            Dialog(
                onDismissRequest = { full = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                ZoomableImage(b) { full = false }
            }
        }
    }
}

@Composable
private fun ZoomableImage(bitmap: ImageBitmap, onClose: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 8f)
                        offset = if (scale == 1f) Offset.Zero else offset + pan
                    }
                }
                .graphicsLayer(
                    scaleX = scale, scaleY = scale,
                    translationX = offset.x, translationY = offset.y
                )
        )
        TextButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            Text("Закрыть", color = Color.White)
        }
    }
}
