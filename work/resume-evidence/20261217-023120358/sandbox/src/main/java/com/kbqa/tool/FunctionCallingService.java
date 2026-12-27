package com.kbqa.tool;

import com.kbqa.gateway.CallScene;
import com.kbqa.gateway.GatewayRequest;
import com.kbqa.gateway.ModelGateway;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

@Service
public class FunctionCallingService {

    private static final Pattern SIMULATED_TOOL_CALL = Pattern.compile(
            "(?is)<(?:weather_query|tool_call|function_call|tool_use|function_calls|invoke)\\b|"
                    + "<\\|tool[^>]*>|\"(?:tool_calls|function_call)\"\\s*:");
    private static final String SYSTEM_PROMPT = """
            你是AI助手，请用用户的语言直接回答。只能使用本次实际提供的工具。
            天气等实时信息必须先通过正式工具调用获得，不得凭记忆编造。
            结合对话历史理解追问，例如先问明天天气、再提供城市时仍应查询明天。
            城市不明时先询问城市。天气工具输入可使用 JSON 字符串，包含 city 和 date；
            date 可用今天、明天、后天或 yyyy-MM-dd。工具未覆盖的日期应明确说明无法查询。
            工具失败时明确告知暂时无法查询，不得编造结果。
            工具通过接口调用，不得在回答正文中用 XML、JSON 或代码块模拟调用。
            最终回答应是可读的自然语言，根据工具结果说明城市、日期和天气。
            普通聊天无需调用工具，直接回答即可。
            """;

    private final ModelGateway modelGateway;
    private final ToolRegistry toolRegistry;

    public FunctionCallingService(ModelGateway modelGateway, ToolRegistry toolRegistry) {
        this.modelGateway = modelGateway;
        this.toolRegistry = toolRegistry;
    }

    public String executeWithTools(String userInput, String model, List<Message> history) {
        return executeWithTools(userInput, model, history, null);
    }

    public String executeWithTools(String userInput, String model, List<Message> history, String clientApiKey) {
        return execute(userInput, model, history, clientApiKey,
                Arrays.asList((Object[]) toolRegistry.components()));
    }

    public String executeDefaultChat(String userInput, String model, List<Message> history, String clientApiKey) {
        return execute(userInput, model, history, clientApiKey, toolRegistry.defaultChatComponents());
    }

    private String execute(String userInput, String model, List<Message> history, String clientApiKey,
                           List<Object> tools) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(SYSTEM_PROMPT));
        if (history != null) {
            // 旧版已保存的模拟调用不应成为后续回答的范例，用户消息仍完整保留。
            history.stream().filter(message -> !(message instanceof AssistantMessage)
                    || !isSimulatedToolCall(message.getText())).forEach(messages::add);
        }
        messages.add(new UserMessage(userInput));

        for (int attempt = 0; attempt < 2; attempt++) {
            String response = modelGateway.call(GatewayRequest.builder(CallScene.FUNCTION_CALLING)
                    .messages(List.copyOf(messages))
                    .tools(tools)
                    .modelOverride(model)
                    .clientApiKey(clientApiKey)
                    .build()).content();
            if (response == null || response.isBlank()) {
                return "暂时未能生成有效回复，请稍后重试。";
            }
            if (!isSimulatedToolCall(response)) {
                return response;
            }
            messages.add(new SystemMessage("上次生成了模拟工具调用，未得到有效回答。请使用实际提供的工具接口，"
                    + "获得结果后用自然语言回答；无法查询时明确说明。不要输出调用标签或调用 JSON。"));
        }
        return "暂时未能完成有效查询，请稍后重试。";
    }

    private static boolean isSimulatedToolCall(String text) {
        return text != null && SIMULATED_TOOL_CALL.matcher(text).find();
    }
}
