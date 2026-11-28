package com.happyericsix.stocktracker.controller;

import com.happyericsix.stocktracker.dto.ExpectationResponse;
import com.happyericsix.stocktracker.dto.PaperEquityResponse;
import com.happyericsix.stocktracker.dto.PaperTradeResponse;
import com.happyericsix.stocktracker.dto.PaperTradeTraceResponse;
import com.happyericsix.stocktracker.dto.TradeJournalResponse;
import com.happyericsix.stocktracker.entity.PaperAuthorization;
import com.happyericsix.stocktracker.entity.Strategy;
import com.happyericsix.stocktracker.service.JobRunService;
import com.happyericsix.stocktracker.entity.User;
import com.happyericsix.stocktracker.repository.PaperAuthorizationRepository;
import com.happyericsix.stocktracker.repository.StrategyRepository;
import com.happyericsix.stocktracker.repository.UserRepository;
import com.happyericsix.stocktracker.service.ExpectationService;
import com.happyericsix.stocktracker.service.PaperEquityBackfillService;
import com.happyericsix.stocktracker.service.StrategyHealthMinerService;
import com.happyericsix.stocktracker.service.StrategyExperimentService;
import com.happyericsix.stocktracker.job.StrategyHealthJob;
import com.happyericsix.stocktracker.service.PaperPeriodicReviewService;
import com.happyericsix.stocktracker.service.PaperTradingService;
import com.happyericsix.stocktracker.service.TradeJournalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 策略模拟盘数据的<b>内部导出接口</b>：给 Python 侧 agent 的复盘工具
 * （{@code review_strategy} / {@code list_user_strategies}）取实际表现数据，不面向前端。
 *
 * <h3>为什么走接口而不是让 Python 直连 MySQL</h3>
 * 与 {@link InternalMemoryController}、{@link InternalNewsController} 同一条纪律：
 * 数据库凭据只存在于 Java 进程，Python 能取到什么被接口形状限制死。
 * 这里导出的是<b>只读快照</b>：策略配置、账户、盘中授权、净值、成交（含每笔实际动用
 * 比例的推导字段，见 {@link #tradesNode}）、结算痕迹、决策日志、预期。
 *
 * <h3>与前端读接口的关系</h3>
 * 数据口径完全复用 {@link PaperTradingService} / {@link TradeJournalService} /
 * {@link ExpectationService}（同一套归属检查与汇总算法），只是形状为 LLM 上下文
 * 做了裁剪：成交/痕迹取最近若干条、净值只出汇总与端点。复盘结论由 agent 综合，
 * 数字仍然全部来自这一份确定性数据 —— 与周报"报告是代码拼装的"同一条纪律。
 *
 * <h3>用户隔离</h3>
 * {@code userId} 参数是<b>数字 userId</b>（与 {@link InternalMemoryController} 同一约定：
 * Python 侧 agent chat 的 {@code memory_user_id} 契约）。tool_scope 注入给工具的
 * 身份就是这个数字 id。归属检查走 {@code findByIdAndUserId}：查别人的策略返回 404，
 * 与"不存在"不可区分。
 *
 * <h3>鉴权</h3>
 * 共享密钥放 {@code X-Internal-Token} 头，常量时间比较；未配置密钥一律拒绝（fail closed）。
 * 这里能导出用户的策略与模拟账户数据，敏感度高于资讯导出，同级保护。
 */
@RestController
@RequestMapping("/api/v1/internal/strategies")
public class InternalStrategyController {

    private static final Logger log = LoggerFactory.getLogger(InternalStrategyController.class);

    /** 复盘导出里成交/痕迹/日志条目的上限：够 agent 看出模式，又不撑爆上下文。 */
    private static final int RECENT_TRADES = 20;
    private static final int RECENT_TRACES = 20;
    private static final int RECENT_JOURNAL_ENTRIES = 10;

    private final UserRepository userRepository;
    private final StrategyRepository strategyRepository;
    private final PaperTradingService paperTradingService;
    private final TradeJournalService tradeJournalService;
    private final ExpectationService expectationService;
    private final JobRunService jobRunService;
    private final PaperAuthorizationRepository paperAuthorizationRepository;
    private final PaperEquityBackfillService paperEquityBackfillService;
    private final StrategyHealthMinerService strategyHealthMinerService;
    private final StrategyExperimentService strategyExperimentService;
    private final StrategyHealthJob strategyHealthJob;
    private final PaperPeriodicReviewService paperPeriodicReviewService;
    private final String internalToken;

    public InternalStrategyController(UserRepository userRepository,
                                      StrategyRepository strategyRepository,
                                      PaperTradingService paperTradingService,
                                      TradeJournalService tradeJournalService,
                                      ExpectationService expectationService,
                                      JobRunService jobRunService,
                                      PaperAuthorizationRepository paperAuthorizationRepository,
                                      PaperEquityBackfillService paperEquityBackfillService,
                                      StrategyHealthMinerService strategyHealthMinerService,
                                      StrategyExperimentService strategyExperimentService,
                                      StrategyHealthJob strategyHealthJob,
                                      PaperPeriodicReviewService paperPeriodicReviewService,
                                      @Value("${internal.api-token:}") String internalToken) {
        this.userRepository = userRepository;
        this.strategyRepository = strategyRepository;
        this.paperTradingService = paperTradingService;
        this.tradeJournalService = tradeJournalService;
        this.expectationService = expectationService;
        this.jobRunService = jobRunService;
        this.paperAuthorizationRepository = paperAuthorizationRepository;
        this.paperEquityBackfillService = paperEquityBackfillService;
        this.strategyHealthMinerService = strategyHealthMinerService;
        this.strategyExperimentService = strategyExperimentService;
        this.strategyHealthJob = strategyHealthJob;
        this.paperPeriodicReviewService = paperPeriodicReviewService;
        this.internalToken = internalToken;
    }

    /** 用户的策略清单（id/名称/标的/状态）——agent 复盘前先用它把"茅台策略"解析成 id。 */
    @GetMapping("/list")
    public ResponseEntity<Map<String, Object>> list(
            @RequestParam Long userId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        User user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Strategy s : strategyRepository.findByUserIdOrderByUpdatedAtDesc(user.getId())) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", s.getId());
            row.put("name", s.getName());
            row.put("symbol", s.getSymbol());
            row.put("paperEnabled", Boolean.TRUE.equals(s.getPaperEnabled()));
            row.put("decisionMode", s.getDecisionMode());
            row.put("updatedAt", s.getUpdatedAt() == null ? null : s.getUpdatedAt().toString());
            items.add(row);
        }
        return ResponseEntity.ok(Map.of("strategies", items, "count", items.size()));
    }

    /**
     * 单条策略的复盘数据包：配置 + 账户 + 净值汇总 + 最近成交 + 痕迹（含 skip 原因分布）
     * + 决策日志 + 当前预期。各节独立 try/catch：一节取不到就置 null 并记原因，
     * 不让单节故障废掉整份复盘。
     */
    @GetMapping("/{id}/review")
    public ResponseEntity<Map<String, Object>> review(
            @PathVariable Long id,
            @RequestParam Long userId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        User user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        Strategy strategy = strategyRepository.findByIdAndUserId(id, user.getId()).orElse(null);
        if (strategy == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        String username = user.getUsername();

        Map<String, Object> strategyNode = new LinkedHashMap<>();
        strategyNode.put("id", strategy.getId());
        strategyNode.put("name", strategy.getName());
        strategyNode.put("symbol", strategy.getSymbol());
        strategyNode.put("configJson", strategy.getConfigJson());
        strategyNode.put("paperEnabled", Boolean.TRUE.equals(strategy.getPaperEnabled()));
        strategyNode.put("decisionMode", strategy.getDecisionMode());
        strategyNode.put("decisionModeSince",
                strategy.getDecisionModeSince() == null ? null : strategy.getDecisionModeSince().toString());
        strategyNode.put("createdAt", strategy.getCreatedAt() == null ? null : strategy.getCreatedAt().toString());
        strategyNode.put("lastBacktestAt",
                strategy.getLastBacktestAt() == null ? null : strategy.getLastBacktestAt().toString());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("strategy", strategyNode);
        body.put("account", section("account", () ->
                paperTradingService.getAccount(username, id) == null ? null
                        : accountNode(username, id)));
        body.put("authorization", section("authorization", () -> authorizationNode(id)));
        body.put("equity", section("equity", () -> equityNode(username, id)));
        body.put("trades", section("trades", () -> tradesNode(username, id)));
        body.put("traces", section("traces", () -> tracesNode(username, id)));
        body.put("journal", section("journal", () -> journalNode(username, id)));
        body.put("expectation", section("expectation", () -> {
            ExpectationService.Expectation e = expectationService.latest(user.getId(), id);
            return e == null ? null : ExpectationResponse.from(e);
        }));

        log.info("internal strategy review-export: user={}, strategyId={}, name={}",
                username, id, strategy.getName());
        return ResponseEntity.ok(body);
    }

    // ==================== 各节数据的紧凑形状 ====================

    private Map<String, Object> accountNode(String username, Long id) {
        var a = paperTradingService.getAccount(username, id);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("initialCapital", a.getInitialCapital());
        node.put("cash", a.getCash());
        node.put("shares", a.getShares());
        node.put("avgCost", a.getAvgCost());
        node.put("equity", a.getEquity());
        node.put("highWatermark", a.getHighWatermark());
        node.put("lastPrice", a.getLastPrice());
        node.put("lastSignal", a.getLastSignal());
        node.put("lastEvalAt", a.getLastEvalAt() == null ? null : a.getLastEvalAt().toString());
        return node;
    }

    private Map<String, Object> equityNode(String username, Long id) {
        PaperEquityResponse curve = paperTradingService.getEquityCurve(username, id, 250);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("summary", curve.getSummary());
        List<Map<String, Object>> points = new ArrayList<>();
        // 只给首尾各一点：汇总里已有收益/回撤/天数，明细点对复盘结论没有增量
        List<PaperEquityResponse.Point> all = curve.getPoints();
        if (!all.isEmpty()) {
            points.add(pointNode(all.get(0)));
            if (all.size() > 1) {
                points.add(pointNode(all.get(all.size() - 1)));
            }
        }
        node.put("pointCount", all.size());
        node.put("endpoints", points);
        return node;
    }

    private Map<String, Object> pointNode(PaperEquityResponse.Point p) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("tradeDate", p.tradeDate() == null ? null : p.tradeDate().toString());
        node.put("equity", p.equity());
        return node;
    }

    /**
     * 成交节（2026-11-17 起每笔带"当时实际动用了多少"的推导字段）。
     *
     * <p>为什么要加：只给配置 size_pct 与成交结果时，agent 复盘只能拿通用常识猜
     * "为什么配 50% 只买了 10%"，把执行引擎的**设计行为**（三层夹取、agent
     * size_fraction 部分卖出、参与率上限）误诊成系统 bug（2026-11-17 用户实例：
     * 金新农按比例减仓被断言为"没清仓的故障"）。这里用成交对应痕迹里的
     * cashBefore/cashAfter、sharesBefore 把两个百分比<b>确定性推出</b>：
     * cashUsedPct = 买入吃掉当时现金的百分比（含费用），soldSharePct = 卖出占
     * 当时持仓的百分比 —— "为什么是这个数"从此在数据里可对账，不靠模型编。
     *
     * <p>推导字段取不到就整个不出现（成交早于痕迹功能、或对应痕迹已滑出最近窗口）：
     * 不填 0（会被读成"全额动用"）也不填 null（会被当缺数硬答），键不在就是
     * "这笔没有推导依据"，与"数据为零"天然区分。
     */
    private List<Map<String, Object>> tradesNode(String username, Long id) {
        List<PaperTradeResponse> trades = paperTradingService.getTrades(username, id);
        Map<Long, PaperTradeTraceResponse> traceById = paperTradingService
                .getTraces(username, id, RECENT_TRADES * 3).stream()
                .collect(Collectors.toMap(PaperTradeTraceResponse::getId,
                        Function.identity(), (a, b) -> a));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PaperTradeResponse t : trades) {
            if (rows.size() >= RECENT_TRADES) {
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tradeDate", t.getTradeDate() == null ? null : t.getTradeDate().toString());
            row.put("side", t.getSide());
            row.put("price", t.getPrice());
            row.put("shares", t.getShares());
            row.put("amount", t.getAmount());
            row.put("reason", t.getReason());
            PaperTradeTraceResponse trace = t.getTraceId() == null ? null
                    : traceById.get(t.getTraceId());
            if (trace != null) {
                if ("BUY".equalsIgnoreCase(t.getSide())) {
                    BigDecimal cashUsedPct = pctOf(
                            trace.getCashBefore().subtract(trace.getCashAfter()),
                            trace.getCashBefore());
                    if (cashUsedPct != null) {
                        row.put("cashUsedPct", cashUsedPct);
                    }
                } else if ("SELL".equalsIgnoreCase(t.getSide())) {
                    BigDecimal soldSharePct = pctOf(t.getShares(), trace.getSharesBefore());
                    if (soldSharePct != null) {
                        row.put("soldSharePct", soldSharePct);
                    }
                }
            }
            // settledUnder（本体的纯语义关系，2026-11-28 疏通）：这笔成交当时适用哪份
            // 授权——按"签发时间 ≤ 成交时刻"取最近一份区间推导，不改表。此前这层
            // 关系只存在于时间窗里，复盘答不出"这单是在什么边界下成交的"。
            Map<String, Object> settledUnder = settledUnderAt(id, t.getCreatedAt());
            if (settledUnder != null) {
                row.put("settledUnder", settledUnder);
            }
            rows.add(row);
        }
        return rows;
    }

    /**
     * 成交时刻适用的授权（settledUnder 的推导实现）：全量授权历史里
     * issued_at ≤ 成交时刻的最近一份。成交早于任何授权（授权机制上线前的
     * 老成交）返回 null——键不出现即"无边界记录"，不填假值。
     */
    private Map<String, Object> settledUnderAt(Long strategyId, java.time.LocalDateTime tradedAt) {
        if (tradedAt == null) {
            return null;
        }
        PaperAuthorization inEffect = null;
        for (PaperAuthorization auth : paperAuthorizationRepository
                .findByStrategyIdOrderByIssuedAtAsc(strategyId)) {
            if (auth.getIssuedAt() != null && !auth.getIssuedAt().isAfter(tradedAt)) {
                inEffect = auth;
            } else {
                break;
            }
        }
        if (inEffect == null) {
            return null;
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("maxPositionPct", inEffect.getMaxPositionPct());
        node.put("allowOpen", inEffect.getAllowOpen());
        node.put("allowClose", inEffect.getAllowClose());
        node.put("issuedAt", inEffect.getIssuedAt().toString());
        return node;
    }

    /** 子量占总量的百分数（1 位小数）。分母缺失或 ≤0 返回 null：宁缺毋假。 */
    private static BigDecimal pctOf(BigDecimal part, BigDecimal whole) {
        if (part == null || whole == null || whole.signum() <= 0) {
            return null;
        }
        return BigDecimal.valueOf(100).multiply(part)
                .divide(whole, 1, java.math.RoundingMode.HALF_UP);
    }

    /**
     * 最新盘中授权（三层夹取的最后一层）。让"配置 50% 却只买了 10%"这类问题
     * 能对上"授权 max_position_pct 只有 10%"的解释，而不是被猜成执行 bug。
     * 无授权记录 = null（rule 模式的策略本来就没有这一层）。
     */
    private Map<String, Object> authorizationNode(Long strategyId) {
        PaperAuthorization auth = paperAuthorizationRepository.findLatest(strategyId).orElse(null);
        if (auth == null) {
            return null;
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("maxPositionPct", auth.getMaxPositionPct());
        node.put("intradayExecution", auth.getIntradayExecution());
        node.put("allowOpen", auth.getAllowOpen());
        node.put("allowClose", auth.getAllowClose());
        node.put("issuedAt", auth.getIssuedAt() == null ? null : auth.getIssuedAt().toString());
        return node;
    }

    /**
     * 痕迹节是复盘的核心：skip_reason 的分布回答"为什么没成交"。
     * 直方图由代码数出来（不是模型数），最近痕迹给足上下文（触发器、信号、bar 收盘价）。
     */
    private Map<String, Object> tracesNode(String username, Long id) {
        List<PaperTradeTraceResponse> traces =
                paperTradingService.getTraces(username, id, RECENT_TRACES * 3);
        Map<String, Integer> histogram = new LinkedHashMap<>();
        for (PaperTradeTraceResponse t : traces) {
            String reason = t.getSkipReason();
            if (reason != null && !reason.isBlank()) {
                histogram.merge(reason, 1, Integer::sum);
            }
        }
        List<Map<String, Object>> recent = new ArrayList<>();
        for (PaperTradeTraceResponse t : traces) {
            if (recent.size() >= RECENT_TRACES) {
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tradeDate", t.getTradeDate() == null ? null : t.getTradeDate().toString());
            row.put("settlementKind", t.getSettlementKind());
            row.put("trigger", t.getTrigger());
            row.put("decision", t.getDecision());
            row.put("skipReason", t.getSkipReason());
            row.put("signal", t.getSignal());
            row.put("barClose", t.getBarClose());
            recent.add(row);
        }
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("recentCount", traces.size());
        node.put("skipReasonHistogram", histogram);
        node.put("recent", recent);
        return node;
    }

    private Map<String, Object> journalNode(String username, Long id) {
        TradeJournalResponse j = tradeJournalService.journal(username, id, 90);
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("evaluated", j.evaluated());
        node.put("hits", j.hits());
        node.put("misses", j.misses());
        node.put("pending", j.pending());
        node.put("skips", j.skips());
        node.put("hitRate", j.hitRate());
        List<Map<String, Object>> entries = new ArrayList<>();
        for (TradeJournalResponse.Entry e : j.entries()) {
            if (entries.size() >= RECENT_JOURNAL_ENTRIES) {
                break;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tradeDate", e.tradeDate() == null ? null : e.tradeDate().toString());
            row.put("decision", e.decision());
            row.put("signal", e.signal());
            row.put("skipReason", e.skipReason());
            row.put("nextChangePct", e.nextChangePct());
            row.put("verdict", e.verdict());
            entries.add(row);
        }
        node.put("recentEntries", entries);
        return node;
    }

    // ==================== 鉴权与工具 ====================

    private interface SectionSupplier {
        Object get() throws Exception;
    }

    /** 单节失败只置 null + 记日志：复盘是增强功能，半份数据也比"接口 500"强。 */
    private Object section(String name, SectionSupplier supplier) {
        try {
            return supplier.get();
        } catch (Exception e) {
            log.warn("review-export 节 {} 取数失败：{}", name, e.getMessage());
            return null;
        }
    }

    private boolean authorized(String token) {
        if (internalToken == null || internalToken.isBlank()) {
            log.error("internal.api-token 未配置，拒绝内部策略复盘导出接口访问");
            return false;
        }
        if (token == null) {
            return false;
        }
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                internalToken.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 手动触发"当天结算失败重试"（运维入口）：部署修复后当晚补跑一次，
     * 让委员会的首会/当天的净值格不必等到下一个交易日。幂等 ——
     * 只碰当天 no_bar / data_unavailable 的策略，成功过的不会重跑。
     * 终轮语义（finalAttemptOfDay=true）：手动补跑是运维下的定论，允许发日报。
     */
    @PostMapping("/paper/retry-settlement")
    public ResponseEntity<Map<String, Object>> retrySettlement(
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        String summary = paperTradingService.retryFailedDailySettlements(true);
        jobRunService.record(JobRunService.JOB_PAPER_RETRY, JobRunService.STATUS_OK,
                "手动补跑：" + summary);
        return ResponseEntity.ok(Map.of("ok", true, "summary", summary));
    }

    /**
     * 手动触发"净值补账"（运维入口，2026-11-18）：与启动钩子/20:30 定时同一入口。
     * 部署修复后（或本地后端只偶尔开机）跑一次，把曲线缺口补上——
     * 痕迹回填（精确）+ 缺口补算（估算，限最近 N 个交易日），只补曲线不补交易。
     * 幂等：(strategy, tradeDate) 唯一，已有即跳过。
     */
    @PostMapping("/paper/backfill-equity")
    public ResponseEntity<Map<String, Object>> backfillEquity(
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        String summary = paperEquityBackfillService.catchUpAll();
        jobRunService.record(JobRunService.JOB_PAPER_EQUITY_BACKFILL, JobRunService.STATUS_OK,
                "手动补账：" + summary);
        return ResponseEntity.ok(Map.of("ok", true, "summary", summary));
    }

    /**
     * 手动触发"周期复盘"（运维入口，2026-11-27）：复盘**上一个自然月**，幂等
     * （已发的 dedupeKey 跳过）。存在的理由：任务只在周五 16:40 跑一次，且永远
     * 只看"上个月"——当周任务失败（如 2026-11-27 的懒代理事故），那份月报过了
     * 月底就**再也不会有第二次机会**。部署修复后手动补一发，把丢的信找回来。
     */
    @PostMapping("/paper/run-periodic-reviews")
    public ResponseEntity<Map<String, Object>> runPeriodicReviews(
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        paperPeriodicReviewService.runPeriodicReports(
                com.happyericsix.stocktracker.util.CnTime.today());
        String summary = "周期复盘已按今天（" + java.time.LocalDate.now() + "）补跑，"
                + "已发的期间会幂等跳过";
        jobRunService.record(JobRunService.JOB_PAPER_PERIODIC, JobRunService.STATUS_OK,
                "手动补跑：" + summary);
        return ResponseEntity.ok(Map.of("ok", true, "summary", summary));
    }

    /**
     * 手动触发"策略健康体检"（运维/军师 S1 消费入口，2026-11-28）：
     * ?notify=true 时同步发送摘要消息（与周六定时同一入口），否则只返回候选数据。
     * 全确定性纯代码，幂等可重复跑。
     */
    @PostMapping("/paper/health-mining")
    public ResponseEntity<Map<String, Object>> healthMining(
            @RequestParam(defaultValue = "false") boolean notify,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        String summary;
        if (notify) {
            summary = strategyHealthJob.mineAndNotify();
        } else {
            Map<Long, List<com.happyericsix.stocktracker.service.StrategyHealthMinerService.Candidate>> found =
                    strategyHealthMinerService.mineAll();
            summary = found.isEmpty() ? "0 只策略有病理候选"
                    : found.size() + " 只策略有病理候选";
        }
        return ResponseEntity.ok(Map.of("ok", true, "summary", summary,
                "candidates", strategyHealthMinerService.mineAll()));
    }

    /**
     * 军师链（spec S1）：为策略跑一轮 候选→假设→回测对比→注册实验（待人批准）。
     * 三铁律（活跃≤1/驻留期/单变量）在服务层拦截；军师 LLM 停摆不影响现状。
     */
    @PostMapping("/paper/experiments/run")
    public ResponseEntity<Map<String, Object>> runExperiment(
            @RequestParam Long strategyId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        String summary = strategyExperimentService.runForStrategy(strategyId);
        return ResponseEntity.ok(Map.of("ok", true, "summary", summary));
    }

    /** 人批（唯一生效门）：新配置整体生效、父版备份、杀线盯守开启。 */
    @PostMapping("/paper/experiments/{id}/approve")
    public ResponseEntity<Map<String, Object>> approveExperiment(
            @PathVariable Long id,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        return ResponseEntity.ok(Map.of("ok", true,
                "summary", strategyExperimentService.approve(id)));
    }

    /** 人否：教训照写（FR7——被否的假设也是知识）。 */
    @PostMapping("/paper/experiments/{id}/reject")
    public ResponseEntity<Map<String, Object>> rejectExperiment(
            @PathVariable Long id,
            @RequestParam(required = false) String note,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        return ResponseEntity.ok(Map.of("ok", true,
                "summary", strategyExperimentService.reject(id, note)));
    }

    /** 杀线评估（每日 20:35 定时 + 手动）：破线自动回退父版，活过驻留期转正。 */
    @PostMapping("/paper/experiments/evaluate-kill-lines")
    public ResponseEntity<Map<String, Object>> evaluateKillLines(
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!authorized(token)) {
            return unauthorized();
        }
        return ResponseEntity.ok(Map.of("ok", true,
                "summary", strategyExperimentService.evaluateKillLines()));
    }

    private <T> ResponseEntity<T> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
    }
}
