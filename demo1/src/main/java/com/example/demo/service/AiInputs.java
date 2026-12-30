package com.example.demo.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit, allow-listed Java/Python API contract. Client fields are never forwarded wholesale. */
public final class AiInputs {
    public static final int MAX_QUESTION = 500;
    public static final int MAX_ENCODED_IMAGE = ((5 * 1024 * 1024 + 2) / 3) * 4;
    private static final Set<String> IMAGE_TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    private static final Set<String> SHARDS = Set.of("rules", "guides", "faq", "campus", "reference");

    private AiInputs() { }

    public static AiClient.RequestFailure invalid(String field) {
        return new AiClient.RequestFailure(400, field + " 格式或长度不符合要求");
    }

    public static String text(Map<?, ?> map, String key, int max) {
        Object raw = map == null ? null : map.get(key);
        if (raw == null) return "";
        if (!(raw instanceof String value)) throw invalid(key);
        return bounded(value, key, max);
    }

    public static String bounded(String text, String field, int max) {
        if (text == null) return "";
        if (text.codePointCount(0, text.length()) > max || text.indexOf('\0') >= 0) throw invalid(field);
        return text;
    }

    public static String require(String text, String field, int max) {
        text = bounded(text, field, max);
        if (text.isBlank()) throw invalid(field);
        return text.trim();
    }

    public static int range(int n, String field, int min, int max) {
        if (n < min || n > max) throw invalid(field);
        return n;
    }

    public static BigDecimal price(Map<?, ?> map, String field) {
        Object raw = map == null ? null : map.get(field);
        if (raw == null) return null;
        if (!(raw instanceof Number || raw instanceof String)) throw invalid(field);
        try {
            String s = raw.toString();
            if (s.length() > 32) throw invalid(field);
            BigDecimal price = new BigDecimal(s);
            if (price.signum() < 0 || price.compareTo(new BigDecimal("100000000.00")) > 0 ||
                    price.scale() > 2 || price.scale() < -10) throw invalid(field);
            return price;
        } catch (NumberFormatException e) {
            throw invalid(field);
        }
    }

    /** Report invalid roles rather than treating arbitrary client "system" roles as instructions. */
    public static List<Map<String, String>> turns(Map<?, ?> body, String key, int maxItems, int maxChars,
                                                  Set<String> roles) {
        Object raw = body == null ? null : body.get(key);
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> items) || items.size() > maxItems) throw invalid(key);
        List<Map<String, String>> output = new ArrayList<>(items.size());
        for (Object item : items) {
            if (!(item instanceof Map<?, ?> msg)) throw invalid(key);
            String role = text(msg, "role", 16);
            if (!roles.contains(role)) throw invalid("role");
            String content = text(msg, "content", maxChars);
            if (!content.isBlank()) output.add(Map.of("role", role, "content", content));
        }
        return List.copyOf(output);
    }

    public static Map<String, Object> knowledge(Map<?, ?> body) {
        if (body == null) throw invalid("知识条目");
        Map<String, Object> data = new LinkedHashMap<>();
        String id = text(body, "id", 80);
        if (!id.isBlank()) data.put("id", id(id));
        String shard = shard(text(body, "shard", 16));
        if (!shard.isBlank()) data.put("shard", shard);
        data.put("title", require(text(body, "title", 200), "title", 200));
        data.put("content", require(text(body, "content", 8000), "content", 8000));
        data.put("source", text(body, "source", 200));
        data.put("updated", text(body, "updated", 40));
        Object tags = body.get("tags");
        List<String> checked = new ArrayList<>();
        if (tags != null) {
            if (!(tags instanceof List<?> list) || list.size() > 30) throw invalid("tags");
            for (Object item : list) {
                if (!(item instanceof String value)) throw invalid("tags");
                value = bounded(value, "tags", 80).trim();
                if (!value.isBlank()) checked.add(value);
            }
        }
        data.put("tags", checked);
        return data;
    }

    /** The path is the immutable resource identity. Missing optional metadata
     * is left absent so the upstream locked update preserves it. */
    public static Map<String, Object> knowledgeUpdate(String pathId, Map<?, ?> body) {
        id(pathId);
        if (body == null) throw invalid("知识条目");
        if (body.containsKey("id") && !pathId.equals(body.get("id")))
            throw new AiClient.RequestFailure(400, "不能修改知识 ID");
        Map<String, Object> data = knowledge(body);
        if (!data.containsKey("shard")) throw invalid("shard");
        for (String field : List.of("tags", "source", "updated")) {
            if (!body.containsKey(field)) data.remove(field);
        }
        data.put("id", pathId);
        return data;
    }

    public static String id(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,80}")) throw invalid("id");
        return id;
    }

    public static String shard(String shard) {
        if (shard == null || shard.isBlank()) return "";
        if (!SHARDS.contains(shard)) throw invalid("shard");
        return shard;
    }

    /** Reject oversized encoded input before decoding. Verify image signature matches
     * declared MIME; Python repeats strict validation before inference. */
    public static String visionMime(String image, String mime) {
        if (image == null || image.isBlank() || image.length() > MAX_ENCODED_IMAGE) throw invalid("image");
        if (mime == null || mime.isBlank()) mime = "image/jpeg";
        if (!IMAGE_TYPES.contains(mime)) throw invalid("mime");
        if ((image.length() & 3) != 0) throw invalid("image");
        byte[] bytes;
        try {
            bytes = java.util.Base64.getDecoder().decode(image);
        } catch (IllegalArgumentException e) {
            throw invalid("image");
        }
        if (bytes.length > 5 * 1024 * 1024 || bytes.length < 12) throw invalid("image");
        boolean valid = switch (mime) {
            case "image/jpeg" -> (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255;
            case "image/png" -> (bytes[0] & 255) == 137 && bytes[1] == 80 && bytes[2] == 78 && bytes[3] == 71 &&
                    bytes[4] == 13 && bytes[5] == 10 && bytes[6] == 26 && bytes[7] == 10;
            case "image/gif" -> new String(bytes, 0, 6, java.nio.charset.StandardCharsets.US_ASCII).matches("GIF8[79]a");
            case "image/webp" -> new String(bytes, 0, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF") &&
                    new String(bytes, 8, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP");
            default -> false;
        };
        if (!valid) throw invalid("mime");
        return mime;
    }
}
