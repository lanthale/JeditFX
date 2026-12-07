package at.itarchitects.jeditfx;

import at.itarchitects.jeditfx.doc.LargeFileModel;
import java.text.DecimalFormat;
import javafx.beans.property.ObjectProperty;
import javafx.scene.Node;
import javafx.scene.control.Labeled;
import javafx.scene.text.Font;
import jfx.incubator.scene.control.richtext.LineNumberDecorator;

/**
 * Gutter showing physical line numbers: display lines that continue a long
 * line (after a soft break) are marked with an arrow instead of a number.
 */
public final class PhysicalLineNumberDecorator extends LineNumberDecorator {

    private static final String CONTINUATION = "↪";

    private final LargeFileModel model;
    private final ObjectProperty<Font> font;
    private final DecimalFormat format = new DecimalFormat("#,##0");

    public PhysicalLineNumberDecorator(LargeFileModel model, ObjectProperty<Font> font) {
        this.model = model;
        this.font = font;
    }

    @Override
    public Node getMeasurementNode(int index) {
        return bindFont(super.getMeasurementNode(index));
    }

    @Override
    public Node getNode(int index) {
        Node n = super.getNode(index);
        if (n instanceof Labeled l) {
            if (index > 0 && model.isContinued(index - 1)) {
                l.setText(CONTINUATION);
                l.getStyleClass().add("soft-break-marker");
            } else {
                l.setText(format.format(model.content().physicalLine(index) + 1L));
            }
        }
        return bindFont(n);
    }

    private Node bindFont(Node n) {
        if (n instanceof Labeled l) {
            l.fontProperty().bind(font);
        }
        return n;
    }
}
