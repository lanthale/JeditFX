package at.itarchitects.jeditfx.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import at.itarchitects.jeditfx.doc.FileBackedContent;
import at.itarchitects.jeditfx.syntax.Language;
import java.io.File;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class SearchAndSyntaxTest {

    private static FileBackedContent doc(String... lines) {
        FileBackedContent c = new FileBackedContent();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                c.insertLineBreak(i - 1, c.getText(i - 1).length());
            }
            c.insertTextSegment(i, 0, lines[i], null);
        }
        return c;
    }

    @Test
    void literalCaseInsensitiveSearch() throws Exception {
        FileBackedContent c = doc("Foo bar", "nothing", "a.b FOO foo", "x");
        Pattern p = SearchEngine.compile("foo", false);
        SearchEngine.Result r = SearchEngine.search(c.snapshot(), p, null, () -> false);
        assertEquals(3, r.matchCount());
        assertEquals(2, r.matchingLineCount());
        assertEquals(2, r.nextLine(0));
        assertEquals(-1, r.nextLine(2));
        assertEquals(0, r.previousLine(2));
        assertEquals(-1, r.previousLine(0));
        // literal: '.' is not a wildcard
        assertEquals(1, SearchEngine.search(c.snapshot(), SearchEngine.compile("a.b", false), null, () -> false).matchCount());
    }

    @Test
    void expertRegexSearch() throws Exception {
        FileBackedContent c = doc("id=12", "id=x", "id=345");
        SearchEngine.Result r = SearchEngine.search(c.snapshot(), SearchEngine.compile("id=\\d+", true), null, () -> false);
        assertEquals(2, r.matchCount());
        assertEquals(2, r.line(1));
    }

    @Test
    void languageDetectionAndTokens() {
        assertEquals(Language.JAVA, Language.detect(new File("A.java")));
        assertEquals(Language.XML, Language.detect(new File("pom.xml")));
        assertEquals(Language.LOG, Language.detect(new File("server.log.1")));
        assertEquals(Language.PLAIN, Language.detect(new File("readme")));

        List<Language.Token> t = Language.JAVA.tokenize("public int x = 42; // c");
        assertEquals("syn-keyword", t.get(0).styleClass());
        assertTrue(t.stream().anyMatch(k -> k.styleClass().equals("syn-number")));
        assertEquals("syn-comment", t.get(t.size() - 1).styleClass());

        List<Language.Token> x = Language.XML.tokenize("<a href=\"x\">");
        assertTrue(x.stream().anyMatch(k -> k.styleClass().equals("syn-attr")));
        assertTrue(x.stream().anyMatch(k -> k.styleClass().equals("syn-string")));

        List<Language.Token> l = Language.LOG.tokenize("2024-01-01 10:00:00 ERROR boom");
        assertEquals("syn-timestamp", l.get(0).styleClass());
        assertEquals("syn-log-error", l.get(1).styleClass());
    }
}
