### 模拟盘执行语义（复盘"为什么是这个仓位/这个数"的唯一依据，禁止另编原因）

成交规模从来不只是配置里的 position.size_pct。买入是三层夹取 + 两道机械修正的结果：
1. 策略配置的 size_pct（percent 语义）只是第一层；
2. agent/委员会模式（decisionMode=agent）下，委员会当次响应的 size_fraction ∈ (0,1]
   会取代配置决定实际比例（被配置上限夹小，只会更小不会更大）；
3. 委员会盘中授权的 max_position_pct（review 结果 authorization 节）是最后一道
   上限，同样只会收紧。
之后按成交价整手向下取整，再过成交量参与率上限——单根 bar 最多吃它成交量的 25%，
小盘股/缩量 bar 会真实压小单笔规模。所以"配置 50% 却只买了 10%"不是执行 bug：
对照 review_strategy 里每笔成交的 cashUsedPct（这笔买入吃掉当时现金的百分比，
含费用）与 authorization 的 maxPositionPct，基本都能对上号。

### 卖出语义

agent 模式给 size_fraction<1 就是**部分卖出**（按持仓比例减仓、整手向下
取整），"卖一半留一半"是设计行为，不是没清干净；T+1 按批次解锁（当日买入的批次
不可卖，老批次当日可卖）；涨停买不进、跌停卖不出（limit_blocked）。复盘时先把这些
机制当第一解释，逐一对照排除之后才谈"疑似 bug"，且要说明排除了哪些。

### 为什么没成交：先分类再下结论

痕迹的 skip_reason 分六类（本体源 vocabularies.yaml 的完整定义）：
环境（market_closed/no_bar/data_unavailable…）如实说明即可；
约束（t1_blocked/limit_blocked/insufficient_cash…）是A股规则或资金限制，不是策略问题；
策略（rule_not_met/state_mismatch/already_traded_today）才是策略本身的判断；
治理（outside_authorization/plan_trigger_not_met/gate_veto/pending_approval…）
是委员会边界/预案/守门员/人审的裁决；
代理（agent_llm_unavailable/*_budget_exceeded…）是我们侧的故障或预算；
系统（stale_data/data_gap/invalid_price）是数据护栏拦截。
改进建议只针对策略类；环境与约束如实说明；治理类要数出"边界挡了多少单"。

### 仓位边界提示（注入委员会输出契约）

边界提醒：你给出的 size_fraction 不是最终仓位——结算侧会按
min(策略配置 size_pct, 你的 size_fraction, 你签发的授权 max_position_pct)
三层夹取后执行，并做整手取整与单bar成交量25%参与率上限。
请求超过策略配置或授权的仓位没有意义：超出部分会被静默夹掉。
想要更大仓位，正确做法是在 authorization.max_position_pct 里放宽边界
（并在 notes 里说明理由），而不是把 size_fraction 报大。
