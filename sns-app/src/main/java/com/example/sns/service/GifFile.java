package com.example.sns.service;

import static java.nio.charset.StandardCharsets.ISO_8859_1;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * GIF를 디코딩하지 않고 블록 단위로 읽는다. 움직이는 GIF를 다시 인코딩하면 모든 프레임을 디코딩해야 해서,
 * 표시에 필요한 블록만 그대로 옮기고 주석, XMP 같은 메타데이터와 trailer 뒤의 바이트는 버린다.
 * 구조가 깨진 파일은 예외를 던진다(부른 쪽이 400으로 바꾼다).
 *
 * @param maxPixels 캔버스(logical screen)와 모든 프레임 중 가장 큰 가로x세로
 * @param cleaned   메타데이터를 버린 파일
 */
record GifFile(int width, int height, int left, int top, int frames, long maxPixels, byte[] cleaned) {

    private static final int EXTENSION = 0x21;
    private static final int IMAGE = 0x2C;
    private static final int TRAILER = 0x3B;

    static GifFile parse(byte[] bytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(bytes.length);
        int width = uint16(bytes, 6);
        int height = uint16(bytes, 8);
        int position = 13 + colorTableSize(bytes[10]);
        out.write(bytes, 0, position);

        long maxPixels = (long) width * height;
        int left = 0;
        int top = 0;
        int frames = 0;
        // 바로 다음 그림에 붙는 블록(지연 시간, 투명색). 그 그림을 쓸 때 같이 쓴다
        byte[] control = new byte[0];
        while (true) {
            int start = position;
            int type = bytes[position++] & 0xFF;
            if (type == TRAILER) {
                break;
            }
            if (type == IMAGE) {
                int frameWidth = uint16(bytes, position + 4);
                int frameHeight = uint16(bytes, position + 6);
                if (frames == 0) {
                    left = uint16(bytes, position);
                    top = uint16(bytes, position + 2);
                }
                frames++;
                maxPixels = Math.max(maxPixels, (long) frameWidth * frameHeight);
                // 그림 정보 9바이트, 색상표, LZW 최소 코드 크기 1바이트 뒤에 데이터 블록이 온다
                position = skipSubBlocks(bytes, position + 9 + colorTableSize(bytes[position + 8]) + 1);
                out.writeBytes(control);
                control = new byte[0];
                out.write(bytes, start, position - start);
            } else if (type == EXTENSION) {
                int label = bytes[position++] & 0xFF;
                int data = position;
                position = skipSubBlocks(bytes, position);
                if (label == 0xF9) {
                    control = Arrays.copyOfRange(bytes, start, position);
                } else if (label == 0x01) {
                    control = new byte[0];   // Plain Text도 앞의 제어 블록을 쓰므로 같이 버린다
                } else if (label == 0xFF) {
                    writeLoop(bytes, data, out);
                }
            } else {
                throw new IllegalStateException("GIF 블록 종류가 올바르지 않습니다: " + type);
            }
        }
        if (frames == 0) {
            throw new IllegalStateException("GIF에 그림이 없습니다.");
        }
        out.write(TRAILER);
        return new GifFile(width, height, left, top, frames, maxPixels, out.toByteArray());
    }

    /** 반복 재생 설정만 새로 쓴다. 같은 블록 안에 덧붙은 다른 데이터는 옮기지 않는다 */
    private static void writeLoop(byte[] bytes, int position, ByteArrayOutputStream out) {
        if (bytes[position] != 11) {
            return;
        }
        String application = new String(bytes, position + 1, 11, ISO_8859_1);
        int data = position + 12;
        if ((application.equals("NETSCAPE2.0") || application.equals("ANIMEXTS1.0"))
                && bytes[data] == 3 && bytes[data + 1] == 1) {
            out.write(EXTENSION);
            out.write(0xFF);
            out.write(bytes, position, 12);
            out.write(bytes, data, 4);
            out.write(0);
        }
    }

    private static int skipSubBlocks(byte[] bytes, int position) {
        while (bytes[position] != 0) {
            position += (bytes[position] & 0xFF) + 1;
        }
        return position + 1;
    }

    private static int colorTableSize(byte packed) {
        return (packed & 0x80) == 0 ? 0 : 3 << ((packed & 0x07) + 1);
    }

    private static int uint16(byte[] bytes, int position) {
        return (bytes[position] & 0xFF) | (bytes[position + 1] & 0xFF) << 8;
    }
}
