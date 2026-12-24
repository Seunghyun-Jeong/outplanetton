package com.example.sns.support;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;

/** 업로드 테스트가 같이 쓰는 사진 데이터. 업로드는 사진을 디코딩하므로 실제로 열리는 것만 통과한다 */
public final class TestImages {

    /** 투명한 픽셀이 있어 PNG로 저장되는 작은 사진 */
    public static final byte[] PNG = encode("png", transparentSquare(8, 8));

    private TestImages() {
    }

    /** 한 가지 색으로 채운 사진 */
    public static BufferedImage solid(int width, int height, Color color) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        fill(image, color, 0, 0, width, height);
        return image;
    }

    /** 왼쪽 위 4분의 1만 빨갛고 나머지는 투명한 사진 */
    public static BufferedImage transparentSquare(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        fill(image, Color.RED, 0, 0, width / 2, height / 2);
        return image;
    }

    public static void fill(BufferedImage image, Color color, int x, int y, int width, int height) {
        Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(x, y, width, height);
        g.dispose();
    }

    public static byte[] encode(String format, BufferedImage image) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (!ImageIO.write(image, format, out)) {
                throw new IllegalStateException(format + " writer가 없습니다.");
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static BufferedImage decode(byte[] bytes) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) {
                throw new AssertionError("사진으로 열리지 않습니다.");
            }
            return image;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** EXIF(회전 방향, GPS)를 넣은 JPEG */
    public static byte[] jpegWithExif(BufferedImage image, int orientation) {
        ByteBuffer tiff = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN);
        tiff.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        tiff.putShort((short) 2);
        tiff.putShort((short) 0x0112).putShort((short) 3).putInt(1).putInt(orientation);   // Orientation
        tiff.putShort((short) 0x8825).putShort((short) 4).putInt(1).putInt(38);            // GPS IFD 위치
        tiff.putInt(0);
        tiff.putShort((short) 1);
        tiff.putShort((short) 1).putShort((short) 2).putInt(2).put(new byte[]{'N', 0, 0, 0});   // GPSLatitudeRef
        tiff.putInt(0);
        return jpegWithSegment(image, 0xE1, concat("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1), tiff.array()));
    }

    /** SOI와 JFIF(APP0) 뒤에 세그먼트 하나를 끼운다 */
    public static byte[] jpegWithSegment(BufferedImage image, int marker, byte[] payload) {
        byte[] jpeg = encode("jpg", image);
        int at = 4 + (((jpeg[4] & 0xFF) << 8) | (jpeg[5] & 0xFF));
        int length = payload.length + 2;
        byte[] header = {(byte) 0xFF, (byte) marker, (byte) (length >> 8), (byte) length};
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, at);
        out.writeBytes(header);
        out.writeBytes(payload);
        out.write(jpeg, at, jpeg.length - at);
        return out.toByteArray();
    }

    public static byte[] concat(byte[] first, byte[] second) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(first);
        out.writeBytes(second);
        return out.toByteArray();
    }
}
