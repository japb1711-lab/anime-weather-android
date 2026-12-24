package io.github.animeweather.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Query

enum class WeatherCondition(val label: String) {
    CLEAR("Despejado"),
    CLOUDY("Nublado"),
    FOG("Niebla"),
    RAIN("Lluvia"),
    SNOW("Nieve"),
    STORM("Tormenta"),
    UNKNOWN("Sin clasificar");

    companion object {
        fun fromCode(code: Int): WeatherCondition = when (code) {
            0, 1 -> CLEAR
            2, 3 -> CLOUDY
            45, 48 -> FOG
            in 51..67, in 80..82 -> RAIN
            in 71..77, 85, 86 -> SNOW
            in 95..99 -> STORM
            else -> UNKNOWN
        }
    }
}

/** Degradado (arriba, abajo) compartido por la app y el widget. Admite texto blanco. */
fun skyColors(condition: WeatherCondition?, isDay: Boolean): Pair<Long, Long> = when {
    condition == WeatherCondition.STORM -> 0xFF17132E to 0xFF4A3B78
    condition == WeatherCondition.RAIN ->
        if (isDay) 0xFF263B5E to 0xFF3F6C8C else 0xFF0D1629 to 0xFF293E5C
    condition == WeatherCondition.SNOW ->
        if (isDay) 0xFF426A8C to 0xFF5B7F9E else 0xFF17243D to 0xFF435C7D
    condition == WeatherCondition.CLOUDY || condition == WeatherCondition.FOG ->
        if (isDay) 0xFF465A78 to 0xFF687892 else 0xFF151C30 to 0xFF3B4562
    isDay -> 0xFF1559B7 to 0xFFA8508C
    else -> 0xFF0B1033 to 0xFF49306B
}

@Serializable
data class HourForecast(
    val time: String,
    val temperatureC: Double,
    val weatherCode: Int,
    val isDay: Boolean,
    val precipitationPercent: Int?
)

/** Estado visual compartido por ambos personajes. */
enum class OutfitState {
    STORM, SNOW, RAIN_COLD, RAIN_WARM, WINDY_COLD, WINDY_WARM, HOT, MILD, COOL, COLD,
    PAJAMA_WARM, PAJAMA_COLD
}

object OutfitResolver {
    /** Descanso: de 21:00 a 06:59, hora de la ubicación. */
    fun isRestTime(hour: Int): Boolean = hour >= 21 || hour < 7

    fun resolve(
        condition: WeatherCondition,
        apparentC: Double,
        windKmh: Double,
        gustsKmh: Double,
        localHour: Int
    ): OutfitState {
        val windy = windKmh >= 30.0 || gustsKmh >= 50.0
        val warm = apparentC >= 18.0
        return when {
            condition == WeatherCondition.STORM -> OutfitState.STORM
            isRestTime(localHour) ->
                if (apparentC >= 20.0) OutfitState.PAJAMA_WARM else OutfitState.PAJAMA_COLD
            condition == WeatherCondition.SNOW -> OutfitState.SNOW
            condition == WeatherCondition.RAIN ->
                if (warm) OutfitState.RAIN_WARM else OutfitState.RAIN_COLD
            windy -> if (warm) OutfitState.WINDY_WARM else OutfitState.WINDY_COLD
            apparentC >= 30.0 -> OutfitState.HOT
            warm -> OutfitState.MILD
            apparentC >= 10.0 -> OutfitState.COOL
            else -> OutfitState.COLD
        }
    }
}

@Serializable
data class WeatherSnapshot(
    val latitude: Double,
    val longitude: Double,
    val locationName: String,
    val temperatureC: Double,
    val apparentTemperatureC: Double,
    val weatherCode: Int,
    val windSpeedKmh: Double,
    val windGustsKmh: Double,
    val isDay: Boolean,
    val condition: WeatherCondition,
    val updatedAtEpochMillis: Long,
    // Con valores por defecto para poder leer la caché de la versión anterior.
    val humidityPercent: Int? = null,
    val precipitationPercent: Int? = null,
    val hourly: List<HourForecast> = emptyList(),
    val utcOffsetSeconds: Int? = null
) {
    /** Hora actual en la ubicación; la caché antigua usa la zona del teléfono. */
    fun localHour(nowMillis: Long): Int {
        val instant = Instant.ofEpochMilli(nowMillis)
        val zone: ZoneId = utcOffsetSeconds?.let { ZoneOffset.ofTotalSeconds(it) }
            ?: ZoneId.systemDefault()
        return instant.atZone(zone).hour
    }

    fun outfitAt(nowMillis: Long): OutfitState = OutfitResolver.resolve(
        condition, apparentTemperatureC, windSpeedKmh, windGustsKmh, localHour(nowMillis)
    )
}

@Serializable
private data class ForecastResponse(
    val current: CurrentDto,
    val hourly: HourlyDto,
    @SerialName("utc_offset_seconds") val utcOffsetSeconds: Int
)

@Serializable
private data class HourlyDto(
    val time: List<String>,
    @SerialName("temperature_2m") val temperature: List<Double?>,
    @SerialName("weather_code") val weatherCode: List<Int?>,
    @SerialName("is_day") val isDay: List<Int?>,
    @SerialName("precipitation_probability") val precipitation: List<Int?> = emptyList()
) {
    fun toForecast(): List<HourForecast> = time.indices.mapNotNull { i ->
        val temp = temperature.getOrNull(i) ?: return@mapNotNull null
        val code = weatherCode.getOrNull(i) ?: return@mapNotNull null
        HourForecast(time[i], temp, code, isDay.getOrNull(i) == 1, precipitation.getOrNull(i))
    }
}

@Serializable
private data class CurrentDto(
    @SerialName("temperature_2m") val temperature: Double,
    @SerialName("apparent_temperature") val apparentTemperature: Double,
    @SerialName("weather_code") val weatherCode: Int,
    @SerialName("is_day") val isDay: Int,
    @SerialName("wind_speed_10m") val windSpeed: Double,
    @SerialName("wind_gusts_10m") val windGusts: Double,
    @SerialName("relative_humidity_2m") val humidity: Int? = null
)

private interface OpenMeteoApi {
    @GET("v1/forecast")
    suspend fun forecast(
        @Query("latitude") latitude: Double,
        @Query("longitude") longitude: Double,
        @Query("current") current: String =
            "temperature_2m,apparent_temperature,weather_code,is_day," +
                "wind_speed_10m,wind_gusts_10m,relative_humidity_2m",
        @Query("hourly") hourly: String =
            "temperature_2m,weather_code,is_day,precipitation_probability",
        @Query("forecast_hours") forecastHours: Int = 12,
        @Query("temperature_unit") temperatureUnit: String = "celsius",
        @Query("wind_speed_unit") windSpeedUnit: String = "kmh",
        @Query("timezone") timezone: String = "auto"
    ): ForecastResponse
}

private val Context.weatherDataStore: DataStore<Preferences> by preferencesDataStore("weather")

class WeatherRepository private constructor(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }
    private val snapshotKey = stringPreferencesKey("snapshot")

    private val api: OpenMeteoApi = Retrofit.Builder()
        .baseUrl("https://api.open-meteo.com/")
        .client(OkHttpClient.Builder().callTimeout(8, TimeUnit.SECONDS).build())
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(OpenMeteoApi::class.java)

    val snapshot: Flow<WeatherSnapshot?> = context.weatherDataStore.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
        .map { preferences -> preferences[snapshotKey]?.let(::decode) }
        .distinctUntilChanged()

    suspend fun refresh(
        latitude: Double,
        longitude: Double,
        locationName: String
    ): Result<WeatherSnapshot> = try {
        require(latitude in -90.0..90.0) { "Latitud fuera de rango" }
        require(longitude in -180.0..180.0) { "Longitud fuera de rango" }

        val response = api.forecast(latitude, longitude)
        val current = response.current
        val hours = response.hourly.toForecast()
        val condition = WeatherCondition.fromCode(current.weatherCode)
        val result = WeatherSnapshot(
            latitude = latitude,
            longitude = longitude,
            locationName = locationName.ifBlank { "Mi ubicación" },
            temperatureC = current.temperature,
            apparentTemperatureC = current.apparentTemperature,
            weatherCode = current.weatherCode,
            windSpeedKmh = current.windSpeed,
            windGustsKmh = current.windGusts,
            isDay = current.isDay == 1,
            condition = condition,
            updatedAtEpochMillis = System.currentTimeMillis(),
            humidityPercent = current.humidity,
            precipitationPercent = hours.firstOrNull()?.precipitationPercent,
            hourly = hours,
            utcOffsetSeconds = response.utcOffsetSeconds
        )
        context.weatherDataStore.edit { it[snapshotKey] = json.encodeToString(result) }
        Result.success(result)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Result.failure(error)
    }

    /** Actualiza la última ubicación guardada; la usan el widget y el Worker. */
    suspend fun refreshLast(): Result<WeatherSnapshot> {
        val last = snapshot.first()
            ?: return Result.failure(IllegalStateException("No hay ubicación guardada"))
        return refresh(last.latitude, last.longitude, last.locationName)
    }

    private fun decode(text: String): WeatherSnapshot? = try {
        json.decodeFromString<WeatherSnapshot>(text)
    } catch (error: SerializationException) {
        null
    }

    companion object {
        @Volatile
        private var instance: WeatherRepository? = null

        fun getInstance(context: Context): WeatherRepository =
            instance ?: synchronized(this) {
                instance ?: WeatherRepository(context.applicationContext).also { instance = it }
            }
    }
}
