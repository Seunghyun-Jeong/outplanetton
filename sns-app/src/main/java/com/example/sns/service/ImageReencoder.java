package com.example.sns.service;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

import com.example.sns.exception.ImageBusyException;
import com.twelvemonkeys.imageio.metadata.CompoundDirectory;
import com.twelvemonkeys.imageio.metadata.Entry;
import com.twelvemonkeys.imageio.metadata.jpeg.JPEG;
import com.twelvemonkeys.imageio.metadata.jpeg.JPEGSegment;
import com.twelvemonkeys.imageio.metadata.jpeg.JPEGSegmentUtil;
import com.twelvemonkeys.imageio.metadata.tiff.TIFF;
import com.twelvemonkeys.imageio.metadata.tiff.TIFFReader;
import com.twelvemonkeys.imageio.plugins.jpeg.JPEGImageReaderSpi;
import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.color.ColorSpace;
import java.awt.color.ICC_ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.ColorConvertOp;
import java.awt.image.ComponentColorModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.zip.InflaterInputStream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.spi.IIORegistry;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 업로드한 사진을 다시 인코딩한다. 픽셀만 옮겨 쓰므로 EXIF(촬영 위치 등)가 남지 않는다.
 * 회전 정보는 픽셀에 적용하고 색은 sRGB로 맞춘다.
 */
@Slf4j
@Component
public class ImageReencoder {

    public record Photo(byte[] bytes, String contentType) {
    }

    /** @param animation 움직이는 GIF일 때만 있고 아니면 null */
    public record PostPhoto(Photo large, Photo thumbnail, Photo animation) {
    }

    private record Source(BufferedImage image, byte[] animation) {
    }

    private interface Work<T, E extends Exception> {
        T run() throws E;
    }

    private static final long MAX_PIXELS = 50_000_000;
    // WebP와 스캔이 여러 개인 JPEG는 축소하며 읽어도 전체를 메모리에 올린다. 메모리 768MB 컨테이너에 띄운 앱(평소 480~560MB)에서
    // 1,600만 화소 progressive 4:4:4는 한 장씩이면 최대 658MB였고, 두 장을 동시에 처리하면 OOM kill됐다(1GB에서는 990MB).
    // 그래서 이 크기까지만 받고 한 장씩 디코딩한다. 한 장씩이어도 해제한 메모리가 쌓이지 않으려면
    // MALLOC_MMAP_THRESHOLD_ 설정이 필요하다(k8s/base/sns-app.yaml)
    private static final long MAX_BUFFERED_PIXELS = 16_000_000;
    // 색 프로파일은 보통 수 KB다. 압축을 풀 크기를 정하지 않으면 작은 파일이 힙을 다 쓴다
    private static final int MAX_PROFILE_BYTES = 1024 * 1024;
    private static final int POST_SIZE = 1600;
    private static final int THUMBNAIL_SIZE = 640;
    private static final int PROFILE_SIZE = 640;
    private static final float JPEG_QUALITY = 0.85f;
    private static final int CONCURRENCY = 2;
    private static final int WAIT_SECONDS = 5;

    // 실행 jar에서는 ImageIO의 플러그인 자동 검색이 클래스로더에 따라 TwelveMonkeys를 놓칠 수 있어 직접 만든다.
    // JPEG는 JDK reader를 감싸는 구조라 등록해야 그 reader를 찾는다
    private static final ImageReaderSpi JPEG_SPI = registered(new JPEGImageReaderSpi());
    private static final ImageReaderSpi WEBP_SPI = new WebPImageReaderSpi();

    private final Semaphore slots = new Semaphore(CONCURRENCY);
    // slots를 얻은 뒤에만 얻는다. 순서가 하나라 서로 기다리며 멈추지 않는다
    private final Semaphore bufferedSlot = new Semaphore(1);

    private static ImageReaderSpi registered(ImageReaderSpi spi) {
        IIORegistry.getDefaultInstance().registerServiceProvider(spi);
        return spi;
    }

    /** 게시글 사진. 큰 사진과 썸네일을 만들고, 움직이는 GIF는 움직이는 파일도 돌려준다 */
    public PostPhoto post(Supplier<byte[]> upload) {
        return limited(slots, () -> {
            Source source = read(upload.get(), POST_SIZE);
            Photo animation = source.animation() == null ? null : new Photo(source.animation(), "image/gif");
            return new PostPhoto(encode(source.image()), encode(resize(source.image(), THUMBNAIL_SIZE)), animation);
        });
    }

    /** 프로필 사진. 움직이는 사진도 첫 프레임만 남긴다 */
    public Photo profile(Supplier<byte[]> upload) {
        return limited(slots, () -> encode(read(upload.get(), PROFILE_SIZE).image()));
    }

    /**
     * 디코딩한 사진은 파일 크기와 상관없이 수십 MB라 동시에 처리하는 수를 제한한다.
     * 파일도 차례를 얻은 뒤에 읽어야 기다리는 요청이 힙을 잡지 않는다.
     */
    private static <T, E extends Exception> T limited(Semaphore semaphore, Work<T, E> work) throws E {
        try {
            if (!semaphore.tryAcquire(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new ImageBusyException();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ImageBusyException();
        }
        try {
            return work.run();
        } finally {
            semaphore.release();
        }
    }

    /** 첫 프레임을 긴 변 target 이하로 줄이고 회전 정보를 적용해 읽는다 */
    private Source read(byte[] bytes, int target) {
        String type = detectImageType(bytes);
        try {
            return switch (type) {
                case "image/jpeg" -> new Source(hasMultipleScans(bytes)
                        ? readBuffered(JPEG_SPI, type, bytes, target)
                        : readStill(JPEG_SPI.createReaderInstance(), type, bytes, target, MAX_PIXELS), null);
                case "image/png" -> new Source(
                        readStill(jdkReader("png"), type, bytes, target, MAX_PIXELS), null);
                case "image/webp" -> {
                    // reader는 캔버스 크기를 알려 주는데 디코더는 프레임 크기대로 메모리를 잡는다
                    forEachChunk(webpChunks(bytes), ImageReencoder::checkWebpPicture);
                    yield new Source(readBuffered(WEBP_SPI, type, bytes, target), null);
                }
                case "image/gif" -> readGif(bytes, target);
                default -> throw new IllegalStateException(type);
            };
        } catch (TooManyPixelsException | ImageBusyException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // 입력은 메모리의 바이트라 여기서 나는 오류는 모두 파일 내용 때문이다
            throw new IllegalArgumentException("사진 파일이 손상되어 읽을 수 없습니다.", e);
        }
    }

    /** 전체를 메모리에 올리는 형식. reader를 dispose해 네이티브 메모리가 풀릴 때까지 다음 장을 기다리게 한다 */
    private BufferedImage readBuffered(ImageReaderSpi spi, String type, byte[] bytes, int target) throws IOException {
        return limited(bufferedSlot,
                () -> readStill(spi.createReaderInstance(), type, bytes, target, MAX_BUFFERED_PIXELS));
    }

    /**
     * 파일 시그니처로 형식을 판별한다. 요청의 Content-Type은 클라이언트가 마음대로 적을 수 있어 보지 않는다.
     * SVG는 스크립트를 담을 수 있어 받지 않는다.
     */
    private static String detectImageType(byte[] bytes) {
        // ISO-8859-1은 바이트 하나가 문자 하나라 시그니처를 문자열로 비교할 수 있다
        String head = new String(bytes, 0, Math.min(bytes.length, 12), ISO_8859_1);
        if (head.startsWith("\u00FF\u00D8\u00FF")) {
            return "image/jpeg";
        }
        if (head.startsWith("\u0089PNG\r\n\u001A\n")) {
            return "image/png";
        }
        if (head.startsWith("GIF87a") || head.startsWith("GIF89a")) {
            return "image/gif";
        }
        if (head.startsWith("RIFF") && head.startsWith("WEBP", 8)) {
            return "image/webp";
        }
        throw new IllegalArgumentException("JPEG, PNG, GIF, WebP 사진만 올릴 수 있습니다.");
    }

    private static final class TooManyPixelsException extends IllegalArgumentException {
        TooManyPixelsException(long limit) {
            super(String.format("사진의 가로세로 픽셀이 너무 큽니다. %,d만 화소 이하의 사진을 올려 주세요.", limit / 10_000));
        }
    }

    private static void checkPixels(long pixels, long limit) {
        if (pixels > limit) {
            throw new TooManyPixelsException(limit);
        }
    }

    /** progressive이거나, 첫 스캔에 컴포넌트가 다 들어 있지 않으면 libjpeg가 전체 DCT 계수를 네이티브 메모리에 둔다 */
    private static boolean hasMultipleScans(byte[] jpeg) throws IOException {
        try (ImageInputStream input = stream(jpeg)) {
            int components = 0;
            for (JPEGSegment segment : JPEGSegmentUtil.readSegments(input, JPEGSegmentUtil.ALL_SEGMENTS)) {
                int marker = segment.marker();
                if (marker == JPEG.SOF2 || marker == JPEG.SOF6 || marker == JPEG.SOF10 || marker == JPEG.SOF14) {
                    return true;
                }
                // SOF 내용은 정밀도 1, 높이 2, 너비 2바이트 다음이, SOS 내용은 첫 바이트가 컴포넌트 수다
                if (marker >= JPEG.SOF0 && marker <= JPEG.SOF15
                        && marker != JPEG.DHT && marker != JPEG.DAC && marker != 0xFFC8) {
                    components = segment.data().readNBytes(6)[5];
                } else if (marker == JPEG.SOS) {
                    return segment.data().read() < components;
                }
            }
            return false;
        }
    }

    private static ImageReader jdkReader(String format) {
        return ImageIO.getImageReadersByFormatName(format).next();
    }

    private static ImageInputStream stream(byte[] bytes) {
        // ImageIO.createImageInputStream은 임시 파일을 캐시로 쓴다
        return new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes));
    }

    private static BufferedImage readStill(ImageReader reader, String type, byte[] bytes, int target, long maxPixels)
            throws IOException {
        try (ImageInputStream input = stream(bytes)) {
            reader.setInput(input);
            // 헤더만 읽는다. 디코딩 전에 거절해야 작은 파일이 메모리를 다 쓰지 못한다
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            checkPixels((long) width * height, maxPixels);

            // 끝이 잘린 JPEG는 예외 없이 빈 곳을 회색으로 채워 돌려주고 경고만 남긴다
            AtomicBoolean truncated = new AtomicBoolean();
            reader.addIIOReadWarningListener((source, warning) -> {
                if (warning.toLowerCase().contains("premature end")) {
                    truncated.set(true);
                }
            });
            BufferedImage image = reader.read(0, subsampled(reader, width, height, target));
            if (truncated.get()) {
                throw new IOException("사진 데이터가 중간에 끝납니다.");
            }

            IIOMetadataNode png = null;
            if (type.equals("image/png")) {
                png = (IIOMetadataNode) reader.getImageMetadata(0).getAsTree("javax_imageio_png_1.0");
                image = withPngProfile(image, png);
            }
            // 줄인 뒤에 돌려야 큰 사진 두 장이 메모리에 같이 올라가지 않는다
            return rotate(resize(image, target), orientation(type, bytes, png));
        } finally {
            reader.dispose();
        }
    }

    /**
     * 읽을 때부터 픽셀을 건너뛴다. 원본 크기로 디코딩하면 힙 185MB에서 12MP 사진 4장을 동시에 올릴 때
     * OOM이 났다(16번 중 15번).
     */
    private static ImageReadParam subsampled(ImageReader reader, int width, int height, int target) {
        int step = Math.max(1, Math.max(width, height) / target);
        ImageReadParam param = reader.getDefaultReadParam();
        param.setSourceSubsampling(step, step, 0, 0);
        return param;
    }

    /** 첫 프레임은 캔버스보다 작거나 안쪽에 놓일 수 있어 캔버스 크기의 투명한 바탕에 그린다 */
    private static Source readGif(byte[] bytes, int target) throws IOException {
        GifFile gif = GifFile.parse(bytes);
        checkPixels(gif.maxPixels(), MAX_PIXELS);
        ImageReader reader = jdkReader("gif");
        try (ImageInputStream input = stream(gif.cleaned())) {
            reader.setInput(input);
            ImageReadParam param = subsampled(reader, gif.width(), gif.height(), target);
            int step = param.getSourceXSubsampling();
            BufferedImage screen = new BufferedImage(
                    Math.ceilDiv(gif.width(), step), Math.ceilDiv(gif.height(), step), BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = screen.createGraphics();
            g.drawImage(reader.read(0, param), gif.left() / step, gif.top() / step, null);
            g.dispose();
            return new Source(resize(screen, target), gif.frames() > 1 ? gif.cleaned() : null);
        } finally {
            reader.dispose();
        }
    }

    /** 긴 변을 target 이하로 줄이며 sRGB 사진으로 옮긴다. 키우지 않는다 */
    private static BufferedImage resize(BufferedImage image, int target) {
        double ratio = Math.min(1, (double) target / Math.max(image.getWidth(), image.getHeight()));
        int width = Math.max(1, (int) Math.round(image.getWidth() * ratio));
        int height = Math.max(1, (int) Math.round(image.getHeight() * ratio));
        int type = image.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage current = image;
        do {
            // bilinear는 한 번에 절반 넘게 줄이면 픽셀을 건너뛰어 거칠어진다
            BufferedImage next = new BufferedImage(Math.max(width, (current.getWidth() + 1) / 2),
                    Math.max(height, (current.getHeight() + 1) / 2), type);
            Graphics2D g = next.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(current, 0, 0, next.getWidth(), next.getHeight(), null);
            g.dispose();
            current = next;
        } while (current.getWidth() != width || current.getHeight() != height);
        return current;
    }

    /** EXIF orientation 1~8을 픽셀에 적용한다 */
    private static BufferedImage rotate(BufferedImage image, int orientation) {
        int w = image.getWidth();
        int h = image.getHeight();
        AffineTransform transform = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            case 8 -> new AffineTransform(0, -1, 1, 0, 0, w);
            default -> null;   // 1과 규격 밖의 값은 브라우저처럼 그대로 둔다
        };
        if (transform == null) {
            return image;
        }
        boolean sideways = orientation >= 5;
        BufferedImage rotated = new BufferedImage(sideways ? h : w, sideways ? w : h, image.getType());
        Graphics2D g = rotated.createGraphics();
        g.drawImage(image, transform, null);
        g.dispose();
        return rotated;
    }

    /** EXIF의 회전 방향. 없으면 1(그대로) */
    private static int orientation(String type, byte[] bytes, IIOMetadataNode png) {
        try {
            byte[] exif = switch (type) {
                case "image/jpeg" -> jpegExif(bytes);
                case "image/png" -> pngExif(png);
                case "image/webp" -> webpExif(bytes);
                default -> throw new IllegalStateException(type);
            };
            if (exif == null) {
                return 1;
            }
            try (ImageInputStream input = stream(exif)) {
                CompoundDirectory directories = (CompoundDirectory) new TIFFReader().read(input);
                Entry entry = directories.getDirectory(0).getEntryById(TIFF.TAG_ORIENTATION);
                return entry == null ? 1 : ((Number) entry.getValue()).intValue();
            }
        } catch (IOException | RuntimeException e) {
            // EXIF만 깨진 사진은 브라우저가 정상으로 보여 주므로 거절하지 않고 회전 없이 저장한다
            log.warn("EXIF를 읽지 못해 회전 없이 저장한다: {}", e.toString());
            return 1;
        }
    }

    private static byte[] jpegExif(byte[] bytes) throws IOException {
        try (ImageInputStream input = stream(bytes)) {
            List<JPEGSegment> segments = JPEGSegmentUtil.readSegments(input, JPEG.APP1, "Exif");
            if (segments.isEmpty()) {
                return null;
            }
            byte[] data = segments.get(0).data().readAllBytes();
            return Arrays.copyOfRange(data, 1, data.length);   // "Exif\0" 뒤의 채움 바이트
        }
    }

    private static byte[] pngExif(IIOMetadataNode metadata) {
        var chunks = metadata.getElementsByTagName("UnknownChunk");
        for (int i = 0; i < chunks.getLength(); i++) {
            IIOMetadataNode chunk = (IIOMetadataNode) chunks.item(i);
            if (chunk.getAttribute("type").equals("eXIf")) {
                return (byte[]) chunk.getUserObject();
            }
        }
        return null;
    }

    /** RIFF 헤더 12바이트 뒤의 청크 영역 */
    private static ByteBuffer webpChunks(byte[] bytes) {
        return ByteBuffer.wrap(bytes, 12, bytes.length - 12).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    private static void forEachChunk(ByteBuffer chunks, BiConsumer<String, ByteBuffer> action) {
        while (chunks.remaining() >= 8) {
            byte[] name = new byte[4];
            chunks.get(name);
            int size = chunks.getInt();
            ByteBuffer data = chunks.slice(chunks.position(), Math.min(size, chunks.remaining()))
                    .order(ByteOrder.LITTLE_ENDIAN);
            action.accept(new String(name, ISO_8859_1), data);
            chunks.position((int) Math.min(chunks.limit(), chunks.position() + (long) size + (size & 1)));
        }
    }

    private static void checkWebpPicture(String name, ByteBuffer data) {
        switch (name) {
            // 캔버스 크기. flags 4바이트 뒤에 (너비-1), (높이-1)이 3바이트씩이다
            case "VP8X" -> checkPixels((long) ((data.getInt(4) & 0xFFFFFF) + 1) * ((data.getInt(6) >>> 8) + 1),
                    MAX_BUFFERED_PIXELS);
            case "VP8 " -> checkPixels((long) (data.getShort(6) & 0x3FFF) * (data.getShort(8) & 0x3FFF),
                    MAX_BUFFERED_PIXELS);
            case "VP8L" -> {
                int bits = data.getInt(1);
                checkPixels((long) ((bits & 0x3FFF) + 1) * ((bits >> 14 & 0x3FFF) + 1), MAX_BUFFERED_PIXELS);
            }
            // 움직이는 WebP의 프레임. 위치, 크기, 지연 시간 16바이트 뒤에 이미지 청크가 온다
            case "ANMF" -> forEachChunk(data.position(16).slice().order(ByteOrder.LITTLE_ENDIAN),
                    ImageReencoder::checkWebpPicture);
            default -> {
            }
        }
    }

    private static byte[] webpExif(byte[] bytes) {
        AtomicReference<byte[]> exif = new AtomicReference<>();
        forEachChunk(webpChunks(bytes), (name, data) -> {
            if (name.equals("EXIF")) {
                byte[] tiff = new byte[data.remaining()];
                data.get(tiff);
                // JPEG의 식별자("Exif\0\0")를 붙여 쓰는 프로그램이 있다
                exif.set(new String(tiff, ISO_8859_1).startsWith("Exif")
                        ? Arrays.copyOfRange(tiff, 6, tiff.length) : tiff);
            }
        });
        return exif.get();
    }

    /** JDK의 PNG reader는 색 프로파일(iCCP)을 무시한다. 붙여 두지 않으면 Display P3 캡처의 색이 바랜다 */
    private static BufferedImage withPngProfile(BufferedImage image, IIOMetadataNode metadata) throws IOException {
        var nodes = metadata.getElementsByTagName("iCCP");
        if (nodes.getLength() == 0 || !(image.getColorModel() instanceof ComponentColorModel model)
                || model.getNumColorComponents() != 3) {
            return image;
        }
        byte[] compressed = (byte[]) ((IIOMetadataNode) nodes.item(0)).getUserObject();
        byte[] data = new InflaterInputStream(new ByteArrayInputStream(compressed)).readNBytes(MAX_PROFILE_BYTES + 1);
        if (data.length > MAX_PROFILE_BYTES) {
            throw new IOException("색 프로파일이 너무 큽니다.");
        }
        ICC_Profile profile = ICC_Profile.getInstance(data);
        if (profile.getColorSpaceType() != ColorSpace.TYPE_RGB) {
            return image;
        }
        ComponentColorModel tagged = new ComponentColorModel(new ICC_ColorSpace(profile), model.getComponentSize(),
                model.hasAlpha(), false, model.getTransparency(), model.getTransferType());
        BufferedImage converted = new BufferedImage(image.getWidth(), image.getHeight(),
                model.hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        // drawImage는 프로파일을 붙인 사진도 표준 형태로 보고 값을 그대로 옮긴다. 색 변환은 ColorConvertOp가 한다
        new ColorConvertOp(null).filter(new BufferedImage(tagged, image.getRaster(), false, null), converted);
        return converted;
    }

    /** 투명한 픽셀이 있으면 PNG, 아니면 JPEG */
    private static Photo encode(BufferedImage image) {
        boolean transparent = hasTransparentPixel(image);
        String format = transparent ? "png" : "jpeg";
        if (!transparent && image.getColorModel().hasAlpha()) {
            // JPEG writer는 알파 채널이 있는 사진을 쓰지 못한다
            BufferedImage opaque = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = opaque.createGraphics();
            g.drawImage(image, 0, 0, null);
            g.dispose();
            image = opaque;
        }

        ImageWriter writer = ImageIO.getImageWritersByFormatName(format).next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var output = new MemoryCacheImageOutputStream(bytes)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (!transparent) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(JPEG_QUALITY);
            }
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), param);
        } catch (IOException e) {
            throw new UncheckedIOException("사진을 인코딩하지 못했습니다.", e);
        } finally {
            writer.dispose();
        }
        return new Photo(bytes.toByteArray(), "image/" + format);
    }

    private static boolean hasTransparentPixel(BufferedImage image) {
        if (!image.getColorModel().hasAlpha()) {
            return false;
        }
        int[] row = new int[image.getWidth()];
        for (int y = 0; y < image.getHeight(); y++) {
            image.getRGB(0, y, row.length, 1, row, 0, row.length);
            for (int pixel : row) {
                if (pixel >>> 24 != 0xFF) {
                    return true;
                }
            }
        }
        return false;
    }
}
