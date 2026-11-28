# 本体层（Ontology Layer）PRD

> 状态：设计稿（2026-11-27），待评审。
> 一句话：把散落在枚举、契约、prompt 段落、实体注释里的几十个"微本体"收拢成
> **一处机器可读的唯一真相源**，让 Java、Python、agent、测试、文档全部从它派生。

---

## 1. 背景与问题（全部是真实事故）

本系统是一个本体高度密集的领域（信号/决策/成交/痕迹/授权/预案/记忆），但本体
至今是**隐式**的。三次事故各自付了一笔学费：

| 事故 | 缺失的本体件 | 代价 |
|---|---|---|
| 金新农"全仓"误诊（2026-11-17） | 过程本体（三层夹取/部分卖出）没有共享给 agent | 助手把设计行为断言为系统 bug |
| 预案重叠爆炸（2026-11-18，246 次/天） | 关系公理未声明："同日多份生效预案、最新胜出" | 盘中执行臂瘫痪多日才被发现 |
| Java/Python 枚举手工镜像 | 受控词汇表没有单一定义源 | 每次镜像同步都是一次将来的漂移 |

共同根因：**概念的定义权分散在代码注释、prompt 散文和两份手工同步的常量里**。
改代码的人不知道哪段 prompt 会变成谎言，写 prompt 的人不知道哪条枚举加了新值。

## 2. 目标 / 非目标

**目标**
1. 受控词汇表（skip_reason / trigger / decision_mode / fact keys / 新闻方向…）
   单一来源、双端生成、漂移被 CI 拦截。
2. 关系与不变式（恒等式、latest-wins、trade→trace 必要性）显式声明并生成性质测试。
3. agent 的执行语义知识从本体**生成**，不再手写后靠自觉同步。

**非目标（明确不做）**
- 不引入 OWL/RDF/三元组库/SPARQL——推理能力对本项目是屠龙刀。
- 不做通用本体编辑器，不做图形化。
- 不一次性迁移全部实体——只收词汇表与公理，JPA 实体保持原样。

## 3. 术语

- **本体源**：`ontology/` 下的 YAML 文件，唯一真相源，人手写。
- **派生物**：从本体源生成的 Java 常量 / Python 镜像 / prompt 段 / 测试 / 文档。
- **受控词汇表**：一个枚举域 + 每个词条的人话定义（agent 可直接消费）。
- **公理**：跨概念的不变式（如 `equity == cash + shares × close`）。

## 4. 用户故事

- US1 复盘者问"为什么只卖了一半"，agent 引用本体生成的语义段 +
  `soldSharePct` 数据回答，不再编造机制（已用手工 prompt 兑现过一次，本 PRD 让它可持续）。
- US2 开发者新增一个 skip_reason：只改 YAML，`make ontology` 一条命令后，
  Java 常量、Python 镜像、prompt 词条、文档四处的 diff 自动出现，漏改会被同步测试打红。
- US3 未来某人改 `PaperTradingService` 想动部分卖出语义 → 本体源里的定义标着
  owner=结算引擎，CI 提示"此公理关联的性质测试需要同步评审"。
- US4 记忆巩固按本体类型分账：事实（客观键）与教训（经验）在召回时不互相污染。

## 5. 功能需求

### FR1 本体源与目录（P0）
```
ontology/
  vocabularies.yaml   # 受控词汇表：skip_reason/trigger/decision_mode/fact_keys/news_*
  axioms.yaml         # 公理：恒等式、基数、latest-wins、取代链
  README.md           # 写作规约与 owner 标注
```
词条结构示例：
```yaml
skip_reason:
  owner: 结算引擎(PaperTradingService)
  terms:
    t1_blocked:
      zh: 当日买入的批次不可卖，老批次不受限
      agent_note: 这是 A 股规则约束，不是策略问题；复盘时归"环境"不归"策略"
    limit_blocked:
      zh: 涨停买不进/跌停卖不出
      agent_note: 环境类原因，如实说明即可
```

### FR2 生成器（P0）
`python-data-service/scripts/gen_ontology.py`：
- 生成① `ExecutionContract` 的词汇常量段（Java，标记生成区，手改即被测试打红）
- 生成② `agent/execution_contract.py` 镜像段（Python）
- 生成③ `prompts/execution_semantics.md`（agent system prompt 的执行语义块，
  替换 2026-11-17 手写并入 react_agent.py 的那一段）
- 生成④ review_strategy 导出字段的说明块（拼进工具 schema description）
- 生成⑤ 性质测试骨架（见 FR4）
- 生成⑥ `docs/ONTOLOGY.md` 人读版
幂等：重复运行零 diff；CI 校验"工作区干净"。

### FR3 同步契约测试（P0）
- Java 侧：反编译/常量比对——本体源里的词条集合 ≡ 生成的 Java 常量集合。
- Python 侧：同上，两端共用同一份 YAML fixture。
- 违例样例：往 Java 手加一个枚举值而没改 YAML → 测试红。

### FR4 公理 → 性质测试（P1）
`axioms.yaml` 声明 → 生成 JUnit/pytest 骨架（人来填场景数据）：
- `equity_identity`：任意快照满足 equity == cash + shares × close（已有手动版，转生成）
- `plan_latest_wins`：同日多份生效预案时读取层取最新、不抛异常（11-18 事故回归）
- `trade_has_trace`：新成交必有痕迹（时间窗内）

### FR5 记忆类型化（P2）
MemoryFact 的 key 全部收进 `vocabularies.yaml`（现 ObjectiveFactKeys 的白名单
即雏形）；巩固与召回按类型路由，教训/事实/事件不混检索。

### FR6 词汇表借用 FIBO（P2）
对齐外部标准术语（Order/Execution/Position/Account 的定义），在词条上标
`fibo_ref:`，仅作定义引用，不引入其 OWL 工件。

## 6. 完整链路（作者 → 生成 → 消费 → 回流）

```
ontology/*.yaml（唯一真相源，人手写，词条带 owner）
   │ gen_ontology.py（CI 与 pre-commit 双闸）
   ├─→ Java 常量 ──→ 结算/痕迹/复盘代码  ┐
   ├─→ Python 镜像 ─→ 引擎/工具层        ├─ 运行时消费
   ├─→ prompt 语义段 → react_agent      │
   ├─→ 字段说明块   → review_strategy   │
   ├─→ 性质测试骨架 → CI 站岗           ┘
   └─→ docs/ONTOLOGY.md → 人
回流：改语义 → 先改 YAML → 生成 diff → 同步测试红 → 代码跟上 → prompt 自动正确
```

运行时一笔交易的本体路径（每跳的"合同"）：
`信号(size_fraction) → 授权边界 → 三层夹取 → PaperTrade —tracedBy→ Trace(skip_reason∈词汇表)
 → Snapshot(恒等式) —factKeys→ MemoryFact —巩固→ MemoryLesson(取代链) —按类型召回→ agent 复盘`

### 6.1 关系清单与逐条语义（axioms.yaml 设计正文）

核心链路每一跳一条关系，断一跳链路即断。多数关系已由外键/字段承载
（本体层做的是命名+基数+公理），少数为纯语义新增（标注 ⚠️）。

**归属结构**

| 关系 | 语义（回答什么问题 / 断了会怎样） |
|---|---|
| `owns` User→Strategy 1:N | 谁的策略——决定 BYOK 花谁的 Key、复盘信发给谁、教训归谁；断 = 越权 |
| `hasAccount` Strategy→Account 严格 1:1 | 钱在哪——每策略独立核算，"策略对比"因此成立；行坏即脏数据（11-27 version 事故） |
| `authorizedBy` latest-wins | 当时边界画在哪——授权只收紧不放宽；断 = 盘中执行没笼子 |
| `hasPlan` 有效期窗口 | 说好要做什么——T 日预注册 T+1，把临场判断换成事先立规 |
| `hasProposal` 状态机 | 委员会想动但要人签字（在途功能，词汇以本体源为出生地） |

**证据与幂等**

| 关系 | 语义 |
|---|---|
| `decidedBy` Signal→{rule,agent,plan,proposal} | 这个信号是谁的主意——同一路径四种语义，复盘答案完全不同 |
| `sizedBy` ⚠️ Trade→size_pct∧size_fraction∧max_position_pct | 为什么是这个数——cashUsedPct/soldSharePct 是它的可观测投影（金新农误诊的答案全在此） |
| `tracedBy` Trade→Trace 1:0..1 | 成交证据在哪——0..1 是分代线不是缺陷；导出纪律"键不出现"围绕它设计 |
| `snapshotOfDay` 函数依赖 | 那天账户长什么样——补账幂等的根基，恒等式骑在上面 |
| `dedupedBy` dedupe_key 唯一 | 结算重跑不翻倍——整条链路的幂等骨架 |
| `issuedBy` Plan→Trace | 预案由哪次开会签发 |

**版本与取代（时间维度）**

| 关系 | 语义 |
|---|---|
| `supersedes` Lesson→Lesson 无环 | 系统现在相信什么、凭什么——旧版本只降级不删除（反问功能的依据） |
| `replaces` Fact→Fact 同键 | 客观事实的取代链——"数字"与"观点"分家的起点 |
| `overlapsWith` ⚠️ Plan↔Plan | 交界日必然重叠、读取 latest-wins——11-18 事故的正式名字，库里无字段纯靠语义 |
| `originatedFrom` Lesson→Strategy | 经验在哪学的——同标的直接参考，跨标的只作启发（prompt 已有此纪律） |

**链路回环**

| 关系 | 语义 |
|---|---|
| factKeys 结算→Fact | 客观上发生了什么 |
| recall 按类型分账 | 事实/教训/事件不混检索（防"微软新闻硬搭金新农"式污染） |
| `dedupeKey` Message 幂等 | 发过不再发——幂等即调度（11-27 月报事故：这跳断了要等一个月） |

**链路体检：三处薄弱点（疏通项）**

1. `settledUnder`（成交当时适用哪份授权）无物理承载 → **疏通：review 导出按
   trade 时间窗与 issued_at 区间 join 推导，不改表**（二期）。
2. `sizedBy` 原始意图（委员会 size_fraction）未逐笔留存 → **疏通：痕迹快照补
   `size_fraction` 字段，从源头留住**（二期，随提案功能一并）。
3. `tracedBy` 历史 NULL → 不可补（无证据不编造），分代线语义管理，终态。

## 7. 迁移计划

| 期 | 内容 | 验收标准 |
|---|---|---|
| 一（1-2 天） | FR1+FR2+FR3：词汇表收拢 + 生成器 + 同步测试 | 手改任一端枚举不同步 → CI 红；生成幂等零 diff |
| 二（2-3 天） | FR4：三条公理转生成式性质测试；疏通 `settledUnder`（导出时区间 join 推导）与 `sizedBy`（痕迹快照补 size_fraction，随提案功能落地） | 人为制造恒等式破坏/latest-wins 破坏被测试捕获；review 导出能回答"这单在哪个授权下成交" |
| 三（按需） | FR5 记忆类型化、FR6 FIBO 引用、prompt 段全量生成替换 | 金新农式提问的回归评测全绿 |

## 8. 风险与对策

- **过度工程**：只收词汇表与公理，实体/业务逻辑不进本体 → 明确的非目标兜底。
- **生成器成为新单点**：生成器本身 <300 行、纯标准库；YAML 结构保持 LinkML
  可迁移（未来可换 `gen-pydantic`/`gen-owl` 而不重写本体源）。
- **与在途功能冲突**：提案功能（PaperTradeProposal）落地时新增的词汇
  （proposal 状态机）直接以本体源为出生地，而不是加第二份枚举。

## 9. 成功度量

- 双端枚举漂移事故：目标 0（同步测试拦截即计为拦截成功，不算事故）。
- 新增一个受控词汇词条的端到端成本：从"改 4 处+祈祷"降到"改 1 处 + 1 条命令"。
- agent 复盘误诊率：以"金新农式提问"回归用例（已有 3 条对话级用例）持续全绿。

## 10. 技术选型结论

- **本体源格式**：自研极简 YAML（结构对齐 LinkML 便于将来迁移），不上 OWL。
- **参考项目**：LinkML（生成器生态与"YAML 单源多派生"同路）、FIBO（金融域
  术语定义借用）、OntoGPT（未来新闻→结构化事实抽取的候选）、Microsoft GraphRAG
  与 Neo4j LLM Graph Builder（记忆图谱化的远期候选）。

### 10.1 与 EvoOntology（ruc-datalab）的关系：互补，不是替代

EvoOntology（人大，arXiv 2609.15779，2026）是"面向数据代理的自进化本体层"：
本体分 Content/Schema/Tool 三层，经 MCP 工具（browse_semantics /
resolve_semantics）**按需检索**；进化由执行轨迹诊断驱动，且**门控发布**
（候选版本必须可复现地优于父版本才允许上线）。

与本 PRD 的分工：

| 问题 | 归属 |
|---|---|
| 编译期一致性（枚举双端同步、prompt 不说谎） | 本 PRD（YAML 源 + 生成器）——EvoOntology 不做代码生成 |
| 运行期语义检索（长尾概念按需查，不占常驻 prompt） | EvoOntology 的 Tool 层（三期候选运行时） |
| 语义进化的证据沉淀与门控 | 借鉴其 Evidence 节点与 Parent/Candidate 门控；**评测门用我们已有的"金新农式提问"对话回归用例**充当 |

节点家族映射：Terms↔vocabularies.yaml 词条；Mappings↔review 导出字段语义
（cashUsedPct 等）；Constraints↔axioms.yaml 公理；Evidence↔事故记录
（三次学费各成一条证据节点）。

采纳路径：一期二期照本 PRD 自研；三期把 YAML 源**同时**作为 EvoOntology
store 的种子（经现有 MCP 工具通道暴露 browse/resolve），长尾语义走按需检索，
核心热路径语义（三层夹取等）仍常驻 prompt。先做一次插件实验
（/evo-build 对 stockdb）验证其 builder 在我们数据上的产出质量再定。
