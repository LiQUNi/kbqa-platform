package com.kbqa.tool.builtin;

import com.kbqa.tool.ToolComponent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

@Component
public class WeatherTool implements ToolComponent {

    private final RestClient restClient;
    private final Clock clock;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public WeatherTool() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
        this.restClient = RestClient.builder().requestFactory(factory).build();
        this.clock = Clock.system(ZoneId.of("Asia/Shanghai"));
    }

    WeatherTool(RestClient restClient, Clock clock) {
        this.restClient = restClient;
        this.clock = clock;
    }

    @Tool(name = "weather", description = "查询城市当前天气或日期预报。input 为城市名，或 JSON 字符串，"
            + "例如 {\"city\":\"长沙\",\"date\":\"明天\"}。date 支持今天、明天、后天、yyyy-MM-dd；"
            + "不传 date 则查当前天气。相对日期按北京时间计算。必须保留用户在对话历史中指定的日期。")
    public String execute(String input) {
        if (input == null || input.isBlank()) {
            return "请提供城市名称。";
        }
        String city = input.trim();
        String date = "";
        if (city.startsWith("{")) {
            try {
                JsonNode request = objectMapper.readTree(city);
                city = request.path("city").asText("").trim();
                date = request.path("date").asText("").trim();
            } catch (Exception e) {
                return "天气查询参数无效，请提供 city 和 date。";
            }
        }
        if (city.isBlank()) {
            return "请提供城市名称。";
        }
        LocalDate targetDate = null;
        if (!date.isBlank() && !date.equals("现在") && !date.equals("当前")) {
            LocalDate today = LocalDate.now(clock);
            try {
                targetDate = switch (date) {
                    case "今天" -> today;
                    case "明天" -> today.plusDays(1);
                    case "后天" -> today.plusDays(2);
                    default -> LocalDate.parse(date);
                };
            } catch (DateTimeParseException e) {
                return "无法识别天气查询日期，请使用今天、明天、后天或 yyyy-MM-dd。";
            }
        }

        try {
            String response = restClient.get()
                    .uri("https://wttr.in/{city}?format=j1&lang=zh", city)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(response);
            String area = root.path("nearest_area").path(0).path("areaName").path(0)
                    .path("value").asText(city);
            if (targetDate != null) {
                for (JsonNode day : root.path("weather")) {
                    if (targetDate.toString().equals(day.path("date").asText())) {
                        if (!hasText(day, "mintempC") || !hasText(day, "maxtempC")) {
                            return "天气服务返回的预报不完整，暂时无法查询。";
                        }
                        JsonNode sample = day.path("hourly").path(0);
                        for (JsonNode hour : day.path("hourly")) {
                            if ("1200".equals(hour.path("time").asText())) {
                                sample = hour;
                                break;
                            }
                        }
                        return String.format("%s（%s）%s 天气预报：最低 %s°C，最高 %s°C；"
                                        + "时段概况（当地 %s）：%s。来源：wttr.in。",
                                city, area, targetDate, day.path("mintempC").asText(),
                                day.path("maxtempC").asText(), hourLabel(sample),
                                description(sample));
                    }
                }
                return String.format("天气服务未提供 %s 在 %s 的预报，暂时无法查询该日期的天气。", city, targetDate);
            }
            JsonNode current = root.path("current_condition").path(0);
            if (!hasText(current, "temp_C")) {
                return "天气服务返回的数据不完整，暂时无法查询。";
            }
            return String.format("%s（%s）当前天气：%s，温度 %s°C，体感 %s°C，湿度 %s%%，"
                            + "风速 %s km/h。观测时间：%s。来源：wttr.in。",
                    city, area, description(current), current.path("temp_C").asText(),
                    current.path("FeelsLikeC").asText("未知"), current.path("humidity").asText("未知"),
                    current.path("windspeedKmph").asText("未知"),
                    current.path("localObsDateTime").asText("未知"));
        } catch (Exception e) {
            return "天气服务暂时不可用，查询失败，请稍后重试。";
        }
    }

    private static boolean hasText(JsonNode node, String field) {
        return !node.path(field).asText("").isBlank();
    }

    private static String description(JsonNode condition) {
        String chinese = condition.path("lang_zh").path(0).path("value").asText("");
        return chinese.isBlank()
                ? condition.path("weatherDesc").path(0).path("value").asText("暂无天气概况")
                : chinese;
    }

    private static String hourLabel(JsonNode condition) {
        String raw = condition.path("time").asText("");
        try {
            int time = Integer.parseInt(raw);
            return String.format("%02d:%02d", time / 100, time % 100);
        } catch (NumberFormatException e) {
            return "时间未知";
        }
    }
}
