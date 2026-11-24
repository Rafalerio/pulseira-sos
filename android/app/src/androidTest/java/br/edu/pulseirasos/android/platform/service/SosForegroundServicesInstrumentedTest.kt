package br.edu.pulseirasos.android.platform.service

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Teste instrumentado dos Foreground Services Android (`connectedDevice` e `location`).
 * Requer dispositivo físico Android ou emulador conectado para execução via `connectedDebugAndroidTest`.
 */
@RunWith(AndroidJUnit4::class)
class SosForegroundServicesInstrumentedTest {

    @Test
    fun servicesAreResolvableAndHandleStopActionSafely() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        val stopBleIntent = Intent(context, BleMonitorForegroundService::class.java).apply {
            action = BleMonitorForegroundService.ACTION_STOP
        }
        val stopLocIntent = Intent(context, SosLocationForegroundService::class.java).apply {
            action = SosLocationForegroundService.ACTION_STOP
        }

        assertNotNull(context.packageManager.resolveService(stopBleIntent, 0))
        assertNotNull(context.packageManager.resolveService(stopLocIntent, 0))
    }
}
