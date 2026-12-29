package com.example.sns.service;

import com.example.messages.web.NotFoundException;
import com.example.messages.web.PhotoUrls;
import com.example.sns.exception.StorageUnavailableException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * 업로드된 이미지를 S3 호환 저장소에 두고 읽는 공용 서비스.
 * 프로필 이미지, 게시글 이미지 등에서 재사용한다.
 *
 * DB에는 저장소 주소 없이 /uploads/파일명만 둔다. 저장소를 옮겨도 DB를 고치지 않는다(읽기는 UploadController).
 */
@Service
public class FileStorageService {

    private static final String URL_PREFIX = "/uploads/";

    private final S3Client s3;
    private final ImageReencoder reencoder;
    private final String bucket;

    public FileStorageService(S3Client s3, ImageReencoder reencoder, @Value("${storage.s3.bucket}") String bucket) {
        this.s3 = s3;
        this.reencoder = reencoder;
        this.bucket = bucket;
    }

    /**
     * 게시글 사진을 다시 인코딩해 저장하고 큰 사진의 주소(/uploads/파일명)를 돌려준다.
     * 썸네일과 움직이는 GIF는 파일명 규칙(PhotoUrls)으로 찾는다.
     *
     * @param prefix 저장 파일명 접두어 (예: "post_5")
     */
    public String storePostImage(MultipartFile file, String prefix) {
        ImageReencoder.PostPhoto photo = reencoder.post(() -> bytes(file));
        String base = newKey(prefix) + (photo.animation() == null ? "" : PhotoUrls.GIF);

        if (photo.animation() != null) {
            put(base, photo.animation());
        }
        put(base + PhotoUrls.THUMBNAIL, photo.thumbnail());
        // DB에 적는 큰 사진을 마지막에 올린다. 앞에서 실패하면 주소가 남지 않는다
        return put(base + PhotoUrls.LARGE, photo.large());
    }

    /** 프로필 사진을 다시 인코딩해 저장하고 주소를 돌려준다 */
    public String storeProfileImage(MultipartFile file, String prefix) {
        return put(newKey(prefix), reencoder.profile(() -> bytes(file)));
    }

    // S3는 같은 이름이면 덮어쓰는데 시각(밀리초)은 서버 여러 대에서 겹칠 수 있다.
    // 보낸 파일명의 확장자는 임의 문자가 주소에 들어가게 해서 붙이지 않는다. 형식은 객체의 Content-Type으로 남는다
    private static String newKey(String prefix) {
        return prefix + "_" + UUID.randomUUID();
    }

    private static byte[] bytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("업로드한 파일을 읽지 못했습니다.", e);
        }
    }

    private String put(String key, ImageReencoder.Photo photo) {
        try {
            s3.putObject(r -> r.bucket(bucket).key(key).contentType(photo.contentType()),
                    RequestBody.fromBytes(photo.bytes()));
        } catch (SdkException e) {
            throw new StorageUnavailableException(e);
        }
        return URL_PREFIX + key;
    }

    /** DB에 적었던 주소의 사진을 크기별 파일까지 지운다. S3 삭제는 없는 파일이어도 성공해 다시 실행해도 된다 */
    public void delete(String imageUrl) {
        for (String url : PhotoUrls.files(imageUrl)) {
            String key = url.substring(URL_PREFIX.length());
            try {
                s3.deleteObject(r -> r.bucket(bucket).key(key));
            } catch (SdkException e) {
                throw new StorageUnavailableException(e);
            }
        }
    }

    /** 저장된 사진을 연다. 돌려받은 스트림은 부른 쪽이 닫는다(닫지 않으면 저장소 연결이 샌다) */
    public ResponseInputStream<GetObjectResponse> open(String key) {
        try {
            return s3.getObject(r -> r.bucket(bucket).key(key));
        } catch (NoSuchKeyException e) {
            throw new NotFoundException("사진을 찾을 수 없습니다.");
        } catch (SdkException e) {
            throw new StorageUnavailableException(e);
        }
    }
}
