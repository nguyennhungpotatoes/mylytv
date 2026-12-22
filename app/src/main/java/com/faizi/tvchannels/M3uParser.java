package com.faizi.tvchannels;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class M3uParser {

    private static final Map<String, Map<String, String>> REQUEST_HEADERS =
            new HashMap<String, Map<String, String>>();

    public static Map<String, String> getRequestHeaders(String url) {
        Map<String, String> headers = REQUEST_HEADERS.get(url);
        return headers == null ? new HashMap<String, String>() : new HashMap<String, String>(headers);
    }

    /** Parses an M3U/M3U8 playlist. #EXTINF gives name + optional group-title. */
    public static List<Channel> parse(BufferedReader r) throws IOException {
        List<Channel> out = new ArrayList<>();
        String line;
        String name = null;
        String category = null;
        Map<String, String> pendingHeaders = new LinkedHashMap<String, String>();
        while ((line = r.readLine()) != null) {
            line = line.trim();
            if (line.length() == 0) continue;
            if (line.startsWith("#EXTVLCOPT:http-user-agent=")) {
                pendingHeaders.put("User-Agent", valueAfterEquals(line));
            } else if (line.startsWith("#EXTVLCOPT:http-referrer=")) {
                pendingHeaders.put("Referer", valueAfterEquals(line));
            } else if (line.startsWith("#EXTVLCOPT:http-origin=")) {
                pendingHeaders.put("Origin", valueAfterEquals(line));
            } else if (line.startsWith("#KODIPROP:")) {
                parseKodiProp(line.substring(10), pendingHeaders);
            } else if (line.startsWith("#EXTINF")) {
                int comma = line.lastIndexOf(',');
                name = (comma >= 0 && comma + 1 < line.length())
                        ? line.substring(comma + 1).trim() : "Channel";
                category = primaryCategory(attr(line, "group-title"));
            } else if (line.startsWith("#")) {
                // #EXTM3U and comments are ignored.
            } else {
                out.add(new Channel(name != null ? name : line, line, category));
                if (!pendingHeaders.isEmpty()) {
                    REQUEST_HEADERS.put(line, new HashMap<String, String>(pendingHeaders));
                }
                name = null;
                category = null;
                pendingHeaders.clear();
            }
        }
        return out;
    }

    private static String valueAfterEquals(String line) {
        int equals = line.indexOf('=');
        return equals < 0 ? "" : line.substring(equals + 1).trim();
    }

    private static void parseKodiProp(String property, Map<String, String> headers) {
        int equals = property.indexOf('=');
        if (equals < 0) return;
        String key = property.substring(0, equals).trim().toLowerCase();
        String value = property.substring(equals + 1).trim();
        if (key.indexOf("stream_headers") >= 0 || key.indexOf("http_headers") >= 0) {
            String[] parts = value.split("&");
            for (String part : parts) {
                int separator = part.indexOf('=');
                if (separator <= 0) continue;
                String header = part.substring(0, separator).trim();
                String headerValue = part.substring(separator + 1).trim();
                if ("user-agent".equalsIgnoreCase(header)) headers.put("User-Agent", headerValue);
                else if ("referer".equalsIgnoreCase(header)) headers.put("Referer", headerValue);
                else if ("origin".equalsIgnoreCase(header)) headers.put("Origin", headerValue);
            }
        }
    }

    /** Extracts attr="value" from an #EXTINF line. */
    private static String attr(String line, String key) {
        String needle = key + "=\"";
        int i = line.indexOf(needle);
        if (i < 0) return null;
        int start = i + needle.length();
        int end = line.indexOf('"', start);
        if (end < 0) return null;
        return line.substring(start, end);
    }

    /** "Animation;Kids" -> "Kids"? No — keep first token, title-cased lightly. */
    private static String primaryCategory(String raw) {
        if (raw == null) return "Other";
        String c = raw.trim();
        int semi = c.indexOf(';');
        if (semi >= 0) c = c.substring(0, semi).trim();
        return c.length() == 0 ? "Other" : c;
    }

    private M3uParser() {}
}
