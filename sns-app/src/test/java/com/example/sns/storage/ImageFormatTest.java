package com.example.sns.storage;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.example.sns.entity.User;
import com.example.sns.exception.ImageBusyException;
import com.example.sns.service.FileStorageService;
import com.example.sns.service.ImageReencoder;
import com.example.sns.support.S3TestContainer;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 형식마다 다른 처리(색, WebP, 움직이는 GIF)와 동시 처리 상한 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = S3TestContainer.class)
@Transactional
class ImageFormatTest {

    @Autowired MockMvc mockMvc;
    @Autowired TestUsers testUsers;
    @Autowired ImageReencoder reencoder;
    @Autowired FileStorageService fileStorageService;

    private User user;

    @BeforeEach
    void setUp() {
        user = testUsers.create("imgformat");
    }

    @Test
    @DisplayName("Display P3 프로파일이 붙은 JPEG와 PNG는 sRGB로 바꿔 저장한다")
    void Display_P3() throws Exception {
        BufferedImage image = TestImages.solid(64, 64, new Color(200, 100, 50));
        byte[] icc = displayP3();
        byte[] jpeg = TestImages.jpegWithSegment(image, 0xE2,
                TestImages.concat("ICC_PROFILE\0\u0001\u0001".getBytes(ISO_8859_1), icc));
        byte[] compressed = deflate(icc);
        byte[] png = pngWithChunk(TestImages.encode("png", image), "iCCP",
                TestImages.concat("p3\0\0".getBytes(ISO_8859_1), compressed));

        BufferedImage clear = TestImages.transparentSquare(64, 64);
        byte[] transparent = pngWithChunk(TestImages.encode("png", clear), "iCCP",
                TestImages.concat("p3\0\0".getBytes(ISO_8859_1), compressed));
        assertThat(image(uploadPost(transparent)).getRGB(63, 63) >>> 24).isZero();

        for (byte[] photo : new byte[][]{jpeg, png}) {
            // P3의 (200, 100, 50)은 sRGB로 약 (215, 95, 38)이다
            Color color = new Color(image(uploadPost(photo)).getRGB(32, 32));
            assertThat(color.getRed()).as(photo[1] == (byte) 0xD8 ? "JPEG" : "PNG").isBetween(210, 221);
            assertThat(color.getBlue()).isBetween(30, 44);
        }
    }

    @Test
    @DisplayName("회색조 PNG의 밝기가 그대로다")
    void 회색조() throws Exception {
        BufferedImage gray = new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_GRAY);
        int[] samples = new int[64 * 64];
        Arrays.fill(samples, 128);
        gray.getRaster().setPixels(0, 0, 64, 64, samples);

        assertThat(new Color(image(uploadPost(TestImages.encode("png", gray))).getRGB(32, 32)).getRed())
                .isBetween(126, 130);
    }

    @Test
    @DisplayName("CMYK JPEG도 저장된다")
    void CMYK() throws Exception {
        WritableRaster raster = Raster.createInterleavedRaster(0, 64, 64, 4, null);
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            writer.write(null, new IIOImage(raster, null, null), null);
        }

        assertSize(image(uploadPost(bytes.toByteArray())), 64, 64);
    }

    @Test
    @DisplayName("WebP를 읽어 JPEG로, 투명하면 PNG로 저장한다")
    void WebP() throws Exception {
        String url = uploadPost(resource("opaque.webp"));
        assertThat(download(url).getContentType()).isEqualTo("image/jpeg");
        assertSize(image(url), 1600, 800);
        assertRed(image(url).getRGB(100, 100));

        MockHttpServletResponse transparent = download(uploadPost(resource("transparent.webp")));
        assertThat(transparent.getContentType()).isEqualTo("image/png");
        assertThat(TestImages.decode(transparent.getContentAsByteArray()).getRGB(399, 399) >>> 24).isZero();
    }

    @Test
    @DisplayName("WebP와 PNG의 EXIF 회전 정보도 적용한다")
    void WebP와_PNG의_회전() throws Exception {
        byte[] tiff = tiffOrientation(6);
        byte[] vp8 = vp8Chunk();
        byte[] webp = riff(chunk("VP8X", vp8x(0x08, 2000, 1000)), vp8, chunk("EXIF", tiff));
        byte[] png = pngWithChunk(TestImages.encode("png", TestImages.solid(200, 100, Color.RED)), "eXIf", tiff);

        assertSize(image(uploadPost(webp)), 800, 1600);
        assertSize(image(uploadPost(png)), 100, 200);
    }

    @Test
    @DisplayName("WebP의 캔버스 크기가 작아도 프레임의 픽셀이 아주 크면 디코딩 전에 400")
    void WebP의_프레임_크기() throws Exception {
        byte[] huge = vp8Chunk();
        // 청크 헤더 8바이트, 프레임 태그와 시작 코드 6바이트 뒤가 가로, 세로(14비트)다
        ByteBuffer.wrap(huge).order(ByteOrder.LITTLE_ENDIAN).putShort(14, (short) 16383).putShort(16, (short) 16383);

        MockHttpServletResponse response = upload(riff(chunk("VP8X", vp8x(0, 100, 100)), huge));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("픽셀");
    }

    @Test
    @DisplayName("progressive나 컴포넌트를 나눠 담은 JPEG는 1,600만 화소를 넘으면 디코딩 전에 400")
    void 스캔이_여러_개인_JPEG의_상한() throws Exception {
        // 헤더만 있다. 상한을 지나 디코딩까지 갔다면 "손상" 문구가 나온다
        assertTooLarge(jpegHeader(0xC2, 3), "1,600만");
        assertTooLarge(jpegHeader(0xC0, 1), "1,600만");
        assertThat(upload(progressive(TestImages.solid(400, 300, Color.RED))).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("보통의 JPEG는 1,600만 화소를 넘어도 저장되고 5,000만 화소까지 받는다")
    void 보통_JPEG의_상한() throws Exception {
        assertSize(image(uploadPost(TestImages.encode("jpg", TestImages.solid(4100, 4000, Color.RED)))), 1600, 1561);
        assertTooLarge(jpegHeader(0xC0, 3, 8000, 6500), "5,000만");
    }

    @Test
    @DisplayName("WebP는 캔버스 크기와 프레임 크기 모두 1,600만 화소까지")
    void WebP의_상한() throws Exception {
        byte[] large = vp8Chunk();
        ByteBuffer.wrap(large).order(ByteOrder.LITTLE_ENDIAN).putShort(14, (short) 4100).putShort(16, (short) 4000);

        assertTooLarge(riff(chunk("VP8X", vp8x(0, 100, 100)), large), "1,600만");
        assertTooLarge(riff(chunk("VP8X", vp8x(0, 4100, 4000)), vp8Chunk()), "1,600만");
        assertTooLarge(riff(large), "1,600만");
    }

    @Test
    @DisplayName("PNG의 색 프로파일이 풀었을 때 지나치게 크면 400")
    void 너무_큰_색_프로파일() throws Exception {
        byte[] png = pngWithChunk(TestImages.encode("png", TestImages.solid(8, 8, Color.RED)), "iCCP",
                TestImages.concat("p3\0\0".getBytes(ISO_8859_1), deflate(TestImages.concat(displayP3(), new byte[2 * 1024 * 1024]))));

        assertThat(upload(png).getStatus()).isEqualTo(400);
    }

    @Test
    @DisplayName("EXIF만 깨진 사진은 회전 없이 저장한다")
    void 깨진_EXIF() throws Exception {
        BufferedImage image = TestImages.solid(200, 100, Color.RED);
        byte[] garbage = "XXXXXXXXXXXX".getBytes(ISO_8859_1);

        for (byte[] photo : new byte[][]{
                TestImages.jpegWithSegment(image, 0xE1,
                        TestImages.concat("Exif\0\0".getBytes(ISO_8859_1), garbage)),
                pngWithChunk(TestImages.encode("png", image), "eXIf", garbage),
                riff(chunk("VP8X", vp8x(0x08, 2000, 1000)), vp8Chunk(), chunk("EXIF", garbage))}) {
            BufferedImage stored = image(uploadPost(photo));
            assertThat(stored.getWidth()).isGreaterThan(stored.getHeight());
        }
    }

    @Test
    @DisplayName("움직이는 WebP는 첫 프레임만 저장한다")
    void 움직이는_WebP() throws Exception {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.writeBytes(new byte[6]);                       // 위치 (0, 0)
        frame.writeBytes(uint24(1999));
        frame.writeBytes(uint24(999));
        frame.writeBytes(new byte[]{100, 0, 0, 0});          // 지연 시간, 옵션
        frame.writeBytes(vp8Chunk());
        byte[] animated = riff(chunk("VP8X", vp8x(0x02, 2000, 1000)), chunk("ANIM", new byte[6]),
                chunk("ANMF", frame.toByteArray()), chunk("ANMF", frame.toByteArray()));

        String url = uploadPost(animated);

        assertThat(url).endsWith("_1600").doesNotContain("_gif");
        assertSize(image(url), 1600, 800);
        assertRed(image(url).getRGB(100, 100));
    }

    @Test
    @DisplayName("움직이는 GIF는 첫 프레임의 정지 사진 두 장과, 메타데이터를 버린 GIF를 저장한다")
    void 움직이는_GIF() throws Exception {
        String url = uploadPost(animatedGif());

        assertThat(url).endsWith("_gif_1600");
        String base = url.substring(0, url.length() - "_1600".length());
        for (String still : new String[]{url, base + "_640"}) {
            assertThat(download(still).getContentType()).isEqualTo("image/jpeg");
            assertRed(image(still).getRGB(10, 10));
        }
        MockHttpServletResponse gif = download(base);
        assertThat(gif.getContentType()).isEqualTo("image/gif");
        String stored = new String(gif.getContentAsByteArray(), ISO_8859_1);
        assertThat(stored).contains("NETSCAPE2.0").doesNotContain("secret-comment", "XMP DataXMP", "secret-trailing");
        assertThat(stored).endsWith(";");
        ImageReader reader = ImageIO.getImageReadersByFormatName("gif").next();
        reader.setInput(new MemoryCacheImageInputStream(new ByteArrayInputStream(gif.getContentAsByteArray())));
        assertThat(reader.getNumImages(true)).isEqualTo(2);
        assertThat(new Color(reader.read(1).getRGB(10, 10))).isEqualTo(Color.BLUE);
    }

    @Test
    @DisplayName("프레임이 하나인 GIF는 일반 사진이다")
    void 정지_GIF() throws Exception {
        String url = uploadPost(TestImages.encode("gif", TestImages.solid(100, 50, Color.RED)));

        assertThat(url).doesNotContain("_gif");
        assertThat(download(url).getContentType()).isEqualTo("image/jpeg");
        assertSize(image(url), 100, 50);
    }

    @Test
    @DisplayName("첫 프레임이 GIF 캔버스보다 작으면 캔버스 크기의 투명한 바탕에 놓는다")
    void GIF_캔버스보다_작은_프레임() throws Exception {
        byte[] gif = TestImages.encode("gif", TestImages.solid(100, 50, Color.RED));
        gif[6] = (byte) 200;   // logical screen 너비만 늘린다

        BufferedImage stored = image(uploadPost(gif));

        assertSize(stored, 200, 50);
        assertThat(stored.getRGB(199, 0) >>> 24).isZero();
    }

    @Test
    @DisplayName("프로필 사진으로 올린 움직이는 GIF는 첫 프레임만 저장한다")
    void 프로필_GIF() throws Exception {
        String body = mockMvc.perform(multipart("/api/users/profile-image")
                        .file(new MockMultipartFile("profileImage", "a.gif", "image/gif", animatedGif()))
                        .cookie(testUsers.cookie(user)))
                .andReturn().getResponse().getContentAsString();
        String url = new ObjectMapper().readTree(body).get("imageUrl").asText();

        assertThat(url).doesNotContain("_gif");
        assertThat(download(url).getContentType()).isEqualTo("image/jpeg");
    }

    @Test
    @DisplayName("처리 중인 사진이 상한이면 기다리다가 503")
    void 동시_처리_상한() throws Exception {
        Semaphore slots = (Semaphore) ReflectionTestUtils.getField(reencoder, "slots");
        assertThat(slots.availablePermits()).isEqualTo(2);
        slots.acquire(2);
        try {
            MockHttpServletResponse response = upload(TestImages.PNG);

            AtomicInteger reads = new AtomicInteger();
            MockMultipartFile file = new MockMultipartFile("image", "a.png", "image/png", TestImages.PNG) {
                @Override
                public byte[] getBytes() throws IOException {
                    reads.incrementAndGet();
                    return super.getBytes();
                }
            };
            assertThatThrownBy(() -> fileStorageService.storeProfileImage(file, "profile_0"))
                    .isInstanceOf(ImageBusyException.class);
            assertThat(reads).hasValue(0);

            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("다시 시도");
        } finally {
            slots.release(2);
        }
        assertThat(upload(TestImages.PNG).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("전체를 메모리에 올리는 사진은 한 장씩만 처리하고, 그동안에도 보통 JPEG는 처리한다")
    void 전체를_올리는_형식은_한_장씩() throws Exception {
        Semaphore slot = (Semaphore) ReflectionTestUtils.getField(reencoder, "bufferedSlot");
        byte[] progressive = progressive(TestImages.solid(40, 30, Color.RED));
        byte[] webp = resource("opaque.webp");
        slot.acquire();
        try {
            assertThat(upload(progressive).getStatus()).isEqualTo(503);
            assertThat(upload(webp).getStatus()).isEqualTo(503);
            assertThat(upload(TestImages.encode("jpg", TestImages.solid(40, 30, Color.RED))).getStatus())
                    .isEqualTo(200);
        } finally {
            slot.release();
        }
        assertThat(upload(progressive).getStatus()).isEqualTo(200);
        assertThat(upload(webp).getStatus()).isEqualTo(200);
        assertThat(slot.availablePermits()).isEqualTo(1);
    }

    private void assertTooLarge(byte[] photo, String limit) throws Exception {
        MockHttpServletResponse response = upload(photo);

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("픽셀", limit);
    }

    private static byte[] jpegHeader(int frameType, int componentsInFirstScan) {
        return jpegHeader(frameType, componentsInFirstScan, 4100, 4000);
    }

    /** 컴포넌트 3개인 JPEG의 헤더(SOI, SOF, 첫 SOS) */
    private static byte[] jpegHeader(int frameType, int componentsInFirstScan, int width, int height) {
        ByteBuffer header = ByteBuffer.allocate(2 + 19 + 8 + 2 * componentsInFirstScan);
        header.putShort((short) 0xFFD8);
        header.put((byte) 0xFF).put((byte) frameType).putShort((short) 17).put((byte) 8)
                .putShort((short) height).putShort((short) width).put((byte) 3)
                .put(new byte[]{1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0});
        header.putShort((short) 0xFFDA).putShort((short) (6 + 2 * componentsInFirstScan))
                .put((byte) componentsInFirstScan);
        for (int i = 1; i <= componentsInFirstScan; i++) {
            header.put((byte) i).put((byte) 0);
        }
        header.put(new byte[]{0, 63, 0});
        return header.array();
    }

    private static byte[] progressive(BufferedImage image) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        param.setProgressiveMode(ImageWriteParam.MODE_DEFAULT);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), param);
        }
        return bytes.toByteArray();
    }

    private static byte[] deflate(byte[] data) throws IOException {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(compressed)) {
            deflater.write(data);
        }
        return compressed.toByteArray();
    }

    /** 빨강, 파랑 두 프레임에 반복 설정, 주석, XMP, trailer 뒤의 바이트를 붙인 GIF */
    private static byte[] animatedGif() throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            writer.setOutput(output);
            writer.prepareWriteSequence(null);
            writer.writeToSequence(new IIOImage(TestImages.solid(64, 64, Color.RED), null, null), null);
            writer.writeToSequence(new IIOImage(TestImages.solid(64, 64, Color.BLUE), null, null), null);
            writer.endWriteSequence();
        }
        byte[] gif = bytes.toByteArray();
        int first = 13 + ((gif[10] & 0x80) == 0 ? 0 : 3 << ((gif[10] & 7) + 1));
        String blocks = "!\u00FF\u000BNETSCAPE2.0\u0003\u0001\0\0\0"
                + "!\u00FE\u000Esecret-comment\0"
                + "!\u00FF\u000BXMP DataXMP\u0003gps\0";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(gif, 0, first);
        out.writeBytes(blocks.getBytes(ISO_8859_1));
        out.write(gif, first, gif.length - first);
        out.writeBytes("secret-trailing".getBytes(ISO_8859_1));
        return out.toByteArray();
    }

    /** sRGB 프로파일의 원색 좌표만 Display P3로 바꾼다. 밝기 곡선은 둘이 같다 */
    private static byte[] displayP3() {
        ICC_Profile profile = ICC_Profile.getInstance(ColorSpace.CS_sRGB);
        profile = ICC_Profile.getInstance(profile.getData());
        setXyz(profile, ICC_Profile.icSigRedColorantTag, 0.5151, 0.2412, -0.0011);
        setXyz(profile, ICC_Profile.icSigGreenColorantTag, 0.2920, 0.6922, 0.0419);
        setXyz(profile, ICC_Profile.icSigBlueColorantTag, 0.1571, 0.0666, 0.7841);
        return profile.getData();
    }

    private static void setXyz(ICC_Profile profile, int tag, double x, double y, double z) {
        ByteBuffer data = ByteBuffer.allocate(20);
        data.put("XYZ ".getBytes(ISO_8859_1)).putInt(0);
        for (double value : new double[]{x, y, z}) {
            data.putInt((int) Math.round(value * 65536));
        }
        profile.setData(tag, data.array());
    }

    /** IHDR(서명 8 + 청크 25바이트) 뒤에 청크를 끼운다 */
    private static byte[] pngWithChunk(byte[] png, String type, byte[] data) {
        byte[] body = TestImages.concat(type.getBytes(ISO_8859_1), data);
        CRC32 crc = new CRC32();
        crc.update(body);
        ByteBuffer chunk = ByteBuffer.allocate(body.length + 8);
        chunk.putInt(data.length).put(body).putInt((int) crc.getValue());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(png, 0, 33);
        out.writeBytes(chunk.array());
        out.write(png, 33, png.length - 33);
        return out.toByteArray();
    }

    private static byte[] tiffOrientation(int orientation) {
        ByteBuffer tiff = ByteBuffer.allocate(26).order(ByteOrder.LITTLE_ENDIAN);
        tiff.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8).putShort((short) 1);
        tiff.putShort((short) 0x0112).putShort((short) 3).putInt(1).putInt(orientation).putInt(0);
        return tiff.array();
    }

    /** opaque.webp(2000x1000, 왼쪽 위가 빨강)의 이미지 청크 */
    private byte[] vp8Chunk() throws IOException {
        byte[] webp = resource("opaque.webp");
        return Arrays.copyOfRange(webp, 12, webp.length);
    }

    private static byte[] vp8x(int flags, int width, int height) {
        return TestImages.concat(new byte[]{(byte) flags, 0, 0, 0},
                TestImages.concat(uint24(width - 1), uint24(height - 1)));
    }

    private static byte[] uint24(int value) {
        return new byte[]{(byte) value, (byte) (value >> 8), (byte) (value >> 16)};
    }

    private static byte[] chunk(String name, byte[] data) {
        ByteBuffer chunk = ByteBuffer.allocate(8 + data.length + data.length % 2).order(ByteOrder.LITTLE_ENDIAN);
        chunk.put(name.getBytes(ISO_8859_1)).putInt(data.length).put(data);
        return chunk.array();
    }

    private static byte[] riff(byte[]... chunks) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes("WEBP".getBytes(ISO_8859_1));
        for (byte[] chunk : chunks) {
            body.writeBytes(chunk);
        }
        ByteBuffer header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes(ISO_8859_1)).putInt(body.size());
        return TestImages.concat(header.array(), body.toByteArray());
    }

    private byte[] resource(String name) throws IOException {
        try (var stream = getClass().getResourceAsStream("/images/" + name)) {
            return stream.readAllBytes();
        }
    }

    private static void assertSize(BufferedImage image, int width, int height) {
        assertThat(image.getWidth()).isEqualTo(width);
        assertThat(image.getHeight()).isEqualTo(height);
    }

    private static void assertRed(int rgb) {
        Color color = new Color(rgb);
        assertThat(color.getRed()).isGreaterThan(200);
        assertThat(color.getBlue()).isLessThan(60);
    }

    private MockHttpServletResponse upload(byte[] bytes) throws Exception {
        return mockMvc.perform(multipart("/api/posts")
                        .file(new MockMultipartFile("image", "a", "image/png", bytes))
                        .param("content", "사진 글")
                        .cookie(testUsers.cookie(user)))
                .andReturn().getResponse();
    }

    private String uploadPost(byte[] bytes) throws Exception {
        MockHttpServletResponse response = upload(bytes);
        assertThat(response.getStatus()).as(response.getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return new ObjectMapper().readTree(response.getContentAsString()).get("imageUrl").asText();
    }

    private BufferedImage image(String url) throws Exception {
        return TestImages.decode(download(url).getContentAsByteArray());
    }

    private MockHttpServletResponse download(String url) throws Exception {
        MockHttpServletResponse response = mockMvc.perform(get(url.substring("http://img.test".length())))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response;
    }
}
