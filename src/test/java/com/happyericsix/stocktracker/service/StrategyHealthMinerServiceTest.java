package com.happyericsix.stocktracker.service;

import com.happyericsix.stocktracker.entity.MemoryLesson;
import com.happyericsix.stocktracker.entity.PaperTrade;
import com.happyericsix.stocktracker.entity.PaperTradeTrace;
import com.happyericsix.stocktracker.entity.Strategy;
import com.happyericsix.stocktracker.entity.User;
import com.happyericsix.stocktracker.repository.MemoryLessonRepository;
import com.happyericsix.stocktracker.repository.PaperTradeRepository;
import com.happyericsix.stocktracker.repository.PaperTradeTraceRepository;
import com.happyericsix.stocktracker.repository.StrategyRepository;
import com.happyericsix.stocktracker.repository.UserRepository;
import com.happyericsix.stocktracker.service.StrategyHealthMinerService.Candidate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 体检挖掘器的已知答案回归钉（军师 S0 验收锚，见施工计划 §0.2）：
 * 本地策略 #4（宁德时代）2026-09-16 的"同日 BUY 200 股 + 止损 SELL 286 股"
 * 是 P1 的真实样本；P2-P6 各钉判定边界与"数据不足不判"的诚实分支。
 */
class StrategyHealthMinerServiceTest {

    private final PaperTradeRepository tradeRepository = Mockito.mock(PaperTradeRepository.class);
    private final PaperTradeTraceRepository traceRepository = Mockito.mock(PaperTradeTraceRepository.class);
    private final MemoryLessonRepository lessonRepository = Mockito.mock(MemoryLessonRepository.class);
    private final TradeJournalService journalService = Mockito.mock(TradeJournalService.class);
    private final StockDataGateway stockDataGateway = Mockito.mock(StockDataGateway.class);
    private final UserRepository userRepository = Mockito.mock(UserRepository.class);
    private final StrategyRepository strategyRepository = Mockito.mock(StrategyRepository.class);

    private StrategyHealthMinerService service;

    @BeforeEach
    void setUp() {
        service = new StrategyHealthMinerService(strategyRepository, tradeRepository,
                traceRepository, lessonRepository, journalService, stockDataGateway,
                userRepository);
        when(tradeRepository.findByStrategyIdOrderByTradeDateDescCreatedAtDesc(anyLong()))
                .thenReturn(List.of());
        when(traceRepository.findByStrategyIdAndSettlementKindOrderByTradeDateAscCreatedAtAsc(
                anyLong(), any())).thenReturn(List.of());
        when(lessonRepository.findByUserIdAndStatusOrderByIdDesc(anyLong(), anyString()))
                .thenReturn(List.of());
        when(stockDataGateway.getStockHistory(anyString(), anyString())).thenReturn(null);
    }

    private static PaperTrade trade(LocalDate date, String side, String price, String reason) {
        return PaperTrade.builder()
                .tradeDate(date).side(side)
                .price(new BigDecimal(price))
                .shares(new BigDecimal("100"))
                .amount(new BigDecimal("1000"))
                .reason(reason)
                .build();
    }

    private static PaperTradeTrace dailyTrace(LocalDate date, String decision, String skipReason) {
        return PaperTradeTrace.builder()
                .tradeDate(date).decision(decision).skipReason(skipReason)
                .settlementKind(ExecutionContract.SETTLEMENT_DAILY)
                .build();
    }

    // ==================== P1 同日信号打架（已知答案） ====================

    /** 2026-09-16 真实形状：同日 BUY + 止损 SELL → P1 高优先级。 */
    @Test
    void sameDayBuyAndStopSellFiresP1High() {
        List<Candidate> out = List.of();
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectSignalConflict(List.of(
                trade(LocalDate.of(2026, 9, 3), "BUY", "349.16", "rsi_below"),
                trade(LocalDate.of(2026, 9, 16), "BUY", "309.81", "rsi_below"),
                trade(LocalDate.of(2026, 9, 16), "SELL", "312.70", "stop_loss_pct")),
                candidates);

        assertEquals(1, candidates.size());
        Candidate p1 = candidates.get(0);
        assertEquals(StrategyHealthMinerService.Pathology.P1_SIGNAL_CONFLICT.name(),
                p1.pathologyId());
        assertEquals("high", p1.priority(), "同日含止损 = 高优先级");
        assertEquals("2026-09-16", p1.evidence().get("date"));
        assertEquals(Boolean.TRUE, p1.evidence().get("sameDayStop"));
    }

    /** 只有单边成交的日子不判——正常买卖不是打架。 */
    @Test
    void singleSideDaysDoNotFireP1() {
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectSignalConflict(List.of(
                trade(LocalDate.of(2026, 9, 3), "BUY", "349.16", "rsi_below"),
                trade(LocalDate.of(2026, 9, 17), "SELL", "312.70", "stop_loss_pct")),
                candidates);
        assertTrue(candidates.isEmpty());
    }

    // ==================== P2 止损后反弹 ====================

    @Test
    void stopSellFollowedByReboundFiresP2() {
        LocalDate sellDay = LocalDate.of(2026, 9, 16);
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>(Map.of(
                sellDay, new BigDecimal("312.70"),
                sellDay.plusDays(1), new BigDecimal("320.00"),   // +2.3% ≥ 阈值
                sellDay.plusDays(2), new BigDecimal("321.00")));
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectStopRebound(
                List.of(trade(sellDay, "SELL", "312.70", "trailing_stop_pct")),
                closes, candidates);

        assertEquals(1, candidates.size());
        assertEquals(StrategyHealthMinerService.Pathology.P2_STOP_REBOUND.name(),
                candidates.get(0).pathologyId());
    }

    /** 无 K 线（数据不足）不判——"没证据"不冒充"没病理"。 */
    @Test
    void noClosesMeansNoP2Verdict() {
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectStopRebound(
                List.of(trade(LocalDate.of(2026, 9, 16), "SELL", "312.70", "stop_loss_pct")),
                new TreeMap<>(), candidates);
        assertTrue(candidates.isEmpty());
    }

    // ==================== P3 预案空转 ====================

    @Test
    void threeConsecutiveIdlePlansFireP3() {
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectPlanIdle(List.of(
                dailyTrace(LocalDate.of(2026, 11, 16), "skip", "plan_trigger_not_met"),
                dailyTrace(LocalDate.of(2026, 11, 17), "skip", "rule_not_met"),  // 其他 skip 不重置
                dailyTrace(LocalDate.of(2026, 11, 18), "skip", "plan_trigger_not_met"),
                dailyTrace(LocalDate.of(2026, 11, 19), "skip", "plan_trigger_not_met")),
                candidates);

        assertEquals(1, candidates.size());
        assertEquals(3, candidates.get(0).evidence().get("consecutiveIdle"));
    }

    /** 空转链被成交打断（11-19 止损那种日子）→ 不判。 */
    @Test
    void tradeBreaksTheIdleChain() {
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectPlanIdle(List.of(
                dailyTrace(LocalDate.of(2026, 11, 16), "skip", "plan_trigger_not_met"),
                dailyTrace(LocalDate.of(2026, 11, 17), "skip", "plan_trigger_not_met"),
                dailyTrace(LocalDate.of(2026, 11, 18), "sell", null),
                dailyTrace(LocalDate.of(2026, 11, 19), "skip", "plan_trigger_not_met")),
                candidates);
        assertTrue(candidates.isEmpty());
    }

    // ==================== P5 机会饥饿 ====================

    @Test
    void constraintHeavySkipsFireP5() {
        java.util.List<PaperTradeTrace> traces = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            traces.add(dailyTrace(LocalDate.of(2026, 11, i + 1), "skip",
                    i % 4 == 0 ? "rule_not_met" : "t1_blocked"));   // 7/10 饥饿类（严格 > 60%）
        }
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectSkipStarvation(traces, candidates);

        assertEquals(1, candidates.size());
        assertEquals("t1_blocked", candidates.get(0).evidence().get("topReason"));
    }

    @Test
    void healthySkipMixDoesNotFireP5() {
        java.util.List<PaperTradeTrace> traces = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            traces.add(dailyTrace(LocalDate.of(2026, 11, i + 1), "skip",
                    i % 2 == 0 ? "rule_not_met" : "agent_no_new_information"));
        }
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectSkipStarvation(traces, candidates);
        assertTrue(candidates.isEmpty());
    }

    // ==================== P6 教训复发 ====================

    @Test
    void twoActiveLessonsWithSameSymptomFireP6() {
        when(lessonRepository.findByUserIdAndStatusOrderByIdDesc(9L, "active")).thenReturn(List.of(
                MemoryLesson.builder().symptom("越跌越买").build(),
                MemoryLesson.builder().symptom("越跌越买").build(),
                MemoryLesson.builder().symptom("孤例").build()));
        var candidates = new java.util.ArrayList<Candidate>();
        service.detectLessonRecurrence(
                Strategy.builder().id(4L).user(User.builder().id(9L).build()).build(),
                candidates);

        assertEquals(1, candidates.size());
        assertEquals(2, candidates.get(0).evidence().get("activeLessons"));
    }

    // ==================== regime 标签 ====================

    @Test
    void regimeLabelsNeedEnoughBars() {
        TreeMap<LocalDate, BigDecimal> shortSeries = new TreeMap<>();
        for (int i = 1; i <= 25; i++) {
            shortSeries.put(LocalDate.of(2026, 10, 1).plusDays(i), new BigDecimal("10"));
        }
        assertTrue(service.regimeLabels(shortSeries).size() > 0);
        assertTrue(service.regimeLabels(new TreeMap<>()).isEmpty(), "数据不足不打标");
    }

    // ==================== mineStrategy 集成（mock 全链） ====================

    /** 端到端：已知答案样本进 mineStrategy，P1 必须出现（S0 验收锚）。 */
    @Test
    void mineStrategyFiresKnownAnswerP1() {
        when(tradeRepository.findByStrategyIdOrderByTradeDateDescCreatedAtDesc(4L)).thenReturn(List.of(
                trade(LocalDate.of(2026, 9, 3), "BUY", "349.16", "rsi_below"),
                trade(LocalDate.of(2026, 9, 16), "BUY", "309.81", "rsi_below"),
                trade(LocalDate.of(2026, 9, 16), "SELL", "312.70", "stop_loss_pct")));

        List<Candidate> candidates = service.mineStrategy(
                Strategy.builder().id(4L).symbol("300750")
                        .user(User.builder().id(9L).build()).build());

        assertTrue(candidates.stream().anyMatch(c ->
                StrategyHealthMinerService.Pathology.P1_SIGNAL_CONFLICT.name()
                        .equals(c.pathologyId())), "9-16 同日打架必须被挖出");
        assertFalse(candidates.stream().anyMatch(c ->
                StrategyHealthMinerService.Pathology.P5_SKIP_STARVATION.name()
                        .equals(c.pathologyId())), "痕迹为空时 P5 不判");
    }
}
