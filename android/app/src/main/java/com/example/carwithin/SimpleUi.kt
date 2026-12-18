package com.example.carwithin

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** 大白话的当前状态：未连接 / 已连接仪表 / 授权中 / 投屏中 / 异常。 */
internal enum class SimpleStatus(val text: String) {
    IDLE("未连接"),
    CONNECTED("已连接仪表"),
    AUTHORIZING("授权中"),
    PROJECTING("投屏中"),
    ERROR("异常"),
}

internal data class SimpleFlowStep(
    val title: String,
    val state: SimpleFlowState,
    val detail: String = "",
)

internal enum class SimpleFlowState { PENDING, RUNNING, DONE, FAILED }

/** 一次启动链路的完整进度。 */
internal data class SimpleFlow(
    val running: Boolean = false,
    val steps: List<SimpleFlowStep> = emptyList(),
    val failure: String? = null,
    val finished: Boolean = false,
)

internal fun simpleFlowWith(
    steps: List<SimpleFlowStep>,
    index: Int,
    state: SimpleFlowState,
    detail: String = "",
): List<SimpleFlowStep> = steps.mapIndexed { i, step ->
    if (i == index) step.copy(state = state, detail = detail) else step
}

/** 计算当前状态展示文本，投屏中 / 授权中优先级最高。 */
internal fun simpleStatusOf(
    flow: SimpleFlow,
    carLifeRunning: Boolean,
    pictureReady: Boolean,
    authorized: Boolean,
    connectedToDashboard: Boolean,
    failure: String?,
): Pair<SimpleStatus, String> {
    if (failure != null && failure.isNotBlank()) return SimpleStatus.ERROR to failure
    if (flow.running) {
        val current = flow.steps.firstOrNull { it.state == SimpleFlowState.RUNNING }
        return when {
            current == null -> SimpleStatus.IDLE to "正在启动…"
            current.title.contains("授权") || current.title.contains("图片通道") ->
                SimpleStatus.AUTHORIZING to current.title + "…"
            else -> SimpleStatus.IDLE to current.title + "…"
        }
    }
    if (flow.failure != null) return SimpleStatus.ERROR to flow.failure
    if (authorized && (pictureReady || connectedToDashboard)) return SimpleStatus.PROJECTING to "投屏中"
    if (authorized) return SimpleStatus.AUTHORIZING to "授权中"
    if (connectedToDashboard) return SimpleStatus.CONNECTED to "已连接仪表"
    if (carLifeRunning) return SimpleStatus.CONNECTED to "已连接 CarLife，等待仪表"
    return SimpleStatus.IDLE to "未连接"
}

@Composable
internal fun SimpleStatusLine(status: SimpleStatus, detail: String) {
    val color = when (status) {
        SimpleStatus.PROJECTING -> Color(0xFF2E7D32)
        SimpleStatus.AUTHORIZING, SimpleStatus.CONNECTED -> Color(0xFF1565C0)
        SimpleStatus.ERROR -> Color(0xFFC62828)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(color),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = status.text + " · " + detail,
            color = color,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** 自检结果列表，未通过项可点击直接修复。 */
@Composable
internal fun SimpleCheckList(results: List<SimpleCheckResult>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            results.forEachIndexed { index, item ->
                SimpleCheckRow(item)
                if (index != results.lastIndex) {
                    HorizontalDivider(Modifier.padding(horizontal = 14.dp))
                }
            }
        }
    }
}

@Composable
private fun SimpleCheckRow(item: SimpleCheckResult) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !item.passed && item.fix != null) { item.fix?.invoke() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (item.passed) "✓" else "✕",
            color = if (item.passed) Color(0xFF2E7D32) else Color(0xFFC62828),
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(item.id.title, style = MaterialTheme.typography.bodyMedium)
            Text(
                item.detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!item.passed && item.fix != null) {
            TextButton(onClick = { item.fix?.invoke() }) { Text(item.fixLabel) }
        }
    }
}

/** 每一步的进度条与结果，失败时显示具体原因。 */
@Composable
internal fun SimpleFlowList(flow: SimpleFlow) {
    if (flow.steps.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(vertical = 6.dp),
    ) {
        flow.steps.forEach { step ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val mark = when (step.state) {
                    SimpleFlowState.DONE -> "✓"
                    SimpleFlowState.RUNNING -> "…"
                    SimpleFlowState.FAILED -> "✕"
                    SimpleFlowState.PENDING -> "·"
                }
                val color = when (step.state) {
                    SimpleFlowState.DONE -> Color(0xFF2E7D32)
                    SimpleFlowState.RUNNING -> Color(0xFF1565C0)
                    SimpleFlowState.FAILED -> Color(0xFFC62828)
                    SimpleFlowState.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(mark, color = color, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(step.title, style = MaterialTheme.typography.bodyMedium)
                    if (step.detail.isNotBlank()) {
                        Text(
                            step.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = color,
                        )
                    }
                }
            }
        }
    }
}

/** 仪表画面预览：显示当前 CarLife 帧的缩略图。 */
@Composable
internal fun SimplePreview(snapshot: () -> Pair<Long, ByteArray>?, active: Boolean) {
    var frame by remember { mutableStateOf<Pair<Long, ByteArray>?>(null) }
    LaunchedEffect(active) {
        while (active) {
            frame = snapshot()
            delay(250)
        }
    }
    val bitmap = remember(frame?.first) {
        frame?.second?.let { bytes -> runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() }
    }
    Box(
        modifier = Modifier.fillMaxWidth().aspectRatio(1.35f)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0B1220)),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "仪表画面预览",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = if (active) "等待仪表画面…" else "尚未投屏",
                color = Color(0xFF90A4AE),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** 设置页。只保留小牛账户、蓝牙预设、诊断日志导出。 */
@Composable
internal fun SimpleSettingsPage(
    onOpenAccount: () -> Unit,
    onOpenPreset: () -> Unit,
    onExportLog: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("返回") }
            Spacer(Modifier.width(4.dp))
            Text("设置", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text("小牛账户与车辆凭据", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    "登录小牛账户后自动载入车辆蓝牙凭据。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onOpenAccount, modifier = Modifier.fillMaxWidth()) {
                    Text("管理账户与凭据")
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text("蓝牙预设", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    "当前只保留小牛 NX 风速 2025 4.3 寸这一条蓝牙图片投屏链路。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onOpenPreset, modifier = Modifier.fillMaxWidth()) {
                    Text("选择仪表预设")
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Text("诊断日志", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    "导出包含崩溃与授权失败原因的脱敏日志，用于排查问题。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onExportLog, modifier = Modifier.fillMaxWidth()) {
                    Text("导出诊断日志")
                }
            }
        }
    }
}
