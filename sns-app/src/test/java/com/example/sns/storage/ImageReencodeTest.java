package com.example.sns.storage;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.example.sns.entity.User;
import com.example.sns.repository.PostRepository;
import com.example.sns.support.S3TestContainer;
import com.example.sns.support.TestImages;
import com.example.sns.support.TestUsers;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** 업로드한 사진을 다시 인코딩해 저장하는지, 저장된 사진을 받아 디코딩해서 본다 */
@SpringBootTest
@AutoConfigureMockMvc
@ContextConfiguration(initializers = S3TestContainer.class)
@Transactional
class ImageReencodeTest {

    @Autowired MockMvc mockMvc;
    @Autowired TestUsers testUsers;
    @Autowired PostRepository postRepository;

    private User user;

    @BeforeEach
    void setUp() {
        user = testUsers.create("reencode");
    }

    @Test
    @DisplayName("GPS가 든 JPEG를 올리면 저장된 사진에 EXIF가 없다")
    void EXIF가_지워진다() throws Exception {
        byte[] photo = TestImages.jpegWithExif(TestImages.solid(2000, 1000, Color.BLUE), 1);
        assertThat(new String(photo, ISO_8859_1)).contains("Exif");

        String url = uploadPost(photo);

        for (String stored : new String[]{url, thumbnail(url)}) {
            assertThat(new String(download(stored).getContentAsByteArray(), ISO_8859_1)).doesNotContain("Exif");
        }
    }

    /** 저장된 방향 값대로 돌리면 왼쪽 위의 빨간 네모가 가야 하는 모서리 */
    @ParameterizedTest(name = "orientation {0}")
    @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8})
    @DisplayName("EXIF 회전 정보가 있는 사진이 똑바로 보인다")
    void 회전_정보를_적용한다(int orientation) throws Exception {
        BufferedImage raw = TestImages.solid(400, 200, Color.BLUE);
        TestImages.fill(raw, Color.RED, 0, 0, 100, 100);

        BufferedImage stored = image(uploadPost(TestImages.jpegWithExif(raw, orientation)));

        boolean sideways = orientation >= 5;
        assertThat(stored.getWidth()).isEqualTo(sideways ? 200 : 400);
        assertThat(stored.getHeight()).isEqualTo(sideways ? 400 : 200);
        boolean right = orientation == 2 || orientation == 3 || orientation == 6 || orientation == 7;
        boolean bottom = orientation == 3 || orientation == 4 || orientation == 7 || orientation == 8;
        Color corner = new Color(stored.getRGB(right ? stored.getWidth() - 20 : 20, bottom ? stored.getHeight() - 20 : 20));
        assertThat(corner.getRed()).isGreaterThan(200);
        assertThat(corner.getBlue()).isLessThan(60);
    }

    @Test
    @DisplayName("큰 사진은 긴 변 1600과 640으로 줄고, 작은 사진은 커지지 않는다")
    void 크기() throws Exception {
        String large = uploadPost(TestImages.encode("jpg", TestImages.solid(4000, 3000, Color.GREEN)));
        assertSize(image(large), 1600, 1200);
        assertSize(image(thumbnail(large)), 640, 480);

        String small = uploadPost(TestImages.encode("jpg", TestImages.solid(300, 200, Color.GREEN)));
        assertSize(image(small), 300, 200);
        assertSize(image(thumbnail(small)), 300, 200);
    }

    @Test
    @DisplayName("투명한 PNG의 배경이 검게 변하지 않는다")
    void 투명한_PNG() throws Exception {
        String url = uploadPost(TestImages.encode("png", TestImages.transparentSquare(2000, 2000)));

        for (String stored : new String[]{url, thumbnail(url)}) {
            MockHttpServletResponse response = download(stored);
            BufferedImage image = TestImages.decode(response.getContentAsByteArray());
            assertThat(response.getContentType()).isEqualTo("image/png");
            assertThat(image.getRGB(image.getWidth() - 1, image.getHeight() - 1) >>> 24).isZero();
            assertThat(image.getRGB(0, 0)).isEqualTo(Color.RED.getRGB());
        }
    }

    @Test
    @DisplayName("알파 채널이 있어도 투명한 픽셀이 없으면 JPEG로 저장한다")
    void 불투명한_PNG() throws Exception {
        BufferedImage opaque = new BufferedImage(100, 100, BufferedImage.TYPE_INT_ARGB);
        TestImages.fill(opaque, Color.RED, 0, 0, 100, 100);

        assertThat(download(uploadPost(TestImages.encode("png", opaque))).getContentType()).isEqualTo("image/jpeg");
    }

    @Test
    @DisplayName("파일은 작지만 가로세로 픽셀이 아주 큰 사진은 디코딩 전에 400")
    void 픽셀이_너무_큰_사진() throws Exception {
        // 헤더만 3만x3만이고 내용은 없다. 디코딩까지 갔다면 "손상" 문구가 나온다
        ByteBuffer ihdr = ByteBuffer.allocate(17);
        ihdr.put("IHDR".getBytes(ISO_8859_1)).putInt(30000).putInt(30000).put(new byte[]{8, 2, 0, 0, 0});
        CRC32 crc = new CRC32();
        crc.update(ihdr.array());
        ByteBuffer png = ByteBuffer.allocate(8 + 4 + 17 + 4);
        png.put("\u0089PNG\r\n\u001A\n".getBytes(ISO_8859_1)).putInt(13).put(ihdr.array()).putInt((int) crc.getValue());

        MockHttpServletResponse response = upload(png.array());

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("픽셀");
        assertThat(postRepository.countByAuthor_Id(user.getId())).isZero();
    }

    static byte[][] 깨진_파일() {
        byte[] jpeg = TestImages.encode("jpg", noise(400, 400));
        byte[] png = TestImages.encode("png", noise(400, 400));
        byte[] gif = TestImages.encode("gif", noise(400, 400));
        return new byte[][]{
                "\u00FF\u00D8\u00FF\u00E0photo".getBytes(ISO_8859_1),
                java.util.Arrays.copyOf(jpeg, jpeg.length / 2),
                java.util.Arrays.copyOf(png, png.length / 2),
                java.util.Arrays.copyOf(gif, gif.length / 2),
                "GIF89aphoto".getBytes(ISO_8859_1),
                "RIFF0000WEBPVP8 ".getBytes(ISO_8859_1)};
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("깨진_파일")
    @DisplayName("앞부분만 사진이고 내용이 깨진 파일은 400")
    void 깨진_파일은_400(byte[] bytes) throws Exception {
        assertThat(upload(bytes).getStatus()).isEqualTo(400);
        assertThat(postRepository.countByAuthor_Id(user.getId())).isZero();
    }

    @Test
    @DisplayName("프로필 사진도 EXIF를 지우고 회전해 긴 변 640으로 저장한다")
    void 프로필_사진() throws Exception {
        byte[] photo = TestImages.jpegWithExif(TestImages.solid(2000, 1000, Color.BLUE), 6);

        String changed = mockMvc.perform(multipart("/api/users/profile-image")
                        .file(new MockMultipartFile("profileImage", "a.jpg", "image/jpeg", photo))
                        .cookie(testUsers.cookie(user)))
                .andReturn().getResponse().getContentAsString();
        byte[] stored = download(new ObjectMapper().readTree(changed).get("imageUrl").asText()).getContentAsByteArray();

        assertThat(new String(stored, ISO_8859_1)).doesNotContain("Exif");
        assertSize(TestImages.decode(stored), 320, 640);
    }

    private static BufferedImage noise(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(1);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        return image;
    }

    private static void assertSize(BufferedImage image, int width, int height) {
        assertThat(image.getWidth()).isEqualTo(width);
        assertThat(image.getHeight()).isEqualTo(height);
    }

    private static String thumbnail(String url) {
        assertThat(url).endsWith("_1600");
        return url.substring(0, url.length() - "_1600".length()) + "_640";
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
        assertThat(response.getStatus()).isEqualTo(200);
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
