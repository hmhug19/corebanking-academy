package vn.com.coreacademy.identity.repository.projection;

/** Người có thể mời cùng soạn: đúng ba thông tin được phép cho người mời thấy. */
public interface CourseAuthorRow {
    String getId();

    String getFullName();

    String getTeamName();
}
