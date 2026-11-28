# 军师（策略进化代理）设计 spec

> 日期：2026-11-28 · 主线：**把"策略改进"从被动单点反思变成主动周度流水线**
> 前置阅读：`docs/ONTOLOGY-PRD.md`（本体层，军师在本体上工作、被本体管教）
> 状态：设计稿（含跨领域调研依据），待评审 → 评审过后出施工 plan

---

## 0. 开工前必读

### 0.1 产品定位（一句话）

军师 = **研究员流水线**：挖掘审计数据里的病理模式 → 生成**可证伪的**单变量假设 →
多时段/换票检验 → 分级上线与自动回滚 → 教训（无论成败）回流本体。

它**不是**预测器、不是股评家、不是"更聪明的委员会"。委员会管**今天这单怎么执行**，
军师管**下个月这套策略该怎么变**。两者共用基础设施但角色分离。

### 0.2 调研依据（2026-11-28，跨领域开源/论文实测结论）

| 来源 | 关键结论 | 对本设计的直接塑造 |
|---|---|---|
| **RD-Agent(Q)**（Microsoft，NeurIPS 2025，开源） | 量化研究自动化的首个闭环：研究阶段出假设 → 开发阶段写因子/回测 → **经验合成进知识库** → 下一轮；全程 ~$10 LLM 成本 | 军师的五步闭环与其同构；"经验合成进知识库"= 我们的教训回流本体 |
| **AI Scientist 独立评估**（arXiv 2502.14297） | 42% 实验因执行错误失败；**LLM 极易自我确认自己的假设**，端到端自治不可靠；Google AI Co-Scientist 刻意选 human-in-the-loop | 假设必须过**确定性外部检验**（backtest_matrix）+ **人签字才上线**（复用在途的 requireApproval 机制） |
| **Freqtrade hyperopt 社区共识**（issue #2472/#11737） | 参数寻优= "过拟合引擎"；缓解但无法消除；少参数+样本外验证是共识；WFO 未内建 | 我们的"单变量铁律 + matrix 多时段"恰是社区教训的答案；再加**最小驻留期与变异预算** |
| **时序基础模型基准**（TimesFM 3.0 / Chronos-2 / Toto 2.0 实测） | **方向预测全部跑不过简单基线**；金融上的希望方向是 **VaR/波动率预测与场景生成**，不是点位预测 | 本设计**不做价格方向预测**；波动率预测仅列为三期可选项（喂仓位层，不喂信号层） |

### 0.3 已有零件盘点（军师不是从零造，60% 已存在）

| 零件 | 现状 |
|---|---|
| 审计数据 | traces（skip 直方图）、trades（settledUnder/cashUsedPct/soldSharePct）、plans 对账（trigger_not_met）、journal 方向命中率、snapshots（flatRatio/回撤）、lessons（occurrences 复发计数） |
| 反思触发（被动） | 单笔大亏反思、教训复发 pattern_escalation → revision proposal（864ce71） |
| 检验机器 | backtest_matrix 多时段、stress_lab、scenario_lab |
| 版本与回滚 | StrategyRevisionService + 版本链 |
| 影子对比 | shadow 模式（SKIP_SHADOW_RECORDED）——委员会影子跑，可扩展到策略版本影子 |
| 预算纪律 | 委员会 token 预算、盯盘调用预算——纪律机制可复用为"实验预算" |
| 人在环 | 在途 requireApproval 提案审批——直接复用为假设上线的签字门 |

缺口只有四件：**周度体检挖掘器、病理学库、研究会议模式、实验注册**。见 §3。

## 1. 问题定义

现状的进化触发全是**被动单点**：亏大了才反思、教训攒够复发才升级。两次真实证据：
复盘助手人工发现了"止损日同日买入"的规则打架（9-16），我人工提出"止损后冷却"假设
并约定跑多时段对比——**这就是一次手工军师流程**。本设计把它自动化，并加防过拟合闸。

反例（不做什么）：让 LLM 每周自由发挥"我觉得可以试试 MACD"——3 笔成交的样本上
它能编出一百个过拟合。AI Scientist 评估已证明这条路不可靠。

## 2. 五步闭环（架构）

```
周度体检(纯代码,S0)          研究会议(LLM主场,S1)           检验(确定性,S1)
──────────────────    ─────────────────────────    ─────────────────────
traces/trades/plans/  → 候选包+证据 → 军师角色卡开会 → 注册假设(单变量+证伪条件)
journal/snapshots         (病理学库约束假设空间)            │
                                              backtest_matrix vs 父版 + 换票 + 压力
                                                            │
教训回流本体(S2)  ←  分级上线: 人签→影子→小仓(S2)  ←  杀线判定/自动回滚
```

## 3. 功能需求

### FR1 周度体检挖掘器（S0，纯代码零 LLM）
`StrategyHealthMinerService`，周六 16:00 跑，六类病理模式各出一份候选包（证据全带数字）：
1. **同日信号打架**：同 trade_date 出现 BUY+SELL（或 BUY 当日触发止损）——规则相干性
2. **止损后反弹**：止损成交后 N(=5) 交易日收盘价 ≥ 卖出价×(1+2%)——止损过紧
3. **预案空转**：连续 ≥M 次 plan_trigger_not_met——入场条件与行情脱节
4. **命中率分层下滑**：journal hitRate 按趋势/震荡 regime 分层（regime 用 ADX/ATR
   纯规则打标，不用模型），某层显著差——策略假设与 regime 错配
5. **skip 直方图失衡**：约束类/系统类占比 > 60%——策略"看得见的机会"太少
6. **教训复发**：同 symptom occurrences ≥ 阈值（复用 pattern_escalation 信号源）
输出：`StrategyHealthCandidate`（含病理类型、证据 JSON、涉及策略、优先级）。
全部为**候选**，不直接触发任何变更。

### FR2 病理学库入本体（S0）
`ontology/pathologies.yaml`：每条病理 = 模式定义 + 指认证据 + **候选处方集**（封闭集：
冷却期/regime 过滤/波动率目标/参数窗约束/仓位上限调整/证伪即弃）。军师的假设
**只能从处方集选题**——假设空间的纪律，防自由发挥。生成器同步出文档与军师 prompt 卡。

### FR3 研究会议模式（S1）
委员会基础设施换召集模式：输入=候选包+当前配置+父版 matrix 基线；角色卡=军师
（职责：从处方集选题、写可证伪假设、给证伪条件）；输出 schema 钉死：
```
{symptom_ref, pathology_id, hypothesis(≤100字), falsification_criteria,
 change: {单字段变更}, expected_effect, min_sample_days}
```
预算：每次体检最多 K(=2) 个假设进入检验——变异预算。

### FR4 实验注册（S1）
被采纳的假设落 `strategy_experiments` 表：预期效果、**杀线**（跑输父版 X% 达 N 天即回退）、
评估日、涉及 matrix 结果指针。期望服务形状已有（ExpectationService），补杀线字段。
**没有杀线的改动不叫实验，叫折腾**——注册即预注册（与预案同一哲学）。

### FR5 检验管线（S1，全部复用）
新假设 → 修订版策略 → backtest_matrix vs 父版（并排数字给人）+ 换票验证
（同处方跑 2-3 个不同波动层级标的）+ stress_lab 场景。不新增回测能力。

### FR6 分级上线与回滚（S2）
人签字（requireApproval）→ 影子期（新旧版本并行 paper，影子版不写正式账户）→
小仓期 → 转正。杀线由定时任务判定，触发即自动回退父版并留痕。
三铁律进代码：单变量、最小驻留期（≥M 交易日且 ≥K 笔成交才许再变异）、
同时活跃实验 ≤1/策略。

### FR7 教训回流（S2）
实验结束（成功/证伪/回滚）一律写 Lesson（带 matrix 数字与实验 id），证伪的处方
在病理学库标记"此票此行情已证伪"——防半年后换个说法重来。

### FR8 时序预测：明确不进信号层（决策）
依据 §0.2 第四条：TSFM 方向预测跑不过基线。三期唯一可选项：**波动率/VaR 预测**
（TimesFM-for-VaR 路线）作为授权层 max_position_pct 的**参考输入**——
进仓位层、不进信号层，且必须先以影子指标跑一个月（只记录不生效）再评审。

## 4. 缺失信息盘点（体检挖掘器需要但现在没有的数据）

| 缺口 | 补法 | 期 |
|---|---|---|
| regime 标签序列（趋势/震荡） | ADX/ATR 纯规则打标，快照表加 `regime` 列（回填用历史K线） | S0 |
| 逐笔基准归因（同期买入持有对比） | 结算时算好随 trade 落库（复用快照 close 序列） | S0 |
| matrix 结果持久化（供假设对照基线） | 回测结果摘要落表（现在只在报告里） | S1 |
| 止损后反弹测量 | 挖掘器现算（历史K线可得） | S0 |
| 标的池元数据（波动层级/行业，换票验证用） | 小字典表，手工维护即可 | S1 |

## 5. 分期与验收

| 期 | 内容 | 验收 |
|---|---|---|
| S0（3-4 天） | FR1 体检挖掘器 + FR2 病理学库 + regime 标签/逐笔基准两项数据补齐 | 对金新农跑一次体检，能挖出"同日打架"与"止损后反弹"两个真实候选（已知答案的回归测试） |
| S1（3-4 天） | FR3 研究会议 + FR4 实验注册 + FR5 检验管线 | 从"止损后冷却"候选走完整链到注册实验（含 matrix 并排），人签字环节用消息中心 |
| S2（按需） | FR6 分级上线/自动回滚 + FR7 教训回流 | 影子并行跑一周，杀线触发回退的演练通过 |
| S3（远期） | FR8 波动率参考（先影子一个月） | 影子指标与实际波动的一致性报告 |

## 6. 风险与对策

| 风险 | 对策 |
|---|---|
| 过拟合噪声（样本极小） | 单变量+变异预算+最小驻留期；matrix 多数段无改善=证伪 |
| LLM 自我确认 | 外部确定性检验（matrix）是唯一裁判；人签字是第二裁判 |
| 成本失控 | 体检纯代码零 LLM；研究会议限额 K 个假设/周（复用预算纪律） |
| 军师与委员会耦合污染 | 独立召集模式、独立角色卡、独立预算；结算执行链路零改动 |

## 7. 非目标

- 不做价格方向预测（含 LLM 直觉与 TSFM）
- 不做自动参数寻优（hyperopt 路线被社区证明是过拟合引擎，我们走假设驱动单变量）
- 不做无人值守的策略变异（人签字是硬门）
- 不改结算/盘中执行链路一行

## 8. 参考

- RD-Agent(Q)：[GitHub](https://github.com/microsoft/rd-agent) · [论文](https://arxiv.org/html/2505.15155v2) · [NeurIPS 2025](https://neurips.cc/virtual/2025/poster/121804)
- AI Scientist 评估：[arXiv 2502.14297](https://arxiv.org/html/2502.14297v3) · [AI Co-Scientist](https://research.google/blog/accelerating-scientific-breakthroughs-with-an-ai-co-scientist)
- 过拟合教训：[freqtrade #2472](https://github.com/freqtrade/freqtrade/issues/2472) · [WFO 讨论 #11737](https://github.com/freqtrade/freqtrade/issues/11737)
- TSFM 基准：[TimesFM/Chronos-2/Toto 对比](https://www.reddit.com/r/MachineLearning/comments/1xsqztt/i_benchmarked_timesfm_30_chronos2_and_toto_20_on) · [TimesFM for VaR](https://arxiv.org/html/2410.11773v7) · [Chronos-2](https://www.amazon.science/blog/introducing-chronos-2-from-univariate-to-universal-forecasting)
