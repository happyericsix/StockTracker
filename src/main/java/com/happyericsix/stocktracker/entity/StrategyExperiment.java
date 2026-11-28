package com.happyericsix.stocktracker.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 策略实验注册表（军师 S1/S2，spec FR4）：每一次策略变更都是一次<b>预注册实验</b>——
 * 预期效果、证伪条件、杀线在动手之前就写死。"没有杀线的改动叫折腾，不叫实验。"
 *
 * <h3>状态机（分级上线的轨道）</h3>
 * <pre>
 * REGISTERED（军师产出假设+回测对比，待人批准）
 *   ├─ approve → ADOPTED（新配置生效；父版备份在 parentConfigJson）
 *   │            ├─ 杀线触发（跑输父版基准超线）→ ROLLED_BACK（自动回退父版）
 *   │            └─ 活过 min_sample_days → CONFIRMED（转正）
 *   └─ reject  → REJECTED
 * BLOCKED_DSL：军师如实说"最佳处方在当前 DSL 表达不了"——不算失败，
 *   它暴露的是 DSL 的缺口清单，是产品待办的一部分。
 * 终态（REJECTED/ROLLED_BACK/CONFIRMED）一律写教训（FR7，成败都入库）。
 * </pre>
 *
 * <h3>三铁律的落点</h3>
 * 单变量=change 只有一个字段路径；最小驻留期=minSampleDays 内不许再开新实验
 * （服务层校验）；同时活跃 ≤1=ADOPTED 期间注册新实验直接拒绝。
 */
@Entity
@Table(name = "strategy_experiments",
        indexes = @Index(name = "idx_experiment_strategy", columnList = "strategy_id,status"))
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class StrategyExperiment {

    public static final String STATUS_REGISTERED = "REGISTERED";
    public static final String STATUS_ADOPTED = "ADOPTED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_ROLLED_BACK = "ROLLED_BACK";
    public static final String STATUS_CONFIRMED = "CONFIRMED";
    public static final String STATUS_BLOCKED_DSL = "BLOCKED_DSL";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "strategy_id", nullable = false)
    private Strategy strategy;

    /** 病理 id（P1-P6，本体病理学库的键）。 */
    @Column(name = "pathology_id", nullable = false, length = 64)
    private String pathologyId;

    /** 处方 id（病理学库处方集成员）。 */
    @Column(nullable = false, length = 64)
    private String prescription;

    /** 因果假设（军师产出，≤80 字）。 */
    @Column(nullable = false, length = 500)
    private String hypothesis;

    /** 证伪条件：看到什么就承认失败。 */
    @Column(nullable = false, length = 500)
    private String falsificationCriteria;

    /** 单字段变更：{"field":"entry.conditions[0].value","value":25}。 */
    @Column(name = "change_json", nullable = false, length = 1000)
    private String changeJson;

    /** 预期效果（哪个指标上看到什么改善）。 */
    @Column(length = 500)
    private String expectedEffect;

    /** 体检候选的数字证据（审计链）。 */
    @Column(name = "candidate_evidence", length = 2000)
    private String candidateEvidence;

    /** 变更后配置全文（审批时整体生效，避免再拼装）。 */
    @Column(name = "modified_config_json", columnDefinition = "TEXT")
    private String modifiedConfigJson;

    /** 父版配置备份（回滚的唯一依据）。 */
    @Column(name = "parent_config_json", columnDefinition = "TEXT")
    private String parentConfigJson;

    /** 多时段对比摘要（父版 vs 候选版的并排数字，JSON）。 */
    @Column(name = "matrix_summary_json", columnDefinition = "TEXT")
    private String matrixSummaryJson;

    /** 杀线：自采纳起 N 个交易日内净值收益 ≤ 此值（%）即自动回退。 */
    @Column(name = "kill_line_pct", nullable = false)
    private BigDecimal killLinePct;

    /** 杀线的观察窗（交易日）。 */
    @Column(name = "kill_line_days", nullable = false)
    private Integer killLineDays;

    /** 最小驻留期（交易日）：活过它才允许 CONFIRMED 与下一轮变异。 */
    @Column(name = "min_sample_days", nullable = false)
    private Integer minSampleDays;

    @Column(nullable = false, length = 32)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "adopted_at")
    private LocalDateTime adoptedAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    @Column(name = "outcome_note", length = 1000)
    private String outcomeNote;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
