package com.kbqa.audit;

import java.util.regex.Pattern;

/**
 * 审计详情脱敏（S5-C）：写审计前先抹掉凭据、令牌、邮箱与长数字串。
 *
 * <p>只做保守替换（宁可少留信息），不试图“识别所有秘密”；凭据本身不应出现在业务日志里。
 */
public final class LogSanitizer {

    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._\\-]+");
    private static final Pattern API_KEY = Pattern.compile("(?i)(api[_-]?key|token|secret)\\s*[=:]\\s*[^\\s,;]+");
    private static final Pattern SK_TOKEN = Pattern.compile("sk-[A-Za-z0-9_\\-]{8,}");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    private static final Pattern LONG_DIGITS = Pattern.compile("\\d{11,}");

    private LogSanitizer() {
    }

    public static String redact(String raw) {
        if (raw == null || raw.isBlank()) {
            return raw;
        }
        String value = BEARER.matcher(raw).replaceAll("Bearer ***");
        value = API_KEY.matcher(value).replaceAll("$1=***");
        value = SK_TOKEN.matcher(value).replaceAll("sk-***");
        value = EMAIL.matcher(value).replaceAll("***@***");
        value = LONG_DIGITS.matcher(value).replaceAll("***");
        return value;
    }
}
