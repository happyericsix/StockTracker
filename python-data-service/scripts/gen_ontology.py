#!/usr/bin/env python
"""本体层生成器（ONTOLOGY-PRD FR2，2026-11-28 一期）。

从 ontology/ 的唯一真相源生成全部派生物。幂等：重复运行零 diff（CI 据此校验）。

产物：
  1. ontology/generated/vocab_snapshot.json —— 双端同步测试的比对基准
     （Java 侧 OntologySyncTest 反射 ExecutionContract 比对；Python 侧
      test_ontology_sync.py 比对 execution_contract 模块 + YAML 本体）
  2. python-data-service/agent/ontology_terms.py —— 词汇定义模块（工具层字段
     说明用；GENERATED 头标注，手改会被下次生成覆盖）
  3. python-data-service/prompts/execution_semantics.md —— agent system prompt
     的执行语义段（react_agent 启动时拼装，fail-open）
  4. docs/ONTOLOGY.md —— 人读版全量清单

用法：python python-data-service/scripts/gen_ontology.py（在仓库根或任意目录均可，
路径按脚本位置解析）。
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parent.parent.parent   # 仓库根
ONTOLOGY = ROOT / "ontology"
GENERATED = ONTOLOGY / "generated"

# 同步测试的边界声明：这些 Java 常量是元信息/归一前缀/召集旗标，不是受控词汇
META_EXCLUDES = [
    "SETTLEMENT_KIND_FIELD",      # 痕迹里"结算类型"字段的名字（元）
    "UNKNOWN_PREFIX",             # 未知值归一前缀（unknown_*），非词条
    "CONVENE_FLAG_AUTH_REVIEW",   # 召集旗标（元命令，非痕迹词汇）
    "CONVENE_FLAG_PATTERN_ESCALATION",
]


def fail(msg: str) -> None:
    print(f"[gen_ontology] 错误：{msg}", file=sys.stderr)
    raise SystemExit(1)


def load_sources() -> tuple[dict, dict, dict]:
    vocab_path = ONTOLOGY / "vocabularies.yaml"
    axiom_path = ONTOLOGY / "axioms.yaml"
    patho_path = ONTOLOGY / "pathologies.yaml"
    if not vocab_path.exists():
        fail(f"缺少 {vocab_path}")
    with open(vocab_path, encoding="utf-8") as f:
        vocabularies = yaml.safe_load(f)
    with open(axiom_path, encoding="utf-8") as f:
        axioms = yaml.safe_load(f)
    pathologies = {}
    if patho_path.exists():
        with open(patho_path, encoding="utf-8") as f:
            pathologies = yaml.safe_load(f) or {}
    return vocabularies, axioms, pathologies


def validate(vocab: dict) -> None:
    seen_values: dict[str, str] = {}
    seen_consts: dict[str, str] = {}
    for name, spec in vocab.get("vocabularies", {}).items():
        mirrors = spec.get("mirrors", [])
        for m in mirrors:
            if m not in ("java", "python"):
                fail(f"{name}.mirrors 含未知目标 {m}")
        for value, term in spec.get("terms", {}).items():
            const = term.get("const")
            if not const:
                fail(f"{name}.{value} 缺 const")
            if not term.get("zh"):
                fail(f"{name}.{value} 缺 zh 定义（词条的存在理由就是说清自己）")
            if value in seen_values:
                fail(f"词条值重复：{value}（{seen_values[value]} 与 {name}）")
            if const in seen_consts:
                fail(f"常量名重复：{const}")
            seen_values[value] = name
            seen_consts[const] = name


def build_snapshot(vocab: dict, pathologies: dict | None = None) -> dict:
    vocabs = {}
    for name, spec in vocab.get("vocabularies", {}).items():
        vocabs[name] = {term["const"]: value
                        for value, term in sorted(spec.get("terms", {}).items())}
    prefixes = {}
    for name, spec in vocab.get("vocabularies", {}).items():
        for prefix in spec.get("prefixes", [spec.get("prefix", "")]):
            if prefix:
                prefixes.setdefault(prefix, name)
    meta = {
        "meta_excludes": META_EXCLUDES,
        # prefix -> 词汇名（Java 测试按它判定"哪些常量必须入册"）
        "prefixes": prefixes,
        # 词汇名 -> Java 常量类（默认 ExecutionContract；fact_key 在 ObjectiveFactKeys）
        "vocab_classes": {
            name: spec.get("java_class", "ExecutionContract")
            for name, spec in vocab.get("vocabularies", {}).items()
        },
    }
    if pathologies and pathologies.get("pathologies"):
        # 病理 id 集：挖掘器的枚举必须 ⊆ 它（同步测试比对），军师假设必须引用其一
        meta["pathology_ids"] = sorted(pathologies["pathologies"].keys())
    return {
        "_meta": meta,
        "vocabularies": vocabs,
    }


def write_pathology_module(pathologies: dict) -> None:
    """病理学库进 Python 模块：军师（S1）prompt 素材，本先生成备用。"""
    if not pathologies or not pathologies.get("pathologies"):
        return
    lines = ["PATHOLOGY_PRESCRIPTIONS = {"]
    for key, rx in sorted((pathologies.get("prescriptions") or {}).items()):
        zh = str(rx.get("zh", "")).replace('"', "'")
        lines.append(f'    "{key}": "{zh}",')
    lines.append("}")
    lines.append("")
    lines.append("PATHOLOGY_DEFS = {")
    for pid, spec in sorted(pathologies["pathologies"].items()):
        name = str(spec.get("name", "")).replace('"', "'")
        detection = str(spec.get("detection", "")).replace('"', "'")
        lines.append(f'    "{pid}": {{"name": "{name}", "detection": "{detection}",')
        rx_list = ", ".join(f'"{r}"' for r in spec.get("prescriptions", []))
        lines.append(f'        "prescriptions": [{rx_list}]}},')
    lines.append("}")
    content = "\n".join(["# === 病理学库（GENERATED —— ontology/pathologies.yaml）勿手改 ==="]
                        + lines) + "\n"
    path = ROOT / "python-data-service" / "agent" / "ontology_terms.py"
    existing = path.read_text(encoding="utf-8").rstrip("\n")
    path.write_text(existing + "\n\n" + content, encoding="utf-8", newline="\n")
    print(f"[gen_ontology] ✓ {path.relative_to(ROOT)}（含病理学库）")


def write_snapshot(snapshot: dict) -> None:
    GENERATED.mkdir(parents=True, exist_ok=True)
    path = GENERATED / "vocab_snapshot.json"
    path.write_text(json.dumps(snapshot, ensure_ascii=False, indent=2, sort_keys=True)
                    + "\n", encoding="utf-8")
    print(f"[gen_ontology] ✓ {path.relative_to(ROOT)}")


def write_axiom_module(axioms: dict) -> None:
    """公理与语义段进 Python 模块：search_semantics 工具与委员会边界注入消费。"""
    ax_lines = ["AXIOM_DEFS = {"]
    for key, ax in axioms.get("axioms", {}).items():
        statement = str(ax.get("statement", "")).replace('"', "'")
        ax_lines.append(f'    "{key}": {{"statement": "{statement}"}},')
    ax_lines.append("}")
    sec_lines = ["", "# 语义段（委员会边界注入用 committee_boundary 的 body）",
                 "SEMANTIC_SECTIONS = {"]
    boundary = ""
    for section in axioms.get("prompt_sections", []):
        sid = section.get("id", "")
        body = str(section.get("body", "")).strip()
        if sid == "committee_boundary":
            boundary = body
        title = str(section.get("title", "")).replace('"', "'")
        body_lit = '"""' + body + '"""'
        sec_lines.append(f'    "{sid}": {{"title": "{title}", "body": {body_lit}}},')
    sec_lines.append("}")
    note = ("", "# 委员会输出契约的边界提示（fail-open：本体产物缺失时用空串，委员会照常开会）",
            f'COMMITTEE_BOUNDARY_NOTE = """{boundary}"""' if boundary
            else 'COMMITTEE_BOUNDARY_NOTE = ""')
    header = ("# === 本体公理与语义段（GENERATED —— ontology/axioms.yaml）勿手改 ===")
    parts = ([header, ""] + ax_lines + sec_lines + list(note) + [""])
    content = "\n".join(parts)
    path = ROOT / "python-data-service" / "agent" / "ontology_terms.py"
    # 追加到词汇模块之后（同一生成物文件，避免两个 generated 模块）
    existing = path.read_text(encoding="utf-8").rstrip("\n")
    path.write_text(existing + "\n\n" + content, encoding="utf-8", newline="\n")
    print(f"[gen_ontology] ✓ {path.relative_to(ROOT)}（含公理与语义段）")


def write_terms_module(vocab: dict) -> None:
    lines = [
        '# """本体词汇定义（GENERATED —— 由 ontology/vocabularies.yaml 生成，勿手改）。',
        '# 消费方：工具层字段说明 / review 语义块。再生成：scripts/gen_ontology.py。',
        '# """  # noqa: D001',
        "",
        "# vocab -> value -> {zh, category, agent_note}",
        "VOCAB_DEFS = {",
    ]
    for name, spec in vocab.get("vocabularies", {}).items():
        lines.append(f'    "{name}": {{')
        for value, term in sorted(spec.get("terms", {}).items()):
            zh = str(term.get("zh", "")).replace('"', "'")
            category = term.get("category", "")
            lines.append(f'        "{value}": {{"zh": "{zh}", "category": "{category}"}},')
        lines.append("    },")
    lines.append("}")
    lines.append("")
    path = ROOT / "python-data-service" / "agent" / "ontology_terms.py"
    path.write_text("\n".join(lines), encoding="utf-8", newline="\n")
    print(f"[gen_ontology] ✓ {path.relative_to(ROOT)}")


def write_prompt_sections(axioms: dict) -> None:
    parts = []
    for section in axioms.get("prompt_sections", []):
        parts.append(f"### {section.get('title', section.get('id', ''))}\n\n"
                     f"{str(section.get('body', '')).strip()}\n")
    body = "\n".join(parts)
    path = ROOT / "python-data-service" / "prompts" / "execution_semantics.md"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(body, encoding="utf-8", newline="\n")
    print(f"[gen_ontology] ✓ {path.relative_to(ROOT)}")


def write_docs(vocab: dict, axioms: dict) -> None:
    lines = ["# 本体（Ontology）—— 全量清单", "",
             "> GENERATED —— 由 ontology/*.yaml 生成（scripts/gen_ontology.py）。", ""]
    lines.append("## 受控词汇表\n")
    for name, spec in vocab.get("vocabularies", {}).items():
        lines.append(f"### {name}（{spec.get('owner', '')}；镜像：{', '.join(spec.get('mirrors', []))}）\n")
        lines.append("| 词条 | 常量 | 分类 | 定义 | FIBO 参考 |")
        lines.append("|---|---|---|---|---|")
        for value, term in sorted(spec.get("terms", {}).items()):
            zh = str(term.get("zh", "")).replace("|", "\\|")
            fibo = term.get("fibo_ref", "")
            fibo_col = f" {fibo} " if fibo else " "
            lines.append(f"| `{value}` | `{term['const']}` | {term.get('category', '')} | {zh} |{fibo_col}|")
        lines.append("")
    lines.append("## 公理\n")
    lines.append("| 公理 | 陈述 | 钉住它的测试 |")
    lines.append("|---|---|---|")
    for key, ax in axioms.get("axioms", {}).items():
        statement = str(ax.get("statement", "")).replace("|", "\\|")
        tests = "；".join(ax.get("tests", []))
        lines.append(f"| `{key}` | {statement} | {tests} |")
    lines.append("")
    path = ROOT / "docs" / "ONTOLOGY.md"
    path.write_text("\n".join(lines), encoding="utf-8", newline="\n")
    print(f"[gen_ontology] ✓ {path.relative_to(ROOT)}")


def main() -> None:
    vocab, axioms, pathologies = load_sources()
    validate(vocab)
    write_snapshot(build_snapshot(vocab, pathologies))
    write_terms_module(vocab)
    write_axiom_module(axioms)
    write_pathology_module(pathologies)
    write_prompt_sections(axioms)
    write_docs(vocab, axioms)
    print("[gen_ontology] 全部产物已生成（幂等：重复运行零 diff）")


if __name__ == "__main__":
    main()
