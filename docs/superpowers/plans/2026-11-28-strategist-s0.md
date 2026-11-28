# 军师 S0 施工计划（体检挖掘器 + 病理学库）

> 日期：2026-11-28 · 主线：**把"策略病理"从人工发现变成周度机器扫描**
> 设计依据：`docs/superpowers/specs/2026-11-28-strategist-design.md`（下称 spec）
> 范围：**仅 S0**（FR1 体检挖掘器 + FR2 病理学库 + §4 两项数据补齐）。
> 研究会议/实验注册（S1）不在本计划——等 S0 验收后另出计划。

---

## 0. 开工前必读

### 0.1 与 spec 的两处有意偏差（记录在案）

1. **regime 标签不落库**：spec §4 建议"快照表加 regime 列 + 回填"。本计划改为
   **挖掘器按需现算**（从日 K 收盘序列，ADX 简化规则）。理由：regime 目前只有
   挖掘器一个消费方，落列是给唯一读者建仓库；S1 若军师也要用，再落列不迟
   （现算是纯函数，随时可迁移）。
2. **候选不落表**：spec 的候选包在 S0 以"报告消息 + 内部端点现算"交付，
   不建 `strategy_health_candidates` 表。理由同上——S1 军师直接调挖掘器，
   持久化在 S1 连同实验注册一起设计（候选表届时要挂 experiment 外键）。

### 0.2 已知答案的回归测试（S0 验收的锚）

本地库策略 #4（宁德时代 RSI）存在真实病理样本：
- **同日打架**：2026-09-16 同日 BUY(200股) + SELL(止损 286股) —— 病理 P1
- **止损后反弹**：9-16 止损卖 312.70，9-18 收盘 314+（待用真实 K 线核数）—— 病理 P2

单测用 mock 数据钉住判定规则；端到端用本地库真数据跑通即验收。

## 1. 任务序列

```
T1 病理学库本体化 ──> T2 生成器扩展 ──> T3 挖掘器服务 ──> T4 定时+端点
                                    └──> T5 单测（已知答案）──> T6 全量回归
                                                          └──> T7 本地全栈实测
```

### T1 病理学库（ontology/pathologies.yaml）
六条病理（P1-P6），每条：`{id, name, detection(人话规则), evidence_schema, prescriptions[封闭集], refs}`。
处方全集（跨病理共享，spec §3 FR2）：cooldown / regime_filter / vol_target /
param_constraint / position_cap / falsified_drop（证伪即弃）。

### T2 生成器扩展（gen_ontology.py）
- 快照 `_meta.pathology_ids` = 六条 id（供 Java 同步测试比对挖掘器枚举）
- `ontology_terms.py` 增 `PATHOLOGY_DEFS`（军师 S1 的 prompt 素材，本计划先生成）
- docs/ONTOLOGY.md 出病理学章节

### T3 StrategyHealthMinerService（Java，纯代码零 LLM）
- 入口：`mineStrategy(strategy)` → List<Candidate>；`mineAll()` 给定时/端点
- 六个判定器（全确定性，每个返回 Candidate{pathologyId, priority, evidence}）：
  - P1 同日打架：同 trade_date ≥1 买 + ≥1 卖（或买入日当日 traces 有止损 skip）
  - P2 止损后反弹：止损卖后 5 个交易日内收盘 ≥ 卖价×1.02
  - P3 预案空转：近 M(=3) 份预案全部 plan_trigger_not_met 收场
  - P4 命中率分层：journal 方向命中按 regime 分层，某层样本 ≥5 且命中 ≤40%
  - P5 skip 失衡：近 60 痕迹中 constraint+system 类占比 > 60%
  - P6 教训复发：lesson symptom occurrences ≥2（读 memory lesson 服务）
- regime 现算：`(close>MA20 && MA20↑)==trend_up；(close<MA20 && MA20↓)==trend_down; else chop`
- K 线来源：StockDataGateway（与补账同一通道，失败则该病理降级为"数据不足不判"）

### T4 接线
- Job：周六 16:00（cron `0 0 16 * * SAT`），job_runs 心跳，产出=每人一条
  `STRATEGY_HEALTH` 摘要消息（有病理才发，零病理不发——安静即健康）
- 内部端点：`POST /internal/strategies/paper/health-mining`（运维/军师 S1 消费）

### T5 单测（已知答案）
- P1/P2/P3/P5 用 mock 仓储钉判定边界（含"数据不足不判"分支）
- 同步测试：挖掘器病理枚举 ⊆ 快照 pathology_ids

### T6/T7 全量回归 + 本地全栈实测
- Java 全套 + Python 全套（本体侧不动，理应全绿）
- 本地起服务 → 端点触发 → 策略 #4 必须报出 P1（已知答案）→ 消息落库可查
- 顺手盘点测试既有功能：settledUnder / search_semantics / 同步闸

## 2. 明确不做（本计划）

- 不做研究会议、实验注册、杀线、回滚（S1/S2）
- 不做 regime 落列、候选落表（见 §0.1）
- 不部署服务器（用户指定全本地）
- 不动结算/执行链路（spec 非目标）
