package vn.com.coreacademy.learning.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Lộ trình học của cả đơn vị (ownerTeamId null) hoặc của một nhóm.
 * Các cột ID liên kết là scalar, không tạo khóa ngoại.
 */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "learning_paths", schema = "learning_hub")
public class LearningPath extends LearningRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "path_id", nullable = false)
    private Long id;

    @Column(name = "owner_org_id", nullable = false)
    private Long ownerOrgId;

    @Column(name = "owner_team_id")
    private Long ownerTeamId;

    @Column(name = "code", length = 50, nullable = false)
    private String code;

    @Column(name = "name", length = 255, nullable = false)
    private String name;

    @Column(name = "description", columnDefinition = "text")
    @JdbcTypeCode(SqlTypes.LONGVARCHAR)
    private String description;

    @Column(name = "audience", length = 255)
    private String audience;

    @Column(name = "status", length = 20, nullable = false)
    private String status;
}
