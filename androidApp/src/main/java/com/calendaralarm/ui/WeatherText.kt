package com.calendaralarm.ui

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.calendaralarm.R
import com.calendaralarm.shared.model.DailyForecast
import com.calendaralarm.shared.weather.WeatherApi
import com.calendaralarm.shared.weather.WeatherKind

/**
 * 天気の種類 → 表示名の文字リソース (ja/en)。shared は文字リソースを持たないので、種類だけ受け取って Android で引く。
 * 画面では [weatherWord] を使う。
 */
@StringRes
fun WeatherKind.labelRes(): Int = when (this) {
    WeatherKind.CLEAR -> R.string.weather_clear
    WeatherKind.MAINLY_CLEAR -> R.string.weather_mainly_clear
    WeatherKind.PARTLY_CLOUDY -> R.string.weather_partly_cloudy
    WeatherKind.OVERCAST -> R.string.weather_overcast
    WeatherKind.FOG -> R.string.weather_fog
    WeatherKind.DRIZZLE -> R.string.weather_drizzle
    WeatherKind.FREEZING_DRIZZLE -> R.string.weather_freezing_drizzle
    WeatherKind.RAIN -> R.string.weather_rain
    WeatherKind.FREEZING_RAIN -> R.string.weather_freezing_rain
    WeatherKind.SNOW -> R.string.weather_snow
    WeatherKind.SNOW_GRAINS -> R.string.weather_snow_grains
    WeatherKind.RAIN_SHOWERS -> R.string.weather_rain_showers
    WeatherKind.SNOW_SHOWERS -> R.string.weather_snow_showers
    WeatherKind.THUNDERSTORM -> R.string.weather_thunderstorm
    WeatherKind.THUNDERSTORM_HAIL -> R.string.weather_thunderstorm_hail
    WeatherKind.UNKNOWN -> R.string.weather_unknown
}

internal fun weatherWord(res: Resources, weatherCode: Int): String =
    res.getString(WeatherApi.kindOf(weatherCode).labelRes())

@Composable
internal fun weatherWord(weatherCode: Int): String = weatherWord(LocalContext.current.resources, weatherCode)

/** 日ごとの予報の1行。「雨 20°/12° 降水40%」。降水確率が無い日は気温まで */
internal fun weatherDailySummary(res: Resources, f: DailyForecast): String = listOfNotNull(
    res.getString(R.string.weather_daily_summary, weatherWord(res, f.weatherCode), f.tempMax.toInt(), f.tempMin.toInt()),
    f.precipitationProbability?.let { res.getString(R.string.weather_precip_chance, it) },
).joinToString(" ")

@Composable
internal fun weatherDailySummary(f: DailyForecast): String = weatherDailySummary(LocalContext.current.resources, f)
