package io.github.animeweather.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import io.github.animeweather.data.skyColors
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import io.github.animeweather.R
import io.github.animeweather.data.OutfitState
import io.github.animeweather.data.WeatherRepository
import io.github.animeweather.data.WeatherSnapshot
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first

class WeatherWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Single

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val repository = WeatherRepository.getInstance(context)
        val initial = repository.snapshot.first()

        provideContent {
            val snapshot by repository.snapshot.collectAsState(initial)
            GlanceTheme {
                WidgetContent(context, snapshot)
            }
        }
    }
}

class WeatherWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = WeatherWidget()
}

class RefreshWeatherAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        // Si falla, se conserva el último dato y su hora de actualización.
        WeatherRepository.getInstance(context).refreshLast()
        WeatherWidget().updateAll(context)
    }
}

@Composable
private fun WidgetContent(context: Context, snapshot: WeatherSnapshot?) {
    val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
    val openApp = launchIntent?.let { GlanceModifier.clickable(actionStartActivity(it)) }
        ?: GlanceModifier

    val (top, bottom) = skyColors(snapshot?.condition, snapshot?.isDay ?: true)
    val container = GlanceModifier
        .fillMaxSize()
        .appWidgetBackground()
        .background(ImageProvider(gradient(top, bottom)))
        .cornerRadius(28.dp)
        .padding(8.dp)
        .then(openApp)
    val white = ColorProvider(Color.White)
    val accent = ColorProvider(Color(0xFFFFE0EC))

    if (snapshot == null) {
        Column(
            modifier = container,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Abre la app para ver el clima",
                style = textStyle(white, 14)
            )
        }
        return
    }

    val (maleAvatar, femaleAvatar) = avatarsFor(snapshot.outfitAt(System.currentTimeMillis()))
    val temperature = snapshot.temperatureC.roundToInt()
    val apparent = snapshot.apparentTemperatureC.roundToInt()
    val time = DateFormat.getTimeFormat(context).format(Date(snapshot.updatedAtEpochMillis))
    val ageMillis = System.currentTimeMillis() - snapshot.updatedAtEpochMillis
    val staleMark = if (ageMillis > 2 * 60 * 60 * 1000L) "⚠ " else ""

    Row(modifier = container, verticalAlignment = Alignment.CenterVertically) {
        Avatar(maleAvatar, "Personaje masculino: ${snapshot.condition.label}")

        Column(
            modifier = GlanceModifier.defaultWeight().fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = snapshot.locationName,
                maxLines = 1,
                style = textStyle(white, 12)
            )
            Text(
                text = "$temperature°",
                maxLines = 1,
                style = textStyle(white, 32, FontWeight.Bold)
            )
            Text(
                text = "Sensación $apparent°",
                maxLines = 1,
                style = textStyle(accent, 13, FontWeight.Bold)
            )
            Text(
                text = "$staleMark↻ Actualizar · $time",
                maxLines = 1,
                modifier = GlanceModifier
                    .padding(4.dp)
                    .clickable(actionRunCallback<RefreshWeatherAction>()),
                style = textStyle(white, 11)
            )
            Text(
                text = "Open-Meteo.com",
                maxLines = 1,
                style = textStyle(white, 9)
            )
        }

        Avatar(femaleAvatar, "Personaje femenino: ${snapshot.condition.label}")
    }
}

/** Glance no dibuja degradados: se genera una imagen pequeña con esquinas redondeadas. */
private fun gradient(top: Long, bottom: Long): Bitmap {
    val bitmap = Bitmap.createBitmap(250, 110, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(
            0f, 0f, 250f, 110f, top.toInt(), bottom.toInt(), Shader.TileMode.CLAMP
        )
    }
    Canvas(bitmap).drawRoundRect(0f, 0f, 250f, 110f, 24f, 24f, paint)
    return bitmap
}

@Composable
private fun Avatar(@DrawableRes resource: Int, description: String) {
    Image(
        provider = ImageProvider(resource),
        contentDescription = description,
        contentScale = ContentScale.Fit,
        modifier = GlanceModifier.width(68.dp).fillMaxHeight()
    )
}

private fun textStyle(
    color: ColorProvider,
    size: Int,
    weight: FontWeight = FontWeight.Normal
) = TextStyle(
    color = color,
    fontSize = size.sp,
    fontWeight = weight,
    textAlign = TextAlign.Center
)

private fun avatarsFor(state: OutfitState): Pair<Int, Int> = when (state) {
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
