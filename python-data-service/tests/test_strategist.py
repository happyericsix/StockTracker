"""军师会议的纪律钉（spec FR3，S1 验收的 Python 半边）。

generate_hypothesis 的四条假设空间纪律（处方集封闭/单字段 DSL/证伪条件必填/
min_sample_days>=20）+ 一次纠正重试 + LLM 停摆的诚实信封，全部在这里钉住。
LLM 用 monkeypatch 假冒——这里测的是**纪律**，不是模型。
"""
import json

import pytest

import llm_service
from agent import strategist

CANDIDATE = {"pathologyId": "P1_signal_conflict", "name": "同日信号打架",
             "priority": "high", "evidence": {"date": "2026-09-16", "sameDayStop": True}}
CONFIG = {"schema_version": "1.0", "name": "RSI", "symbol": "300750",
          "entry": {"logic": "all", "conditions": [{"type": "rsi_below", "value": 30}]}}

GOOD = json.dumps({
    "prescription": "param_constraint",
    "dsl_expressible": True,
    "hypothesis": "RSI 阈值收紧到 25，减少下跌途中的接刀买入",
    "falsification_criteria": "3 段回测里 2 段无改善即弃",
    "change": {"field": "entry.conditions[0].value", "value": 25},
    "expected_effect": "同日打架亏损减少",
    "min_sample_days": 20,
    "rationale": "两次同日打架均发生在 RSI<30 的急跌中",
}, ensure_ascii=False)


def _patch_llm(monkeypatch, replies):
    calls = {"n": 0}

    def fake_completion(messages, **kwargs):
        reply = replies[min(calls["n"], len(replies) - 1)]
        calls["n"] += 1
        return {"message": {"content": reply}}

    monkeypatch.setattr(llm_service, "_is_available", lambda: True)
    monkeypatch.setattr(llm_service, "chat_completion", fake_completion)
    return calls


def test_good_hypothesis_passes(monkeypatch):
    _patch_llm(monkeypatch, [f"```json\n{GOOD}\n```"])
    result = strategist.generate_hypothesis(CANDIDATE, CONFIG, None)
    assert result["ok"], result
    assert result["hypothesis"]["change"]["field"] == "entry.conditions[0].value"
    assert result["hypothesis"]["pathology_id"] == "P1_signal_conflict"


def test_violation_gets_one_correction_retry(monkeypatch):
    bad = json.loads(GOOD)
    bad["prescription"] = "vol_target"          # 不在 P1 处方集
    bad["min_sample_days"] = 5                  # 过拟合闸
    calls = _patch_llm(monkeypatch, [json.dumps(bad, ensure_ascii=False), GOOD])

    result = strategist.generate_hypothesis(CANDIDATE, CONFIG, None)

    assert result["ok"]
    assert calls["n"] == 2, "违规输出必须获得恰好一次纠正机会"


def test_two_violations_honestGiveup(monkeypatch):
    bad = json.loads(GOOD)
    bad["falsification_criteria"] = ""          # 没有证伪条件的假设是愿望
    _patch_llm(monkeypatch, [json.dumps(bad) + " ", json.dumps(bad)])

    result = strategist.generate_hypothesis(CANDIDATE, CONFIG, None)

    assert not result["ok"] and result["error"] == "contract_violation"


def test_inexpressible_prescription_is_honest(monkeypatch):
    """cooldown 在 DSL 表达不了 → dsl_expressible=false + change=null，合法输出。"""
    raw = json.loads(GOOD)
    raw.update({"prescription": "cooldown", "dsl_expressible": False, "change": None})
    _patch_llm(monkeypatch, [json.dumps(raw, ensure_ascii=False)])

    result = strategist.generate_hypothesis(CANDIDATE, CONFIG, None)

    assert result["ok"], "如实说不可表达是合法产出（BLOCKED_DSL 由 Java 侧登记）"
    assert result["hypothesis"]["change"] is None


def test_llm_outage_is_an_honest_envelope_not_a_crash(monkeypatch):
    monkeypatch.setattr(llm_service, "_is_available", lambda: False)
    result = strategist.generate_hypothesis(CANDIDATE, CONFIG, None)
    assert result["ok"] is False and result["error"] == "llm_unavailable"


@pytest.mark.parametrize("field,valid", [
    ("entry.conditions[0].value", True),
    ("exit.conditions[2].window", True),
    ("position.size_pct", True),
    ("entry.cooldown_days", False),          # DSL 不存在
    ("position.leverage", False),            # 白名单外
    ("entry.conditions[].value", False),     # 缺下标——单变量必须可定位
])
def test_field_whitelist(field, valid):
    hypothesis = json.loads(GOOD)
    hypothesis["change"] = {"field": field, "value": 25}
    problems = strategist._validate(hypothesis, CANDIDATE)
    assert (not problems) == valid, f"{field}: {problems}"
