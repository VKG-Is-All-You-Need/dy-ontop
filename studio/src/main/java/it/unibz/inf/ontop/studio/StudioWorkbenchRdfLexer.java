package it.unibz.inf.ontop.studio;

import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMakerBase;
import org.fife.ui.rsyntaxtextarea.TokenTypes;

import javax.swing.text.Segment;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Line-oriented highlighting for Turtle and SPARQL; parsing remains in Ontop. */
public final class StudioWorkbenchRdfLexer extends TokenMakerBase {
    private static final Pattern TERMS = Pattern.compile(
            "(?<space>\\s+)|(?<comment>\\#.*)|(?<iri><[^<>\\s]*>)"
            + "|(?<literal>\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*')"
            + "|(?<variable>[?$][\\p{L}\\p{N}_]+)"
            + "|(?<name>@?[\\p{L}_][\\p{L}\\p{N}_-]*(?::[\\p{L}\\p{N}_-]*)?|:[\\p{L}\\p{N}_-]*)"
            + "|(?<number>\\d+(?:\\.\\d+)?)|.");
    private static final Set<String> KEYWORDS = Set.of(
            "PREFIX", "BASE", "@PREFIX", "@BASE", "SELECT", "ASK", "DESCRIBE", "CONSTRUCT",
            "WHERE", "FILTER", "DISTINCT", "OPTIONAL", "VALUES", "ORDER", "BY", "GROUP", "HAVING",
            "UNION", "MINUS", "BIND", "AS", "FROM", "NAMED", "GRAPH", "OFFSET", "LIMIT", "EXISTS",
            "NOT", "SERVICE", "ASC", "DESC", "REDUCED", "A", "TRUE", "FALSE");

    @Override public Token getTokenList(Segment line, int initialType, int startOffset) {
        resetTokenList();
        var matcher = TERMS.matcher(line);
        while (matcher.find()) {
            int type = TokenTypes.SEPARATOR;
            if (matcher.start("space") >= 0) type = TokenTypes.WHITESPACE;
            else if (matcher.start("comment") >= 0) type = TokenTypes.COMMENT_EOL;
            else if (matcher.start("iri") >= 0) type = TokenTypes.LITERAL_BACKQUOTE;
            else if (matcher.start("literal") >= 0) type = TokenTypes.LITERAL_STRING_DOUBLE_QUOTE;
            else if (matcher.start("variable") >= 0) type = TokenTypes.VARIABLE;
            else if (matcher.start("number") >= 0) type = TokenTypes.LITERAL_NUMBER_DECIMAL_INT;
            else if (matcher.start("name") >= 0) {
                type = KEYWORDS.contains(matcher.group().toUpperCase(Locale.ROOT))
                        ? TokenTypes.RESERVED_WORD : TokenTypes.IDENTIFIER;
            }
            addToken(line, line.offset + matcher.start(), line.offset + matcher.end() - 1, type,
                    startOffset + matcher.start());
        }
        addNullToken();
        return firstToken;
    }

    @Override public String[] getLineCommentStartAndEnd(int languageIndex) {
        return new String[]{"#", null};
    }
}
