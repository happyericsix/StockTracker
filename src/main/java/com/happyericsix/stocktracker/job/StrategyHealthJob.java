package com.happyericsix.stocktracker.job;

import com.happyericsix.stocktracker.entity.Strategy;
import com.happyericsix.stocktracker.entity.User;
import com.happyericsix.stocktracker.repository.StrategyRepository;
import com.happyericsix.stocktracker.repository.UserRepository;
import com.happyericsix.stocktracker.service.JobRunService;
import com.happyericsix.stocktracker.service.MessageService;
import com.happyericsix.stocktracker.service.StrategyHealthMinerService;
import com.happyericsix.stocktracker.service.StrategyExperimentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 策略健康体检（军师 S0 的定时入口，spec FR1）：周六 16:00——收盘数据齐、
 * 周报已发（16:30 周报在 PaperReviewJob，本任务刻意排在它之前不影响）。
 *
 * <p>纪律：**零病理不发消息**——安静即健康，周周"一切正常"的推送是噪声
 * （与"结算未完成才告警"同一条线）。有候选才发摘要，摘要只报事实与数字，
 * 不带建议——建议是 S1 军师会议的事，体检只负责"值得看一眼"的信号。
 */
@Component
public class StrategyHealthJob {

    private static final Logger log = LoggerFactory.getLogger(StrategyHealthJob.class);

    private final StrategyHealthMinerService miner;
    private final StrategyRepository strategyRepository;
    private final UserRepository userRepository;
    private final MessageService messageService;
    private final JobRunService jobRunService;
    private final StrategyExperimentService experimentService;

    public StrategyHealthJob(StrategyHealthMinerService miner,
                             StrategyRepository strategyRepository,
                             UserRepository userRepository,
                             MessageService messageService,
                             JobRunService jobRunService,
                             StrategyExperimentService experimentService) {
        this.miner = miner;
        this.strategyRepository = strategyRepository;
        this.userRepository = userRepository;
        this.messageService = messageService;
        this.jobRunService = jobRunService;
        this.experimentService = experimentService;
    }

    @Scheduled(cron = "0 0 16 * * SAT", zone = "Asia/Shanghai")
    public void runWeekly() {
        jobRunService.runWithHeartbeat(JobRunService.JOB_STRATEGY_HEALTH, this::mineAndNotify);
    }

    /**
     * 杀线盯守（S2，2026-11-28）：交易日 20:35——净值补账（20:30）落完最后一格后，
     * 对所有 ADOPTED 实验做当日判定。破线自动回退是保护不是惩罚，数字进 outcomeNote。
     */
    @Scheduled(cron = "0 35 20 * * MON-FRI", zone = "Asia/Shanghai")
    public void evaluateKillLines() {
        jobRunService.runWithHeartbeat(JobRunService.JOB_STRATEGY_HEALTH,
                experimentService::evaluateKillLines);
    }

    /** 体检 + 摘要消息（手动端点与定时共用；消息按幂等键周幂等）。 */
    public String mineAndNotify() {
        Map<Long, List<StrategyHealthMinerService.Candidate>> found = miner.mineAll();
        if (found.isEmpty()) {
            return "策略体检：0 只策略有病理候选（安静即健康）";
        }
        int notified = 0;
        for (Map.Entry<Long, List<StrategyHealthMinerService.Candidate>> entry : found.entrySet()) {
            try {
                Strategy strategy = strategyRepository.findById(entry.getKey()).orElse(null);
                if (strategy == null || strategy.getUser() == null) {
                    continue;
                }
                User owner = userRepository.findById(strategy.getUser().getId()).orElse(null);
                if (owner == null) {
                    continue;
                }
                java.time.LocalDate today = java.time.LocalDate.now();
                int week = today.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear());
                String dedupeKey = "health:" + strategy.getId() + ":"
                        + today.getYear() + "W" + week;
                if (messageService.reportSent(dedupeKey)) {
                    continue;
                }
                messageService.saveReport(owner, "STRATEGY_HEALTH", dedupeKey,
                        strategy.getSymbol(), digest(strategy, entry.getValue()));
                notified++;
            } catch (Exception e) {   // noqa: 备忘 —— 单策略通知失败不连坐
                log.warn("体检摘要发送失败 strategy id={}: {}", entry.getKey(), e.getMessage());
            }
        }
        return String.format("策略体检：%d 只策略有病理候选，已通知 %d 只",
                found.size(), notified);
    }

    private String digest(Strategy strategy, List<StrategyHealthMinerService.Candidate> candidates) {
        StringBuilder sb = new StringBuilder();
        sb.append("【策略体检】").append(strategy.getName()).append(" · ")
                .append(strategy.getSymbol()).append('\n');
        sb.append("发现 ").append(candidates.size()).append(" 个病理候选（只是信号，不是结论）：\n");
        for (StrategyHealthMinerService.Candidate candidate : candidates) {
            sb.append("- [").append(candidate.priority()).append("] ")
                    .append(candidate.name()).append("（").append(candidate.pathologyId()).append("）");
            sb.append(candidate.evidence().toString());
            sb.append('\n');
        }
        sb.append("\n详情可问助手\"复盘一下这个策略的健康状况\"。");
        return sb.toString();
    }
}
