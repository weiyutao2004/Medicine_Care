package com.medicinecare.app

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Suppress("DEPRECATION")
internal fun lockIntent(context: Context): Intent? =
    context.getSystemService(KeyguardManager::class.java)
        .createConfirmDeviceCredentialIntent("解锁用药管家", "使用手机的锁屏密码、图案或 PIN")

@Composable
internal fun DeviceUnlockScreen(onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val credential = context.getSystemService(KeyguardManager::class.java)
    val auth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) onUnlocked()
    }
    Column(
        Modifier.fillMaxSize().background(paper).safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PageHeader("用药管家")
        if (credential.isDeviceSecure) {
            Button(onClick = { lockIntent(context)?.let(auth::launch) }) { Text("使用设备密码解锁") }
        } else {
            Body("请在手机设置中恢复锁屏密码，再打开应用。")
        }
    }
}
