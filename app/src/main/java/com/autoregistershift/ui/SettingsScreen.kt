package com.autoregistershift.ui

import android.content.Intent
import android.content.pm.ResolveInfo
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.autoregistershift.automation.AutomationController
import com.autoregistershift.data.SettingsRepository
import com.autoregistershift.model.AppSettings
import com.autoregistershift.model.normalized
import com.autoregistershift.service.FloatingOverlayService
import com.autoregistershift.ui.components.SectionCard
import com.autoregistershift.ui.components.ToggleRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onCoordinates: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val repository = remember { SettingsRepository(context.applicationContext) }
    val stored by repository.settings.collectAsStateWithLifecycle(initialValue = null)
    val initialSettings = stored
    if (initialSettings == null) {
        Text("Đang tải cấu hình…", modifier = Modifier.padding(16.dp))
        return
    }
    // Keep a stable baseline: overlay or sheet edits must not erase an in-progress form.
    val baseline = rememberSaveable(saver = SettingsDraftSaver) { initialSettings }
    var draft by rememberSaveable(stateSaver = SettingsDraftSaver) { mutableStateOf(baseline) }
    var showPicker by remember { mutableStateOf(false) }
    var showAdvancedRecognition by remember { mutableStateOf(false) }
    var showBankingDialog by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Quay lại"
                    )
                }
                Text(
                    text = "Cài đặt",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
            }

            SectionCard("Ứng dụng mục tiêu") {
                OutlinedTextField(
                    value = draft.targetPackage,
                    onValueChange = { draft = draft.copy(targetPackage = it.trim()) },
                    label = { Text("Package name") },
                    supportingText = { Text("Mặc định: ${AppSettings.DEFAULT_TARGET_PACKAGE}") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { draft = draft.copy(targetPackage = AppSettings.DEFAULT_TARGET_PACKAGE) },
                        modifier = Modifier.weight(1f)
                    ) { Text("Grab Driver") }
                    OutlinedButton(
                        onClick = { showPicker = true },
                        modifier = Modifier.weight(1f)
                    ) { Text("Chọn app khác") }
                }
                ToggleRow(
                    label = "Chế độ mô phỏng (Simulator)",
                    checked = draft.dryRunMode,
                    subtitle = "Chạy thử bằng Shift Booking Simulator thay cho Grab thật"
                ) {
                    draft = draft.copy(dryRunMode = it)
                }
            }

            SectionCard("Hỗ trợ & an toàn") {
                ToggleRow(
                    label = "Hiện nút nổi điều khiển",
                    checked = draft.showOverlay,
                    subtitle = "Hiển thị cửa sổ kính nổi khi chạy trên ứng dụng mục tiêu"
                ) {
                    draft = draft.copy(showOverlay = it)
                }
                ToggleRow(
                    label = "Giữ sáng màn hình khi đang chạy",
                    checked = draft.keepScreenOn
                ) {
                    draft = draft.copy(keepScreenOn = it)
                }
                ToggleRow(
                    label = "Tự hủy ca sai giờ hoặc khu vực",
                    checked = draft.autoCancelWrongShift,
                    subtitle = "Chỉ hủy khi xác minh đủ ngày, giờ và khu vực thực tế của ca đã nhận."
                ) {
                    draft = draft.copy(autoCancelWrongShift = it)
                }
                ToggleRow(
                    label = "Biến thiên thao tác vuốt/chạm",
                    checked = draft.antiDetectionEnabled,
                    subtitle = "Tạo độ lệch nhẹ tự nhiên cho vuốt làm mới; chạm nhận ca vẫn chạy ngay 0 ms"
                ) {
                    draft = draft.copy(antiDetectionEnabled = it)
                }
                ToggleRow(
                    label = "Chạy liên tục 24/7 và tự phục hồi",
                    checked = draft.continuousMode,
                    subtitle = "Tự bỏ qua giới hạn thời gian/số ca; vẫn dừng khi khóa máy hoặc rời app"
                ) {
                    draft = draft.copy(continuousMode = it)
                }
                ToggleRow(
                    label = "Đăng ký tất cả ca khớp lựa chọn",
                    checked = draft.registerAll
                ) {
                    draft = draft.copy(registerAll = it)
                }
                ToggleRow(
                    label = "Dừng sau khi đăng ký thành công",
                    checked = draft.stopAfterSuccess
                ) { enabled ->
                    draft = draft.copy(
                        stopAfterSuccess = enabled,
                        continuousMode = if (enabled) false else draft.continuousMode
                    )
                }
                ToggleRow(
                    label = "Phát âm thanh & rung khi thành công",
                    checked = draft.soundOnSuccess && draft.vibrateOnSuccess
                ) { enabled ->
                    draft = draft.copy(soundOnSuccess = enabled, vibrateOnSuccess = enabled)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ToggleRow(label = "Tải lịch nhanh", checked = draft.rapidRefreshEnabled,
                    subtitle = "Bật: dùng chu kỳ riêng. Tắt: giữ logic tải lịch 2–5 phút.",
                    onCheckedChange = { draft = draft.copy(rapidRefreshEnabled = it) })
                LongEditor("Chu kỳ tải nhanh (ms, 1000 ms = 1 giây)", draft.rapidRefreshIntervalMs) {
                    draft = draft.copy(rapidRefreshIntervalMs = it)
                }
                IntEditor("Giới hạn bấm tối đa mỗi phút", draft.maxClicksPerMinute) {
                    draft = draft.copy(maxClicksPerMinute = it)
                }
                IntEditor("Số lần thử lại khi lỗi", draft.maxRetry) {
                    draft = draft.copy(maxRetry = it)
                }
                if (onCoordinates != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onCoordinates)
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Tọa độ dự phòng", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "Chỉnh vị trí chạm thủ công khi nút không tìm thấy theo chữ",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            SectionCard("Nhận diện màn hình & thời gian") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Chuỗi nhận diện Grab & độ trễ nâng cao",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { showAdvancedRecognition = !showAdvancedRecognition },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(if (showAdvancedRecognition) "Thu gọn" else "Mở rộng")
                    }
                }
                if (showAdvancedRecognition) {
                    ListEditor("Màn hình danh sách", draft.scheduleScreenTexts) {
                        draft = draft.copy(scheduleScreenTexts = it)
                    }
                    ListEditor("Trang chi tiết", draft.detailScreenTexts) {
                        draft = draft.copy(detailScreenTexts = it)
                    }
                    ListEditor("Nút đăng ký", draft.registerButtonTexts) {
                        draft = draft.copy(registerButtonTexts = it)
                    }
                    ListEditor("Không có ca", draft.noSlotTexts) {
                        draft = draft.copy(noSlotTexts = it)
                    }
                    ListEditor("Đăng ký thành công", draft.successTexts) {
                        draft = draft.copy(successTexts = it)
                    }
                    ListEditor("Ca đã đầy / bị nhận", draft.fullTexts) {
                        draft = draft.copy(fullTexts = it)
                    }
                    ListEditor("Lỗi mạng", draft.networkErrorTexts) {
                        draft = draft.copy(networkErrorTexts = it)
                    }
                    ListEditor("Yêu cầu giảm tốc", draft.refreshRateLimitTexts) {
                        draft = draft.copy(refreshRateLimitTexts = it)
                    }
                    ListEditor("Đang tải", draft.loadingTexts) {
                        draft = draft.copy(loadingTexts = it)
                    }
                    ListEditor("Dừng khẩn cấp (CAPTCHA/OTP)", draft.prohibitedTexts) {
                        draft = draft.copy(prohibitedTexts = it)
                    }
                    LongEditor("Chờ ổn định sau vuốt (ms)", draft.waitAfterSwipeMs) {
                        draft = draft.copy(waitAfterSwipeMs = it)
                    }
                    LongEditor("Thời gian vuốt làm mới (ms)", draft.refreshSwipeDurationMs) {
                        draft = draft.copy(refreshSwipeDurationMs = it)
                    }
                    LongEditor("Chờ sau khi mở ca (ms)", draft.waitAfterOpenSlotMs) {
                        draft = draft.copy(waitAfterOpenSlotMs = it)
                    }
                    LongEditor("Timeout kết quả đăng ký (ms)", draft.registrationTimeoutMs) {
                        draft = draft.copy(registrationTimeoutMs = it)
                    }
                    LongEditor("Cooldown cùng một ca (ms)", draft.shiftCooldownMs) {
                        draft = draft.copy(shiftCooldownMs = it)
                    }
                }
            }

            SectionCard("Chế độ ngân hàng & khôi phục") {
                Text(
                    "Chế độ ngân hàng dừng tool, ẩn nút nổi và tắt dịch vụ Trợ năng trước khi bạn chuyển khoản.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { showBankingDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Tắt tool và vào chế độ ngân hàng") }
                TextButton(
                    onClick = {
                        scope.launch {
                            AutomationController.stop()
                            repository.reset()
                            if (android.provider.Settings.canDrawOverlays(context)) {
                                FloatingOverlayService.show(context)
                            }
                            Toast.makeText(context, "Đã khôi phục mặc định", Toast.LENGTH_SHORT).show()
                            onBack()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Khôi phục toàn bộ mặc định",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onBack,
                    enabled = !saving,
                    modifier = Modifier.weight(1f)
                ) { Text("Hủy") }
                Button(
                    onClick = {
                        if (draft.targetPackage.isBlank()) {
                            Toast.makeText(context, "Package không được để trống", Toast.LENGTH_LONG).show()
                        } else {
                            saving = true
                            scope.launch {
                                try {
                                    AutomationController.updateBookingPreferences(context) { current ->
                                        mergeSettingsDraft(baseline, draft, current).normalized()
                                    }
                                    if (!draft.showOverlay) {
                                        FloatingOverlayService.hide(context)
                                    }
                                    withContext(Dispatchers.Main.immediate) {
                                        Toast.makeText(context, "Đã lưu cấu hình", Toast.LENGTH_SHORT).show()
                                        onBack()
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    withContext(Dispatchers.Main.immediate) {
                                        Toast.makeText(context, "Không thể lưu cấu hình", Toast.LENGTH_LONG).show()
                                    }
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !saving
                ) { Text(if (saving) "Đang lưu…" else "Lưu") }
            }
        }
    }

    if (showPicker) {
        PackagePicker(
            onDismiss = { showPicker = false },
            onSelected = {
                draft = draft.copy(targetPackage = it)
                showPicker = false
            }
        )
    }

    if (showBankingDialog) {
        AlertDialog(
            onDismissRequest = { showBankingDialog = false },
            title = { Text("Bật chế độ ngân hàng?") },
            text = {
                Text("Automation sẽ dừng, nút nổi biến mất và quyền Trợ năng của AutoDkCa sẽ được tắt.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showBankingDialog = false
                        AutomationController.enterBankingMode(context)
                        Toast.makeText(
                            context,
                            "Đã tắt tool, nút nổi và Trợ năng.",
                            Toast.LENGTH_LONG
                        ).show()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) { Text("Tắt và tiếp tục") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showBankingDialog = false }) { Text("Hủy") }
            }
        )
    }
}

@Composable
private fun ListEditor(label: String, values: List<String>, onChange: (List<String>) -> Unit) {
    OutlinedTextField(
        value = values.joinToString("\n"),
        onValueChange = { text -> onChange(text.split('\n')) },
        label = { Text(label) },
        supportingText = { Text("Mỗi dòng là một chuỗi") },
        minLines = 2,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun LongEditor(label: String, value: Long, onChange: (Long) -> Unit) {
    var input by rememberSaveable { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if ((input.toLongOrNull() ?: 0L) != value) input = value.toString()
    }
    OutlinedTextField(
        value = input,
        onValueChange = { text ->
            if (text.isEmpty() || text.toLongOrNull() != null) {
                input = text
                onChange(text.toLongOrNull() ?: 0L)
            }
        },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun IntEditor(label: String, value: Int, onChange: (Int) -> Unit) {
    var input by rememberSaveable { mutableStateOf(value.toString()) }
    LaunchedEffect(value) {
        if ((input.toIntOrNull() ?: 0) != value) input = value.toString()
    }
    OutlinedTextField(
        value = input,
        onValueChange = { text ->
            if (text.isEmpty() || text.toIntOrNull() != null) {
                input = text
                onChange(text.toIntOrNull() ?: 0)
            }
        },
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun PackagePicker(onDismiss: () -> Unit, onSelected: (String) -> Unit) {
    val context = LocalContext.current
    val apps = remember {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        context.packageManager.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .distinctBy { it.activityInfo.packageName }
            .sortedBy { it.loadLabel(context.packageManager).toString().lowercase() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Chọn ứng dụng mục tiêu") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                apps.forEach { app: ResolveInfo ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelected(app.activityInfo.packageName) }
                            .padding(vertical = 10.dp)
                    ) {
                        Text(app.loadLabel(context.packageManager).toString())
                        Text(
                            app.activityInfo.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Đóng") } }
    )
}
