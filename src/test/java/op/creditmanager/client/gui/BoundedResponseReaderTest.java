package op.creditmanager.client.gui;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

class BoundedResponseReaderTest {
    @Test
    void acceptsExactLimitAndRejectsOversizedResponse() throws Exception {
        byte[] exact = new byte[]{1, 2, 3, 4};
        assertArrayEquals(exact, new BoundedResponseReader().read(new ByteArrayInputStream(exact), 4));
        assertThrows(IOException.class, () -> new BoundedResponseReader().read(
                new ByteArrayInputStream(new byte[]{1, 2, 3, 4, 5}), 4));
    }
}
