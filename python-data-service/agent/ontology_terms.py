# """本体词汇定义（GENERATED —— 由 ontology/vocabularies.yaml 生成，勿手改）。
# 消费方：工具层字段说明 / review 语义块。再生成：scripts/gen_ontology.py。
# """  # noqa: D001

# vocab -> value -> {zh, category, agent_note}
VOCAB_DEFS = {
    "skip_reason": {
        "agent_budget_exceeded": {"zh": "agent当日硬预算（调用次数/token）用完——与模型说HOLD分开统计", "category": "agent"},
        "agent_intraday_disabled": {"zh": "委员会开会后明确关闭盘中执行——与没开会方向相反", "category": "governance"},
        "agent_llm_unavailable": {"zh": "LLM服务不可用（如用户未配BYOK Key）——我们的故障，不是市场的结论", "category": "agent"},
        "agent_no_new_information": {"zh": "没有值得开会的触发理由，根本没开会（事件驱动召集门控）——与规则没触发分开", "category": "agent"},
        "agent_unparsable": {"zh": "agent输出读不懂——频次高说明提示词或模型有问题", "category": "agent"},
        "already_traded_today": {"zh": "今天已成交过（盘中那条路），本节只按收盘重估不再下单——那天恰恰是唯一有成交的一天", "category": "strategy"},
        "auth_expired": {"zh": "授权超过TTL（持仓3天/空仓5天），旧边界不再管当天的事", "category": "governance"},
        "awaiting_authorization": {"zh": "agent盘中执行还没有任何一次委员会授权（策略刚开或从未开会）", "category": "governance"},
        "data_gap": {"zh": "bar序列断档/乱序/盘前竞价柱——数据问题不能被当成没有信号", "category": "system"},
        "data_unavailable": {"zh": "取数失败（数据源不可用）——查数据源可用性", "category": "environment"},
        "ex_dividend_day": {"zh": "除权除息日跳过（复权口径切换日）", "category": "constraint"},
        "gate_budget_exceeded": {"zh": "守门员当日LLM预算用完", "category": "agent"},
        "gate_hold": {"zh": "守门员看过决定不动（含flag只标记不下单）", "category": "governance"},
        "gate_veto": {"zh": "账户守门员否决了信号/提案（看过且给出账户级理由）", "category": "governance"},
        "insufficient_cash": {"zh": "现金不足", "category": "constraint"},
        "insufficient_cash_for_one_lot": {"zh": "现金不够买一手（高价股常见）", "category": "constraint"},
        "intraday_watch_budget_exceeded": {"zh": "盯盘agent当日预算（默认20次/策略）用完，回落到规则+授权边界执行", "category": "agent"},
        "invalid_price": {"zh": "无可用价格，宁可不结算也不写错净值", "category": "system"},
        "limit_blocked": {"zh": "涨停买不进/跌停卖不出——排队也成交不了，模拟盘同样不成交", "category": "constraint"},
        "market_closed": {"zh": "非交易时段", "category": "environment"},
        "no_bar": {"zh": "当日无K线（日线源未发布或休市），结算以它跳过的日子可被晚间重试补回", "category": "environment"},
        "outside_authorization": {"zh": "信号在授权边界之外（如allow_open=false时买入）——被边界挡下，与市场没给机会分开", "category": "governance"},
        "pending_approval": {"zh": "人工授权闭环：委员会想动但这一单要人签字，拦成待审批提案——止损硬通道不排队", "category": "governance"},
        "plan_invalidated": {"zh": "预案失效条款命中（价格出区间/高影响新闻）——失效当天可能恢复盯盘接管", "category": "governance"},
        "plan_trigger_not_met": {"zh": "预案当日生效、收盘时一条都没触发——预注册了但市场没走到，是预案质量复盘的核心样本", "category": "governance"},
        "portfolio_halted": {"zh": "组合级熔断：用户全部模拟盘总净值回撤超阈值，新开仓暂停（平仓不受影响——熔断降风险不锁出口）", "category": "governance"},
        "rule_not_met": {"zh": "规则看过、条件没成立——市场没给机会", "category": "strategy"},
        "shadow_recorded": {"zh": "影子会议：委员会照常辩论、结论进痕迹但不执行不落授权，不计入真开会统计", "category": "governance"},
        "stale_data": {"zh": "最新完结bar距墙钟过远（停牌/数据源卡住）——取到了数据但它是旧的，与data_unavailable分开", "category": "system"},
        "state_mismatch": {"zh": "信号与账户状态不符（已持仓却收到买入/空仓却收到卖出）", "category": "strategy"},
        "suspended": {"zh": "停牌", "category": "environment"},
        "t1_blocked": {"zh": "T+1批次锁：当日买入的批次不可卖，老批次不受限——A股规则，不是策略问题", "category": "constraint"},
        "volume_capped": {"zh": "单bar成交量参与率不够吃下一手（25%上限）——流动性约束", "category": "constraint"},
        "warmup": {"zh": "指标窗口未预热（如MA60需60根K线），规则当时不可能触发，与规则没成立是两回事", "category": "constraint"},
        "watch_hold": {"zh": "盘中盯盘agent被问过但决定不动（含否决规则信号）——规则与盯盘分歧是最需审计的样本", "category": "governance"},
    },
    "decision": {
        "buy": {"zh": "买入信号", "category": ""},
        "sell": {"zh": "卖出信号", "category": ""},
        "skip": {"zh": "看过但不动（最终裁决字段——覆盖buy/sell时表示不下单）", "category": ""},
    },
    "decision_mode": {
        "agent": {"zh": "多角色agent辩论后给出的决策——曲线中途换模式即为两条曲线", "category": ""},
        "rule": {"zh": "策略DSL的确定性规则", "category": ""},
    },
    "settlement_kind": {
        "daily": {"zh": "日线结算（15:30），唯一写净值快照与客观事实的路径", "category": ""},
        "realtime": {"zh": "盘中实时结算（事件驱动，一天可多次，不写快照）", "category": ""},
    },
    "fill_basis": {
        "close": {"zh": "信号当根收盘价（日线用）", "category": ""},
        "next_open": {"zh": "次日开盘价（回测默认）", "category": ""},
        "realtime_last": {"zh": "盘中最新价（实时结算，不参与回测对照）", "category": ""},
    },
    "adjust_mode": {
        "none": {"zh": "不复权", "category": ""},
        "qfq": {"zh": "前复权（默认——回测与实时必须同口径）", "category": ""},
    },
    "trigger": {
        "account_gate": {"zh": "账户守门员触发", "category": ""},
        "corporate_action": {"zh": "公司行动（除权除息等）触发", "category": ""},
        "cron": {"zh": "定时触发（15:30日线结算）", "category": ""},
        "event": {"zh": "行情刷新事件触发（盘中）", "category": ""},
        "manual": {"zh": "手动触发", "category": ""},
        "plan": {"zh": "前日预案确定性执行触发", "category": ""},
        "proposal": {"zh": "提案审批后重放触发", "category": ""},
        "watch": {"zh": "盯盘agent触发", "category": ""},
    },
    "fact_key": {
        "backtest_at": {"zh": "回测时刻", "category": ""},
        "backtest_buy_and_hold_return_pct": {"zh": "回测期买入持有收益", "category": ""},
        "backtest_excess_return_pct": {"zh": "超额收益", "category": ""},
        "backtest_max_drawdown_pct": {"zh": "回测最大回撤", "category": ""},
        "backtest_sharpe": {"zh": "夏普比率", "category": ""},
        "backtest_total_return_pct": {"zh": "回测总收益", "category": ""},
        "backtest_trade_count": {"zh": "成交笔数", "category": ""},
        "backtest_win_rate_pct": {"zh": "胜率", "category": ""},
        "paper_cash": {"zh": "模拟盘现金", "category": ""},
        "paper_equity": {"zh": "模拟盘净值", "category": ""},
        "paper_flat_days": {"zh": "空仓交易日数", "category": ""},
        "paper_last_eval_at": {"zh": "最近结算时刻", "category": ""},
        "paper_max_drawdown_pct": {"zh": "至今最大回撤（由快照序列算出，单点不算）", "category": ""},
        "paper_return_pct": {"zh": "相对初始本金收益率", "category": ""},
        "paper_shares": {"zh": "模拟盘持股数", "category": ""},
    },
}

# === 本体公理与语义段（GENERATED —— ontology/axioms.yaml）勿手改 ===

AXIOM_DEFS = {
    "equity_identity": {"statement": "任意净值快照满足 equity = cash + shares × close（允许 ±0.01 量化误差）"},
    "snapshot_day_functional": {"statement": "(strategy, trade_date) → 快照 是函数依赖：一天至多一格，补账幂等的根基"},
    "trade_has_trace": {"statement": "痕迹纪元后的成交必有痕迹（tracedBy 的必要性）；纪元前的 NULL 是分代线不是缺陷"},
    "plan_latest_wins": {"statement": "同日多份生效预案是常态（valid_days=2 交界日必然重叠），读取层取最新签发、绝不抛异常"},
    "authorization_only_tightens": {"statement": "授权只收紧不放宽——边界不是加成；夹取序为 min(策略size_pct, 委员会size_fraction, 授权max)"},
    "supersedes_acyclic": {"statement": "教训/事实的取代链无环，旧版本只降级不删除——审计链完整"},
    "settlement_idempotent": {"statement": "结算重跑不翻倍：痕迹按 dedupe_key 唯一、快照按日唯一、已发消息按幂等键跳过"},
}

# 语义段（委员会边界注入用 committee_boundary 的 body）
SEMANTIC_SECTIONS = {
    "execution_semantics": {"title": "模拟盘执行语义（复盘'为什么是这个仓位/这个数'的唯一依据，禁止另编原因）", "body": """成交规模从来不只是配置里的 position.size_pct。买入是三层夹取 + 两道机械修正的结果：
1. 策略配置的 size_pct（percent 语义）只是第一层；
2. agent/委员会模式（decisionMode=agent）下，委员会当次响应的 size_fraction ∈ (0,1]
   会取代配置决定实际比例（被配置上限夹小，只会更小不会更大）；
3. 委员会盘中授权的 max_position_pct（review 结果 authorization 节）是最后一道
   上限，同样只会收紧。
之后按成交价整手向下取整，再过成交量参与率上限——单根 bar 最多吃它成交量的 25%，
小盘股/缩量 bar 会真实压小单笔规模。所以"配置 50% 却只买了 10%"不是执行 bug：
对照 review_strategy 里每笔成交的 cashUsedPct（这笔买入吃掉当时现金的百分比，
含费用）与 authorization 的 maxPositionPct，基本都能对上号。"""},
    "sell_semantics": {"title": "卖出语义", "body": """agent 模式给 size_fraction<1 就是**部分卖出**（按持仓比例减仓、整手向下
取整），"卖一半留一半"是设计行为，不是没清干净；T+1 按批次解锁（当日买入的批次
不可卖，老批次当日可卖）；涨停买不进、跌停卖不出（limit_blocked）。复盘时先把这些
机制当第一解释，逐一对照排除之后才谈"疑似 bug"，且要说明排除了哪些。"""},
    "skip_reason_taxonomy": {"title": "为什么没成交：先分类再下结论", "body": """痕迹的 skip_reason 分六类（本体源 vocabularies.yaml 的完整定义）：
环境（market_closed/no_bar/data_unavailable…）如实说明即可；
约束（t1_blocked/limit_blocked/insufficient_cash…）是A股规则或资金限制，不是策略问题；
策略（rule_not_met/state_mismatch/already_traded_today）才是策略本身的判断；
治理（outside_authorization/plan_trigger_not_met/gate_veto/pending_approval…）
是委员会边界/预案/守门员/人审的裁决；
代理（agent_llm_unavailable/*_budget_exceeded…）是我们侧的故障或预算；
系统（stale_data/data_gap/invalid_price）是数据护栏拦截。
改进建议只针对策略类；环境与约束如实说明；治理类要数出"边界挡了多少单"。"""},
    "committee_boundary": {"title": "仓位边界提示（注入委员会输出契约）", "body": """边界提醒：你给出的 size_fraction 不是最终仓位——结算侧会按
min(策略配置 size_pct, 你的 size_fraction, 你签发的授权 max_position_pct)
三层夹取后执行，并做整手取整与单bar成交量25%参与率上限。
请求超过策略配置或授权的仓位没有意义：超出部分会被静默夹掉。
想要更大仓位，正确做法是在 authorization.max_position_pct 里放宽边界
（并在 notes 里说明理由），而不是把 size_fraction 报大。"""},
}

# 委员会输出契约的边界提示（fail-open：本体产物缺失时用空串，委员会照常开会）
COMMITTEE_BOUNDARY_NOTE = """边界提醒：你给出的 size_fraction 不是最终仓位——结算侧会按
min(策略配置 size_pct, 你的 size_fraction, 你签发的授权 max_position_pct)
三层夹取后执行，并做整手取整与单bar成交量25%参与率上限。
请求超过策略配置或授权的仓位没有意义：超出部分会被静默夹掉。
想要更大仓位，正确做法是在 authorization.max_position_pct 里放宽边界
（并在 notes 里说明理由），而不是把 size_fraction 报大。"""

# === 病理学库（GENERATED —— ontology/pathologies.yaml）勿手改 ===
PATHOLOGY_PRESCRIPTIONS = {
    "cooldown": "冷却期：止损/信号触发后 N 日禁止再入场",
    "falsified_drop": "证伪即弃：证据不支持时什么都不改（也是一种处方）",
    "param_constraint": "参数约束：收紧指标窗口/阈值的可行域",
    "position_cap": "仓位上限：压低 size_pct 或授权 max",
    "regime_filter": "行情过滤：仅在指定 regime（趋势/震荡）下启用原规则",
    "vol_target": "波动率目标：按 ATR 分位数调整仓位上限",
}

PATHOLOGY_DEFS = {
    "P1_signal_conflict": {"name": "同日信号打架", "detection": "同一 trade_date 既出现买入又出现卖出（尤其 买入当日即触发止损）",
        "prescriptions": ["cooldown", "param_constraint"]},
    "P2_stop_rebound": {"name": "止损后反弹（止损过紧）", "detection": "止损卖出后 5 个交易日内收盘价 ≥ 卖出价×1.02",
        "prescriptions": ["param_constraint", "vol_target"]},
    "P3_plan_idle": {"name": "预案空转（入场条件与行情脱节）", "detection": "连续 ≥3 份预案以 plan_trigger_not_met 收场且零成交",
        "prescriptions": ["regime_filter", "param_constraint"]},
    "P4_regime_mismatch": {"name": "命中率分层下滑（策略假设与行情错配）", "detection": "方向命中率按 regime 分层后，某层样本≥5 且命中≤40%",
        "prescriptions": ["regime_filter", "falsified_drop"]},
    "P5_skip_starvation": {"name": "机会饥饿（约束/系统类 skip 占比失衡）", "detection": "近 60 条痕迹中 constraint+system 类占比 > 60%",
        "prescriptions": ["position_cap", "param_constraint"]},
    "P6_lesson_recurrence": {"name": "教训复发（同一症状反复出现）", "detection": "同 symptom 的教训 occurrences ≥ 2 且仍 active",
        "prescriptions": ["cooldown", "regime_filter", "position_cap", "falsified_drop"]},
}
