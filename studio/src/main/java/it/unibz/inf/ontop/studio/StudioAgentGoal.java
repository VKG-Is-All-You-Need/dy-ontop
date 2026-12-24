package it.unibz.inf.ontop.studio;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Local intent routing for common workspace tasks, with an optional AI CLI classifier. */
enum StudioAgentGoal {
    CREATE_PROJECT, OPEN_PROJECT, VERSIONS, SAVE_VERSION, RESTORE_VERSION, GIT_VERSION, SKILLS,
    IMPORT, CONNECT_GRAPH, KNOWLEDGE_EXAMPLE, BUILD, GRAPH, OBJECTS, REVIEW, HISTORY, VALIDATE, DRAFT, AUTOMATION, GUIDE, UNKNOWN;

    private static final Pattern GREETING = Pattern.compile("(?:hi(?: there)?|hello(?: there)?|hey|你好|您好|哈喽|嗨)[ !！.。?？,，]*",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    static boolean isGreeting(String goal) {
        return GREETING.matcher(goal.strip()).matches();
    }

    static StudioAgentGoal local(String goal) {
        String input = goal.toLowerCase(Locale.ROOT);
        if (contains(input, "使用业务 skill", "打开业务 skill", "我的业务 skill", "open business skills", "my business skills")) return SKILLS;
        if (contains(input, "在哪里", "在哪看", "指给我", "提示", "气泡", "导览", "怎么用", "怎么导入",
                "show me where", "point to", "walkthrough", "highlight", "guide me", "where is")) return GUIDE;
        if (input.contains("项目") && contains(input, "新建", "创建", "建立")
                || input.contains("project") && contains(input, "create", "new project")) return CREATE_PROJECT;
        if (contains(input, "打开项目", "重新打开项目", "open a project", "open project")) return OPEN_PROJECT;
        if (contains(input, "git 记录", "用git", "用 git", "with git", "git version")) return GIT_VERSION;
        if (contains(input, "审计", "回执", "执行历史", "receipt", "audit", "execution history")) return HISTORY;
        if (contains(input, "恢复上一版", "恢复旧版", "恢复版本", "回到上一版", "restore version", "restore the previous")) return RESTORE_VERSION;
        if (contains(input, "保存版本", "记录版本", "save version", "snapshot")) return SAVE_VERSION;
        if (contains(input, "版本", "回溯", "项目历史", "revision", "versions", "project history")) return VERSIONS;
        if (contains(input, "维保文档示例", "设备维护示例", "maintenance document example")) return KNOWLEDGE_EXAMPLE;
        if (contains(input, "sparql", "neo4j") && contains(input, "连接", "接入", "导入", "connect", "import")) return CONNECT_GRAPH;
        if (contains(input, "导入", "接入", "连接数据库", "import", "bring in", "onboard", "connect my database")) return IMPORT;
        if (contains(input, "草拟", "动作草稿", "draft action", "design an action")) return DRAFT;
        if (contains(input, "回执", "审计", "历史", "receipt", "audit", "history")) return HISTORY;
        if (contains(input, "自动化", "automation")) return AUTOMATION;
        if (contains(input, "预检", "审批", "审阅", "确认预约", "可执行", "执行动作", "preflight", "approve", "review", "confirm booking")) return REVIEW;
        if (contains(input, "校验", "验证", "validate", "check config")) return VALIDATE;
        if (contains(input, "建图", "生成", "建立", "build", "create a graph", "generate")) return BUILD;
        if (contains(input, "图谱", "本体", "关系", "graph", "ontology", "relationship")) return GRAPH;
        if (contains(input, "对象", "待办", "预约", "清单", "objects", "bookings", "work queue", "list")) return OBJECTS;
        return UNKNOWN;
    }

    static StudioAgentGoal classify(String goal, StudioAiCli.Provider provider, String executable) throws Exception {
        if (provider == null) return local(goal);
        var command = StudioAiCli.find(provider, executable);
        if (command.isEmpty()) throw new StudioAiCli.Failure("missing");
        String allowed = Arrays.stream(values()).map(Enum::name).collect(Collectors.joining(", "));
        var answer = StudioAiCli.generate(provider, command,
                "Classify the user's Dynamic Ontop Studio goal into one of " + allowed
                        + ". Return only a JSON object with schemaVersion 1 and a string intent from that list.\n"
                        + "User goal:\n" + goal);
        if (answer.path("schemaVersion").asInt() != 1 || !Set.of("schemaVersion", "intent").containsAll(fieldNames(answer))) {
            return UNKNOWN;
        }
        try { return valueOf(answer.path("intent").asText()); }
        catch (IllegalArgumentException unrecognized) { return UNKNOWN; }
    }

    private static Set<String> fieldNames(com.fasterxml.jackson.databind.JsonNode value) {
        var names = new java.util.HashSet<String>();
        value.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static boolean contains(String text, String... candidates) {
        return Arrays.stream(candidates).anyMatch(text::contains);
    }
}
