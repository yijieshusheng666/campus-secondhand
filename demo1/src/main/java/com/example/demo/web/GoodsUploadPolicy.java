package com.example.demo.web;

import java.util.Map;
import org.springframework.web.multipart.MultipartFile;

/** One server authority for listing image selection limits; multipart has separate transport limits.
 *  The 9 MiB image aggregate leaves room within the 10 MiB multipart request for text and headers.
 *  Image content is still independently decoded and normalized by SafeImages.
 */
public final class GoodsUploadPolicy {
    public static final int MAX_IMAGE_COUNT = 6;
    public static final long MAX_TOTAL_BYTES = 9L * 1024 * 1024;

    private GoodsUploadPolicy() {}

    public static Map<String, Object> view() {
        return Map.of(
                "maxImageCount", MAX_IMAGE_COUNT,
                "maxImageBytes", SafeImages.MAX_BYTES,
                "maxTotalBytes", MAX_TOTAL_BYTES,
                "allowedMimeTypes", SafeImages.UPLOAD_MIME_TYPES);
    }

    /** Reject the complete over-limit batch before moderation, decoding or any disk writes. */
    public static void validate(MultipartFile[] images) {
        if (images == null) return; // No images is a valid listing.
        if (images.length > MAX_IMAGE_COUNT) throw new IllegalArgumentException("最多上传" + MAX_IMAGE_COUNT + "张图片");
        long total = 0;
        for (MultipartFile image : images) {
            if (image == null || image.isEmpty() || image.getSize() <= 0 || image.getSize() > SafeImages.MAX_BYTES)
                throw new IllegalArgumentException("图片不能为空且单张最多" + SafeImages.MAX_BYTES / (1024 * 1024) + " MiB");
            if (!SafeImages.UPLOAD_MIME_TYPES.contains(image.getContentType() == null ? "" : image.getContentType()))
                throw new IllegalArgumentException("图片仅支持真实 JPEG/PNG/GIF 格式");
            // Individual lengths are bounded before addition, avoiding overflow.
            total += image.getSize();
            if (total > MAX_TOTAL_BYTES) throw new IllegalArgumentException("图片总大小不能超过" + MAX_TOTAL_BYTES / (1024 * 1024) + " MiB");
        }
    }
}
