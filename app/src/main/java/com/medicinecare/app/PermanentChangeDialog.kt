package com.medicinecare.app

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.LocalDateTime

@Composable
internal fun PermanentChangeDialog(
    model: CareViewModel,
    title: String,
    summary: String,
    close: () -> Unit,
    confirmLabel: String = "确认删除",
    completed: () -> Unit = close,
    operation: suspend (authorize: () -> Unit) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    CareDialog(
        title, { if (!busy) close() },
        confirmLabel = confirmLabel,
        confirmEnabled = !busy && password.isNotBlank(),
        error = error,
        confirm = {
            val input = password
            password = ""
            error = null
            busy = true
            scope.launch {
                try {
                    model.confirmPermanentAction(input, operation)
                    completed()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (invalid: IllegalArgumentException) {
                    error = invalid.message ?: "操作未完成，请检查后重试。"
                } catch (_: Exception) {
                    error = "操作未完成，请检查文件、权限或网络后重试。"
                } finally {
                    busy = false
                }
            }
        },
    ) {
        Body(summary)
        Body("此操作无法撤销，请再次输入管理员口令。")
        OutlinedTextField(
            password, { if (it.length <= 64) password = it }, Modifier.fillMaxWidth().testTag("permanent-action-password"),
            label = { Text("管理员口令") }, enabled = !busy, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun PermanentChangeButton(
    model: CareViewModel,
    label: String,
    title: String,
    summary: String,
    audit: String = title,
    completed: () -> Unit = {},
    transform: (CareState) -> CareState,
) {
    var visible by remember { mutableStateOf(false) }
    TextButton(onClick = { visible = true }) { Text(label) }
    if (visible) {
        PermanentChangeDialog(model, title, summary, close = { visible = false }, completed = {
            visible = false
            completed()
        }) { authorize -> model.applyPermanentChange(authorize, audit, transform) }
    }
}

@Composable
internal fun PermanentRecordButton(
    model: CareViewModel,
    target: LogTarget,
    label: String,
    title: String,
    completed: () -> Unit = {},
) {
    val selection = setOf(target)
    PermanentChangeButton(model, label, title, logRemovalSummary(selection), completed = completed) {
        it.removeLogRecords(selection, LocalDateTime.now())
    }
}
