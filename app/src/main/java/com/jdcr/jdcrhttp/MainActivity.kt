package com.jdcr.jdcrhttp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jdcr.jdcrpullrefresh.JdcrPullRefresh
import com.jdcr.jdcrpullrefresh.PullRefreshResult
import com.jdcr.jdcrhttp.ui.theme.JdcrHttpTheme
import kotlinx.coroutines.*
import kotlin.time.TimeSource

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { JdcrHttpTheme { Lab(remember { networkCases(cacheDir) }) } }
    }
}

internal class DemoCase(
    val group: String,
    val name: String,
    val expected: String,
    val test: suspend () -> String,
)

private enum class Outcome(val label: String) {
    Running("进行中"), Passed("通过"), Failed("失败"), Cancelled("已取消")
}

private data class Report(val outcome: Outcome, val detail: String = "")

@Composable
private fun Lab(cases: List<DemoCase>) {
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    val results = remember { mutableStateMapOf<DemoCase, Report>() }
    var running by remember { mutableStateOf<Job?>(null) }
    var current by remember { mutableStateOf("") }
    val groups = cases.groupBy { it.group }
    val visible = groups[page] ?: cases
    val passed = visible.count { results[it]?.outcome == Outcome.Passed }
    val failed = visible.filter { results[it]?.outcome == Outcome.Failed }

    suspend fun run(selection: List<DemoCase>): PullRefreshResult = coroutineScope {
        if (running != null) return@coroutineScope PullRefreshResult.Failure
        running = coroutineContext.job
        try {
            selection.forEach { results.remove(it) }
            for (item in selection) {
                ensureActive()
                current = item.name
                results[item] = Report(Outcome.Running)
                val start = TimeSource.Monotonic.markNow()
                try {
                    val detail = withTimeoutOrNull(20_000) {
                        withContext(Dispatchers.IO) { item.test() }
                    } ?: error("20 秒内未完成")
                    results[item] = Report(Outcome.Passed, "$detail  ·  ${start.elapsedNow().inWholeMilliseconds} ms")
                } catch (cancel: CancellationException) {
                    results[item] = Report(Outcome.Cancelled)
                    throw cancel
                } catch (error: Exception) {
                    results[item] = Report(Outcome.Failed, error.message ?: error.javaClass.simpleName)
                }
            }
            if (selection.all { results[it]?.outcome == Outcome.Passed }) PullRefreshResult.Success
            else PullRefreshResult.Failure
        } finally {
            current = ""
            running = null
        }
    }

    BackHandler(page != null) { page = null }
    Scaffold { insets ->
        JdcrPullRefresh(
            onRefresh = { run(visible) },
            modifier = Modifier.fillMaxSize().padding(insets)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    if (page != null) TextButton({ page = null }) { Text("‹  全部场景") }
                    Text("JdcrHttp   /   自测", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(page ?: "网络与传输", style = MaterialTheme.typography.headlineMedium)
                    Text("仅访问本机服务，使用临时文件和模拟账号。", style = MaterialTheme.typography.bodyMedium)
                }
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("$passed / ${visible.size}  通过    ${failed.size}  失败", style = MaterialTheme.typography.titleLarge)
                            LinearProgressIndicator({ passed.toFloat() / visible.size }, Modifier.fillMaxWidth())
                            Text(current.ifEmpty { "下拉复测当前页，点场景查看明细" })
                            Row {
                                if (running != null) {
                                    Button({ running?.cancel() }) { Text("取消本轮") }
                                } else {
                                    Button({ scope.launch { run(visible) } }) { Text(if (page == null) "全部自测" else "运行本组") }
                                    if (failed.isNotEmpty()) TextButton({ scope.launch { run(failed) } }) { Text("重试失败项") }
                                }
                            }
                        }
                    }
                }
                if (page == null) {
                    items(groups.keys.toList()) { title ->
                        val group = groups.getValue(title)
                        val count = group.count { results[it]?.outcome == Outcome.Passed }
                        val hasError = group.any { results[it]?.outcome == Outcome.Failed }
                        OutlinedCard(onClick = { page = title }) {
                            ListItem(
                                headlineContent = { Text(title) },
                                supportingContent = { Text(group.joinToString(" · ") { it.name }) },
                                trailingContent = { Text(if (hasError) "有失败  ›" else "$count/${group.size}  ›") }
                            )
                        }
                    }
                } else {
                    items(visible) { item ->
                        val report = results[item]
                        OutlinedCard {
                            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(item.name, style = MaterialTheme.typography.titleMedium)
                                Text(item.expected)
                                val color = when (report?.outcome) {
                                    Outcome.Failed -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.primary
                                }
                                SelectionContainer { Text(report?.let { "${it.outcome.label}  ${it.detail}" } ?: "未运行", color = color) }
                                TextButton({ scope.launch { run(listOf(item)) } }, enabled = running == null) { Text("单项验证") }
                            }
                        }
                    }
                }
                item { TextButton({ results.clear() }, enabled = running == null) { Text("清空本次报告") } }
            }
        }
    }
}
