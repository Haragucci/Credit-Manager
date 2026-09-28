package op.creditmanager.client.gui;

import java.io.IOException;
import java.io.InputStream;

final class BoundedResponseReader {
    byte[] read(InputStream input, int maximumBytes) throws IOException {
        if (maximumBytes < 1) throw new IllegalArgumentException("maximumBytes");
        byte[] bytes = input.readNBytes(maximumBytes + 1);
        if (bytes.length > maximumBytes) throw new IOException("Input exceeds permitted size");
        return bytes;
    }
}
