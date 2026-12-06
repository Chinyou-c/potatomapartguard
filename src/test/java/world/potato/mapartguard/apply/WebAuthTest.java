package world.potato.mapartguard.apply;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class WebAuthTest {
    @Test
    void signsPayloadAndBindsImageSignatureToApplicationAndExpiry() {
        String expected = "f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8";
        assertEquals(expected, WebAuth.sign("key", "The quick brown fox jumps over the lazy dog".getBytes(StandardCharsets.UTF_8)));
        String signature = WebAuth.imageSignature("key", 1, 500);
        assertTrue(WebAuth.matches(signature, WebAuth.imageSignature("key", 1, 500)));
        assertFalse(WebAuth.matches(signature, WebAuth.imageSignature("key", 2, 500)));
        assertFalse(WebAuth.matches(signature, WebAuth.imageSignature("key", 1, 600)));
        assertFalse(WebAuth.matches("key", signature));
        assertFalse(WebAuth.matches("", ""));
    }
}
