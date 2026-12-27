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

/** Quan hệ của một người với lộ trình của nhóm, mỗi người một dòng; state theo LearningCodes.PathMemberState. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "learning_path_members", schema = "learning_hub")
public class LearningPathMember extends LearningRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "path_member_id", nullable = false)
    private Long id;

    @Column(name = "path_id", nullable = false)
    private Long pathId;

    @Column(name = "user_id", length = 20, nullable = false)
    private String userId;

    @Column(name = "state", length = 20, nullable = false)
    private String state;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "end_reason", length = 500)
    private String endReason;
}
