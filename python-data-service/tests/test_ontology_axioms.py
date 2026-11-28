"""本体源质量闸（ONTOLOGY-PRD FR4 的 Python 半边，2026-11-28 二期）。

同步测试（test_ontology_sync.py）钉"代码 ↔ 快照"一致；这里钉**本体源自身的质量**：
改坏 YAML（公理没陈述、词条没分类、边界段丢失）在 CI 变红，而不是等到 agent
拿坏本体答错问题才被发现。二期先做结构闸，公理的运行时性质由 Java 侧的
生成式/手写性质测试承担（见 axioms.yaml 各条 tests 引用）。
"""
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]
VOCAB = yaml.safe_load((ROOT / "ontology" / "vocabularies.yaml").read_text(encoding="utf-8"))
AXIOMS = yaml.safe_load((ROOT / "ontology" / "axioms.yaml").read_text(encoding="utf-8"))

LEGAL_CATEGORIES = {"environment", "constraint", "strategy", "governance", "agent", "system"}


def test_every_axiom_has_statement_and_a_pinning_test():
    """公理必须有陈述 + 至少一个钉住它的测试引用——没有测试的公理是装饰品。"""
    axioms = AXIOMS.get("axioms", {})
    assert axioms, "公理清单不许为空"
    for key, ax in axioms.items():
        assert str(ax.get("statement", "")).strip(), f"公理 {key} 缺 statement"
        assert ax.get("tests"), f"公理 {key} 没有钉住它的测试（写 '（二期性质测试）' 也要显式写）"


def test_prompt_sections_complete():
    """执行语义段三节 + 委员会边界段齐备（缺一节，生成物就静默变薄）。"""
    ids = {s.get("id") for s in AXIOMS.get("prompt_sections", [])}
    for required in ("execution_semantics", "sell_semantics", "skip_reason_taxonomy",
                     "committee_boundary"):
        assert required in ids, f"prompt_sections 缺 {required}"
        body = next(s["body"] for s in AXIOMS["prompt_sections"] if s["id"] == required)
        assert str(body).strip(), f"{required} 的 body 为空"


def test_committee_boundary_mentions_all_three_clamp_layers():
    """边界提示必须说全三层（配置/委员会自己/授权）——漏一层委员会就还会请求超界值。"""
    body = next(s["body"] for s in AXIOMS["prompt_sections"] if s["id"] == "committee_boundary")
    for keyword in ("size_pct", "size_fraction", "max_position_pct"):
        assert keyword in body, f"committee_boundary 漏了 {keyword}"


def test_vocabulary_terms_carry_legal_categories():
    """skip_reason 词条必须带六分类之一——复盘纪律依赖这个分类回答"改进建议给谁"。"""
    for value, term in VOCAB["vocabularies"]["skip_reason"]["terms"].items():
        category = term.get("category", "")
        assert category in LEGAL_CATEGORIES, (
            f"skip_reason.{value} 的 category={category!r} 不在法定集合 {sorted(LEGAL_CATEGORIES)}")


def test_fact_keys_all_declared():
    """客观事实键全量入册（记忆里的数字只许走这套键——分家的根基）。"""
    terms = VOCAB["vocabularies"]["fact_key"]["terms"]
    for required in ("paper_equity", "paper_cash", "paper_shares", "paper_return_pct",
                     "paper_max_drawdown_pct", "paper_flat_days"):
        assert required in terms, f"fact_key 缺 {required}"
    assert len(terms) >= 15, "fact_key 应覆盖 BACKTEST_* 与 PAPER_* 全部 15 键"


def test_fibo_refs_wellformed():
    """FIBO 参考标注非空且提到 FIBO（拼写自检）。"""
    for name, spec in VOCAB["vocabularies"].items():
        for value, term in spec["terms"].items():
            ref = term.get("fibo_ref")
            if ref:
                assert "FIBO" in str(ref), f"{name}.{value} 的 fibo_ref 没提 FIBO：{ref}"
