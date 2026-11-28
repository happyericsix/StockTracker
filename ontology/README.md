# ontology/ —— 本体层唯一真相源

设计文档：`docs/ONTOLOGY-PRD.md`。

## 文件

- `vocabularies.yaml` —— 受控词汇表（skip_reason / trigger / decision / …），
  每个词条带中文定义、复盘分类、agent 提示。**新增枚举值从这里出生。**
- `axioms.yaml` —— 公理（恒等式、latest-wins、成交必有痕…）与执行语义段
  （生成 agent system prompt 的素材）。
- `generated/` —— 生成物（勿手改）：
  - `vocab_snapshot.json` 双端同步测试的比对基准

## 派生物（`python-data-service/scripts/gen_ontology.py` 生成）

| 产物 | 消费方 |
|---|---|
| `python-data-service/agent/ontology_terms.py` | 工具层字段说明（三期） |
| `python-data-service/prompts/execution_semantics.md` | agent system prompt 执行语义段 |
| `docs/ONTOLOGY.md` | 人读 |

## 纪律

1. 改词汇/公理 → **先改这里** → 跑 `python python-data-service/scripts/gen_ontology.py`
   → 提交全部派生物（生成幂等，重复运行零 diff）。
2. Java/Python 侧**不许**单独新增镜像常量——同步测试
   （`OntologySyncTest` / `test_ontology_sync.py`）会打红。
3. 既有 Java 常量的富 javadoc 仍是事故档案；本源词条的 `zh` 与之同义，
   冲突时以代码评审同时改两处为准（二期将把 javadoc 也改为生成）。
