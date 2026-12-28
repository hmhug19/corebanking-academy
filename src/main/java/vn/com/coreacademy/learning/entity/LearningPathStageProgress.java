package vn.com.coreacademy.learning.entity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Chặng đã mở cho một thành viên của lộ trình; chưa có dòng là chưa mở. Tiến độ khóa vẫn tính từ các lần học. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "learning_path_stage_progress", schema = "learning_hub")
public class LearningPathStageProgress extends LearningRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "stage_progress_id", nullable = false)
    private Long id;

    @Column(name = "path_member_id", nullable = false)
    private Long pathMemberId;

    @Column(name = "stage_id", nullable = false)
    private Long stageId;

    @Column(name = "opened_at", nullable = false)
    private Instant openedAt;

    @Column(name = "due_at")
    private Instant dueAt;

    @Column(name = "completed_at")
    private Instant completedAt;
}
