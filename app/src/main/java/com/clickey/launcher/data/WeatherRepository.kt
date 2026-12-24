package com.clickey.launcher.data

import com.clickey.launcher.R
import com.clickey.launcher.tool.rtText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

data class WeatherInfo(
    val city: String,
    val tempC: Int,
    val code: Int,
    val updatedAt: Long
) {
    val summary: String get() = "${weatherLabel(code)} ${tempC}°C"
}

fun weatherLabel(code: Int, zh: Boolean = Locale.getDefault().language == "zh"): String = when (code) {
    0 -> if (zh) "晴" else "Clear"
    1 -> if (zh) "少云" else "Mainly clear"
    2 -> if (zh) "多云" else "Partly cloudy"
    3 -> if (zh) "阴" else "Overcast"
    45, 48 -> if (zh) "雾" else "Fog"
    51, 53, 55 -> if (zh) "毛毛雨" else "Drizzle"
    56, 57 -> if (zh) "冻毛毛雨" else "Freezing drizzle"
    61 -> if (zh) "小雨" else "Light rain"
    63 -> if (zh) "中雨" else "Rain"
    65 -> if (zh) "大雨" else "Heavy rain"
    66, 67 -> if (zh) "冻雨" else "Freezing rain"
    71 -> if (zh) "小雪" else "Light snow"
    73 -> if (zh) "中雪" else "Snow"
    75 -> if (zh) "大雪" else "Heavy snow"
    77 -> if (zh) "雪粒" else "Snow grains"
    80 -> if (zh) "小阵雨" else "Light showers"
    81 -> if (zh) "阵雨" else "Showers"
    82 -> if (zh) "强阵雨" else "Heavy showers"
    85, 86 -> if (zh) "阵雪" else "Snow showers"
    95 -> if (zh) "雷暴" else "Thunderstorm"
    96, 99 -> if (zh) "雷暴冰雹" else "Thunderstorm hail"
    else -> if (zh) "未知" else "Unknown"
}

class WeatherRepository(private val settingsRepo: SettingsRepository) {
    private val http = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }

    private val _weather = MutableStateFlow<WeatherInfo?>(null)
    val weather: StateFlow<WeatherInfo?> = _weather

    fun restoreFromCache(settings: LauncherSettings) {
        if (_weather.value == null && settings.weatherCity.isNotBlank() && settings.weatherUpdatedAt > 0L) {
            _weather.value = WeatherInfo(
                city = settings.weatherCity,
                tempC = settings.weatherTemp,
                code = settings.weatherCode,
                updatedAt = settings.weatherUpdatedAt
            )
        }
    }

    suspend fun setCity(city: String): Result<WeatherInfo> = withContext(Dispatchers.IO) {
        runCatching {
            require(city.isNotBlank()) { rtText(R.string.svc_weather_err_city_empty, "城市不能为空") }
            val geo = geocode(city.trim())
                ?: error(rtText(R.string.svc_weather_err_city_not_found, "未找到城市: $city", city))
            val resolvedName = geo.name.ifBlank { city.trim() }
            val info = fetchForecast(geo.latitude, geo.longitude, resolvedName)
            _weather.value = info
            settingsRepo.setWeatherLocation(resolvedName, geo.latitude, geo.longitude)
            settingsRepo.setWeatherCache(info.tempC, info.code, info.updatedAt)
            info
        }
    }

    suspend fun refresh(settings: LauncherSettings): Result<WeatherInfo> = withContext(Dispatchers.IO) {
        runCatching {
            require(settings.weatherCity.isNotBlank()) {
                rtText(R.string.svc_weather_err_city_not_set, "未设置天气城市")
            }
            var lat = settings.weatherLat
            var lon = settings.weatherLon
            if (lat == null || lon == null) {
                val geo = geocode(settings.weatherCity) ?: error(
                    rtText(
                        R.string.svc_weather_err_city_not_found,
                        "未找到城市: ${settings.weatherCity}",
                        settings.weatherCity
                    )
                )
                lat = geo.latitude
                lon = geo.longitude
                settingsRepo.setWeatherLocation(settings.weatherCity, lat, lon)
            }
            val info = fetchForecast(lat, lon, settings.weatherCity)
            _weather.value = info
            settingsRepo.setWeatherCache(info.tempC, info.code, info.updatedAt)
            info
        }
    }

    suspend fun clear() {
        settingsRepo.clearWeather()
        _weather.value = null
    }

    private fun geocode(city: String): GeoLocation? {
        val q = URLEncoder.encode(city, "UTF-8")
        val lang = if (Locale.getDefault().language == "zh") "zh" else "en"
        val body = get("https://geocoding-api.open-meteo.com/v1/search?name=$q&count=1&language=$lang&format=json")
        val first = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: return null
        return GeoLocation(
            latitude = first["latitude"]?.jsonPrimitive?.double ?: return null,
            longitude = first["longitude"]?.jsonPrimitive?.double ?: return null,
            name = first["name"]?.jsonPrimitive?.content.orEmpty()
        )
    }

    private fun fetchForecast(lat: Double, lon: Double, city: String): WeatherInfo {
        val body = get(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code&timezone=auto"
        )
        val current = json.parseToJsonElement(body).jsonObject["current"]?.jsonObject
            ?: error(rtText(R.string.svc_weather_err_response_invalid, "天气接口返回异常"))
        return WeatherInfo(
            city = city,
            tempC = current["temperature_2m"]?.jsonPrimitive?.double?.toInt() ?: 0,
            code = current["weather_code"]?.jsonPrimitive?.int ?: -1,
            updatedAt = System.currentTimeMillis()
        )
    }

    private fun get(url: String): String {
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private data class GeoLocation(val latitude: Double, val longitude: Double, val name: String)
}
