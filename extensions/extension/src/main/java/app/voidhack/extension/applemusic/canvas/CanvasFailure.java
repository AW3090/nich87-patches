package app.voidhack.extension.applemusic.canvas;

import java.io.IOException;

/** Keeps the HTTP status independent of the localized message. */
final class CanvasFailure extends IOException {
    final String key;
    final int status;
    final Object[] arguments;

    CanvasFailure(String key) {
        this(key, 0, new Object[0]);
    }

    CanvasFailure(String key, int status) {
        this(key, status, status);
    }

    CanvasFailure(String key, int status, Object... arguments) {
        super(status == 0 ? key : key + " HTTP " + status);
        this.key = key;
        this.status = status;
        this.arguments = arguments;
    }
}
