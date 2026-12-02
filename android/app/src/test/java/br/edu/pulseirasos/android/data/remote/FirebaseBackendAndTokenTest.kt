package br.edu.pulseirasos.android.data.remote

import br.edu.pulseirasos.android.core.security.SosPrivateAccessTokenGenerator
import br.edu.pulseirasos.android.domain.model.AlertDeliveryState
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.EmergencySession
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import br.edu.pulseirasos.android.domain.model.PhoneLocationState
import br.edu.pulseirasos.android.domain.model.SosState
import br.edu.pulseirasos.android.domain.repository.AlertGatewayMode
import br.edu.pulseirasos.android.domain.repository.BackendCreateSessionRequest
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class FirebaseBackendAndTokenTest {

    private class FakeRealtimeSessionClient(
        override var isConfigured: Boolean = true,
        var ownerUid: String = "owner-uid-01",
    ) : FirebaseRealtimeSessionClient {
        var failNextCreate: Boolean = false
        val createdRecords = LinkedHashMap<String, Pair<RemoteSessionAuthMeta, RemoteSessionPayload>>()
        val publishedSamples = mutableListOf<Pair<String, RemoteLocationSamplePayload>>()
        val statusUpdates = mutableListOf<Pair<String, Map<String, Any>>>()

        override suspend fun ensureAuthenticatedOwnerUid(): Result<String> =
            if (isConfigured) Result.success(ownerUid) else Result.failure(IllegalStateException("Unconfigured"))

        override suspend fun createSessionRecord(
            accessToken: String,
            authMeta: RemoteSessionAuthMeta,
            session: RemoteSessionPayload,
        ): Result<Unit> {
            if (failNextCreate) {
                failNextCreate = false
                return Result.failure(IllegalStateException("Network error on create"))
            }
            createdRecords[accessToken] = authMeta to session
            return Result.success(Unit)
        }

        override suspend fun publishSampleAtomic(
            accessToken: String,
            sample: RemoteLocationSamplePayload,
            updatedAtEpochMs: Long,
            batteryPercentage: Int?,
        ): Result<Unit> {
            publishedSamples += accessToken to sample
            return Result.success(Unit)
        }

        override suspend fun updateSessionStatus(
            accessToken: String,
            fields: Map<String, Any>,
        ): Result<Unit> {
            statusUpdates += accessToken to fields
            return Result.success(Unit)
        }
    }

    @Test
    fun `SosPrivateAccessTokenGenerator produces unique 256-bit URL-safe tokens and fragment links`() {
        val generator = SosPrivateAccessTokenGenerator()
        val generated = (1..100).map { generator.generateToken() }.toSet()

        assertEquals(100, generated.size)
        generated.forEach { token ->
            assertEquals(43, token.length)
            assertTrue(SosPrivateAccessTokenGenerator.isValidToken(token))
            assertFalse(token.contains("+"))
            assertFalse(token.contains("/"))
            assertFalse(token.contains("="))
        }

        val sampleToken = generated.first()
        val link = generator.buildPrivateTrackingUrl("https://pulseira-sos.web.app/", sampleToken)
        assertEquals("https://pulseira-sos.web.app/#token=$sampleToken", link)
        assertEquals(sampleToken, SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl(link))
        assertEquals(
            sampleToken,
            SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl("https://pulseira-sos.web.app/?token=$sampleToken"),
        )

        assertFalse(SosPrivateAccessTokenGenerator.isValidToken("short-token"))
        assertNull(
            SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl("https://demo.local.invalid/#token=$sampleToken"),
        )
    }

    @Test
    fun `FirebaseEmergencyBackendRepository creates private session, throttles rapid stationary samples, rejects mock and revokes on close`() =
        runTest {
            var now = Instant.parse("2026-12-02T22:00:00Z")
            val client = FakeRealtimeSessionClient()
            val repo = FirebaseEmergencyBackendRepository(
                isDemoMode = false,
                portalBaseUrl = "https://pulseira-sos.web.app",
                remoteClient = client,
                throttleConfig = LocationPublishThrottleConfig(
                    minPublishIntervalMs = 3_000L,
                    forceHeartbeatIntervalMs = 10_000L,
                    minDisplacementMeters = 3.0,
                ),
                clock = { now },
            )

            assertTrue(repo.isRealBackendConfigured)
            assertEquals(AlertGatewayMode.FIREBASE_REALTIME, repo.gatewayMode)

            val createRes = repo.createEmergency(
                BackendCreateSessionRequest(
                    deviceId = "PULSEIRA-98D331F512AB",
                    eventId = "evt-001",
                    protocolVersion = 1,
                    deviceSequence = 1L,
                    contactId = "contact-1",
                    deviceName = "HC-06 Principal",
                    batteryPercentage = 91,
                ),
            )
            assertTrue(createRes.isSuccess)
            val created = createRes.getOrThrow()
            assertEquals("sos-evt-001", created.emergencyId)
            assertFalse(created.isSimulatedDemo)
            val token = SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl(created.trackingUrl)
            assertNotNull(token)
            assertEquals(1, client.createdRecords.size)
            val (authMeta, sessionPayload) = client.createdRecords[token!!]!!
            assertEquals("owner-uid-01", authMeta.ownerId)
            assertEquals("PULSEIRA-98D331F512AB", sessionPayload.deviceId)
            assertEquals("ACTIVE", sessionPayload.status)
            assertFalse(sessionPayload.revoked)

            // 1ª amostra real: enviada imediatamente sem atraso
            val s1 = PhoneLocationSample(
                latitude = -23.550520,
                longitude = -46.633308,
                accuracyMeters = 8.0f,
                capturedAt = now.minusMillis(500),
                receivedAt = now,
                provider = "fused",
                isMock = false,
                sequence = 1L,
                sessionEventId = "evt-001",
            )
            assertTrue(repo.publishLocation(created.emergencyId, s1).isSuccess)
            assertEquals(1, client.publishedSamples.size)
            assertEquals("PHONE", client.publishedSamples.single().second.origin)
            assertFalse(client.publishedSamples.single().second.isMock)

            // 2ª amostra apenas 1s depois no mesmo lugar -> filtrada pelo throttling (sem saturar rede)
            now = now.plusSeconds(1)
            val s2 = s1.copy(capturedAt = now.minusMillis(200), receivedAt = now, sequence = 2L)
            assertTrue(repo.publishLocation(created.emergencyId, s2).isSuccess)
            assertEquals(1, client.publishedSamples.size)

            // 3ª amostra 5s depois com deslocamento real (~60m) -> publicada imediatamente
            now = now.plusSeconds(4)
            val s3 = s1.copy(
                latitude = -23.551050,
                longitude = -46.633308,
                capturedAt = now.minusMillis(300),
                receivedAt = now,
                sequence = 3L,
            )
            assertTrue(repo.publishLocation(created.emergencyId, s3).isSuccess)
            assertEquals(2, client.publishedSamples.size)
            assertEquals(3L, client.publishedSamples.last().second.sequence)

            // Amostra simulada (isMock=true) é bloqueada no modo real
            now = now.plusSeconds(5)
            val mockSample = s3.copy(receivedAt = now, capturedAt = now, isMock = true, sequence = 4L)
            assertTrue(repo.publishLocation(created.emergencyId, mockSample).isFailure)
            assertEquals(2, client.publishedSamples.size)

            // Encerramento do SOS revoga link imediatamente e aplica retenção fixa de 96h
            now = now.plusSeconds(10)
            assertTrue(repo.requestCloseEmergency(created.emergencyId).isSuccess)
            val closeUpdate = client.statusUpdates.last().second
            assertEquals("CLOSED", closeUpdate["status"])
            assertEquals(true, closeUpdate["revoked"])
            assertEquals("INACTIVE_OUTSIDE_SOS", closeUpdate["phoneLocationState"])
            assertEquals(
                now.toEpochMilli() + CoordinateRetentionPolicy.FIXED_RETENTION_MS,
                closeUpdate["coordinateRetentionUntil"],
            )

            // Novas coordenadas após encerramento são rejeitadas
            now = now.plusSeconds(5)
            val lateSample = s3.copy(receivedAt = now, capturedAt = now, sequence = 5L)
            assertTrue(repo.publishLocation(created.emergencyId, lateSample).isFailure)
            assertEquals(2, client.publishedSamples.size)
        }

    @Test
    fun `offline start prepares token link locally and bootstraps remote session seamlessly when network returns`() =
        runTest {
            var now = Instant.parse("2026-12-02T22:10:00Z")
            val client = FakeRealtimeSessionClient()
            val repo = FirebaseEmergencyBackendRepository(
                isDemoMode = false,
                portalBaseUrl = "https://pulseira-sos.web.app",
                remoteClient = client,
                clock = { now },
            )

            val preparedUrl = repo.prepareLocalSessionTrackingUrl(
                eventId = "evt-offline-1",
                deviceId = "PULSEIRA-OFFLINE",
                deviceName = "Pulseira SOS",
                batteryPercentage = 77,
            )
            assertNotNull(preparedUrl)
            val preparedToken = SosPrivateAccessTokenGenerator.extractTokenFromTrackingUrl(preparedUrl)
            assertNotNull(preparedToken)
            assertTrue(client.createdRecords.isEmpty())

            // Quando a internet retorna durante o SOS ativo, publishLocation cria a sessão usando o mesmo token!
            now = now.plusSeconds(30)
            val sample = PhoneLocationSample(
                latitude = -23.550520,
                longitude = -46.633308,
                accuracyMeters = 6.0f,
                capturedAt = now.minusMillis(400),
                receivedAt = now,
                provider = "gps",
                isMock = false,
                sequence = 1L,
                sessionEventId = "evt-offline-1",
            )
            assertTrue(repo.publishLocation("local-session-evt-offline-1", sample).isSuccess)
            assertTrue(client.createdRecords.containsKey(preparedToken))
            assertEquals(1, client.publishedSamples.size)
            assertEquals(preparedToken, client.publishedSamples.single().first)
        }

    @Test
    fun `demo mode never calls remote Firebase client`() = runTest {
        val client = FakeRealtimeSessionClient()
        val demoRepo = FirebaseEmergencyBackendRepository(
            isDemoMode = true,
            portalBaseUrl = "DEMO_MOCK_LOCAL",
            remoteClient = client,
        )

        assertFalse(demoRepo.isRealBackendConfigured)
        assertEquals(AlertGatewayMode.DEMO_MOCK, demoRepo.gatewayMode)

        val res = demoRepo.createEmergency(
            BackendCreateSessionRequest(
                deviceId = "DEMO-WRIST-001",
                eventId = "evt-demo",
                protocolVersion = 1,
                deviceSequence = 1L,
                contactId = "c-1",
            ),
        ).getOrThrow()
        assertTrue(res.isSimulatedDemo)
        assertTrue(client.createdRecords.isEmpty())

        val recovered = EmergencySession(
            emergencyId = res.emergencyId,
            eventId = "evt-demo",
            startedAt = Instant.now(),
            endedAt = null,
            sessionState = SosState.TRACKING,
            phoneLocationState = PhoneLocationState.VALID,
            alertState = AlertDeliveryState.ALERT_PENDING,
            trackingUrl = res.trackingUrl,
            lastLocationSequence = 1L,
            lastPhoneLocationState = PhoneLocationState.VALID,
            expiresAt = Instant.now().plusSeconds(3600),
            isSimulatedDemo = true,
        )
        demoRepo.restoreActiveSessionContext(recovered, "DEMO-WRIST-001")
        assertTrue(client.createdRecords.isEmpty())
        assertTrue(client.statusUpdates.isEmpty())
    }
}
