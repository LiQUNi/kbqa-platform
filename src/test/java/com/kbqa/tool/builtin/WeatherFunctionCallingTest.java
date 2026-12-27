package com.kbqa.tool.builtin;

import com.kbqa.gateway.ModelGateway;
import com.kbqa.gateway.ModelGatewayImpl;
import com.kbqa.gateway.ModelRouteService;
import com.kbqa.gateway.GatewayProperties;
import com.kbqa.gateway.PricingCalculator;
import com.kbqa.tool.FunctionCallingService;
import com.kbqa.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** 验证 Spring AI 真正执行工具，并将结果传回模型，而非仅测试提示词。 */
class WeatherFunctionCallingTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void followupRunsWeatherToolAndReturnsFinalNaturalLanguage(boolean gatewayEnabled) throws Exception {
        RestClient.Builder weatherBuilder = RestClient.builder();
        MockRestServiceServer weatherServer = MockRestServiceServer.bindTo(weatherBuilder).build();
        WeatherTool weather = new WeatherTool(weatherBuilder.build(), Clock.fixed(
                Instant.parse("2026-12-14T10:00:00Z"), ZoneId.of("Asia/Shanghai")));
        weatherServer.expect(requestTo("https://wttr.in/Changsha?format=j1&lang=zh"))
                .andRespond(withSuccess("""
                        {"weather":[{"date":"2026-12-15","mintempC":"4","maxtempC":"11",
                        "hourly":[{"time":"1200","lang_zh":[{"value":"小雨"}]}]}]}
                        """, MediaType.APPLICATION_JSON));

        RestClient.Builder modelBuilder = RestClient.builder();
        MockRestServiceServer modelServer = MockRestServiceServer.bindTo(modelBuilder).build();
        ObjectMapper mapper = new ObjectMapper();
        String arguments = mapper.writeValueAsString(Map.of("input",
                mapper.writeValueAsString(Map.of("city", "Changsha", "date", "明天"))));
        modelServer.expect(requestTo("https://model.example/v1/chat/completions"))
                .andExpect(jsonPath("$.tools[0].function.name").value("weather"))
                .andExpect(content().string(containsString("明天天气如何")))
                .andRespond(withSuccess("""
                        {"id":"first","object":"chat.completion","created":1,"model":"test-model",
                         "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant",
                         "tool_calls":[{"id":"call-1","type":"function","function":{"name":"weather",
                         "arguments":%s}}]}}]}
                        """.formatted(mapper.writeValueAsString(arguments)), MediaType.APPLICATION_JSON));
        modelServer.expect(requestTo("https://model.example/v1/chat/completions"))
                .andExpect(content().string(containsString("2026-12-15")))
                .andExpect(content().string(containsString("最低 4°C")))
                .andRespond(withSuccess("""
                        {"id":"second","object":"chat.completion","created":1,"model":"test-model",
                         "choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant",
                         "content":"长沙明天（2026-12-15）有小雨，气温 4～11°C。"}}]}
                        """, MediaType.APPLICATION_JSON));
        ChatClient client = ChatClient.builder(OpenAiChatModel.builder()
                .openAiApi(OpenAiApi.builder().baseUrl("https://model.example").apiKey("test-key")
                        .restClientBuilder(modelBuilder).build())
                .defaultOptions(OpenAiChatOptions.builder().model("test-model").build()).build()).build();
        GatewayProperties properties = new GatewayProperties();
        properties.setEnabled(gatewayEnabled);
        properties.setMeteringEnabled(false);
        properties.setMetricsEnabled(false);
        ModelRouteService routes = mock(ModelRouteService.class);
        when(routes.candidates(anyString(), anyString())).thenReturn(List.of("test-model"));
        ModelGateway gateway = new ModelGatewayImpl(client, null, null, routes, properties,
                new PricingCalculator(properties), null, null, null, null, null, false);
        FunctionCallingService service = new FunctionCallingService(gateway, new ToolRegistry(List.of(weather)));
        assertEquals("长沙明天（2026-12-15）有小雨，气温 4～11°C。",
                service.executeDefaultChat("长沙", "test-model", List.of(
                        new UserMessage("明天天气如何？"), new AssistantMessage("请提供城市。")), null));
        weatherServer.verify();
        modelServer.verify();
    }
}
