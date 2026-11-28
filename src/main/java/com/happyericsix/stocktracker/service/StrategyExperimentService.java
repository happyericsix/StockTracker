package com.happyericsix.stocktracker.service;

import com.happyericsix.stocktracker.client.StrategyClient;
import com.happyericsix.stocktracker.dto.MemoryLessonRequest;
import com.happyericsix.stocktracker.dto.MemoryLessonsRequest;
import com.happyericsix.stocktracker.entity.PaperEquitySnapshot;
import com.happyericsix.stocktracker.entity.Strategy;
import com.happyericsix.stocktracker.entity.StrategyExperiment;
import com.happyericsix.stocktracker.entity.User;
import com.happyericsix.stocktracker.repository.PaperEquitySnapshotRepository;
import com.happyericsix.stocktracker.repository.StrategyExperimentRepository;
import com.happyericsix.stocktracker.repository.StrategyRepository;
import com.happyericsix.stocktracker.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 策略实验编排（军师 S1/S2，spec FR3-FR7）：候选 → 假设 → 回测对比 → 注册 →
 * 人批 → 生效 → 杀线盯守 → 回滚/转正 → 教训回流。
 *
 * <h3>设计立场</h3>
 * 每一步都可能失败，每一步的失败都不许污染执行链：军师 LLM 挂了=本周没有新实验
 * （候选保留）；回测挂了=实验停在 REGISTERED 不落地；杀线评估挂了=明天再评。
 * 人的批准是生效的**唯一**门——军师不碰策略配置，这个服务只在 approve 之后碰。
 *
 * <h3>杀线口径（FR6）</h3>
 * 自采纳日起的**交易日净值收益**（快照序列，与净值曲线同一真相源）≤ killLinePct
 * 且已满 killLineDays 个交易日 → 自动回退父版。回退是保护，不是惩罚：
 * outcomeNote 里写清数字，教训照写（FR7）。
 */
@Service
public class StrategyExperimentService {

    private static final Logger log = LoggerFactory.getLogger(StrategyExperimentService.class);

    /** 杀线与驻留默认值（军师假设里没给时的兜底；给了用它的）。 */
    private static final BigDecimal DEFAULT_KILL_LINE_PCT = new BigDecimal("-3.0");
    private static final int DEFAULT_KILL_LINE_DAYS = 7;
    private static final int DEFAULT_MIN_SAMPLE_DAYS = 20;
    /** matrix 对比段数（与既有回测纪律一致：至少 3 段样本外）。 */
    private static final int MATRIX_SEGMENTS = 3;

    /** change.field 的合法形状：a.b[0].c（条件数组必须带下标——单变量才可定位）。 */
    private static final Pattern FIELD_PATH = Pattern.compile(
            "^(entry|exit)\\.conditions\\[\\d+\\]\\.(value|window|fast|slow)$"
                    + "|^(position\\.size_pct)$");

    private final StrategyRepository strategyRepository;
    private final StrategyExperimentRepository experimentRepository;
    private final PaperEquitySnapshotRepository snapshotRepository;
    private final StrategyHealthMinerService miner;
    private final StrategyClient strategyClient;
    private final MessageService messageService;
    private final MemoryLessonService memoryLessonService;
    private final UserRepository userRepository;
    private final ObjectMapper mapper = new ObjectMapper();

    public StrategyExperimentService(StrategyRepository strategyRepository,
                                     StrategyExperimentRepository experimentRepository,
                                     PaperEquitySnapshotRepository snapshotRepository,
                                     StrategyHealthMinerService miner,
                                     StrategyClient strategyClient,
                                     MessageService messageService,
                                     MemoryLessonService memoryLessonService,
                                     UserRepository userRepository) {
        this.strategyRepository = strategyRepository;
        this.experimentRepository = experimentRepository;
        this.snapshotRepository = snapshotRepository;
        this.miner = miner;
        this.strategyClient = strategyClient;
        this.messageService = messageService;
        this.memoryLessonService = memoryLessonService;
        this.userRepository = userRepository;
    }

    // ==================== S1：候选 → 注册实验 ====================

    /**
     * 为策略跑一轮军师链：取体检最高优先级候选 → 军师假设 → 单字段变更 →
     * 父版/候选版多时段对比 → 注册（REGISTERED，待人批准）。
     * 三铁律在入口就拦：活跃实验存在 / 驻留期未满 / 无候选。
     */
    public String runForStrategy(Long strategyId) {
        Strategy strategy = strategyRepository.findById(strategyId).orElse(null);
        if (strategy == null || !Boolean.TRUE.equals(strategy.getPaperEnabled())) {
            return "策略不存在或未开模拟盘";
        }
        List<String> active = List.of(StrategyExperiment.STATUS_REGISTERED,
                StrategyExperiment.STATUS_ADOPTED);
        if (!experimentRepository.findByStrategyIdAndStatusIn(strategyId, active).isEmpty()) {
            return "该策略已有活跃实验（≤1 铁律），先处理完再开新的";
        }
        List<StrategyHealthMinerService.Candidate> candidates = miner.mineStrategy(strategy);
        if (candidates.isEmpty()) {
            return "体检零候选，本周安静";
        }
        StrategyHealthMinerService.Candidate top = candidates.get(0);
        try {
            return registerFromCandidate(strategy, top);
        } catch (Exception e) {
            log.error("军师链失败 strategy id={}: {}", strategyId, e.getMessage());
            return "军师链失败：" + e.getMessage();
        }
    }

    /** 注册的核心（包可见：单测直调，绕开 miner/LLM）。 */
    String registerFromCandidate(Strategy strategy,
                                 StrategyHealthMinerService.Candidate candidate) throws Exception {
        User owner = ownerOf(strategy);
        JsonNode hypothesisNode = strategyClient.strategistHypothesis(
                mapper.readTree(mapper.writeValueAsString(candidate)),
                strategy.getConfigJson(), null);
        if (!hypothesisNode.path("ok").asBoolean(false)) {
            return "军师停摆：" + hypothesisNode.path("error").asText("unknown")
                    + "（" + hypothesisNode.path("detail").asText("") + "）——候选保留，下周可重试";
        }
        JsonNode hypothesis = hypothesisNode.path("hypothesis");
        String changeField = hypothesis.path("change").path("field").asText("");
        boolean expressible = hypothesis.path("dsl_expressible").asBoolean(false)
                && FIELD_PATH.matcher(changeField).matches();

        StrategyExperiment.StrategyExperimentBuilder builder = StrategyExperiment.builder()
                .user(owner).strategy(strategy)
                .pathologyId(candidate.pathologyId())
                .prescription(hypothesis.path("prescription").asText("param_constraint"))
                .hypothesis(hypothesis.path("hypothesis").asText(""))
                .falsificationCriteria(hypothesis.path("falsification_criteria").asText(""))
                .expectedEffect(hypothesis.path("expected_effect").asText(""))
                .candidateEvidence(String.valueOf(candidate.evidence()))
                .killLinePct(DEFAULT_KILL_LINE_PCT)
                .killLineDays(DEFAULT_KILL_LINE_DAYS)
                .minSampleDays(Math.max(DEFAULT_MIN_SAMPLE_DAYS,
                        hypothesis.path("min_sample_days").asInt(DEFAULT_MIN_SAMPLE_DAYS)))
                .parentConfigJson(strategy.getConfigJson());

        if (!expressible) {
            // 军师如实说表达不了（如 cooldown 需要 DSL 扩展）：登记为 DSL 缺口，不算失败
            StrategyExperiment blocked = builder
                    .changeJson("{\"field\":null}")
                    .status(StrategyExperiment.STATUS_BLOCKED_DSL)
                    .outcomeNote("处方 " + hypothesis.path("prescription").asText()
                            + " 在当前 DSL 不可表达——已进 DSL 待办清单")
                    .build();
            experimentRepository.save(blocked);
            notify(owner, strategy, blocked, "军师发现 DSL 缺口（处方不可表达，已记录）");
            return "BLOCKED_DSL：处方不可表达，已登记";
        }

        // 单字段变更 → 变更后配置全文（这里就改好，审批时整体生效）
        String modified = applySingleFieldChange(strategy.getConfigJson(),
                changeField, hypothesis.path("change").path("value"));
        if (modified == null) {
            return "变更字段路径无效：" + changeField;
        }
        // 父版 vs 候选版多时段对比（真实历史数据的检验，FR5）
        JsonNode parentMatrix = strategyClient.backtestMatrix(
                strategy.getConfigJson(), null, MATRIX_SEGMENTS, null, null);
        JsonNode candidateMatrix = strategyClient.backtestMatrix(
                modified, null, MATRIX_SEGMENTS, null, null);
        String matrixSummary = mapper.writeValueAsString(mapper.createObjectNode()
                .set("parent", summarize(parentMatrix))
                .set("candidate", summarize(candidateMatrix)));

        StrategyExperiment experiment = builder
                .changeJson(mapper.writeValueAsString(hypothesis.path("change")))
                .modifiedConfigJson(modified)
                .matrixSummaryJson(matrixSummary)
                .status(StrategyExperiment.STATUS_REGISTERED)
                .build();
        experiment = experimentRepository.save(experiment);
        notify(owner, strategy, experiment, "新实验待你批准（附父版/候选版多时段对比）");
        return "实验 #" + experiment.getId() + " 已注册，待人批准";
    }

    // ==================== 审批与生效（FR6 前半） ====================

    public String approve(Long experimentId) {
        StrategyExperiment experiment = requireRegistered(experimentId);
        // 实验行携带的是懒代理（无会话），按 id 重取——ownerOf 同一条纪律
        Strategy strategy = strategyRepository
                .findById(experiment.getStrategy().getId()).orElseThrow();
        strategy.setConfigJson(experiment.getModifiedConfigJson());
        strategyRepository.save(strategy);
        experiment.setStatus(StrategyExperiment.STATUS_ADOPTED);
        experiment.setAdoptedAt(java.time.LocalDateTime.now());
        experiment.setDecidedAt(experiment.getAdoptedAt());
        experiment.setOutcomeNote("人工批准生效；父版已备份，杀线盯守开启");
        experimentRepository.save(experiment);
        notify(ownerOf(strategy), strategy, experiment, "实验已批准生效（杀线盯守中）");
        return "实验 #" + experimentId + " 已生效";
    }

    public String reject(Long experimentId, String note) {
        StrategyExperiment experiment = requireRegistered(experimentId);
        experiment.setStatus(StrategyExperiment.STATUS_REJECTED);
        experiment.setDecidedAt(java.time.LocalDateTime.now());
        experiment.setOutcomeNote(note == null || note.isBlank() ? "人工否决" : note);
        experimentRepository.save(experiment);
        writeLesson(experiment, "实验被否决", note);
        notify(ownerOf(experiment.getStrategy()), experiment.getStrategy(), experiment,
                "实验被否决（教训已入库）");
        return "实验 #" + experimentId + " 已否决";
    }

    // ==================== 杀线评估与回滚（FR6 后半） ====================

    /** 每日盯守（结算后跑）：满窗且破线 → 自动回退；活过驻留期 → 转正。 */
    public String evaluateKillLines() {
        int acted = 0;
        for (StrategyExperiment experiment
                : experimentRepository.findByStatus(StrategyExperiment.STATUS_ADOPTED)) {
            try {
                if (evaluateOne(experiment)) {
                    acted++;
                }
            } catch (Exception e) {   // noqa: 备忘 —— 单实验失败不连坐
                log.error("杀线评估失败 experiment id={}: {}", experiment.getId(), e.getMessage());
            }
        }
        return "杀线评估完成，处置 " + acted + " 只实验";
    }

    /** 包可见：单测直调。返回是否发生了终态迁移。 */
    boolean evaluateOne(StrategyExperiment experiment) {
        List<PaperEquitySnapshot> snapshots = snapshotRepository
                .findByStrategyIdOrderByTradeDateAsc(experiment.getStrategy().getId());
        LocalDate adoptedDate = experiment.getAdoptedAt() == null ? null
                : experiment.getAdoptedAt().toLocalDate();
        if (adoptedDate == null || snapshots.isEmpty()) {
            return false;
        }
        PaperEquitySnapshot base = null;
        int daysSince = 0;
        PaperEquitySnapshot latest = null;
        for (PaperEquitySnapshot snapshot : snapshots) {
            if (snapshot.getTradeDate() == null) {
                continue;
            }
            if (!snapshot.getTradeDate().isBefore(adoptedDate)) {
                if (base == null) {
                    base = snapshot;
                }
                daysSince++;
                latest = snapshot;
            }
        }
        if (base == null || latest == null) {
            return false;   // 采纳后还没有快照（周末采纳），明天再看
        }
        BigDecimal returnPct = latest.getEquity().subtract(base.getEquity())
                .multiply(BigDecimal.valueOf(100))
                .divide(base.getEquity(), 2, RoundingMode.HALF_UP);

        if (daysSince >= experiment.getKillLineDays()
                && returnPct.compareTo(experiment.getKillLinePct()) <= 0) {
            rollback(experiment, "杀线触发：采纳后 " + daysSince + " 个交易日收益 "
                    + returnPct + "% ≤ " + experiment.getKillLinePct() + "%");
            return true;
        }
        if (daysSince >= experiment.getMinSampleDays()) {
            experiment.setStatus(StrategyExperiment.STATUS_CONFIRMED);
            experiment.setDecidedAt(java.time.LocalDateTime.now());
            experiment.setOutcomeNote("活过驻留期（" + daysSince + " 个交易日，收益 "
                    + returnPct + "%），转正");
            experimentRepository.save(experiment);
            writeLesson(experiment, "实验转正", "假设存活：" + experiment.getHypothesis());
            notify(ownerOf(experiment.getStrategy()), experiment.getStrategy(), experiment,
                    "实验转正（" + daysSince + " 个交易日，" + returnPct + "%）");
            return true;
        }
        return false;
    }

    private void rollback(StrategyExperiment experiment, String reason) {
        Strategy strategy = strategyRepository
                .findById(experiment.getStrategy().getId()).orElseThrow();
        strategy.setConfigJson(experiment.getParentConfigJson());
        strategyRepository.save(strategy);   // 回滚的第一动作：恢复父版配置
        experiment.setStatus(StrategyExperiment.STATUS_ROLLED_BACK);
        experiment.setDecidedAt(java.time.LocalDateTime.now());
        experiment.setOutcomeNote(reason);
        experimentRepository.save(experiment);
        writeLesson(experiment, "实验回滚", reason);
        notify(ownerOf(strategy), strategy, experiment, "实验触发杀线已自动回退（" + reason + "）");
    }

    // ==================== 工具 ====================

    /** 单字段变更（field 形如 entry.conditions[0].value）。失败返回 null。 */
    String applySingleFieldChange(String configJson, String field, JsonNode value) {
        if (!FIELD_PATH.matcher(field).matches()) {
            return null;   // 纵深防御：注册层校验过，这里再拦一次（本方法包可见可直调）
        }
        try {
            JsonNode root = mapper.readTree(configJson);
            String[] parts = field.split("\\.");
            JsonNode cursor = root;
            for (int i = 0; i < parts.length - 1; i++) {
                cursor = descend(cursor, parts[i]);
                if (cursor == null) {
                    return null;
                }
            }
            if (!(cursor instanceof ObjectNode target)) {
                return null;
            }
            String last = parts[parts.length - 1];
            if (value.isNumber() && !value.isIntegralNumber()) {
                target.put(last, value.asDouble());
            } else if (value.isNumber()) {
                target.put(last, value.asLong());
            } else {
                target.put(last, value.asText());
            }
            return mapper.writeValueAsString(root);
        } catch (Exception e) {
            log.warn("单字段变更失败 {}：{}", field, e.getMessage());
            return null;
        }
    }

    private static JsonNode descend(JsonNode node, String part) {
        int bracket = part.indexOf('[');
        if (bracket < 0) {
            return node.path(part);
        }
        JsonNode array = node.path(part.substring(0, bracket));
        int index = Integer.parseInt(part.substring(bracket + 1, part.length() - 1));
        return array.path(index);
    }

    /**
     * matrix 摘要（形状对齐 /api/v1/strategies/backtest-matrix 的返回：
     * 顶层 valid + summary{beat_buy_and_hold/avg_excess_pct/...} + cells_*）。
     * 只留多时段对比要紧的几项——给人和军师看都够用。
     */
    private JsonNode summarize(JsonNode matrix) {
        ObjectNode out = mapper.createObjectNode();
        if (matrix == null || !matrix.path("valid").asBoolean(false)) {
            out.put("error", matrix == null ? "回测不可用"
                    : matrix.path("error").asText("回测不可用"));
            return out;
        }
        JsonNode summary = matrix.path("summary");
        out.set("cells_valid", matrix.path("cells_valid"));
        out.set("beat_buy_and_hold", summary.path("beat_buy_and_hold"));
        out.set("avg_excess_pct", summary.path("avg_excess_pct"));
        out.set("avg_total_return_pct", summary.path("avg_total_return_pct"));
        out.set("worst_return_pct", summary.path("worst_return_pct"));
        return out;
    }

    private User ownerOf(Strategy strategy) {
        User owner = userRepository.findById(strategy.getUser().getId()).orElse(null);
        if (owner == null) {
            throw new IllegalStateException("策略属主不存在（懒代理防护：按 id 重取失败）");
        }
        return owner;
    }

    private StrategyExperiment requireRegistered(Long experimentId) {
        StrategyExperiment experiment = experimentRepository.findById(experimentId)
                .orElseThrow(() -> new IllegalArgumentException("实验不存在：" + experimentId));
        if (!StrategyExperiment.STATUS_REGISTERED.equals(experiment.getStatus())) {
            throw new IllegalArgumentException(
                    "实验 #" + experimentId + " 状态是 " + experiment.getStatus() + "，只有 REGISTERED 可审批");
        }
        return experiment;
    }

    private void notify(User owner, Strategy strategy, StrategyExperiment experiment, String title) {
        try {
            messageService.saveReport(owner, "STRATEGIST_EXPERIMENT",
                    "experiment:" + experiment.getId() + ":" + experiment.getStatus(),
                    strategy.getSymbol(),
                    "【军师实验】" + strategy.getName() + " · " + strategy.getSymbol() + "\n"
                            + title + "\n假设：" + experiment.getHypothesis() + "\n"
                            + "处方：" + experiment.getPrescription() + "；变更："
                            + experiment.getChangeJson() + "\n"
                            + (experiment.getMatrixSummaryJson() == null ? ""
                                    : "多时段对比：" + experiment.getMatrixSummaryJson()));
        } catch (Exception e) {   // noqa: 备忘 —— 通知失败不影响实验本身
            log.warn("实验通知发送失败 id={}: {}", experiment.getId(), e.getMessage());
        }
    }

    /** 教训回流（FR7）：成败一律入库，防同样的假设半年后换个说法重来。 */
    private void writeLesson(StrategyExperiment experiment, String outcome, String detail) {
        try {
            MemoryLessonRequest lesson = new MemoryLessonRequest();
            lesson.setTaskType("strategist_experiment");
            lesson.setSymptom("病理 " + experiment.getPathologyId() + "：" + experiment.getHypothesis());
            lesson.setResolution(outcome + "——" + detail);
            lesson.setReusableRule("实验 #" + experiment.getId() + "（处方 "
                    + experiment.getPrescription() + "）" + outcome
                    + "；证伪条件：" + experiment.getFalsificationCriteria());
            lesson.setConfidence(0.6);
            MemoryLessonsRequest request = new MemoryLessonsRequest();
            request.setUserId(experiment.getUser().getId());
            request.setSessionKey("strategist");
            request.setLessons(List.of(lesson));
            memoryLessonService.saveLessons(request);
        } catch (Exception e) {   // noqa: 备忘 —— 教训写失败不影响主流程
            log.warn("实验教训入库失败 id={}: {}", experiment.getId(), e.getMessage());
        }
    }
}
