"""本体同步契约（ONTOLOGY-PRD FR3，2026-11-28 一期）。

三方可比性钉在这里：YAML 本体源 ↔ 生成快照 ↔ Python 镜像常量。
任何一方单独漂移（手改快照 / 直接加镜像常量 / 改了 YAML 忘记再生成）
都会在这里变红。Java 侧的对称测试见 OntologySyncTest。

背景：本项目已经因为"两边字符串各写一份"栽过跟头（user_id/user_name 那次），
本体层存在的第一理由就是让这类漂移在 CI 阶段被拦下，而不是线上静默故障。
"""
import json
from pathlib import Path

import yaml

from agent import execution_contract

ROOT = Path(__file__).resolve().parents[2]
SNAPSHOT_PATH = ROOT / "ontology" / "generated" / "vocab_snapshot.json"
VOCAB_PATH = ROOT / "ontology" / "vocabularies.yaml"

MIRROR_PREFIXES = ("SKIP_", "DECISION_", "SETTLEMENT_", "FILL_", "ADJUST_")


def _snapshot() -> dict:
    return json.loads(SNAPSHOT_PATH.read_text(encoding="utf-8"))


def _yaml_vocabularies() -> dict:
    return yaml.safe_load(VOCAB_PATH.read_text(encoding="utf-8"))["vocabularies"]


def _python_constants() -> dict:
    return {name: getattr(execution_contract, name)
            for name in dir(execution_contract)
            if name.isupper() and isinstance(getattr(execution_contract, name), str)}


def test_snapshot_is_faithfully_derived_from_yaml():
    """快照必须忠实于 YAML：手改快照绕过本体源 = 红灯。"""
    snapshot = _snapshot()["vocabularies"]
    for name, spec in _yaml_vocabularies().items():
        expected = {term["const"]: value for value, term in spec["terms"].items()}
        assert snapshot[name] == expected, f"{name}：快照与本体源不一致（改了 YAML 忘记再生成？）"


def test_python_mirrors_match_snapshot():
    """Python 镜像常量与快照逐字一致——两份字符串各写一份的老坑，从此有闸。"""
    snapshot = _snapshot()
    py_consts = _python_constants()
    for name, spec in _yaml_vocabularies().items():
        if "python" not in spec.get("mirrors", []):
            continue
        for const, value in snapshot["vocabularies"][name].items():
            actual = py_consts.get(const)
            assert actual is not None, f"{name}：Python 镜像缺常量 {const}（{value}）"
            assert actual == value, f"{const}：Python={actual!r} ≠ 本体={value!r}"


def test_no_uncaptured_python_constants():
    """镜像里不许有未入本体的词汇：加常量必须先加词条（反过来则测试告诉你加哪边）。"""
    snapshot = _snapshot()
    captured = set()
    for name, spec in _yaml_vocabularies().items():
        if "python" in spec.get("mirrors", []):
            captured.update(snapshot["vocabularies"][name])
    meta_excludes = set(snapshot["_meta"]["meta_excludes"])
    for name, value in _python_constants().items():
        if name.startswith(MIRROR_PREFIXES) and name not in captured and name not in meta_excludes:
            raise AssertionError(
                f"Python 镜像存在未入本体的常量 {name}={value!r}："
                f"先在 ontology/vocabularies.yaml 加词条，再跑 scripts/gen_ontology.py")
