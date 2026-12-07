package at.itarchitects.jeditfx.syntax;

import at.itarchitects.jeditfx.doc.LargeFileModel;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jfx.incubator.scene.control.richtext.SyntaxDecorator;
import jfx.incubator.scene.control.richtext.TextPos;
import jfx.incubator.scene.control.richtext.model.CodeTextModel;
import jfx.incubator.scene.control.richtext.model.RichParagraph;

/**
 * Syntax decorator that colors one paragraph at a time (only visible
 * paragraphs are requested by the control) and overlays the matches of the
 * current search pattern.
 */
public final class HighlightingDecorator implements SyntaxDecorator {

    /** Longest line for which search matches are highlighted. */
    private static final int MAX_SEARCH_LENGTH = 1_000_000;

    private final Language language;
    private final Pattern searchPattern;

    public HighlightingDecorator(Language language, Pattern searchPattern) {
        this.language = language == null ? Language.PLAIN : language;
        this.searchPattern = searchPattern;
    }

    public Language language() {
        return language;
    }

    public Pattern searchPattern() {
        return searchPattern;
    }

    /** Returns a decorator with the same language and a new search pattern. */
    public HighlightingDecorator withSearch(Pattern p) {
        return new HighlightingDecorator(language, p);
    }

    /** Returns a decorator with the same search and another language. */
    public HighlightingDecorator withLanguage(Language l) {
        return new HighlightingDecorator(l, searchPattern);
    }

    @Override
    public RichParagraph createRichParagraph(CodeTextModel model, int index) {
        String text = model.getPlainText(index);
        RichParagraph.Builder b = RichParagraph.builder();
        List<Language.Token> tokens = language.tokenize(text);
        if (tokens.isEmpty()) {
            b.addSegment(text);
        } else {
            int pos = 0;
            for (Language.Token t : tokens) {
                if (t.start() > pos) {
                    b.addSegment(text.substring(pos, t.start()));
                }
                b.addWithStyleNames(text.substring(t.start(), t.end()), t.styleClass());
                pos = t.end();
            }
            if (pos < text.length()) {
                b.addSegment(text.substring(pos));
            }
        }
        if (searchPattern != null && text.length() <= MAX_SEARCH_LENGTH) {
            addSearchHighlights(model, index, text, b);
        }
        return b.build();
    }

    /**
     * Highlights the matches in a row. When the physical line is split by
     * soft breaks, matches crossing the border to the previous or next row
     * are highlighted too.
     */
    private void addSearchHighlights(CodeTextModel model, int index, String text, RichParagraph.Builder b) {
        LargeFileModel lm = model instanceof LargeFileModel x ? x : null;
        int len = text.length();
        // matches starting in this row (may reach into the next row)
        boolean cont = lm != null && lm.isContinued(index) && index + 1 < model.size();
        String joined = cont ? text + model.getPlainText(index + 1) : text;
        Matcher m = searchPattern.matcher(joined);
        while (m.find()) {
            if (m.start() >= len) {
                break;
            }
            int end = Math.min(m.end(), len);
            if (end > m.start()) {
                b.addHighlight(m.start(), end - m.start(), "search-highlight");
            }
        }
        // matches starting in the previous row and reaching into this row
        if (lm != null && index > 0 && lm.isContinued(index - 1)) {
            String prev = model.getPlainText(index - 1);
            int plen = prev.length();
            Matcher pm = searchPattern.matcher(prev + text);
            while (pm.find()) {
                if (pm.start() >= plen) {
                    break;
                }
                if (pm.end() > plen) {
                    b.addHighlight(0, Math.min(pm.end(), plen + len) - plen, "search-highlight");
                }
            }
        }
    }

    @Override
    public void handleChange(CodeTextModel model, TextPos start, TextPos end, int charsTop, int linesAdded, int charsBottom) {
        // stateless: every paragraph is decorated on its own
    }
}
