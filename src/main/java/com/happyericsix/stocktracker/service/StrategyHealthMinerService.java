package com.happyericsix.stocktracker.service;

import com.happyericsix.stocktracker.dto.StockHistoryResponse;
import com.happyericsix.stocktracker.dto.TradeJournalResponse;
import com.happyericsix.stocktracker.entity.MemoryLesson;
import com.happyericsix.stocktracker.entity.PaperTrade;
import com.happyericsix.stocktracker.entity.PaperTradeTrace;
import com.happyericsix.stocktracker.entity.Strategy;
import com.happyericsix.stocktracker.repository.MemoryLessonRepository;
import com.happyericsix.stocktracker.repository.PaperTradeRepository;
import com.happyericsix.stocktracker.repository.PaperTradeTraceRepository;
import com.happyericsix.stocktracker.repository.StrategyRepository;
import com.happyericsix.stocktracker.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 策略健康体检挖掘器（军师 S0，spec FR1，2026-11-28）——**纯代码零 LLM**。
 *
 * <h3>它是什么、不是什么</h3>
 * 把"策略病理"从被动单点反思（亏大了才想）变成<b>周度机器扫描</b>。六个判定器
 * 全部确定性（见 {@link Pathology}），产出的是<b>候选</b>——带数字证据，不触发
 * 任何变更；把它变成假设与实验是 S1 军师会议的事。病理定义与处方集的单一真相源
 * 在 {@code ontology/pathologies.yaml}（{@link Pathology} 的 id 必须与其同步，
 * 由 OntologySyncTest 钉住）。
 *
 * <h3>判定的诚实性纪律</h3>
 * 每个判定器遇到<b>数据不足</b>（无 K 线、样本不够）一律静默不判——
 * "没证据"和"没病理"是两回事，绝不把前者冒充后者。
 *
 * <h3>regime 现算（与 spec §0.1 的偏差，已记录在施工计划）</h3>
 * 不落库，按需从日 K 现算：close 与 MA20 的相对位置 + MA20 斜率 →
 * trend_up / trend_down / chop。简化规则，够 P4 分层用；S1 军师若需要再落列。
 */
@Service
public class StrategyHealthMinerService {

    private static final Logger log = LoggerFactory.getLogger(StrategyHealthMinerService.class);

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** 病理 id 封闭集（与 ontology/pathologies.yaml 同步，OntologySyncTest 钉住）。 */
    public enum Pathology {
        P1_SIGNAL_CONFLICT,     // 同日信号打架
        P2_STOP_REBOUND,        // 止损后反弹（止损过紧）
        P3_PLAN_IDLE,           // 预案空转
        P4_REGIME_MISMATCH,     // 命中率按 regime 分层下滑
        P5_SKIP_STARVATION,     // 机会饥饿（约束/系统类 skip 失衡）
        P6_LESSON_RECURRENCE    // 教训复发
    }

    /** 一条候选：病理 + 优先级 + 全数字证据（军师 S1 的输入）。 */
    public record Candidate(String pathologyId, String name, String priority,
                            Map<String, Object> evidence) {
    }

    // ---- 判定参数（先钉默认，跑出真实数据后再谈调参） ----
    private static final int REBOUND_WINDOW_DAYS = 5;      // P2：止损后观察窗口
    private static final BigDecimal REBOUND_THRESHOLD = new BigDecimal("1.02");
    private static final int PLAN_IDLE_MIN = 3;            // P3：连续空转次数
    private static final int REGIME_MIN_SAMPLES = 5;       // P4：分层最小样本
    private static final BigDecimal REGIME_HIT_MAX = new BigDecimal("0.40");
    private static final int SKIP_WINDOW = 60;             // P5：观察窗口（条）
    private static final BigDecimal SKIP_STARVE_PCT = new BigDecimal("0.60");
    private static final int LESSON_RECURRENCE_MIN = 2;    // P6：同症状最少条数

    /** P5 的"机会饥饿"口径：约束类（A股规则/资金）与系统类（数据护栏）。 */
    private static final Set<String> CONSTRAINT_SKIPS = Set.of(
            "t1_blocked", "limit_blocked", "insufficient_cash", "insufficient_cash_for_one_lot",
            "warmup", "volume_capped", "ex_dividend_day");
    private static final Set<String> SYSTEM_SKIPS = Set.of(
            "stale_data", "data_gap", "invalid_price");

    private final StrategyRepository strategyRepository;
    private final PaperTradeRepository paperTradeRepository;
    private final PaperTradeTraceRepository paperTradeTraceRepository;
    private final MemoryLessonRepository memoryLessonRepository;
    private final TradeJournalService tradeJournalService;
    private final StockDataGateway stockDataGateway;
    private final UserRepository userRepository;

    public StrategyHealthMinerService(StrategyRepository strategyRepository,
                                      PaperTradeRepository paperTradeRepository,
                                      PaperTradeTraceRepository paperTradeTraceRepository,
                                      MemoryLessonRepository memoryLessonRepository,
                                      TradeJournalService tradeJournalService,
                                      StockDataGateway stockDataGateway,
                                      UserRepository userRepository) {
        this.strategyRepository = strategyRepository;
        this.paperTradeRepository = paperTradeRepository;
        this.paperTradeTraceRepository = paperTradeTraceRepository;
        this.memoryLessonRepository = memoryLessonRepository;
        this.tradeJournalService = tradeJournalService;
        this.stockDataGateway = stockDataGateway;
        this.userRepository = userRepository;
    }

    // ==================== 入口 ====================

    /** 全量体检（定时/手动共用）：每只 paper 策略独立 try/catch，互不连坐。 */
    public Map<Long, List<Candidate>> mineAll() {
        Map<Long, List<Candidate>> byStrategy = new LinkedHashMap<>();
        for (Strategy strategy : strategyRepository.findByPaperEnabledTrue()) {
            try {
                List<Candidate> candidates = mineStrategy(strategy);
                if (!candidates.isEmpty()) {
                    byStrategy.put(strategy.getId(), candidates);
                }
            } catch (Exception e) {   // noqa: 备忘 —— fail-open：一只策略的故障不许毁掉整轮体检
                log.error("策略体检失败 strategy id={}: {}", strategy.getId(), e.getMessage());
            }
        }
        return byStrategy;
    }

    /** 单策略体检：六个判定器顺序跑，全确定性。 */
    public List<Candidate> mineStrategy(Strategy strategy) {
        List<Candidate> candidates = new ArrayList<>();
        List<PaperTrade> trades = paperTradeRepository
                .findByStrategyIdOrderByTradeDateDescCreatedAtDesc(strategy.getId());
        List<PaperTradeTrace> traces = paperTradeTraceRepository
                .findByStrategyIdAndSettlementKindOrderByTradeDateAscCreatedAtAsc(
                        strategy.getId(), ExecutionContract.SETTLEMENT_DAILY);
        TreeMap<LocalDate, BigDecimal> closes = loadCloses(strategy.getSymbol());

        detectSignalConflict(trades, candidates);
        detectStopRebound(trades, closes, candidates);
        detectPlanIdle(traces, candidates);
        detectRegimeMismatch(strategy, closes, candidates);
        detectSkipStarvation(traces, candidates);
        detectLessonRecurrence(strategy, candidates);
        return candidates;
    }

    // ==================== P1 同日信号打架 ====================

    /**
     * 同一 trade_date 既买又卖（尤其买入当日即止损）：规则相干性缺陷的最直接证据
     * （本地策略 #4 的 2026-09-16 是已知样本：BUY 200 股 + 止损 SELL 286 股）。
     */
    void detectSignalConflict(List<PaperTrade> trades, List<Candidate> out) {
        Map<LocalDate, List<PaperTrade>> byDay = trades.stream()
                .filter(t -> t.getTradeDate() != null)
                .collect(Collectors.groupingBy(PaperTrade::getTradeDate));
        for (Map.Entry<LocalDate, List<PaperTrade>> day : byDay.entrySet()) {
            boolean hasBuy = day.getValue().stream()
                    .anyMatch(t -> "BUY".equalsIgnoreCase(t.getSide()));
            boolean hasSell = day.getValue().stream()
                    .anyMatch(t -> "SELL".equalsIgnoreCase(t.getSide()));
            if (hasBuy && hasSell) {
                boolean sameDayStop = day.getValue().stream().anyMatch(t ->
                        t.getReason() != null && t.getReason().contains("stop"));
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("date", day.getKey().toString());
                evidence.put("buys", day.getValue().stream()
                        .filter(t -> "BUY".equalsIgnoreCase(t.getSide())).count());
                evidence.put("sells", day.getValue().stream()
                        .filter(t -> "SELL".equalsIgnoreCase(t.getSide())).count());
                evidence.put("sameDayStop", sameDayStop);
                out.add(new Candidate(Pathology.P1_SIGNAL_CONFLICT.name(), "同日信号打架",
                        sameDayStop ? "high" : "medium", evidence));
            }
        }
    }

    // ==================== P2 止损后反弹 ====================

    /** 止损卖出后 {@value REBOUND_WINDOW_DAYS} 个交易日内收盘 ≥ 卖价×1.02 → 止损可能过紧。 */
    void detectStopRebound(List<PaperTrade> trades, TreeMap<LocalDate, BigDecimal> closes,
                           List<Candidate> out) {
        if (closes.isEmpty()) {
            return;   // 数据不足不判（诚实性纪律）
        }
        for (PaperTrade trade : trades) {
            if (!"SELL".equalsIgnoreCase(trade.getSide())
                    || trade.getReason() == null || !trade.getReason().contains("stop")
                    || trade.getPrice() == null) {
                continue;
            }
            List<BigDecimal> after = closes.tailMap(trade.getTradeDate(), false).values()
                    .stream().limit(REBOUND_WINDOW_DAYS).collect(Collectors.toList());
            if (after.size() < 2) {
                continue;   // 后续 K 线不足（近期成交），不判
            }
            BigDecimal maxClose = after.stream().reduce(BigDecimal::max).orElse(null);
            BigDecimal threshold = trade.getPrice().multiply(REBOUND_THRESHOLD);
            if (maxClose.compareTo(threshold) >= 0) {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("sellDate", trade.getTradeDate().toString());
                evidence.put("sellPrice", trade.getPrice());
                evidence.put("maxCloseWithin5d", maxClose);
                evidence.put("reboundPct", maxClose.subtract(trade.getPrice())
                        .multiply(BigDecimal.valueOf(100))
                        .divide(trade.getPrice(), 1, RoundingMode.HALF_UP));
                out.add(new Candidate(Pathology.P2_STOP_REBOUND.name(), "止损后反弹",
                        "medium", evidence));
            }
        }
    }

    // ==================== P3 预案空转 ====================

    /**
     * 连续 {@value PLAN_IDLE_MIN} 次 plan_trigger_not_met 且期间零成交——
     * 预注册的条件与行情脱节（预案质量复盘的核心样本，spec 引用 11-19 对账痕迹）。
     */
    void detectPlanIdle(List<PaperTradeTrace> traces, List<Candidate> out) {
        int consecutive = 0;
        LocalDate firstIdle = null;
        for (PaperTradeTrace trace : traces) {
            if (ExecutionContract.SKIP_PLAN_TRIGGER_NOT_MET.equals(trace.getSkipReason())) {
                consecutive++;
                if (firstIdle == null) {
                    firstIdle = trace.getTradeDate();
                }
            } else if (ExecutionContract.DECISION_BUY.equals(trace.getDecision())
                    || ExecutionContract.DECISION_SELL.equals(trace.getDecision())) {
                break;   // 有成交，空转链断
            } else if (trace.getSkipReason() != null) {
                continue;   // 其他 skip（环境/数据）不构成"预案被检验"，不重置
            }
        }
        if (consecutive >= PLAN_IDLE_MIN) {
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("consecutiveIdle", consecutive);
            evidence.put("since", firstIdle == null ? null : firstIdle.toString());
            out.add(new Candidate(Pathology.P3_PLAN_IDLE.name(), "预案空转", "medium", evidence));
        }
    }

    // ==================== P4 命中率按 regime 分层 ====================

    /**
     * 方向命中率按 regime（趋势上/趋势下/震荡）分层：某层样本 ≥{@value REGIME_MIN_SAMPLES}
     * 且命中 ≤40% → 策略假设与该类行情错配。命中率口径与 TradeJournalService 一致。
     */
    void detectRegimeMismatch(Strategy strategy, TreeMap<LocalDate, BigDecimal> closes,
                              List<Candidate> out) {
        if (closes.isEmpty() || strategy.getUser() == null) {
            return;
        }
        var owner = userRepository.findById(strategy.getUser().getId()).orElse(null);
        if (owner == null) {
            return;
        }
        TradeJournalResponse journal = tradeJournalService.journal(
                owner.getUsername(), strategy.getId(), 120);
        if (journal == null || journal.entries() == null) {
            return;
        }
        Map<String, String> regimeByDate = regimeLabels(closes);
        Map<String, int[]> byRegime = new LinkedHashMap<>();   // regime -> [hits, samples]
        for (TradeJournalResponse.Entry entry : journal.entries()) {
            if (entry.tradeDate() == null) {
                continue;
            }
            String verdict = entry.verdict();
            if (!TradeJournalResponse.VERDICT_HIT.equals(verdict)
                    && !TradeJournalResponse.VERDICT_MISS.equals(verdict)) {
                continue;
            }
            String regime = regimeByDate.get(entry.tradeDate());
            if (regime == null) {
                continue;
            }
            int[] counts = byRegime.computeIfAbsent(regime, k -> new int[2]);
            counts[1]++;
            if (TradeJournalResponse.VERDICT_HIT.equals(verdict)) {
                counts[0]++;
            }
        }
        for (Map.Entry<String, int[]> regime : byRegime.entrySet()) {
            int samples = regime.getValue()[1];
            if (samples < REGIME_MIN_SAMPLES) {
                continue;
            }
            BigDecimal hitRate = BigDecimal.valueOf(regime.getValue()[0])
                    .divide(BigDecimal.valueOf(samples), 2, RoundingMode.HALF_UP);
            if (hitRate.compareTo(REGIME_HIT_MAX) <= 0) {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("regime", regime.getKey());
                evidence.put("samples", samples);
                evidence.put("hitRate", hitRate);
                out.add(new Candidate(Pathology.P4_REGIME_MISMATCH.name(),
                        "命中率分层下滑", "medium", evidence));
            }
        }
    }

    // ==================== P5 机会饥饿 ====================

    /** 近 {@value SKIP_WINDOW} 条痕迹里 约束+系统 类占比 > 60% → 策略"看得见的机会"太少。 */
    void detectSkipStarvation(List<PaperTradeTrace> traces, List<Candidate> out) {
        List<PaperTradeTrace> recent = traces.size() > SKIP_WINDOW
                ? traces.subList(traces.size() - SKIP_WINDOW, traces.size()) : traces;
        if (recent.size() < 10) {
            return;   // 样本不足不判
        }
        int starving = 0;
        Map<String, Integer> reasonCount = new LinkedHashMap<>();
        for (PaperTradeTrace trace : recent) {
            String reason = trace.getSkipReason();
            if (reason == null) {
                continue;
            }
            reasonCount.merge(reason, 1, Integer::sum);
            if (CONSTRAINT_SKIPS.contains(reason) || SYSTEM_SKIPS.contains(reason)) {
                starving++;
            }
        }
        BigDecimal pct = BigDecimal.valueOf(starving)
                .divide(BigDecimal.valueOf(recent.size()), 2, RoundingMode.HALF_UP);
        if (pct.compareTo(SKIP_STARVE_PCT) > 0) {
            String top = reasonCount.entrySet().stream()
                    .max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("constraintSystemPct", pct);
            evidence.put("topReason", top);
            evidence.put("total", recent.size());
            out.add(new Candidate(Pathology.P5_SKIP_STARVATION.name(), "机会饥饿",
                    "low", evidence));
        }
    }

    // ==================== P6 教训复发 ====================

    /** 同 symptom 的 active 教训 ≥{@value LESSON_RECURRENCE_MIN} 条 → 症状反复出现未被根治。 */
    void detectLessonRecurrence(Strategy strategy, List<Candidate> out) {
        if (strategy.getUser() == null) {
            return;
        }
        List<MemoryLesson> lessons = memoryLessonRepository
                .findByUserIdAndStatusOrderByIdDesc(strategy.getUser().getId(), "active");
        Map<String, Integer> bySymptom = new LinkedHashMap<>();
        for (MemoryLesson lesson : lessons) {
            if (lesson.getSymptom() != null) {
                bySymptom.merge(lesson.getSymptom(), 1, Integer::sum);
            }
        }
        for (Map.Entry<String, Integer> symptom : bySymptom.entrySet()) {
            if (symptom.getValue() >= LESSON_RECURRENCE_MIN) {
                Map<String, Object> evidence = new LinkedHashMap<>();
                evidence.put("symptom", symptom.getKey());
                evidence.put("activeLessons", symptom.getValue());
                out.add(new Candidate(Pathology.P6_LESSON_RECURRENCE.name(), "教训复发",
                        "low", evidence));
            }
        }
    }

    // ==================== 工具 ====================

    /** 历史 K 线 → 日期→收盘价（正序）。取不到返回空表（判定器按"数据不足"处理）。 */
    private TreeMap<LocalDate, BigDecimal> loadCloses(String symbol) {
        TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        try {
            StockHistoryResponse history = stockDataGateway.getStockHistory(symbol, "day");
            if (history == null || history.timeSeries() == null) {
                return closes;
            }
            for (Map.Entry<String, StockHistoryResponse.DailyPrice> entry
                    : history.timeSeries().entrySet()) {
                try {
                    LocalDate day = LocalDate.parse(entry.getKey(), DAY);
                    BigDecimal close = entry.getValue() != null && entry.getValue().close() != null
                            ? new BigDecimal(entry.getValue().close()) : null;
                    if (close != null && close.signum() > 0) {
                        closes.put(day, close);
                    }
                } catch (Exception ignore) {   // noqa: BLE001 —— 脏行跳过
                }
            }
        } catch (Exception e) {   // noqa: BLE001 —— fail-open
            log.warn("策略体检：{} 历史K线取数失败：{}", symbol, e.getMessage());
        }
        return closes;
    }

    /**
     * regime 标签（按日期）：close 与 MA20 相对位置 + MA20 斜率的简化规则。
     * 需要 ≥21 根 K 线才能给第一天打标。
     */
    Map<String, String> regimeLabels(TreeMap<LocalDate, BigDecimal> closes) {
        Map<String, String> labels = new LinkedHashMap<>();
        List<LocalDate> days = new ArrayList<>(closes.keySet());
        List<BigDecimal> closesList = new ArrayList<>(closes.values());
        // maPrev 回看 5 根：i-5 也必须够一个完整窗口 → 最早可打标的下标是 24
        if (days.size() < 25) {
            return labels;
        }
        for (int i = 24; i < days.size(); i++) {
            BigDecimal maNow = movingAverage(closesList, i, 20);
            BigDecimal maPrev = movingAverage(closesList, i - 5, 20);
            BigDecimal close = closesList.get(i);
            String regime;
            if (close.compareTo(maNow) > 0 && maNow.compareTo(maPrev) > 0) {
                regime = "trend_up";
            } else if (close.compareTo(maNow) < 0 && maNow.compareTo(maPrev) < 0) {
                regime = "trend_down";
            } else {
                regime = "chop";
            }
            labels.put(days.get(i).toString(), regime);
        }
        return labels;
    }

    private static BigDecimal movingAverage(List<BigDecimal> closes, int endIndexInclusive, int window) {
        BigDecimal sum = BigDecimal.ZERO;
        for (int i = endIndexInclusive - window + 1; i <= endIndexInclusive; i++) {
            sum = sum.add(closes.get(i));
        }
        return sum.divide(BigDecimal.valueOf(window), 4, RoundingMode.HALF_UP);
    }
}
