package com.happyericsix.stocktracker.repository;

import com.happyericsix.stocktracker.entity.PaperAuthorization;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 盘中授权仓储。只读入口两个：
 * {@code findLatest}——授权是"自上次开会起"的持续状态，最新一行生效；
 * {@code findByStrategyIdOrderByIssuedAtAsc}——全量历史（本体的 settledUnder
 * 关系靠它推导：成交当时适用哪份授权，按"签发时间 ≤ 成交时间"取最近一份）。
 */
@Repository
public interface PaperAuthorizationRepository extends JpaRepository<PaperAuthorization, Long> {

    Optional<PaperAuthorization> findFirstByStrategyIdOrderByIssuedAtDesc(Long strategyId);

    /** 全量授权历史（正序）。量级 = 开会次数，天然有界。 */
    List<PaperAuthorization> findByStrategyIdOrderByIssuedAtAsc(Long strategyId);

    default Optional<PaperAuthorization> findLatest(Long strategyId) {
        if (strategyId == null) {
            return Optional.empty();
        }
        return findFirstByStrategyIdOrderByIssuedAtDesc(strategyId);
    }
}
