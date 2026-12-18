package io.github.stoicmonkie.campuswari.media;

/** The file is not an acceptable image. The message is generic and never echoes anything from the file. */
final class ImageRejectedException extends RuntimeException {

    ImageRejectedException(String message) {
        super(message);
    }
}
