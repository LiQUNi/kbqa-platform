package com.kbqa.api;

import com.kbqa.agent.Agent;
import com.kbqa.agent.CoordinatorAgent;
import com.kbqa.config.GlobalExceptionHandler;
import com.kbqa.config.ModelRegistry;
import com.kbqa.gateway.ModelGateway;
import com.kbqa.memory.ChatMemoryService;
import com.kbqa.orchestrator.OrchestrationStrategy;
import com.kbqa.rag.RagService;
import com.kbqa.tool.FunctionCallingService;
import com.kbqa.tool.ToolRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.Message;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ChatControllerTest {

    private MockMvc mockMvc;
    private ChatMemoryService memoryService;
    private ModelGateway modelGateway;
    private FunctionCallingService functionCallingService;

    @BeforeEach
    void setUp() {
        modelGateway = mock(ModelGateway.class);
        CoordinatorAgent coordinatorAgent = mock(CoordinatorAgent.class);
        Map<String, Agent> agents = new HashMap<>();
        memoryService = mock(ChatMemoryService.class);
        ToolRegistry toolRegistry = new ToolRegistry(Collections.emptyList());
        functionCallingService = mock(FunctionCallingService.class);
        RagService ragService = mock(RagService.class);
        Map<String, OrchestrationStrategy> strategies = new HashMap<>();

        ModelRegistry modelRegistry = new ModelRegistry(
                "deepseek-v4-flash", "deepseek-v4-pro",
                "deepseek-v4-flash", "deepseek-v4-flash-vision-exp");

        when(memoryService.getHistory(anyString())).thenReturn(Collections.emptyList());
        when(memoryService.getStorageType()).thenReturn("memory");
        when(memoryService.getConversationIds()).thenReturn(Collections.emptySet());
        when(ragService.getVectorStoreType()).thenReturn("memory");

        ChatController controller = new ChatController(
                modelGateway, coordinatorAgent, agents,
                memoryService, toolRegistry, functionCallingService,
                ragService, strategies, modelRegistry);

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void defaultChatUsesRestrictedToolsWithoutFrontendFlag() throws Exception {
        when(functionCallingService.executeDefaultChat(anyString(), anyString(), anyList(), isNull()))
                .thenReturn("长沙明天天气查询失败，请稍后重试。");
        mockMvc.perform(post("/api/chat/simple")
                        .contentType("application/json")
                        .content("{\"message\":\"长沙明天天气\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response").value("长沙明天天气查询失败，请稍后重试。"))
                .andExpect(jsonPath("$.toolsUsed").value(true));
        verify(functionCallingService).executeDefaultChat(eq("长沙明天天气"), anyString(), anyList(), isNull());
        verifyNoInteractions(modelGateway);
    }

    @Test
    void explicitToolOptOutKeepsPlainChat() throws Exception {
        when(modelGateway.call(any())).thenReturn(
                com.kbqa.gateway.GatewayResponse.degraded("你好", null, null, 0));
        mockMvc.perform(post("/api/chat/simple")
                        .contentType("application/json")
                        .content("{\"message\":\"你好\",\"useTools\":\"false\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response").value("你好"))
                .andExpect(jsonPath("$.toolsUsed").value(false));
        verifyNoInteractions(functionCallingService);
    }

    @Test
    void emptyMessageReturns400() throws Exception {
        mockMvc.perform(post("/api/chat/simple")
                        .contentType("application/json")
                        .content("{\"message\":\"\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void nullMessageReturns400() throws Exception {
        mockMvc.perform(post("/api/chat/simple")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void overLengthMessageReturns400() throws Exception {
        String longMsg = "A".repeat(10001);
        mockMvc.perform(post("/api/chat/simple")
                        .contentType("application/json")
                        .content("{\"message\":\"" + longMsg + "\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownStrategyReturnsError() throws Exception {
        mockMvc.perform(post("/api/chat/orchestrate")
                        .contentType("application/json")
                        .content("{\"message\":\"test\",\"strategy\":\"nonexistent\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void getModelsReturnsList() throws Exception {
        mockMvc.perform(get("/api/chat/models"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").exists());
    }

    @Test
    void getStorageStatus() throws Exception {
        mockMvc.perform(get("/api/chat/storage-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memoryBackend").exists())
                .andExpect(jsonPath("$.vectorStoreBackend").exists());
    }

    @Test
    void getStrategiesEmptyByDefault() throws Exception {
        mockMvc.perform(get("/api/chat/strategies"))
                .andExpect(status().isOk());
    }

    @Test
    void getToolsEmptyByDefault() throws Exception {
        mockMvc.perform(get("/api/chat/tools"))
                .andExpect(status().isOk());
    }

    @Test
    void getHistoryEmptyByDefault() throws Exception {
        mockMvc.perform(get("/api/chat/history/default"))
                .andExpect(status().isOk());
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void sameConversationIdIsScopedPerUser() throws Exception {
        loginAs("user-a");
        mockMvc.perform(get("/api/chat/history/shared")).andExpect(status().isOk());
        verify(memoryService).getHistory("user-a::shared");

        loginAs("user-b");
        mockMvc.perform(get("/api/chat/history/shared")).andExpect(status().isOk());
        verify(memoryService).getHistory("user-b::shared");

        verify(memoryService, never()).getHistory("shared");
    }

    @Test
    void defaultConversationIsScopedPerUser() throws Exception {
        loginAs("user-a");
        mockMvc.perform(get("/api/chat/history/default")).andExpect(status().isOk());
        verify(memoryService).getHistory("user-a::default");

        loginAs("user-b");
        mockMvc.perform(get("/api/chat/history/default")).andExpect(status().isOk());
        verify(memoryService).getHistory("user-b::default");

        verify(memoryService, never()).getHistory("default");
    }

    @Test
    void clearHistoryIsScopedPerUser() throws Exception {
        loginAs("user-a");
        mockMvc.perform(delete("/api/chat/history/shared")).andExpect(status().isOk());
        verify(memoryService).clearHistory("user-a::shared");

        loginAs("user-b");
        mockMvc.perform(delete("/api/chat/history/shared")).andExpect(status().isOk());
        verify(memoryService).clearHistory("user-b::shared");

        verify(memoryService, never()).clearHistory("shared");
    }

    @Test
    void anonymousUsesSeparateKey() throws Exception {
        SecurityContextHolder.clearContext();
        mockMvc.perform(get("/api/chat/history/default")).andExpect(status().isOk());
        verify(memoryService).getHistory("anonymous::default");
        verify(memoryService, never()).getHistory("user-a::default");
    }

    @Test
    void postChatWritesScopedMemory() throws Exception {
        loginAs("user-a");
        mockMvc.perform(post("/api/chat/simple")
                        .contentType("application/json")
                        .content("{\"message\":\"hi\",\"conversationId\":\"shared\"}"))
                .andExpect(status().isOk());

        verify(memoryService).addUserMessage("user-a::shared", "hi");
        verify(memoryService).addAssistantMessage(eq("user-a::shared"), anyString());
        verify(memoryService, never()).addUserMessage("shared", "hi");
    }

    @Test
    void storageStatusCountsOnlyCurrentUserConversations() throws Exception {
        when(memoryService.getConversationIds())
                .thenReturn(Set.of("user-a::x", "user-b::y", "anonymous::z"));
        loginAs("user-a");
        mockMvc.perform(get("/api/chat/storage-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conversations").value(1));
    }

    private void loginAs(String userId) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        userId, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }
}
