package com.example.sns.service;

import com.example.sns.exception.NotFoundException;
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

    private final S3Client s3;
    private final String bucket;

    public FileStorageService(S3Client s3, @Value("${storage.s3.bucket}") String bucket) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    /**
     * 이미지 파일을 저장하고 접근 URL(/uploads/파일명)을 반환한다.
     * 파일이 없거나 비어 있으면 null을 반환한다.
     *
     * @param prefix 저장 파일명 접두어 (예: "profile_5", "post_5")
     */
    public String storeImage(MultipartFile file, String prefix) {
        if (file == null || file.isEmpty()) {
            return null;
        }

        String contentType = file.getContentType();
        if (contentType == null || !contentType.startsWith("image/")) {
            throw new IllegalArgumentException("이미지 파일만 업로드할 수 있습니다.");
        }

        // S3는 같은 이름이면 덮어쓰는데 시각(밀리초)은 서버 여러 대에서 겹칠 수 있다.
        // 보낸 파일명의 확장자는 임의 문자가 주소에 들어가게 해서 붙이지 않는다. 형식은 Content-Type으로 남는다
        String key = prefix + "_" + UUID.randomUUID();

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("업로드한 파일을 읽지 못했습니다.", e);
        }

        try {
            s3.putObject(r -> r.bucket(bucket).key(key).contentType(contentType), RequestBody.fromBytes(bytes));
        } catch (SdkException e) {
            throw new StorageUnavailableException(e);
        }

        return "/uploads/" + key;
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
