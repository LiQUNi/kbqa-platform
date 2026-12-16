package com.kbqa.tool.builtin;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class WeatherToolTest {
    private MockRestServiceServer server;
    private WeatherTool tool;
    private static final String WEATHER = """
            {"nearest_area":[{"areaName":[{"value":"Changsha"}]}],
             "current_condition":[{"temp_C":"99","weatherDesc":[{"value":"Sunny"}]}],
             "weather":[
               {"date":"2026-12-15","mintempC":"3","maxtempC":"10",
                "hourly":[{"time":"0","lang_zh":[{"value":"晴"}]},
                          {"time":"1200","lang_zh":[{"value":"小雨"}]}]},
               {"date":"2026-12-16","mintempC":"4","maxtempC":"11","hourly":[]},
               {"date":"2026-12-17","mintempC":"5","maxtempC":"12","hourly":[]}]}
            """;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        // 北京时间已经是 12 月 15 日，验证日期不依赖主机时区。
        tool = new WeatherTool(builder.build(), Clock.fixed(
                Instant.parse("2026-12-14T17:00:00Z"), ZoneId.of("Asia/Shanghai")));
    }

    private void weatherResponse(String body) {
        server.expect(requestTo("https://wttr.in/Changsha?format=j1&lang=zh"))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    @Test
    void tomorrowUsesExactForecastDateInsteadOfCurrentConditions() {
        weatherResponse(WEATHER);
        String result = tool.execute("{\"city\":\"Changsha\",\"date\":\"明天\"}");
        assertTrue(result.contains("2026-12-16"), result);
        assertTrue(result.contains("最低 4°C，最高 11°C"), result);
        assertFalse(result.contains("99"));
        server.verify();
    }

    @Test
    void todaySelectsNoonDescription() {
        weatherResponse(WEATHER);
        String result = tool.execute("{\"city\":\"Changsha\",\"date\":\"今天\"}");
        assertTrue(result.contains("2026-12-15"));
        assertTrue(result.contains("小雨"));
        server.verify();
    }

    @Test
    void dayAfterTomorrowUsesCorrectDay() {
        weatherResponse(WEATHER);
        assertTrue(tool.execute("{\"city\":\"Changsha\",\"date\":\"后天\"}").contains("2026-12-17"));
    }

    @Test
    void explicitDateOutsideForecastNeverFallsBackToCurrentWeather() {
        weatherResponse(WEATHER);
        String result = tool.execute("{\"city\":\"Changsha\",\"date\":\"2026-12-20\"}");
        assertTrue(result.contains("未提供"));
        assertFalse(result.contains("99"));
    }

    @Test
    void plainCityStillQueriesCurrentWeather() {
        weatherResponse(WEATHER);
        assertTrue(tool.execute("Changsha").contains("温度 99°C"));
    }

    @Test
    void invalidInputDoesNotMakeHttpRequests() {
        assertTrue(tool.execute(null).contains("城市"));
        assertTrue(tool.execute("{broken").contains("参数无效"));
        assertTrue(tool.execute("{\"date\":\"明天\"}").contains("城市"));
        assertTrue(tool.execute("{\"city\":\"Changsha\",\"date\":\"随便\"}").contains("无法识别"));
        server.verify();
    }

    @Test
    void unavailableOrMalformedServiceReturnsReadableFailure() {
        server.expect(requestTo("https://wttr.in/Changsha?format=j1&lang=zh"))
                .andRespond(withServerError());
        assertTrue(tool.execute("Changsha").contains("查询失败"));
    }

    @Test
    void missingDataDoesNotProduceInventedWeather() {
        weatherResponse("{}");
        assertTrue(tool.execute("Changsha").contains("不完整"));
    }
}
