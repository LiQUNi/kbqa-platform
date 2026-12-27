package com.kbqa.tool;

import com.kbqa.gateway.GatewayRequest;
import com.kbqa.gateway.GatewayResponse;
import com.kbqa.gateway.ModelGateway;
import com.kbqa.tool.builtin.CalculatorTool;
import com.kbqa.tool.builtin.FileOperationTool;
import com.kbqa.tool.builtin.TimeTool;
import com.kbqa.tool.builtin.WeatherTool;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FunctionCallingServiceTest {
    private ModelGateway gateway;
    private FunctionCallingService service;
    private WeatherTool weather;

    @BeforeEach
    void setUp() {
        gateway = mock(ModelGateway.class);
        weather = new WeatherTool();
        service = new FunctionCallingService(gateway, new ToolRegistry(List.of(
                weather, new CalculatorTool(), new TimeTool(), new FileOperationTool())));
    }

    private GatewayResponse response(String text) {
        return GatewayResponse.degraded(text, null, null, 0);
    }

    @Test
    void defaultChatOnlyExposesAllowedToolsAndPreservesFollowupContext() {
        when(gateway.call(any())).thenReturn(response("长沙明天有雨。"));
        service.executeDefaultChat("长沙", "model", List.of(new UserMessage("明天天气如何？"),
                new AssistantMessage("请提供城市。")), "client-key");
        ArgumentCaptor<GatewayRequest> captor = ArgumentCaptor.forClass(GatewayRequest.class);
        verify(gateway).call(captor.capture());
        GatewayRequest request = captor.getValue();
        assertTrue(request.tools().contains(weather));
        assertEquals(3, request.tools().size());
        assertFalse(request.tools().stream().anyMatch(FileOperationTool.class::isInstance));
        assertEquals("明天天气如何？", request.messages().get(1).getText());
        assertEquals("长沙", request.messages().getLast().getText());
        assertEquals("model", request.modelOverride());
        assertEquals("client-key", request.clientApiKey());
    }

    @Test
    void simulatedCallIsRetriedOnceAndNeverReturnedToUser() {
        when(gateway.call(any())).thenReturn(response("<weather_query>{}</weather_query>"),
                response("长沙明天最低 4°C，最高 11°C。"));
        assertEquals("长沙明天最低 4°C，最高 11°C。",
                service.executeDefaultChat("长沙", "model", List.of(), null));
        verify(gateway, times(2)).call(any());
    }

    @Test
    void repeatedSimulatedCallsReturnReadableFailureAndOldBadAnswersAreFiltered() {
        when(gateway.call(any())).thenReturn(response("<weather_query>{}</weather_query>"));
        String result = service.executeDefaultChat("长沙", "model", List.of(
                new UserMessage("明天天气如何？"),
                new AssistantMessage("<weather_query>{}</weather_query>")), null);
        assertFalse(result.contains("<weather_query>"));
        assertTrue(result.contains("重试"));
        ArgumentCaptor<GatewayRequest> captor = ArgumentCaptor.forClass(GatewayRequest.class);
        verify(gateway, times(2)).call(captor.capture());
        assertFalse(captor.getAllValues().getFirst().messages().stream()
                .anyMatch(AssistantMessage.class::isInstance));
    }

    @Test
    void ordinaryChatUsesOneCallAndEmptyReplyIsReadable() {
        when(gateway.call(any())).thenReturn(response("你好！"), response(" "));
        assertEquals("你好！", service.executeDefaultChat("你好", "model", List.of(), null));
        assertTrue(service.executeDefaultChat("你好", "model", List.of(), null).contains("重试"));
        verify(gateway, times(2)).call(any());
    }
}
