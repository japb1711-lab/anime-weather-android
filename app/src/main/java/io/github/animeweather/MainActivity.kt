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
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.glance.appwidget.updateAll
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.animeweather.data.OutfitResolver
import io.github.animeweather.data.OutfitState
import io.github.animeweather.data.WeatherCondition
import io.github.animeweather.data.WeatherRepository
import io.github.animeweather.data.WeatherSnapshot
import io.github.animeweather.data.skyColors
import io.github.animeweather.widget.WeatherWidget
import io.github.animeweather.work.WeatherSyncWorker
import java.util.Date
import kotlinx.coroutines.delay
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
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        WeatherSyncWorker.schedule(applicationContext)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { WeatherScreen() }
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

    val (top, bottom) = skyColors(snapshot?.condition, snapshot?.isDay ?: true)

    Surface(color = Color.Transparent, contentColor = Color.White) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(top), Color(bottom))))
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    snapshot?.locationName ?: "Anime Weather",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalIconButton(
                    onClick = { requestOrRefresh() },
                    enabled = !loading,
                    modifier = Modifier.semantics { contentDescription = "Actualizar clima" }
                ) {
                    if (loading) CircularProgressIndicator(Modifier.width(20.dp).height(20.dp))
                    else Text("↻", fontSize = 24.sp)
                }
            }
            message?.let {
                GlassCard(Modifier.fillMaxWidth()) { Text(it, Modifier.padding(12.dp)) }
            }
            snapshot?.let { WeatherContent(it) }
            Text("Datos: Open-Meteo.com (CC BY 4.0)", style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun WeatherContent(weather: WeatherSnapshot) {
    val context = LocalContext.current
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000)
        }
    }
    val outfit = weather.outfitAt(now)
    val (male, female) = charactersFor(outfit)

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${weather.temperatureC.roundToInt()}°", fontSize = 88.sp, fontWeight = FontWeight.Light)
        Text(weather.condition.label, style = MaterialTheme.typography.titleMedium)
        GlassCard {
            Text(
                "Sensación térmica ${weather.apparentTemperatureC.roundToInt()} °C",
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                fontWeight = FontWeight.Bold
            )
        }
    }

    Column {
        Row(Modifier.fillMaxWidth().height(240.dp)) {
            Image(painterResource(male), "Personaje masculino", Modifier.weight(1f).height(240.dp))
            Image(painterResource(female), "Personaje femenino", Modifier.weight(1f).height(240.dp))
        }
        Surface(
            color = Color(0xE6161329),
            contentColor = Color.White,
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(2.dp, Color(0xFFF8BBD0)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Dúo del clima", color = Color(0xFFF8BBD0), fontWeight = FontWeight.Bold)
                Text(commentFor(outfit, weather.condition, weather.localHour(now)))
            }
        }
    }

    if (weather.hourly.isNotEmpty()) {
        LazyRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(weather.hourly) { hour ->
                GlassCard {
                    Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(hour.time.takeLast(5))
                        Text(emojiFor(hour.weatherCode, hour.isDay), fontSize = 24.sp)
                        Text("${hour.temperatureC.roundToInt()}°", fontWeight = FontWeight.Bold)
                        Text("💧 ${hour.precipitationPercent?.let { "$it%" } ?: "–"}", fontSize = 12.sp)
                    }
                }
            }
        }
    }

    GlassCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Detail("Viento", "${weather.windSpeedKmh.roundToInt()} km/h")
            Detail("Humedad", weather.humidityPercent?.let { "$it%" } ?: "–")
            Detail("Prob. de lluvia", weather.precipitationPercent?.let { "$it%" } ?: "–")
            Detail(
                "Actualizado",
                DateFormat.getTimeFormat(context).format(Date(weather.updatedAtEpochMillis))
            )
        }
    }
}

@Composable
private fun GlassCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier,
        color = Color.White.copy(alpha = 0.14f),
        contentColor = Color.White,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.3f)),
        content = content
    )
}

@Composable
private fun Detail(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Text(value, fontWeight = FontWeight.Bold, textAlign = TextAlign.End)
    }
}

private fun emojiFor(code: Int, isDay: Boolean): String = when (WeatherCondition.fromCode(code)) {
    WeatherCondition.CLEAR -> if (isDay) "☀️" else "🌙"
    WeatherCondition.CLOUDY -> "☁️"
    WeatherCondition.FOG -> "🌫️"
    WeatherCondition.RAIN -> "🌧️"
    WeatherCondition.SNOW -> "❄️"
    WeatherCondition.STORM -> "⛈️"
    WeatherCondition.UNKNOWN -> "❔"
}

private fun commentFor(state: OutfitState, condition: WeatherCondition, hour: Int): String {
    val comment = when (state) {
        OutfitState.PAJAMA_WARM, OutfitState.PAJAMA_COLD -> return restComment(state, condition, hour)
        OutfitState.STORM ->
            if (OutfitResolver.isRestTime(hour)) "Hay tormenta... Quedémonos bajo techo y atentos."
            else "¡Se oyen truenos! Mejor esperemos bajo techo."
        OutfitState.SNOW -> "¡Está nevando! Abrígate bien y pisa con cuidado."
        OutfitState.RAIN_COLD -> "Lluvia y frío... Impermeable y algo calentito, ¿sí?"
        OutfitState.RAIN_WARM -> "Llueve, pero no hace frío. ¡No olvides el paraguas!"
        OutfitState.WINDY_COLD -> "Ese viento hiela. ¡Cierra bien la casaca!"
        OutfitState.WINDY_WARM -> "Hay buen viento. ¡Cuidado con la gorra!"
        OutfitState.HOT -> "¡Qué calor! Busquemos sombra y tomemos agua."
        OutfitState.MILD -> "Se siente agradable. ¡Buen momento para pasear!"
        OutfitState.COOL -> "Está fresquito. Una casaca ligera vendría bien."
        OutfitState.COLD -> "¡Brr! Hoy toca salir bien abrigados."
    }
    return if (hour in 7..10 && state != OutfitState.STORM) "¡Buenos días! $comment" else comment
}

private fun restComment(state: OutfitState, condition: WeatherCondition, hour: Int): String {
    val greeting = if (hour in 5..6) "¿Ya despertaste? ¡Buenos días!" else "Buenas noches."
    val weather = when {
        condition == WeatherCondition.RAIN -> "Afuera está lloviendo."
        condition == WeatherCondition.SNOW -> "Afuera está nevando."
        state == OutfitState.PAJAMA_WARM -> "Se siente templado: toca pijama ligera."
        else -> "Está fresco: mejor una pijama abrigadora."
    }
    return "$greeting $weather"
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
    OutfitState.PAJAMA_WARM -> R.drawable.avatar_m_pajama_warm to R.drawable.avatar_f_pajama_warm
    OutfitState.PAJAMA_COLD -> R.drawable.avatar_m_pajama_cold to R.drawable.avatar_f_pajama_cold
}
