package br.edu.pulseirasos.android.platform.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import br.edu.pulseirasos.android.domain.model.CoordinateRetentionPolicy
import br.edu.pulseirasos.android.domain.model.LocationOrigin
import br.edu.pulseirasos.android.domain.model.LocationProviderDisabledException
import br.edu.pulseirasos.android.domain.model.LocationRequestConfig
import br.edu.pulseirasos.android.domain.model.PhoneLocationAvailability
import br.edu.pulseirasos.android.domain.model.PhoneLocationProvider
import br.edu.pulseirasos.android.domain.model.PhoneLocationSample
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import kotlin.coroutines.resume

/**
 * Implementação Android real de `PhoneLocationProvider` (`Docs/Pulseira_SOS_Android_v1.2.md` §8.1–8.7).
 *
 * - Utiliza `FusedLocationProviderClient` (Google Play services) quando disponível no aparelho.
 * - Possui fallback automático para `LocationManager` nativo Android (`GPS_PROVIDER`,
 *   `NETWORK_PROVIDER` e `FUSED_PROVIDER` no Android 12+) caso o Google Play services esteja
 *   ausente ou falhe em tempo de execução.
 * - Nunca inicia coleta contínua por conta própria: a subscrição contínua ocorre exclusivamente via
 *   `SosLocationCoordinator` durante uma sessão SOS ativa e é cancelada imediatamente no encerramento.
 * - Disponibiliza `requestCurrentLocation()` para verificação pontual única sob demanda do usuário.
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
        return if (enabledPlatformProviders(lm).isNotEmpty() || isPlayServicesAvailable()) {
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
        val providers = candidateLastKnownProviders()
        val bestFallback = providers
            .mapNotNull { provider ->
                runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
            }
            .maxByOrNull { it.time }

        val mappedFallback = bestFallback?.toDomainSample(now) ?: return null
        return if (mappedFallback.isStale(maxAgeMs = maxAgeMs, referenceTime = now)) null else mappedFallback
    }

    /**
     * Solicita uma única posição real atual ao provedor do smartphone (sem captura contínua),
     * tentando primeiro o Google Play Services e recorrendo ao `LocationManager` em seguida.
     */
    @SuppressLint("MissingPermission")
    override suspend fun requestCurrentLocation(timeoutMs: Long): Result<PhoneLocationSample> {
        when (currentAvailability()) {
            PhoneLocationAvailability.PERMISSION_DENIED ->
                return Result.failure(SecurityException("Permita o acesso à localização"))
            PhoneLocationAvailability.PROVIDER_DISABLED ->
                return Result.failure(IllegalStateException("Ative a localização do celular"))
            PhoneLocationAvailability.UNAVAILABLE ->
                return Result.failure(IllegalStateException("Serviço de localização indisponível no aparelho"))
            PhoneLocationAvailability.AVAILABLE -> Unit
        }

        val sample = withTimeoutOrNull(timeoutMs) {
            if (isPlayServicesAvailable()) {
                val fusedCurrent = awaitFusedCurrentLocation(maxUpdateAgeMs = 30_000L)
                if (fusedCurrent != null && !fusedCurrent.isStale()) {
                    return@withTimeoutOrNull fusedCurrent
                }
            }
            awaitSinglePlatformFix()
        } ?: lastKnownLocation(CoordinateRetentionPolicy.MAX_FRESH_SAMPLE_AGE_MS)

        return if (sample != null) {
            Result.success(sample)
        } else {
            Result.failure(
                IllegalStateException(
                    "Ainda não foi possível obter sua localização. Verifique o sinal e tente novamente.",
                ),
            )
        }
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
                close(LocationProviderDisabledException("Ative a localização do celular"))
                return@callbackFlow
            }
            PhoneLocationAvailability.UNAVAILABLE -> {
                close(IllegalStateException("Serviço de localização indisponível"))
                return@callbackFlow
            }
            PhoneLocationAvailability.AVAILABLE -> Unit
        }

        val currentCts = CancellationTokenSource()
        var fallbackListener: LocationListener? = null
        val lm = locationManager

        fun checkRuntimeAvailabilityOrClose() {
            when (currentAvailability()) {
                PhoneLocationAvailability.PERMISSION_DENIED ->
                    close(SecurityException("Permissão de localização revogada durante SOS"))
                PhoneLocationAvailability.PROVIDER_DISABLED ->
                    close(LocationProviderDisabledException("GPS/localização do smartphone desativado durante SOS"))
                else -> Unit
            }
        }

        val modeReceiver = registerLocationStateReceiver {
            checkRuntimeAvailabilityOrClose()
        }

        val request = LocationRequest.Builder(preferredPriority(), config.intervalMs)
            .setMinUpdateIntervalMillis(config.minUpdateIntervalMs)
            .setWaitForAccurateLocation(false)
            .build()

        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val receivedAt = clock()
                for (loc in result.locations) {
                    val sample = loc.toDomainSample(receivedAt)
                    if (!sample.isStale(maxAgeMs = config.maxInitialAgeMs, referenceTime = receivedAt)) {
                        trySend(sample)
                    }
                }
            }

            override fun onLocationAvailability(availability: LocationAvailability) {
                if (!availability.isLocationAvailable) {
                    // Se o GPS continuar habilitado e com permissão, trata-se apenas de perda
                    // temporária de sinal (túnel/ambiente interno): mantém a subscrição ativa.
                    // Se o usuário desligou o GPS ou revogou a permissão, encerra o fluxo com erro tipado.
                    checkRuntimeAvailabilityOrClose()
                }
            }
        }

        fun activatePlatformFallback(reasonError: Throwable) {
            if (lm == null || fallbackListener != null) {
                close(reasonError)
                return
            }
            val listener = createPlatformLocationListener(
                maxInitialAgeMs = config.maxInitialAgeMs,
                onSample = { trySend(it) },
                onCheckAvailability = ::checkRuntimeAvailabilityOrClose,
            )
            val registered = registerPlatformListener(lm, config.intervalMs, listener)
            if (registered) {
                fallbackListener = listener
            } else {
                close(reasonError)
            }
        }

        try {
            // Solicita imediatamente um fix atual ativo para evitar espera em cold start
            val currentReq = CurrentLocationRequest.Builder()
                .setPriority(preferredPriority())
                .setMaxUpdateAgeMillis(60_000L)
                .build()
            fusedClient.getCurrentLocation(currentReq, currentCts.token)
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        val receivedAt = clock()
                        val sample = loc.toDomainSample(receivedAt)
                        if (!sample.isStale(maxAgeMs = config.maxInitialAgeMs, referenceTime = receivedAt)) {
                            trySend(sample)
                        }
                    }
                }

            fusedClient.requestLocationUpdates(request, callback, Looper.getMainLooper())
                .addOnFailureListener { err ->
                    activatePlatformFallback(err)
                }
        } catch (se: SecurityException) {
            unregisterLocationStateReceiver(modeReceiver)
            close(se)
            return@callbackFlow
        }

        awaitClose {
            unregisterLocationStateReceiver(modeReceiver)
            currentCts.cancel()
            runCatching { fusedClient.removeLocationUpdates(callback) }
            fallbackListener?.let { listener ->
                runCatching { lm?.removeUpdates(listener) }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun observeWithPlatformLocationManager(config: LocationRequestConfig): Flow<PhoneLocationSample> = callbackFlow {
        val lm = locationManager
        when (currentAvailability()) {
            PhoneLocationAvailability.PERMISSION_DENIED -> {
                close(SecurityException("Permissão de localização ausente"))
                return@callbackFlow
            }
            PhoneLocationAvailability.PROVIDER_DISABLED -> {
                close(LocationProviderDisabledException("Ative a localização do celular"))
                return@callbackFlow
            }
            PhoneLocationAvailability.UNAVAILABLE -> {
                close(IllegalStateException("Serviço de localização indisponível"))
                return@callbackFlow
            }
            PhoneLocationAvailability.AVAILABLE -> Unit
        }
        if (lm == null) {
            close(IllegalStateException("Serviço de localização indisponível"))
            return@callbackFlow
        }

        fun checkRuntimeAvailabilityOrClose() {
            when (currentAvailability()) {
                PhoneLocationAvailability.PERMISSION_DENIED ->
                    close(SecurityException("Permissão de localização revogada durante SOS"))
                PhoneLocationAvailability.PROVIDER_DISABLED ->
                    close(LocationProviderDisabledException("GPS/localização do smartphone desativado durante SOS"))
                else -> Unit
            }
        }

        val modeReceiver = registerLocationStateReceiver {
            checkRuntimeAvailabilityOrClose()
        }

        val listener = createPlatformLocationListener(
            maxInitialAgeMs = config.maxInitialAgeMs,
            onSample = { trySend(it) },
            onCheckAvailability = ::checkRuntimeAvailabilityOrClose,
        )

        val registered = registerPlatformListener(lm, config.intervalMs, listener)
        if (!registered) {
            unregisterLocationStateReceiver(modeReceiver)
            close(LocationProviderDisabledException("Nenhum provedor de localização ativado no aparelho"))
            return@callbackFlow
        }

        awaitClose {
            unregisterLocationStateReceiver(modeReceiver)
            runCatching { lm.removeUpdates(listener) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun awaitFusedCurrentLocation(maxUpdateAgeMs: Long): PhoneLocationSample? =
        suspendCancellableCoroutine { cont ->
            val cts = CancellationTokenSource()
            cont.invokeOnCancellation { cts.cancel() }
            try {
                val request = CurrentLocationRequest.Builder()
                    .setPriority(preferredPriority())
                    .setMaxUpdateAgeMillis(maxUpdateAgeMs)
                    .build()
                fusedClient.getCurrentLocation(request, cts.token)
                    .addOnSuccessListener { loc ->
                        if (cont.isActive) {
                            cont.resume(loc?.toDomainSample(clock()))
                        }
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            } catch (_: SecurityException) {
                if (cont.isActive) cont.resume(null)
            }
        }

    @SuppressLint("MissingPermission")
    private suspend fun awaitSinglePlatformFix(): PhoneLocationSample? =
        suspendCancellableCoroutine { cont ->
            val lm = locationManager
            if (lm == null) {
                cont.resume(null)
                return@suspendCancellableCoroutine
            }
            lateinit var listener: LocationListener
            listener = LocationListener { loc ->
                runCatching { lm.removeUpdates(listener) }
                if (cont.isActive) {
                    val sample = loc.toDomainSample(clock())
                    cont.resume(sample)
                }
            }
            cont.invokeOnCancellation {
                runCatching { lm.removeUpdates(listener) }
            }
            val registered = registerPlatformListener(lm, intervalMs = 1_000L, listener = listener)
            if (!registered && cont.isActive) {
                cont.resume(null)
            }
        }

    @SuppressLint("MissingPermission")
    private fun registerPlatformListener(
        lm: LocationManager,
        intervalMs: Long,
        listener: LocationListener,
    ): Boolean {
        val providers = enabledPlatformProviders(lm)
        var anyRegistered = false
        for (provider in providers) {
            try {
                lm.requestLocationUpdates(
                    provider,
                    intervalMs,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
                anyRegistered = true
            } catch (_: SecurityException) {
                // Ignora provedor específico que exija FINE quando apenas COARSE está disponível
            } catch (_: IllegalArgumentException) {
                // Ignora provedor ausente neste dispositivo
            }
        }
        return anyRegistered
    }

    private fun enabledPlatformProviders(lm: LocationManager): List<String> = buildList {
        if (hasFineLocationPermission() && runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
            add(LocationManager.GPS_PROVIDER)
        }
        if (runCatching { lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false)) {
            add(LocationManager.NETWORK_PROVIDER)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
        ) {
            add(LocationManager.FUSED_PROVIDER)
        }
    }

    private fun candidateLastKnownProviders(): List<String> = buildList {
        if (hasFineLocationPermission()) add(LocationManager.GPS_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(LocationManager.FUSED_PROVIDER)
        }
    }

    private fun preferredPriority(): Int = if (hasFineLocationPermission()) {
        Priority.PRIORITY_HIGH_ACCURACY
    } else {
        Priority.PRIORITY_BALANCED_POWER_ACCURACY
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
        val capturedInstant = if (time > 0L) Instant.ofEpochMilli(time) else receivedAt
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

    private fun createPlatformLocationListener(
        maxInitialAgeMs: Long,
        onSample: (PhoneLocationSample) -> Unit,
        onCheckAvailability: () -> Unit,
    ): LocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val receivedAt = clock()
            val sample = location.toDomainSample(receivedAt)
            if (!sample.isStale(maxAgeMs = maxInitialAgeMs, referenceTime = receivedAt)) {
                onSample(sample)
            }
        }

        override fun onProviderDisabled(provider: String) {
            onCheckAvailability()
        }

        override fun onProviderEnabled(provider: String) = Unit

        @Deprecated("Mantido por compatibilidade com versões anteriores do LocationListener")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    private fun registerLocationStateReceiver(onChanged: () -> Unit): BroadcastReceiver? {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                onChanged()
            }
        }
        val filter = IntentFilter().apply {
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        return runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiver
        }.getOrNull()
    }

    private fun unregisterLocationStateReceiver(receiver: BroadcastReceiver?) {
        if (receiver == null) return
        runCatching { appContext.unregisterReceiver(receiver) }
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
