package vn.com.coreacademy.coauthoring.dto;

import java.util.List;

/**
 * Một người đang mở bản nháp, gộp mọi trang của họ.
 *
 * @param me      là chính người nhận tin
 * @param lessons các bài họ đang mở; rỗng khi ở ngoài bài học
 */
public record EditingPerson(String name, boolean me, List<Long> lessons) {
}
