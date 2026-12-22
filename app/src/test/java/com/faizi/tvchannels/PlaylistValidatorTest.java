package com.faizi.tvchannels;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Unit test cho logic validate M3U playlist
 */
public class PlaylistValidatorTest {

    @Test
    public void testValidPlaylist() {
        String valid = "#EXTM3U\n" +
                       "#EXTINF:-1 group-title=\"Vietnam\",VTV1\n" +
                       "https://example.com/vtv1.m3u8\n";
        assertTrue("Valid playlist should pass", isValidM3U(valid));
    }

    @Test
    public void testEmptyPlaylist() {
        assertFalse("Empty playlist should fail", isValidM3U(""));
        assertFalse("Whitespace only should fail", isValidM3U("   \n  "));
    }

    @Test
    public void testNoHeader() {
        String noHeader = "#EXTINF:-1,Channel\n" +
                          "http://example.com/stream.m3u8\n";
        assertFalse("Missing #EXTM3U header should fail", isValidM3U(noHeader));
    }

    @Test
    public void testNoChannels() {
        String noChannels = "#EXTM3U\n" +
                            "# Just comments\n";
        assertFalse("No channels should fail", isValidM3U(noChannels));
    }

    @Test
    public void testHTMLError() {
        String html = "<html><body>404 Not Found</body></html>\n";
        assertFalse("HTML error page should fail", isValidM3U(html));
    }

    @Test
    public void testWithBOM() {
        String withBOM = "\uFEFF#EXTM3U\n" +
                         "#EXTINF:-1,Channel\n" +
                         "http://example.com/stream.m3u8\n";
        assertTrue("Playlist with BOM should pass", isValidM3U(withBOM));
    }

    @Test
    public void testHTTPandHTTPS() {
        String mixed = "#EXTM3U\n" +
                       "#EXTINF:-1,HTTP Channel\n" +
                       "http://example.com/http.m3u8\n" +
                       "#EXTINF:-1,HTTPS Channel\n" +
                       "https://example.com/https.m3u8\n";
        assertTrue("Both HTTP and HTTPS URLs should be accepted", isValidM3U(mixed));
    }

    @Test
    public void testInvalidURL() {
        String invalid = "#EXTM3U\n" +
                         "#EXTINF:-1,Channel\n" +
                         "ftp://example.com/stream.m3u8\n";
        assertFalse("Non-HTTP(S) URL should fail", isValidM3U(invalid));
    }

    // ---- Helper method mirroring PlaylistUpdater logic ----

    private boolean isValidM3U(String content) {
        if (content == null || content.length() == 0) {
            return false;
        }

        // Loại BOM nếu có
        if (content.startsWith("\uFEFF")) {
            content = content.substring(1);
        }

        String[] lines = content.split("\\r?\\n");
        boolean foundHeader = false;
        boolean foundChannel = false;
        boolean expectingUrl = false;

        for (String line : lines) {
            line = line.trim();
            if (line.length() == 0) continue;

            if (!foundHeader) {
                if (line.startsWith("#EXTM3U")) {
                    foundHeader = true;
                }
                continue;
            }

            if (line.startsWith("#EXTINF:")) {
                expectingUrl = true;
            } else if (!line.startsWith("#")) {
                // URL line
                if (expectingUrl && (line.startsWith("http://") || line.startsWith("https://"))) {
                    foundChannel = true;
                    expectingUrl = false;
                }
            }
        }

        return foundHeader && foundChannel;
    }
}
