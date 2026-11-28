# 本体（Ontology）—— 全量清单

> GENERATED —— 由 ontology/*.yaml 生成（scripts/gen_ontology.py）。

## 受控词汇表

### skip_reason（结算引擎 PaperTradingService 落痕迹；判定源见各词条；镜像：java, python）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `agent_budget_exceeded` | `SKIP_AGENT_BUDGET_EXCEEDED` | agent | agent当日硬预算（调用次数/token）用完——与模型说HOLD分开统计 | |
| `agent_intraday_disabled` | `SKIP_AGENT_INTRADAY_DISABLED` | governance | 委员会开会后明确关闭盘中执行——与没开会方向相反 | |
| `agent_llm_unavailable` | `SKIP_AGENT_LLM_UNAVAILABLE` | agent | LLM服务不可用（如用户未配BYOK Key）——我们的故障，不是市场的结论 | |
| `agent_no_new_information` | `SKIP_AGENT_NO_NEW_INFORMATION` | agent | 没有值得开会的触发理由，根本没开会（事件驱动召集门控）——与规则没触发分开 | |
| `agent_unparsable` | `SKIP_AGENT_UNPARSABLE` | agent | agent输出读不懂——频次高说明提示词或模型有问题 | |
| `already_traded_today` | `SKIP_ALREADY_TRADED_TODAY` | strategy | 今天已成交过（盘中那条路），本节只按收盘重估不再下单——那天恰恰是唯一有成交的一天 | |
| `auth_expired` | `SKIP_AUTH_EXPIRED` | governance | 授权超过TTL（持仓3天/空仓5天），旧边界不再管当天的事 | |
| `awaiting_authorization` | `SKIP_AWAITING_AUTHORIZATION` | governance | agent盘中执行还没有任何一次委员会授权（策略刚开或从未开会） | |
| `data_gap` | `SKIP_DATA_GAP` | system | bar序列断档/乱序/盘前竞价柱——数据问题不能被当成没有信号 | |
| `data_unavailable` | `SKIP_DATA_UNAVAILABLE` | environment | 取数失败（数据源不可用）——查数据源可用性 | |
| `ex_dividend_day` | `SKIP_EX_DIVIDEND_DAY` | constraint | 除权除息日跳过（复权口径切换日） | |
| `gate_budget_exceeded` | `SKIP_GATE_BUDGET_EXCEEDED` | agent | 守门员当日LLM预算用完 | |
| `gate_hold` | `SKIP_GATE_HOLD` | governance | 守门员看过决定不动（含flag只标记不下单） | |
| `gate_veto` | `SKIP_GATE_VETO` | governance | 账户守门员否决了信号/提案（看过且给出账户级理由） | |
| `insufficient_cash` | `SKIP_INSUFFICIENT_CASH` | constraint | 现金不足 | |
| `insufficient_cash_for_one_lot` | `SKIP_INSUFFICIENT_CASH_FOR_ONE_LOT` | constraint | 现金不够买一手（高价股常见） | |
| `intraday_watch_budget_exceeded` | `SKIP_INTRADAY_WATCH_BUDGET_EXCEEDED` | agent | 盯盘agent当日预算（默认20次/策略）用完，回落到规则+授权边界执行 | |
| `invalid_price` | `SKIP_INVALID_PRICE` | system | 无可用价格，宁可不结算也不写错净值 | |
| `limit_blocked` | `SKIP_LIMIT_BLOCKED` | constraint | 涨停买不进/跌停卖不出——排队也成交不了，模拟盘同样不成交 | |
| `market_closed` | `SKIP_MARKET_CLOSED` | environment | 非交易时段 | |
| `no_bar` | `SKIP_NO_BAR` | environment | 当日无K线（日线源未发布或休市），结算以它跳过的日子可被晚间重试补回 | |
| `outside_authorization` | `SKIP_OUTSIDE_AUTHORIZATION` | governance | 信号在授权边界之外（如allow_open=false时买入）——被边界挡下，与市场没给机会分开 | |
| `pending_approval` | `SKIP_PENDING_APPROVAL` | governance | 人工授权闭环：委员会想动但这一单要人签字，拦成待审批提案——止损硬通道不排队 | |
| `plan_invalidated` | `SKIP_PLAN_INVALIDATED` | governance | 预案失效条款命中（价格出区间/高影响新闻）——失效当天可能恢复盯盘接管 | |
| `plan_trigger_not_met` | `SKIP_PLAN_TRIGGER_NOT_MET` | governance | 预案当日生效、收盘时一条都没触发——预注册了但市场没走到，是预案质量复盘的核心样本 | |
| `portfolio_halted` | `SKIP_PORTFOLIO_HALTED` | governance | 组合级熔断：用户全部模拟盘总净值回撤超阈值，新开仓暂停（平仓不受影响——熔断降风险不锁出口） | |
| `rule_not_met` | `SKIP_RULE_NOT_MET` | strategy | 规则看过、条件没成立——市场没给机会 | |
| `shadow_recorded` | `SKIP_SHADOW_RECORDED` | governance | 影子会议：委员会照常辩论、结论进痕迹但不执行不落授权，不计入真开会统计 | |
| `stale_data` | `SKIP_STALE_DATA` | system | 最新完结bar距墙钟过远（停牌/数据源卡住）——取到了数据但它是旧的，与data_unavailable分开 | |
| `state_mismatch` | `SKIP_STATE_MISMATCH` | strategy | 信号与账户状态不符（已持仓却收到买入/空仓却收到卖出） | |
| `suspended` | `SKIP_SUSPENDED` | environment | 停牌 | |
| `t1_blocked` | `SKIP_T1_BLOCKED` | constraint | T+1批次锁：当日买入的批次不可卖，老批次不受限——A股规则，不是策略问题 | |
| `volume_capped` | `SKIP_VOLUME_CAPPED` | constraint | 单bar成交量参与率不够吃下一手（25%上限）——流动性约束 | |
| `warmup` | `SKIP_WARMUP` | constraint | 指标窗口未预热（如MA60需60根K线），规则当时不可能触发，与规则没成立是两回事 | |
| `watch_hold` | `SKIP_WATCH_HOLD` | governance | 盘中盯盘agent被问过但决定不动（含否决规则信号）——规则与盯盘分歧是最需审计的样本 | |

### decision（决策引擎/委员会；镜像：java, python）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `buy` | `DECISION_BUY` |  | 买入信号 | FIBO OrdinaryOrder/Execution — 意图，成交与否另论 |
| `sell` | `DECISION_SELL` |  | 卖出信号 | FIBO OrdinaryOrder |
| `skip` | `DECISION_SKIP` |  | 看过但不动（最终裁决字段——覆盖buy/sell时表示不下单） | |

### decision_mode（策略声明 + 指纹；镜像：java, python）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `agent` | `DECISION_MODE_AGENT` |  | 多角色agent辩论后给出的决策——曲线中途换模式即为两条曲线 | |
| `rule` | `DECISION_MODE_RULE` |  | 策略DSL的确定性规则 | |

### settlement_kind（结算调度；镜像：java, python）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `daily` | `SETTLEMENT_DAILY` |  | 日线结算（15:30），唯一写净值快照与客观事实的路径 | |
| `realtime` | `SETTLEMENT_REALTIME` |  | 盘中实时结算（事件驱动，一天可多次，不写快照） | |

### fill_basis（成交价口径（指纹成员）；镜像：java, python）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `close` | `FILL_CLOSE` |  | 信号当根收盘价（日线用） | FIBO ExecutionPrice 口径之一 |
| `next_open` | `FILL_NEXT_OPEN` |  | 次日开盘价（回测默认） | |
| `realtime_last` | `FILL_REALTIME_LAST` |  | 盘中最新价（实时结算，不参与回测对照） | |

### adjust_mode（复权口径（qfq单一真相源）；镜像：java, python）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `none` | `ADJUST_NONE` |  | 不复权 | |
| `qfq` | `ADJUST_QFQ` |  | 前复权（默认——回测与实时必须同口径） | |

### trigger（结算调度（Java独有镜像，Python侧暂无）；镜像：java）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `account_gate` | `TRIGGER_ACCOUNT_GATE` |  | 账户守门员触发 | |
| `corporate_action` | `TRIGGER_CORPORATE_ACTION` |  | 公司行动（除权除息等）触发 | |
| `cron` | `TRIGGER_CRON` |  | 定时触发（15:30日线结算） | |
| `event` | `TRIGGER_EVENT` |  | 行情刷新事件触发（盘中） | |
| `manual` | `TRIGGER_MANUAL` |  | 手动触发 | |
| `plan` | `TRIGGER_PLAN` |  | 前日预案确定性执行触发 | |
| `proposal` | `TRIGGER_PROPOSAL` |  | 提案审批后重放触发 | |
| `watch` | `TRIGGER_WATCH` |  | 盯盘agent触发 | |

### fact_key（客观事实通道（ObjectiveFactKeys——记忆里的数字必须走这套键）；镜像：java）

| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |
|---|---|---|---|---|
| `backtest_at` | `BACKTEST_AT` |  | 回测时刻 | |
| `backtest_buy_and_hold_return_pct` | `BACKTEST_BUY_AND_HOLD_RETURN_PCT` |  | 回测期买入持有收益 | |
| `backtest_excess_return_pct` | `BACKTEST_EXCESS_RETURN_PCT` |  | 超额收益 | |
| `backtest_max_drawdown_pct` | `BACKTEST_MAX_DRAWDOWN_PCT` |  | 回测最大回撤 | |
| `backtest_sharpe` | `BACKTEST_SHARPE` |  | 夏普比率 | |
| `backtest_total_return_pct` | `BACKTEST_TOTAL_RETURN_PCT` |  | 回测总收益 | |
| `backtest_trade_count` | `BACKTEST_TRADE_COUNT` |  | 成交笔数 | |
| `backtest_win_rate_pct` | `BACKTEST_WIN_RATE_PCT` |  | 胜率 | |
| `paper_cash` | `PAPER_CASH` |  | 模拟盘现金 | |
| `paper_equity` | `PAPER_EQUITY` |  | 模拟盘净值 | |
| `paper_flat_days` | `PAPER_FLAT_DAYS` |  | 空仓交易日数 | |
| `paper_last_eval_at` | `PAPER_LAST_EVAL_AT` |  | 最近结算时刻 | |
| `paper_max_drawdown_pct` | `PAPER_MAX_DRAWDOWN_PCT` |  | 至今最大回撤（由快照序列算出，单点不算） | |
| `paper_return_pct` | `PAPER_RETURN_PCT` |  | 相对初始本金收益率 | |
| `paper_shares` | `PAPER_SHARES` |  | 模拟盘持股数 | |

## 公理

| 公理 | 陈述 | 钉住它的测试 |
|---|---|---|
| `equity_identity` | 任意净值快照满足 equity = cash + shares × close（允许 ±0.01 量化误差） | PaperEquityBackfillServiceTest（对账断言） |
| `snapshot_day_functional` | (strategy, trade_date) → 快照 是函数依赖：一天至多一格，补账幂等的根基 | uk_paper_equity_day 唯一约束；净值补账重复触发补0格（线上实测） |
| `trade_has_trace` | 痕迹纪元后的成交必有痕迹（tracedBy 的必要性）；纪元前的 NULL 是分代线不是缺陷 | （二期性质测试） |
| `plan_latest_wins` | 同日多份生效预案是常态（valid_days=2 交界日必然重叠），读取层取最新签发、绝不抛异常 | PaperTradePlanRepositoryTest.overlappingValidityDaysReturnLatestPlan |
| `authorization_only_tightens` | 授权只收紧不放宽——边界不是加成；夹取序为 min(策略size_pct, 委员会size_fraction, 授权max) | PaperTradingServiceTest（三层夹取） |
| `supersedes_acyclic` | 教训/事实的取代链无环，旧版本只降级不删除——审计链完整 | （二期性质测试） |
| `settlement_idempotent` | 结算重跑不翻倍：痕迹按 dedupe_key 唯一、快照按日唯一、已发消息按幂等键跳过 | PaperTraceService dedupe 唯一约束；reportSent 幂等 |
