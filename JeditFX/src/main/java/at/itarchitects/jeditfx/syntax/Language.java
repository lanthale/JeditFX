package at.itarchitects.jeditfx.syntax;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Line based, regular expression driven syntax definitions.
 * <p>
 * Each language is one pattern with named groups; the group name (lower case,
 * '_' replaced by '-') prefixed with "syn-" is the CSS style class of the
 * token. Tokenizing works on single lines, so it is independent of the file
 * size (multi line comments/strings are only recognized per line).
 */
public enum Language {

    PLAIN("Plain text", null),
    JAVA("Java", javaLike(
            "abstract|assert|boolean|break|byte|case|catch|char|class|const|continue|default|do|double|else|enum|exports|extends|final|finally|float|for|goto|if|implements|import|instanceof|int|interface|long|module|native|new|non-sealed|package|permits|private|protected|public|record|requires|return|sealed|short|static|strictfp|super|switch|synchronized|this|throw|throws|transient|try|var|void|volatile|while|yield|true|false|null")),
    JAVASCRIPT("JavaScript / TypeScript", javaLike(
            "async|await|break|case|catch|class|const|continue|debugger|default|delete|do|else|enum|export|extends|false|finally|for|function|if|implements|import|in|instanceof|interface|let|new|null|of|package|private|protected|public|return|static|super|switch|this|throw|true|try|type|typeof|undefined|var|void|while|with|yield")),
    C("C / C++ / C#", javaLike(
            "auto|bool|break|case|catch|char|class|const|constexpr|continue|default|delete|do|double|else|enum|explicit|extern|false|float|for|friend|goto|if|inline|int|long|namespace|new|nullptr|null|operator|private|protected|public|register|return|short|signed|sizeof|static|struct|switch|template|this|throw|true|try|typedef|typename|union|unsigned|using|virtual|void|volatile|while|#include|#define|#ifdef|#ifndef|#endif|#if|#else|#pragma")),
    XML("XML / HTML", "(?<COMMENT><!--.*?(-->|$))"
            + "|(?<TAG></?[\\w:.-]+|/?>|<\\?[\\w:-]*|\\?>)"
            + "|(?<ATTR>[\\w:.-]+(?=\\s*=))"
            + "|(?<STRING>\"[^\"]*\"|'[^']*')"
            + "|(?<ENTITY>&[#\\w]+;)"),
    JSON("JSON", "(?<ATTR>\"(?:[^\"\\\\]|\\\\.)*\"(?=\\s*:))"
            + "|(?<STRING>\"(?:[^\"\\\\]|\\\\.)*\"?)"
            + "|(?<NUMBER>-?\\b\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?\\b)"
            + "|(?<KEYWORD>\\b(?:true|false|null)\\b)"),
    CSS("CSS", "(?<COMMENT>/\\*.*?(\\*/|$))"
            + "|(?<STRING>\"[^\"]*\"|'[^']*')"
            + "|(?<ATTR>[\\w-]+(?=\\s*:))"
            + "|(?<NUMBER>#[0-9a-fA-F]{3,8}\\b|-?\\b\\d+(?:\\.\\d+)?(?:px|em|rem|pt|%|s|ms|vh|vw)?)"
            + "|(?<TAG>[.#]?[\\w-]+(?=[^{};]*\\{))"),
    SQL("SQL", "(?<COMMENT>--.*$|/\\*.*?(\\*/|$))"
            + "|(?<STRING>'(?:[^']|'')*'?)"
            + "|(?<KEYWORD>(?i)\\b(?:select|from|where|and|or|not|insert|into|values|update|set|delete|create|table|view|index|drop|alter|add|column|primary|key|foreign|references|join|inner|left|right|outer|full|on|as|group|by|order|having|limit|offset|union|all|distinct|null|is|in|like|between|exists|case|when|then|else|end|begin|commit|rollback|default|constraint|unique|asc|desc|count|sum|avg|min|max|with|returning|grant|revoke)\\b)"
            + "|(?<NUMBER>\\b\\d+(?:\\.\\d+)?\\b)"),
    PYTHON("Python", "(?<COMMENT>#.*$)"
            + "|(?<STRING>[rbfuRBFU]{0,2}(\"\"\"|'''|\"(?:[^\"\\\\]|\\\\.)*\"?|'(?:[^'\\\\]|\\\\.)*'?))"
            + "|(?<ANNOTATION>@[\\w.]+)"
            + "|(?<KEYWORD>\\b(?:False|None|True|and|as|assert|async|await|break|class|continue|def|del|elif|else|except|finally|for|from|global|if|import|in|is|lambda|nonlocal|not|or|pass|raise|return|try|while|with|yield|self|match|case)\\b)"
            + "|(?<NUMBER>\\b\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?j?\\b)"),
    SHELL("Shell", "(?<COMMENT>(?<![\\w$])#.*$)"
            + "|(?<STRING>\"(?:[^\"\\\\]|\\\\.)*\"?|'[^']*'?)"
            + "|(?<VARIABLE>\\$\\{[^}]*\\}|\\$\\w+|\\$[#?@*$!0-9])"
            + "|(?<KEYWORD>\\b(?:if|then|else|elif|fi|for|while|until|do|done|case|esac|in|function|return|exit|export|local|readonly|source|echo|cd|set|unset|shift|break|continue)\\b)"
            + "|(?<NUMBER>\\b\\d+\\b)"),
    PROPERTIES("Properties / INI / YAML", "(?<COMMENT>^\\s*[#;!].*$)"
            + "|(?<TAG>^\\s*\\[[^\\]]*\\])"
            + "|(?<ATTR>^\\s*[^=:#;!\\s][^=:]*?(?=\\s*[=:]))"
            + "|(?<STRING>\"[^\"]*\"|'[^']*')"
            + "|(?<NUMBER>\\b\\d+(?:\\.\\d+)?\\b)"
            + "|(?<KEYWORD>\\b(?:true|false|yes|no|on|off|null)\\b)"),
    LOG("Log file", "(?<LOGERROR>\\b(?:FATAL|SEVERE|ERROR|ERR|CRITICAL|Exception|Error)\\b.*$)"
            + "|(?<LOGWARN>\\b(?:WARN|WARNING)\\b)"
            + "|(?<LOGINFO>\\b(?:INFO|NOTICE)\\b)"
            + "|(?<LOGDEBUG>\\b(?:DEBUG|TRACE|FINE|FINER|FINEST)\\b)"
            + "|(?<TIMESTAMP>\\d{2,4}[-./]\\d{2}[-./]\\d{2,4}[ T]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?|\\b\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?\\b)"
            + "|(?<STRING>\"[^\"]*\")"
            + "|(?<NUMBER>\\b\\d+(?:\\.\\d+)?\\b)");

    /** A token of a line: [start, end) with a CSS style class. */
    public record Token(int start, int end, String styleClass) {

    }

    private static final Map<String, Language> EXTENSIONS = Map.ofEntries(
            Map.entry("java", JAVA), Map.entry("kt", JAVA), Map.entry("kts", JAVA), Map.entry("groovy", JAVA),
            Map.entry("scala", JAVA), Map.entry("gradle", JAVA),
            Map.entry("js", JAVASCRIPT), Map.entry("mjs", JAVASCRIPT), Map.entry("cjs", JAVASCRIPT),
            Map.entry("ts", JAVASCRIPT), Map.entry("tsx", JAVASCRIPT), Map.entry("jsx", JAVASCRIPT),
            Map.entry("c", C), Map.entry("h", C), Map.entry("cpp", C), Map.entry("hpp", C), Map.entry("cc", C),
            Map.entry("cs", C), Map.entry("go", C), Map.entry("rs", C), Map.entry("swift", C),
            Map.entry("xml", XML), Map.entry("html", XML), Map.entry("htm", XML), Map.entry("xhtml", XML),
            Map.entry("fxml", XML), Map.entry("svg", XML), Map.entry("xsd", XML), Map.entry("xsl", XML),
            Map.entry("pom", XML), Map.entry("plist", XML),
            Map.entry("json", JSON), Map.entry("css", CSS), Map.entry("scss", CSS), Map.entry("less", CSS),
            Map.entry("sql", SQL), Map.entry("py", PYTHON),
            Map.entry("sh", SHELL), Map.entry("bash", SHELL), Map.entry("zsh", SHELL), Map.entry("command", SHELL),
            Map.entry("properties", PROPERTIES), Map.entry("ini", PROPERTIES), Map.entry("cfg", PROPERTIES),
            Map.entry("conf", PROPERTIES), Map.entry("yml", PROPERTIES), Map.entry("yaml", PROPERTIES),
            Map.entry("toml", PROPERTIES), Map.entry("env", PROPERTIES),
            Map.entry("log", LOG), Map.entry("out", LOG));

    private final String displayName;
    private final Pattern pattern;
    private final List<String> groups;

    Language(String displayName, String regex) {
        this.displayName = displayName;
        this.pattern = regex == null ? null : Pattern.compile(regex);
        this.groups = regex == null ? List.of() : List.copyOf(this.pattern.namedGroups().keySet());
    }

    private static String javaLike(String keywords) {
        return "(?<COMMENT>//.*$|/\\*.*?(\\*/|$))"
                + "|(?<STRING>\"(?:[^\"\\\\]|\\\\.)*\"?|'(?:[^'\\\\]|\\\\.)*'?|`[^`]*`?)"
                + "|(?<ANNOTATION>@\\w+)"
                + "|(?<KEYWORD>(?<![\\w#])(?:" + keywords + ")\\b)"
                + "|(?<NUMBER>\\b(?:0[xX][0-9a-fA-F_]+|\\d[\\d_]*(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)[lLfFdD]?\\b)";
    }

    public String displayName() {
        return displayName;
    }

    @Override
    public String toString() {
        return displayName;
    }

    /** Lines longer than this are not tokenized (performance). */
    public static final int MAX_TOKENIZE_LENGTH = 20_000;

    /**
     * Maximum number of tokens per line: every token becomes a styled text
     * node, so dense content (minified JSON/JS) would otherwise create
     * thousands of nodes per row. The rest of the line stays uncolored.
     */
    public static final int MAX_TOKENS = 200;

    /** Splits a line into tokens (sorted, non overlapping). */
    public List<Token> tokenize(String line) {
        if (pattern == null || line.isEmpty() || line.length() > MAX_TOKENIZE_LENGTH) {
            return List.of();
        }
        List<Token> out = new ArrayList<>();
        Matcher m = pattern.matcher(line);
        while (out.size() < MAX_TOKENS && m.find()) {
            if (m.end() == m.start()) {
                continue;
            }
            for (String g : groups) {
                if (m.start(g) >= 0) {
                    out.add(new Token(m.start(), m.end(), styleClass(g)));
                    break;
                }
            }
        }
        return out;
    }

    private static String styleClass(String group) {
        return switch (group) {
            case "LOGERROR" -> "syn-log-error";
            case "LOGWARN" -> "syn-log-warn";
            case "LOGINFO" -> "syn-log-info";
            case "LOGDEBUG" -> "syn-log-debug";
            default -> "syn-" + group.toLowerCase(Locale.ROOT);
        };
    }

    /** Detects the language by file name. */
    public static Language detect(File file) {
        if (file == null) {
            return PLAIN;
        }
        String name = file.getName().toLowerCase(Locale.ROOT);
        if (name.equals("pom.xml")) {
            return XML;
        }
        if (name.endsWith(".log") || name.matches(".*\\.log\\.\\d+") || name.matches(".*\\.log\\.\\d{4}-\\d{2}-\\d{2}.*")) {
            return LOG;
        }
        if (name.equals("makefile") || name.equals("dockerfile") || name.startsWith(".bash") || name.startsWith(".zsh")) {
            return SHELL;
        }
        int dot = name.lastIndexOf('.');
        if (dot < 0) {
            return PLAIN;
        }
        return EXTENSIONS.getOrDefault(name.substring(dot + 1), PLAIN);
    }
}
