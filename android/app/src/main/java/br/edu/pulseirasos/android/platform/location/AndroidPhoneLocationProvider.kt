package br.edu.pulseirasos.android.platform.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationRequestConfig
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.Instant
import kotlin.coroutines.resume

/**
 * Implementação Android real de `PhoneLocationProvider` (`Docs/Pulseira_SOS_Android_v1.2.md` §8.1–8.7).
 *
 * - Utiliza `FusedLocationProviderClient` (Google Play services) quando disponível no aparelho.
 * - Possui fallback automático tecnicamente justificado para `LocationManager` nativo Android
 *   (`GPS_PROVIDER` / `NETWORK_PROVIDER`) quando o Google Play services está indisponível.
 * - Nunca inicia coleta por conta própria; a subscrição ocorre exclusivamente via `SosLocationCoordinator`
 *   durante uma sessão SOS ativa e é cancelada no `awaitClose` assim que a sessão encerra.
 */
class AndroidPhoneLocationProvider(
    context: Context,
    private val clock: () -> Instant = { Instant.now() },
) : PhoneLocationProvider {

    private val appContext: Context = context.applicationContext
    private val locationManager: LocationManager? =
        appContext.getSystemService(LocationManager::class.java)
    private val fusedClient: FusedLocationProviderClient by lazy {
        LocationServices.getFusedLocationProviderClient(appContext)
    }

    override fun currentAvailability(): PhoneLocationAvailability {
        if (!hasAnyLocationPermission()) {
            return PhoneLocationAvailability.PERMISSION_DENIED
        }
        val lm = locationManager ?: return PhoneLocationAvailability.UNAVAILABLE
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            return PhoneLocationAvailability.PROVIDER_DISABLED
        }
        val hasGpsOrNetwork = runCatching {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
        return if (hasGpsOrNetwork || isPlayServicesAvailable()) {
            PhoneLocationAvailability.AVAILABLE
        } else {
            PhoneLocationAvailability.PROVIDER_DISABLED
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun lastKnownLocation(maxAgeMs: Long): PhoneLocationSample? {
        if (currentAvailability() != PhoneLocationAvailability.AVAILABLE) return null
        val now = clock()

        if (isPlayServicesAvailable()) {
            val fusedLoc = awaitFusedLastLocation()
            val mapped = fusedLoc?.toDomainSample(now)
            if (mapped != null && !mapped.isStale(maxAgeMs = maxAgeMs, referenceTime = now)) {
                return mapped
            }
        }

        val lm = locationManager ?: return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        val bestFallback = providers
            .mapNotNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }
            .maxByOrNull { it.time }

        val mappedFallback = bestFallback?.toDomainSample(now) ?: return null
        return if (mappedFallback.isStale(maxAgeMs = maxAgeMs, referenceTime = now)) null else mappedFallback
    }

    override fun observeLocation(config: LocationRequestConfig): Flow<PhoneLocationSample> {
        return if (isPlayServicesAvailable()) {
            observeWithFusedProvider(config)
        } else {
            observeWithPlatformLocationManager(config)
        }
    }

    @SuppressLint("MissingPermission")
    private fun observeWithFusedProvider(config: LocationRequestConfig): Flow<PhoneLocationSample> = callbackFlow {
        when (currentAvailability()) {
            PhoneLocationAvailability.PERMISSION_DENIED -> {
                close(SecurityException("Permissão de localização ausente"))
                return@callbackFlow
            }
            PhoneLocationAvailability.PROVIDER_DISABLED -> {
                close(IllegalStateException("Provedor de localização desativado"))
                return@callbackFlow
            }
            PhoneLocationAvailability.UNAVAILABLE -> {
                close(IllegalStateException("Serviço de localização indisponível"))
                return@callbackFlow
            }
            PhoneLocationAvailability.AVAILABLE -> Unit
        }

        val priority = if (hasFineLocationPermission()) {
            Priority.PRIORITY_HIGH_ACCURACY
        } else {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }

        val request = LocationRequest.Builder(priority, config.intervalMs)
            .setMinUpdateIntervalMillis(config.minUpdateIntervalMs)
            .setWaitForAccurateLocation(false)
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val receivedAt = clock()
                for (loc in result.locations) {
                    trySend(loc.toDomainSample(receivedAt))
                }
            }
        }

        try {
            fusedClient.requestLocationUpdates(request, callback, Looper.getMainLooper())
                .addOnFailureListener { err ->
                    close(err)
                }
        } catch (se: SecurityException) {
            close(se)
            return@callbackFlow
        }

        awaitClose {
            runCatching { fusedClient.removeLocationUpdates(callback) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun observeWithPlatformLocationManager(config: LocationRequestConfig): Flow<PhoneLocationSample> = callbackFlow {
        val lm = locationManager
        if (lm == null || currentAvailability() != PhoneLocationAvailability.AVAILABLE) {
            close(IllegalStateException("LocationManager indisponível ou sem permissão"))
            return@callbackFlow
        }

        val listener = LocationListener { location ->
            trySend(location.toDomainSample(clock()))
        }

        val registeredProviders = mutableListOf<String>()
        try {
            if (hasFineLocationPermission() && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    config.intervalMs,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
                registeredProviders += LocationManager.GPS_PROVIDER
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    config.intervalMs,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
                registeredProviders += LocationManager.NETWORK_PROVIDER
            }
            if (registeredProviders.isEmpty()) {
                close(IllegalStateException("Nenhum provedor LocationManager habilitado"))
                return@callbackFlow
            }
        } catch (se: SecurityException) {
            close(se)
            return@callbackFlow
        }

        awaitClose {
            runCatching { lm.removeUpdates(listener) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun awaitFusedLastLocation(): Location? = suspendCancellableCoroutine { cont ->
        try {
            fusedClient.lastLocation
                .addOnSuccessListener { loc ->
                    if (cont.isActive) cont.resume(loc)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(null)
                }
        } catch (_: SecurityException) {
            if (cont.isActive) cont.resume(null)
        }
    }

    private fun Location.toDomainSample(receivedAt: Instant): PhoneLocationSample {
        val mocked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isMock
        } else {
            @Suppress("DEPRECATION")
            isFromMockProvider
        }
        val capturedInstant = if (time > 0L) Instant.ofEpochMilli(time) else Instant.EPOCH
        return PhoneLocationSample(
            latitude = latitude,
            longitude = longitude,
            accuracyMeters = if (hasAccuracy() && accuracy > 0f) accuracy else null,
            capturedAt = capturedInstant,
            receivedAt = receivedAt,
            provider = provider ?: "android",
            isMock = mocked,
            origin = LocationOrigin.PHONE,
        )
    }

    private fun isPlayServicesAvailable(): Boolean = runCatching {
        GoogleApiAvailabilityLight.getInstance()
            .isGooglePlayServicesAvailable(appContext) == ConnectionResult.SUCCESS
    }.getOrDefault(false)

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

    private fun hasAnyLocationPermission(): Boolean =
        hasFineLocationPermission() ||
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
}
