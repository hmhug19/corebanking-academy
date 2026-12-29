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

/** Lời mời cùng soạn một khóa. Chỉ có hiệu lực khi người đó còn là người soạn đang hoạt động của đơn vị sở hữu khóa. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "course_collaborators", schema = "learning_hub")
public class CourseCollaborator extends LearningRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "collaborator_id", nullable = false)
    private Long id;

    @Column(name = "course_id", nullable = false)
    private Long courseId;

    @Column(name = "user_id", length = 20, nullable = false)
    private String userId;
}
