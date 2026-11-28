package com.happyericsix.stocktracker.repository;

import com.happyericsix.stocktracker.entity.StrategyExperiment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 实验注册表的读取口径。
 *
 * <p>两个业务查询承载三铁律："活跃 ≤1"靠 {@code findActive}（ADOPTED 期间
 * 不许注册新实验）；"最小驻留期"靠 {@code findLatestTerminal}（上一只实验
 * 的终态时间决定这只策略什么时候允许再变异）。
 */
@Repository
public interface StrategyExperimentRepository extends JpaRepository<StrategyExperiment, Long> {

    /** 指定策略的活跃实验（REGISTERED 待审或 ADOPTED 在跑）。 */
    List<StrategyExperiment> findByStrategyIdAndStatusIn(Long strategyId, List<String> statuses);

    /** 全局在跑的实验（杀线评估的输入）。 */
    List<StrategyExperiment> findByStatus(String status);

    /** 最近一只终态实验（驻留期校验用）。 */
    Optional<StrategyExperiment> findFirstByStrategyIdAndStatusInOrderByIdDesc(
            Long strategyId, List<String> statuses);
}
