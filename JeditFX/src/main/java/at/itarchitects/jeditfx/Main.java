package at.itarchitects.jeditfx;

/**
 * Launcher. Not a subclass of {@link javafx.application.Application}, so the
 * java launcher does not start JavaFX before {@link App#main} can prepare the
 * start (open file handling on macOS).
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        App.main(args);
    }
}
