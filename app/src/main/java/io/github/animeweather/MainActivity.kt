package io.github.animeweather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.animeweather.data.OutfitState
import io.github.animeweather.data.WeatherRepository
import io.github.animeweather.widget.WeatherWidget
import io.github.animeweather.work.WeatherSyncWorker
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WeatherSyncWorker.schedule(applicationContext)
        setContent {
            val colors = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) { WeatherScreen() }
            }
        }
    }
}

@Composable
private fun WeatherScreen() {
    val context = LocalContext.current
    val repository = remember { WeatherRepository.getInstance(context) }
    val snapshot by repository.snapshot.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun refresh() {
        if (loading) return
        loading = true
        message = null
        scope.launch {
            val location = currentLocation(context)
            if (location == null) {
                message = "No se obtuvo la ubicación. Actívala e inténtalo de nuevo."
            } else {
                val name = placeName(context, location)
                repository.refresh(location.latitude, location.longitude, name)
                    .onSuccess { WeatherWidget().updateAll(context) }
                    .onFailure { message = "No se pudo consultar el clima. Revisa tu conexión." }
            }
            loading = false
        }
    }

    val permission = Manifest.permission.ACCESS_COARSE_LOCATION
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) refresh()
        else message = "Sin permiso de ubicación. Puedes concederlo en los ajustes de la app."
    }
    fun requestOrRefresh() {
        val granted = ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) refresh() else launcher.launch(permission)
    }
    LaunchedEffect(Unit) { requestOrRefresh() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        snapshot?.let { weather ->
            val (male, female) = charactersFor(weather.outfitState)
            Text(weather.locationName, style = MaterialTheme.typography.titleLarge)
            Text(
                "${weather.temperatureC.roundToInt()} °C",
                style = MaterialTheme.typography.displayLarge
            )
            Text("Sensación térmica ${weather.apparentTemperatureC.roundToInt()} °C")
            Text(weather.condition.label)
            Row(Modifier.fillMaxWidth().height(320.dp)) {
                Image(
                    painterResource(male), "Personaje masculino",
                    Modifier.weight(1f).height(320.dp)
                )
                Image(
                    painterResource(female), "Personaje femenino",
                    Modifier.weight(1f).height(320.dp)
                )
            }
        }
        if (loading) CircularProgressIndicator()
        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(onClick = { requestOrRefresh() }, enabled = !loading) { Text("Actualizar") }
        Text("Datos: Open-Meteo.com (CC BY 4.0)", style = MaterialTheme.typography.labelSmall)
    }
}

@SuppressLint("MissingPermission")
private suspend fun currentLocation(context: Context): Location? {
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val candidates = buildList {
        if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }
    val provider = candidates.firstOrNull {
        it in manager.allProviders && manager.isProviderEnabled(it)
    } ?: return null

    val fresh = withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine<Location?> { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(
                manager, provider, signal, ContextCompat.getMainExecutor(context)
            ) { location -> if (continuation.isActive) continuation.resume(location) }
        }
    }
    return fresh ?: manager.getLastKnownLocation(provider)
}

@Suppress("DEPRECATION")
private suspend fun placeName(context: Context, location: Location): String =
    withContext(Dispatchers.IO) {
        runCatching {
            Geocoder(context, Locale.getDefault())
                .getFromLocation(location.latitude, location.longitude, 1)
                ?.firstOrNull()
                ?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
        }.getOrNull() ?: "Mi ubicación"
    }

/** Usa los avatares; cambia a char_* cuando tengas las ilustraciones de cuerpo entero. */
private fun charactersFor(state: OutfitState): Pair<Int, Int> = when (state) {
    OutfitState.STORM -> R.drawable.avatar_m_storm to R.drawable.avatar_f_storm
    OutfitState.SNOW -> R.drawable.avatar_m_snow to R.drawable.avatar_f_snow
    OutfitState.RAIN_COLD -> R.drawable.avatar_m_rain_cold to R.drawable.avatar_f_rain_cold
    OutfitState.RAIN_WARM -> R.drawable.avatar_m_rain_warm to R.drawable.avatar_f_rain_warm
    OutfitState.WINDY_COLD -> R.drawable.avatar_m_windy_cold to R.drawable.avatar_f_windy_cold
    OutfitState.WINDY_WARM -> R.drawable.avatar_m_windy_warm to R.drawable.avatar_f_windy_warm
    OutfitState.HOT -> R.drawable.avatar_m_hot to R.drawable.avatar_f_hot
    OutfitState.MILD -> R.drawable.avatar_m_mild to R.drawable.avatar_f_mild
    OutfitState.COOL -> R.drawable.avatar_m_cool to R.drawable.avatar_f_cool
    OutfitState.COLD -> R.drawable.avatar_m_cold to R.drawable.avatar_f_cold
}
