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

/** Một khóa trong một chặng, xếp theo sortNo từ 1; mỗi khóa một lần trong lộ trình và (stageId, sortNo) là duy nhất. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "learning_path_courses", schema = "learning_hub")
public class LearningPathCourse extends LearningRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "path_course_id", nullable = false)
    private Long id;

    @Column(name = "path_id", nullable = false)
    private Long pathId;

    @Column(name = "stage_id", nullable = false)
    private Long stageId;

    @Column(name = "course_id", nullable = false)
    private Long courseId;

    @Column(name = "is_required", nullable = false)
    private boolean required;

    @Column(name = "sort_no", nullable = false)
    private Integer sortNo;
}
