package com.autoregistershift.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.data.BookingSuccessLogRepository
import com.autoregistershift.model.BookingSuccessRecord
import com.autoregistershift.ui.components.FlatCard
import com.autoregistershift.ui.theme.TabularNumberStyle
import com.autoregistershift.util.PackageUtils
import kotlinx.coroutines.launch

@Composable
fun LogScreen(
    records: List<BookingSuccessRecord>,
    onBack: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val repository = remember { BookingSuccessLogRepository(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var pendingCancel by remember { mutableStateOf<BookingSuccessRecord?>(null) }
    var showClearDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        repository.pruneExpired()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Ca đã đặt",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            if (records.isNotEmpty()) {
                TextButton(
                    onClick = { showClearDialog = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Xóa hết",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (onBack != null) {
                TextButton(onClick = onBack) { Text("Quay lại") }
            }
        }

        if (records.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                FlatCard(
                    cornerRadius = 24.dp,
                    contentPadding = 28.dp
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.EventAvailable,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .padding(12.dp)
                                    .size(26.dp)
                            )
                        }
                        Text(
                            text = "Chưa có ca đăng ký thành công",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Ca đã qua ngày sẽ tự động xóa",
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            FlatCard(
                modifier = Modifier.weight(1f, fill = false),
                cornerRadius = 22.dp,
                contentPadding = 0.dp
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(records, key = { it.id }) { record ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = record.displayLine,
                                style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { pendingCancel = record },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "Hủy",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        if (record.id != records.lastOrNull()?.id) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant
                            )
                        }
                    }
                }
            }
        }
    }

    pendingCancel?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingCancel = null },
            title = { Text("Hủy ca đã đặt?") },
            text = {
                Text(
                    "Tool sẽ mở ứng dụng để hủy đúng ca ${target.displayLine}. " +
                        "Nếu Trợ năng chưa bật, bạn có thể hủy trực tiếp trong ứng dụng."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingCancel = null
                        if (!PackageUtils.isAccessibilityEnabled(context)) {
                            Toast.makeText(
                                context,
                                "Hãy bật quyền Trợ năng để hủy ca tự động",
                                Toast.LENGTH_LONG
                            ).show()
                        } else if (!AutomationController.cancelBookedShift(context, target.id)) {
                            Toast.makeText(
                                context,
                                "Chưa thể bắt đầu hủy ca lúc này",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Hủy ca") }
            },
            dismissButton = {
                OutlinedButton(onClick = { pendingCancel = null }) {
                    Text("Đóng")
                }
            }
        )
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Xóa danh sách đã đặt?") },
            text = {
                Text("Chỉ xóa lịch sử hiển thị trong ứng dụng này, không tự hủy ca trên Grab.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDialog = false
                        scope.launch { repository.clearAll() }
                    }
                ) { Text("Xóa hết") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showClearDialog = false }) {
                    Text("Giữ lại")
                }
            }
        )
    }
}
