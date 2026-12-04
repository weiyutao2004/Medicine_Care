package com.medicinecare.app

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent

@Suppress("DEPRECATION")
internal fun lockIntent(context: Context): Intent? =
    context.getSystemService(KeyguardManager::class.java)
        .createConfirmDeviceCredentialIntent("设置管理员口令", "请验证手机锁屏密码、图案或 PIN")
