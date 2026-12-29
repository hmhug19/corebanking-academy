package vn.com.coreacademy.learning.service;

import java.util.Set;

/**
 * Văn bản đang được gõ chung trong bản nháp, nhìn từ các cách lưu theo version. Mọi lời gọi chạy trong transaction của
 * lần lưu và khóa theo thứ tự khối, văn bản, bài để không chờ vòng nhau.
 */
public interface DraftTexts {

    /** Các khối của bài có văn bản đang gõ chung; nội dung của chúng không do lần lưu này quyết định. */
    Set<Long> lockLesson(Long revisionId, Long lessonId);

    /** Lưu cả bản nháp thay mọi khối nên bị từ chối khi đang có văn bản gõ chung. */
    void requireNone(Long revisionId);

    /** Bỏ văn bản của các khối vừa bị xóa. */
    void removeDeleted(Long revisionId);

    /** Chỉ xuất bản khi body đã chứa mọi thay đổi; nêu tên bài còn thiếu. Xong thì xóa văn bản gõ chung. */
    void publish(Long revisionId);

    /** Các bài đã có người gõ chung: chúng không còn là bản chép nguyên của phiên bản trước. */
    Set<Long> editedLessons(Long revisionId);
}
