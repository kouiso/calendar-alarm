import Foundation

/// Open-Meteo 天気。shared の WeatherApi と同じエンドポイント・同じ WMO コード解釈。
/// (KMP suspend 関数を直接呼ぶより URLSession で書く方が iOS 側は素直)
final class WeatherService {

    struct Forecast: Codable {
        var date: String        // YYYY-MM-DD
        var weatherCode: Int
        var tempMax: Double
        var tempMin: Double
        var precipitationProbability: Int?
        /// date が属する地点のタイムゾーン (IANA 名)。端末のタイムゾーンと違う地点の予報を日付で引くのに使う。
        /// 前の版で保存した値には無いので省略可
        var timeZoneId: String? = nil
    }

    func forecast(for location: String, days: Int = 3) async -> [Forecast]? {
        guard !location.isEmpty,
              let point = await geocode(location) else { return nil }
        var comps = URLComponents(string: "https://api.open-meteo.com/v1/forecast")!
        comps.queryItems = [
            .init(name: "latitude", value: "\(point.lat)"),
            .init(name: "longitude", value: "\(point.lon)"),
            .init(name: "daily", value: "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"),
            .init(name: "timezone", value: "auto"),
            .init(name: "forecast_days", value: "\(days)"),
        ]
        guard let url = comps.url,
              let (data, _) = try? await URLSession.shared.data(from: url),
              let res = try? JSONDecoder().decode(ForecastResponse.self, from: data),
              let daily = res.daily else { return nil }
        let timeZoneId = res.timezone
        return daily.time.indices.map { i in
            Forecast(
                date: daily.time[i],
                weatherCode: daily.weatherCode[safe: i] ?? -1,
                tempMax: daily.tempMax[safe: i] ?? .nan,
                tempMin: daily.tempMin[safe: i] ?? .nan,
                precipitationProbability: daily.pop?[safe: i] ?? nil,
                timeZoneId: timeZoneId
            )
        }
    }

    /// 予定の開始の日の予報。予報の日付は地点のタイムゾーンの日付なので、時刻のある予定は地点のタイムゾーンの日付で引く
    /// (端末のタイムゾーンで引くと、地点と端末で日付がずれる時に別の日の予報を出す)。
    /// 終日の予定は EventKit が端末のタイムゾーンの0時を開始にするので、端末のタイムゾーンの日付をそのまま使う
    /// (地点のタイムゾーンに直すと、端末が地点より進んでいる時に前の日の予報を出す)。予報の範囲の外なら nil。
    /// 端末のタイムゾーンは引数で受ける (プロセスの既定を書き換えずに、別のタイムゾーンの端末を試験できるように)
    static func forecast(on start: Date, allDay: Bool, in forecasts: [Forecast]?,
                         deviceZone: TimeZone = .current) -> Forecast? {
        guard let forecasts, let first = forecasts.first else { return nil }
        let zone = allDay ? deviceZone : (first.timeZoneId.flatMap(TimeZone.init(identifier:)) ?? deviceZone)
        let key = DateText.fixed("yyyy-MM-dd", timeZone: zone).string(from: start)
        return forecasts.first { $0.date == key }
    }

    /// ヘッダー/鳴動画面用の現在+時間別天気。
    struct NowForecast {
        struct Current {
            var weatherCode: Int
            var temperature: Double
            var isDay: Bool
        }
        struct Hourly {
            var time: String        // "YYYY-MM-DDTHH:mm" (地点ローカル)
            var weatherCode: Int
            var temperature: Double
            var precipitationProbability: Int?
        }
        var current: Current
        var hourly: [Hourly]
    }

    func now(for location: String, hours: Int = 12) async -> NowForecast? {
        guard !location.isEmpty,
              let point = await geocode(location) else { return nil }
        var comps = URLComponents(string: "https://api.open-meteo.com/v1/forecast")!
        comps.queryItems = [
            .init(name: "latitude", value: "\(point.lat)"),
            .init(name: "longitude", value: "\(point.lon)"),
            .init(name: "current", value: "temperature_2m,weather_code,is_day"),
            .init(name: "hourly", value: "temperature_2m,weather_code,precipitation_probability"),
            .init(name: "timezone", value: "auto"),
            .init(name: "forecast_hours", value: "\(hours)"),
        ]
        guard let url = comps.url,
              let (data, _) = try? await URLSession.shared.data(from: url),
              let res = try? JSONDecoder().decode(NowResponse.self, from: data),
              let cur = res.current else { return nil }
        let hourly: [NowForecast.Hourly] = res.hourly.map { h in
            h.time.indices.map { i in
                NowForecast.Hourly(
                    time: h.time[i],
                    weatherCode: h.weather_code[safe: i] ?? -1,
                    temperature: h.temperature_2m[safe: i] ?? .nan,
                    precipitationProbability: h.precipitation_probability?[safe: i] ?? nil
                )
            }
        } ?? []
        return NowForecast(
            current: .init(
                weatherCode: cur.weather_code,
                temperature: cur.temperature_2m,
                isDay: cur.is_day == 1
            ),
            hourly: hourly
        )
    }

    /// 取れるまで間をあけて取り直す。全部だめなら nil。間と打ち切りの長さは Android の loadRingingWeather と同じ
    // WHY: アラームで起きた直後は通信がまだ通らない事がある。1回であきらめると、止めるまで天気が出ない
    static func retrying<T: Sendable>(
        delays: [Duration] = [.seconds(2), .seconds(4), .seconds(8), .seconds(15), .seconds(30)],
        timeout: Duration = .seconds(10),
        _ load: @escaping @Sendable () async -> T?
    ) async -> T? {
        for wait in [.zero] + delays {
            do { try await Task.sleep(for: wait) } catch { return nil }
            let got = await withTaskGroup(of: T?.self) { group -> T? in
                group.addTask { await load() }
                group.addTask {
                    try? await Task.sleep(for: timeout)
                    return nil
                }
                let first = await group.next() ?? nil
                group.cancelAll()
                return first
            }
            if let got { return got }
        }
        return nil
    }

    // NOTE: 通信の失敗と HTTP のエラー応答は0件と扱わず、そこで止める (shared の WeatherApi.geocode と同じ動き)
    private func geocode(_ query: String) async -> (lat: Double, lon: Double)? {
        for name in SharedDomain.geocodeCandidates(query) {
            guard let res = await searchLocation(name) else { return nil }
            if let hit = res.results?.first { return (hit.latitude, hit.longitude) }
        }
        return nil
    }

    private func searchLocation(_ name: String) async -> GeoResponse? {
        var comps = URLComponents(string: "https://geocoding-api.open-meteo.com/v1/search")!
        comps.queryItems = [
            .init(name: "name", value: name),
            .init(name: "count", value: "1"),
            .init(name: "language", value: "ja"),
            .init(name: "format", value: "json"),
        ]
        guard let url = comps.url,
              let (data, response) = try? await URLSession.shared.data(from: url),
              let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else { return nil }
        return try? JSONDecoder().decode(GeoResponse.self, from: data)
    }

    /// WMO コード → アイコン (SF Symbols 名)
    static func icon(_ code: Int) -> String {
        switch code {
        case 0, 1: return "sun.max.fill"
        case 2: return "cloud.sun.fill"
        case 3: return "cloud.fill"
        case 45, 48: return "cloud.fog.fill"
        case 51, 53, 55, 56, 57: return "cloud.drizzle.fill"
        case 61, 63, 65, 66, 67, 80, 81, 82: return "cloud.rain.fill"
        case 71, 73, 75, 77, 85, 86: return "cloud.snow.fill"
        case 95, 96, 99: return "cloud.bolt.rain.fill"
        default: return "questionmark.circle"
        }
    }

    private struct GeoResponse: Codable {
        struct Hit: Codable { var latitude: Double; var longitude: Double }
        var results: [Hit]?
    }

    private struct NowResponse: Codable {
        struct Current: Codable {
            var temperature_2m: Double
            var weather_code: Int
            var is_day: Int
        }
        struct Hourly: Codable {
            var time: [String]
            var temperature_2m: [Double]
            var weather_code: [Int]
            var precipitation_probability: [Int?]?
        }
        var current: Current?
        var hourly: Hourly?
    }

    private struct ForecastResponse: Codable {
        struct Daily: Codable {
            var time: [String]
            var weatherCode: [Int] { weather_code }
            var tempMax: [Double] { temperature_2m_max }
            var tempMin: [Double] { temperature_2m_min }
            var pop: [Int?]? { precipitation_probability_max }
            private var weather_code: [Int] = []
            private var temperature_2m_max: [Double] = []
            private var temperature_2m_min: [Double] = []
            private var precipitation_probability_max: [Int?]? = nil
            private enum CodingKeys: String, CodingKey {
                case time, weather_code, temperature_2m_max, temperature_2m_min, precipitation_probability_max
            }
        }
        var daily: Daily?
        /// timezone=auto で返る地点のタイムゾーン (daily.time はこの地点の日付)
        var timezone: String?
    }
}

private extension Array {
    subscript(safe i: Int) -> Element? { indices.contains(i) ? self[i] : nil }
}
