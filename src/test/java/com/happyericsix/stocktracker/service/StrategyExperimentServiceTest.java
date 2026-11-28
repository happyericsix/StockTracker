package com.happyericsix.stocktracker.service;

import com.happyericsix.stocktracker.client.StrategyClient;
import com.happyericsix.stocktracker.entity.PaperEquitySnapshot;
import com.happyericsix.stocktracker.entity.Strategy;
import com.happyericsix.stocktracker.entity.StrategyExperiment;
import com.happyericsix.stocktracker.entity.User;
import com.happyericsix.stocktracker.repository.PaperEquitySnapshotRepository;
import com.happyericsix.stocktracker.repository.StrategyExperimentRepository;
import com.happyericsix.stocktracker.repository.StrategyRepository;
import com.happyericsix.stocktracker.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 实验编排的三条纪律钉（军师 S1/S2 验收）：
 * 1. 单字段变更精确落位（含条件数组下标），非法路径拒绝；
 * 2. 杀线=满窗破线才回退，回退的第一动作是恢复父版配置；
 * 3. 活过驻留期转正；未满窗不动作（宁可慢，不可抖）。
 */
class StrategyExperimentServiceTest {

    private final StrategyRepository strategyRepository = Mockito.mock(StrategyRepository.class);
    private final StrategyExperimentRepository experimentRepository =
            Mockito.mock(StrategyExperimentRepository.class);
    private final PaperEquitySnapshotRepository snapshotRepository =
            Mockito.mock(PaperEquitySnapshotRepository.class);
    private final StrategyClient strategyClient = Mockito.mock(StrategyClient.class);
    private final MessageService messageService = Mockito.mock(MessageService.class);
    private final MemoryLessonService memoryLessonService = Mockito.mock(MemoryLessonService.class);
    private final UserRepository userRepository = Mockito.mock(UserRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();

    private StrategyExperimentService service;
    private User owner;
    private Strategy strategy;

    @BeforeEach
    void setUp() {
        service = new StrategyExperimentService(strategyRepository, experimentRepository,
                snapshotRepository, Mockito.mock(StrategyHealthMinerService.class),
                strategyClient, messageService, memoryLessonService, userRepository);
        owner = User.builder().id(9L).username("codex_dash").build();
        when(userRepository.findById(9L)).thenReturn(Optional.of(owner));
        strategy = Strategy.builder().id(4L).user(owner).symbol("300750")
                .configJson(CONFIG).build();
        when(strategyRepository.findById(4L)).thenReturn(Optional.of(strategy));
        when(experimentRepository.findByStrategyIdAndStatusIn(anyLong(), anyList()))
                .thenReturn(List.of());
    }

    private static final String CONFIG =
            "{\"schema_version\":\"1.0\",\"name\":\"RSI\",\"symbol\":\"300750\","
                    + "\"position\":{\"type\":\"percent\",\"size_pct\":50},"
                    + "\"entry\":{\"logic\":\"all\",\"conditions\":["
                    + "{\"type\":\"rsi_below\",\"value\":30}]}}";

    // ==================== 单字段变更 ====================

    @Test
    void singleFieldChangeLandsOnIndexedCondition() throws Exception {
        String modified = service.applySingleFieldChange(CONFIG, "entry.conditions[0].value",
                mapper.readTree("25"));
        var node = mapper.readTree(modified);
        assertEquals(25, node.path("entry").path("conditions").path(0).path("value").asInt());
        assertEquals(50, node.path("position").path("size_pct").asInt(), "其余字段纹丝不动");
    }

    @Test
    void illegalFieldPathRejected() throws Exception {
        assertNull(service.applySingleFieldChange(CONFIG, "entry.cooldown_days",
                mapper.readTree("3")), "DSL 之外的字段一律拒绝");
        assertNull(service.applySingleFieldChange(CONFIG, "position.leverage",
                mapper.readTree("2")));
    }

    // ==================== 军师链：注册（mock 假设与回测） ====================

    @Test
    void registerFromCandidateStoresExperimentWithMatrixComparison() throws Exception {
        Strategy strategy = Strategy.builder().id(4L).user(owner).symbol("300750")
                .configJson(CONFIG).paperEnabled(true).build();
        when(strategyClient.strategistHypothesis(any(), anyString(), isNull()))
                .thenReturn(mapper.readTree(
                        "{\"ok\":true,\"hypothesis\":{"
                                + "\"prescription\":\"param_constraint\","
                                + "\"dsl_expressible\":true,"
                                + "\"hypothesis\":\"RSI 阈值收紧到 25 减少接刀\","
                                + "\"falsification_criteria\":\"3 段中 2 段无改善即弃\","
                                + "\"change\":{\"field\":\"entry.conditions[0].value\",\"value\":25},"
                                + "\"expected_effect\":\"同日打架亏损减少\","
                                + "\"min_sample_days\":20}}"));
        when(strategyClient.backtestMatrix(anyString(), isNull(), anyInt(), isNull(), isNull()))
                .thenReturn(mapper.readTree(
                        "{\"valid\":true,\"cells_valid\":3,\"summary\":{"
                                + "\"beat_buy_and_hold\":2,\"avg_excess_pct\":1.4,"
                                + "\"avg_total_return_pct\":3.1,"
                                + "\"worst_return_pct\":-2.0}}"));
        when(experimentRepository.save(any())).thenAnswer(inv -> {
            StrategyExperiment experiment = inv.getArgument(0);
            experiment.setId(77L);
            return experiment;
        });

        String result = service.registerFromCandidate(strategy,
                new StrategyHealthMinerService.Candidate("P1_signal_conflict", "同日信号打架",
                        "high", java.util.Map.of("date", "2026-09-16")));

        assertTrue(result.contains("77"));
        verify(experimentRepository).save(Mockito.argThat(experiment ->
                StrategyExperiment.STATUS_REGISTERED.equals(experiment.getStatus())
                        && experiment.getModifiedConfigJson() != null
                        && experiment.getModifiedConfigJson().contains("\"value\":25")
                        && experiment.getParentConfigJson().contains("\"value\":30")
                        && experiment.getMatrixSummaryJson().contains("beat_buy_and_hold")));
        verify(messageService).saveReport(any(), anyString(), anyString(), anyString(), anyString());
    }

    /** 军师如实说 DSL 表达不了 → BLOCKED_DSL 登记（缺口清单，不是失败）。 */
    @Test
    void inexpressiblePrescriptionRegistersDslGap() throws Exception {
        Strategy strategy = Strategy.builder().id(4L).user(owner).symbol("300750")
                .configJson(CONFIG).paperEnabled(true).build();
        when(strategyClient.strategistHypothesis(any(), anyString(), isNull()))
                .thenReturn(mapper.readTree(
                        "{\"ok\":true,\"hypothesis\":{"
                                + "\"prescription\":\"cooldown\","
                                + "\"dsl_expressible\":false,\"change\":null,"
                                + "\"hypothesis\":\"止损后冷却 5 日\","
                                + "\"falsification_criteria\":\"—\","
                                + "\"min_sample_days\":20}}"));
        when(experimentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        String result = service.registerFromCandidate(strategy,
                new StrategyHealthMinerService.Candidate("P1_signal_conflict", "同日信号打架",
                        "high", java.util.Map.of()));

        assertTrue(result.contains("BLOCKED_DSL"));
        verify(experimentRepository).save(Mockito.argThat(experiment ->
                StrategyExperiment.STATUS_BLOCKED_DSL.equals(experiment.getStatus())));
    }

    // ==================== 杀线判定（历史快照序列） ====================

    private StrategyExperiment adoptedExperiment() {
        return StrategyExperiment.builder()
                .id(1L).user(owner)
                .strategy(strategy)
                .pathologyId("P1_signal_conflict").prescription("param_constraint")
                .hypothesis("h").falsificationCriteria("f")
                .changeJson("{}").parentConfigJson(CONFIG).modifiedConfigJson(CONFIG)
                .killLinePct(new BigDecimal("-3.0")).killLineDays(7).minSampleDays(20)
                .status(StrategyExperiment.STATUS_ADOPTED)
                .adoptedAt(LocalDateTime.of(2026, 11, 1, 16, 0))
                .build();
    }

    private static PaperEquitySnapshot snap(LocalDate day, String equity) {
        return PaperEquitySnapshot.builder().tradeDate(day)
                .equity(new BigDecimal(equity)).cash(new BigDecimal(equity))
                .shares(BigDecimal.ZERO).build();
    }

    /** 满窗（8 个交易日）且收益 -4.6% ≤ -3% → 回退，第一动作是恢复父版配置。 */
    @Test
    void killLineTriggersRollbackAndRestoresParentConfig() {
        StrategyExperiment experiment = adoptedExperiment();
        java.util.List<PaperEquitySnapshot> snaps = new java.util.ArrayList<>();
        snaps.add(snap(LocalDate.of(2026, 10, 30), "100000"));   // 采纳前基期不算窗
        for (int i = 0; i < 8; i++) {                             // 满 8 个交易日的窗
            snaps.add(snap(LocalDate.of(2026, 11, 1).plusDays(i),
                    i == 7 ? "95400" : "100000"));                // 末日 -4.6%
        }
        when(snapshotRepository.findByStrategyIdOrderByTradeDateAsc(4L)).thenReturn(snaps);
        when(experimentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertTrue(service.evaluateOne(experiment));

        assertEquals(StrategyExperiment.STATUS_ROLLED_BACK, experiment.getStatus());
        assertEquals(CONFIG, experiment.getStrategy().getConfigJson(),
                "回滚的第一动作：恢复父版配置");
        verify(strategyRepository).save(any(Strategy.class));
        verify(memoryLessonService).saveLessons(any());
    }

    /** 满窗但没破线（-1%）→ 不动作（宁可慢，不可抖）。 */
    @Test
    void withinKillLineNoAction() {
        StrategyExperiment experiment = adoptedExperiment();
        java.util.List<PaperEquitySnapshot> snaps = new java.util.ArrayList<>();
        for (int i = 0; i < 8; i++) {
            snaps.add(snap(LocalDate.of(2026, 11, 1).plusDays(i),
                    i == 7 ? "99000" : "100000"));                // -1%，未破线
        }
        when(snapshotRepository.findByStrategyIdOrderByTradeDateAsc(4L)).thenReturn(snaps);
        when(experimentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertFalse(service.evaluateOne(experiment));
        assertEquals(StrategyExperiment.STATUS_ADOPTED, experiment.getStatus());
    }

    /** 活过驻留期（22 个交易日）且没破线 → 转正 + 教训入库。 */
    @Test
    void survivingPastMinSampleDaysConfirms() {
        StrategyExperiment experiment = adoptedExperiment();
        java.util.List<PaperEquitySnapshot> snaps = new java.util.ArrayList<>();
        for (int i = 0; i < 22; i++) {                            // 活过 20 日驻留期
            snaps.add(snap(LocalDate.of(2026, 11, 1).plusDays(i),
                    i == 21 ? "101500" : "100000"));              // +1.5%
        }
        when(snapshotRepository.findByStrategyIdOrderByTradeDateAsc(4L)).thenReturn(snaps);
        when(experimentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertTrue(service.evaluateOne(experiment));
        assertEquals(StrategyExperiment.STATUS_CONFIRMED, experiment.getStatus());
        verify(memoryLessonService).saveLessons(any());
    }

    /** 未满杀线窗即使大亏也不立即回退——观察窗的意义就是过滤单日噪声。 */
    @Test
    void beforeWindowEvenBigLossWaits() {
        StrategyExperiment experiment = adoptedExperiment();
        when(snapshotRepository.findByStrategyIdOrderByTradeDateAsc(4L)).thenReturn(List.of(
                snap(LocalDate.of(2026, 11, 1), "100000"),
                snap(LocalDate.of(2026, 11, 3), "95000")));    // -5% 但只有 2 个交易日
        when(experimentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertFalse(service.evaluateOne(experiment));
    }
}
