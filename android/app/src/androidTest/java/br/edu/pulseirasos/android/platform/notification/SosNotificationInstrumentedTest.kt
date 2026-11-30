package br.edu.pulseirasos.android.platform.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.edu.pulseirasos.android.core.notification.NotificationPostOutcome
import br.edu.pulseirasos.android.core.notification.SosNotificationMode
import br.edu.pulseirasos.android.platform.EmergencyChannelState
import br.edu.pulseirasos.android.platform.NotificationChannelsConfig
import br.edu.pulseirasos.android.platform.PermissionStatusProvider
import br.edu.pulseirasos.android.platform.service.SosLocationForegroundService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Validação instrumentada em dispositivo/emulador Android real para:
 * - registro e leitura do canal `CHANNEL_EMERGENCY`;
 * - publicação e remoção imediata da notificação `DEMO / MOCK` na barra e tela bloqueada;
 * - publicação e remoção da notificação de SOS degradado;
 * - bloqueio de `SosLocationForegroundService` fora de sessão SOS ativa.
 */
@RunWith(AndroidJUnit4::class)
class SosNotificationInstrumentedTest {

    private lateinit var context: Context
    private lateinit var manager: NotificationManager
    private lateinit var controller: AndroidSosNotificationController

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = context.getSystemService(NotificationManager::class.java)!!
        NotificationChannelsConfig.registerAll(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        }
        controller = AndroidSosNotificationController(
            context = context,
            permissionStatusProvider = PermissionStatusProvider(context),
        )
        controller.clearAllSosNotifications()
    }

    @After
    fun tearDown() {
        controller.clearAllSosNotifications()
    }

    @Test
    fun emergencyChannelIsRegisteredWithFixedIdAndDetectedByPermissionStatusProvider() {
        val channel = manager.getNotificationChannel(NotificationChannelsConfig.CHANNEL_EMERGENCY)
        assertNotNull(channel)
        assertEquals("pulseira_sos_emergency", channel?.id)

        val permSnap = PermissionStatusProvider(context).currentSnapshot()
        assertTrue(permSnap.isEmergencyChannelEnabled)
        assertTrue(
            permSnap.emergencyChannelState == EmergencyChannelState.ENABLED_HIGH ||
                permSnap.emergencyChannelState == EmergencyChannelState.ENABLED_DOWNGRADED,
        )
    }

    @Test
    fun demoNotificationAppearsWithSanitizedPrivateVisibilityAndClearsOnSessionClose() {
        val beforeIds = manager.activeNotifications.map { it.id }.toSet()
        assertFalse(beforeIds.contains(AndroidSosNotificationController.NOTIFICATION_ID_SOS_DEMO))
        assertFalse(beforeIds.contains(AndroidSosNotificationController.NOTIFICATION_ID_SOS_LOCATION))

        val outcome = controller.showDemoSosNotification(
            emergencyId = "demo-session-inst-1",
            hasSimulatedSample = true,
        )
        assertTrue(outcome is NotificationPostOutcome.Posted)
        assertEquals(SosNotificationMode.DEMO_SIMULATED_ACTIVE, controller.snapshot.value.mode)

        val activeDemo = manager.activeNotifications.firstOrNull {
            it.id == AndroidSosNotificationController.NOTIFICATION_ID_SOS_DEMO
        }
        assertNotNull("Notificação DEMO / MOCK deve estar visível em activeNotifications", activeDemo)
        val notification = activeDemo!!.notification
        assertEquals(NotificationChannelsConfig.CHANNEL_EMERGENCY, notification.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue(title.contains("DEMO / MOCK"))
        assertFalse(text.contains("-23."))
        assertNotNull(notification.publicVersion)

        // Encerramento remove imediatamente todas as notificações SOS
        controller.clearAllSosNotifications()
        assertEquals(SosNotificationMode.NONE, controller.snapshot.value.mode)
        val remainingSosIds = manager.activeNotifications.map { it.id }.filter {
            it == AndroidSosNotificationController.NOTIFICATION_ID_SOS_DEMO ||
                it == AndroidSosNotificationController.NOTIFICATION_ID_SOS_LOCATION ||
                it == AndroidSosNotificationController.NOTIFICATION_ID_SOS_DEGRADED
        }
        assertTrue(remainingSosIds.isEmpty())
    }

    @Test
    fun degradedNotificationAppearsWhenTriggeredAndClearsCleanly() {
        val outcome = controller.showDegradedSosNotification(
            emergencyId = "em-degraded-inst-1",
            sanitizedReason = "GPS desativado",
            isSimulatedDemo = false,
        )
        assertTrue(outcome is NotificationPostOutcome.Posted)
        assertEquals(SosNotificationMode.REAL_DEGRADED_NO_LOCATION, controller.snapshot.value.mode)

        val activeDegraded = manager.activeNotifications.firstOrNull {
            it.id == AndroidSosNotificationController.NOTIFICATION_ID_SOS_DEGRADED
        }
        assertNotNull(activeDegraded)
        val title = activeDegraded!!.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        assertTrue(title.contains("Localização Indisponível"))

        controller.clearAllSosNotifications()
        assertFalse(
            manager.activeNotifications.any {
                it.id == AndroidSosNotificationController.NOTIFICATION_ID_SOS_DEGRADED
            },
        )
    }

    @Test
    fun locationForegroundServiceDoesNotStayActiveWithoutActiveEmergency() {
        val intent = Intent(context, SosLocationForegroundService::class.java).apply {
            action = SosLocationForegroundService.ACTION_STOP
        }
        context.startService(intent)
        assertFalse(
            manager.activeNotifications.any {
                it.id == AndroidSosNotificationController.NOTIFICATION_ID_SOS_LOCATION
            },
        )
    }
}
