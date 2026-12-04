package com.medicinecare.app

import android.app.Application
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeFalse
import org.junit.Test

class AdminAuthorizationTest {
    @Test
    fun authenticatedSessionGuardsWritesEvenWithoutTheUi() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val application = runner.targetContext.applicationContext as Application
        val prefs = application.getSharedPreferences("administrator", Context.MODE_PRIVATE)
        assumeFalse(AdminAccess(application).configured)
        val store = CareStore.get(application)
        val initial = store.load()
        val chosenSize = if (initial.textSize == TextSize.STANDARD) TextSize.LARGE else TextSize.STANDARD
        lateinit var model: CareViewModel
        runner.runOnMainSync { model = CareViewModel(application) }
        try {
            runner.runOnMainSync { model.saveAdmin("字号测试", { it.copy(textSize = chosenSize) }) }
            withTimeout(10_000) { while (model.error == null) delay(100) }
            assertEquals(initial.textSize, store.load().textSize)

            runner.runOnMainSync {
                model.clearError()
                model.sheet = Sheet.AdminLogin
                model.enterAdmin("verification-492", "verification-492", true)
            }
            val enrolled = withTimeoutOrNull(45_000) {
                while (!model.isAdmin && model.authError == null) delay(100)
                model.isAdmin
            }
            check(enrolled == true) { model.authError ?: "Administrator initialization timed out" }
            runner.runOnMainSync { model.saveAdmin("字号测试", { it.copy(textSize = chosenSize) }) }
            withTimeout(10_000) { while (store.state.value?.textSize != chosenSize) delay(100) }

            runner.runOnMainSync {
                model.exitAdmin()
                model.sheet = Sheet.AdminLogin
                model.enterAdmin("wrong-secret", null, true)
            }
            val rejected = withTimeoutOrNull(45_000) {
                while (model.authError == null) delay(100)
                true
            }
            check(rejected == true) { "Passcode rejection timed out" }
            assertFalse(model.isAdmin)
            assertEquals("管理员口令不正确。", model.authError)
            runner.runOnMainSync { model.saveAdmin("字号测试", { it.copy(textSize = initial.textSize) }) }
            withTimeout(10_000) { while (model.error == null) delay(100) }
            assertEquals(chosenSize, store.load().textSize)
        } finally {
            store.update { current -> current.copy(textSize = initial.textSize, managementChanges = initial.managementChanges) }
            prefs.edit().clear().apply()
        }
        Unit
    }
}
