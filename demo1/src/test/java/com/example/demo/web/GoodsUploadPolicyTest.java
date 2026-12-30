package com.example.demo.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.Arrays;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.example.demo.controller.GoodsController;

class GoodsUploadPolicyTest {
    private static final long MIB = 1024L * 1024;

    private MultipartFile image(String mime, long size) {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getContentType()).thenReturn(mime);
        when(file.getSize()).thenReturn(size);
        when(file.isEmpty()).thenReturn(size == 0);
        return file;
    }

    @Test void authoritativePolicyAndExactEndpointMatch() throws Exception {
        var policy = GoodsUploadPolicy.view();
        assertEquals(6, policy.get("maxImageCount"));
        assertEquals(5 * MIB, policy.get("maxImageBytes"));
        assertEquals(9 * MIB, policy.get("maxTotalBytes"));
        assertEquals(Set.of("image/jpeg","image/png","image/gif"), policy.get("allowedMimeTypes"));
        // Static path must resolve to metadata rather than the numeric /goods/{id} detail.
        MockMvcBuilders.standaloneSetup(new GoodsController()).build()
                .perform(get("/api/goods/upload-policy"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxImageCount").value(6))
                .andExpect(jsonPath("$.maxImageBytes").value(5242880))
                .andExpect(jsonPath("$.maxTotalBytes").value(9437184));
    }

    @Test void byteExactFivePlusFourAllowedButOneExtraRejectedBeforeDecode() {
        var five = image("image/png", 5 * MIB);
        var four = image("image/jpeg", 4 * MIB);
        assertDoesNotThrow(() -> GoodsUploadPolicy.validate(new MultipartFile[]{five, four}));
        var overflow = assertThrows(IllegalArgumentException.class, () ->
                GoodsUploadPolicy.validate(new MultipartFile[]{five, image("image/gif", 4 * MIB + 1)}));
        assertTrue(overflow.getMessage().contains("9 MiB"));
        assertThrows(IllegalArgumentException.class, () ->
                GoodsUploadPolicy.validate(new MultipartFile[]{image("image/png", 5 * MIB + 1)}));
    }

    @Test void omissionAllowedButExplicitEmptyInvalidMimeAndSevenFilesRejected() {
        assertDoesNotThrow(() -> GoodsUploadPolicy.validate(null));
        assertDoesNotThrow(() -> GoodsUploadPolicy.validate(new MultipartFile[0]));
        assertThrows(IllegalArgumentException.class, () ->
                GoodsUploadPolicy.validate(new MultipartFile[]{new MockMultipartFile("images","empty.png","image/png",new byte[0])}));
        assertThrows(IllegalArgumentException.class, () ->
                GoodsUploadPolicy.validate(new MultipartFile[]{null}));
        for (String type : Arrays.asList(null, "text/plain", "image/webp", "image/svg+xml")) {
            assertThrows(IllegalArgumentException.class, () ->
                    GoodsUploadPolicy.validate(new MultipartFile[]{image(type, 1)}));
        }
        MultipartFile[] six = new MultipartFile[6];
        Arrays.fill(six, image("image/png", 1));
        assertDoesNotThrow(() -> GoodsUploadPolicy.validate(six));
        MultipartFile[] seven = Arrays.copyOf(six, 7);
        seven[6] = image("image/gif", 1);
        assertThrows(IllegalArgumentException.class, () -> GoodsUploadPolicy.validate(seven));
    }
}
