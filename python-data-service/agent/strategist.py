# agent/strategist.py —— 军师会议（spec FR3，2026-11-28 S1）
"""候选病理 → 结构化假设：单次 LLM 调用，系统级 key（研究流水线与新闻解读同级，
每周最多 K 个假设，成本美分级；BYOK 留给执行侧的委员会与盯盘）。

军师与委员会的分工（spec §0.1）：委员会管今天这单怎么执行，军师管下个月策略
该怎么变。它的产出**永远不进执行链**——只进实验注册与回测。

假设空间纪律（防过拟合的第一道闸）：
1. pathology_id 必须来自体检候选（不许自己发现新病理）；
2. prescription 必须来自病理学库该病理的处方集（ontology/pathologies.yaml）；
3. change 必须是**单字段**且落在 DSL 可表达字段清单内——表达不了的处方
   （如 cooldown 需要新条件类型）必须如实说 requires_dsl_extension，
   绝不许拿别的改动冒充；
4. falsification_criteria 非空——没有证伪条件的假设不叫假设叫愿望。
"""
from __future__ import annotations

import json
import logging
import re

logger = logging.getLogger(__name__)

_JSON_BLOCK_RE = re.compile(r"```(?:json)?\s*(\{.*?\})\s*```", re.DOTALL)

# DSL 可表达的单字段清单（军师唯一被允许触碰的东西；改动=复刻 config 改一个字段）
DSL_FIELDS = {
    "entry.conditions[].value": "RSI/价位阈值",
    "entry.conditions[].window": "均线/回看窗口",
    "entry.conditions[].fast": "快线窗口",
    "entry.conditions[].slow": "慢线窗口",
    "exit.conditions[].value": "出场阈值（含止损/止盈数值）",
    "exit.conditions[].window": "出场窗口",
    "position.size_pct": "仓位百分比",
    "risk.commission_pct": "佣金假设（非策略语义，慎动）",
}

_OUTPUT_CONTRACT = """输出一个 JSON 块（且只输出它），字段：
{"prescription": "<处方 id，必须来自本病理的处方集>",
 "dsl_expressible": true|false,
 "hypothesis": "<不超过80字的因果假设：为什么这个改动能治这个病理>",
 "falsification_criteria": "<可证伪条件：多时段回测里看到什么就承认失败>",
 "change": {"field": "<DSL字段路径，条件数组带下标，如 entry.conditions[0].value>", "value": <新值>} | null,
 "expected_effect": "<预期在哪个指标上看到改善>",
 "min_sample_days": <最少观察交易日，>=20>,
 "rationale": "<一句话：证据如何支撑假设>"}
若最佳处方在 DSL 里表达不了（如 cooldown/regime_filter 需要新条件类型），
dsl_expressible=false 且 change=null——如实说，不许拿别的改动冒充。"""


def _pathology_context() -> str:
    try:
        from agent import ontology_terms
        defs = getattr(ontology_terms, "PATHOLOGY_DEFS", {})
        if defs:
            return json.dumps(defs, ensure_ascii=False)
    except Exception:  # noqa: BLE001 —— fail-open，本体产物缺失时提示里说明
        pass
    return ("（本体病理学库不可用：处方必须选 cooldown/regime_filter/vol_target/"
            "param_constraint/position_cap/falsified_drop 之一，并说明选择理由）")


def _prompt(candidate: dict, strategy_config: dict, parent_matrix) -> str:
    return (
        "你是策略研究军师。体检挖掘器发现了一个病理候选，你的任务：从该病理的"
        "处方集里选一个处方，转成一个可检验的假设。你只能引用给定证据，"
        "不能发明新病理；改动必须单字段且落在 DSL 可表达清单内。\n\n"
        f"【病理候选】\n{json.dumps(candidate, ensure_ascii=False)}\n\n"
        f"【病理学库（处方集的唯一真相源）】\n{_pathology_context()}\n\n"
        f"【DSL 可表达字段清单】\n{json.dumps(DSL_FIELDS, ensure_ascii=False, indent=1)}\n\n"
        f"【当前策略配置】\n{json.dumps(strategy_config, ensure_ascii=False)}\n\n"
        f"【父版多时段回测基线】\n"
        f"{json.dumps(parent_matrix, ensure_ascii=False) if parent_matrix else '（暂无，写 null）'}\n\n"
        f"{_OUTPUT_CONTRACT}"
    )


def _parse(text: str) -> dict | None:
    match = _JSON_BLOCK_RE.search(text or "")
    if match:
        try:
            return json.loads(match.group(1))
        except Exception:  # noqa: BLE001
            return None
    try:
        return json.loads(text or "")
    except Exception:  # noqa: BLE001
        return None


def _validate(hypothesis: dict, candidate: dict) -> list[str]:
    """四条纪律逐条校验，返回违规清单（空=通过）。"""
    problems = []
    try:
        from agent import ontology_terms
        allowed = getattr(ontology_terms, "PATHOLOGY_DEFS", {}).get(
            str(candidate.get("pathologyId") or candidate.get("pathology_id") or ""),
            {}).get("prescriptions", [])
    except Exception:  # noqa: BLE001
        allowed = []
    prescription = str(hypothesis.get("prescription", ""))
    if not prescription:
        problems.append("缺 prescription")
    if allowed and prescription not in allowed:
        problems.append(f"处方 {prescription} 不在该病理的处方集 {allowed} 内")
    if not str(hypothesis.get("hypothesis", "")).strip():
        problems.append("缺 hypothesis")
    if not str(hypothesis.get("falsification_criteria", "")).strip():
        problems.append("缺 falsification_criteria（没有证伪条件的假设是愿望）")
    change = hypothesis.get("change")
    if hypothesis.get("dsl_expressible", True):
        if not isinstance(change, dict) or not change.get("field"):
            problems.append("dsl_expressible=true 必须带单字段 change")
        elif "conditions" in str(change.get("field")) and not re.search(r"\[\d+\]", str(change.get("field"))):
            problems.append("conditions 路径必须带数组下标——单变量要可精确定位")
        elif re.sub(r"\[\d+\]", "[]", str(change.get("field"))) not in DSL_FIELDS:
            problems.append(f"change.field={change.get('field')} 不在 DSL 可表达清单内")
    if not isinstance(hypothesis.get("min_sample_days"), (int, float)) \
            or hypothesis.get("min_sample_days", 0) < 20:
        problems.append("min_sample_days 必须 >= 20（过拟合闸）")
    return problems


def generate_hypothesis(candidate: dict, strategy_config: dict, parent_matrix) -> dict:
    """军师会议主入口：一次生成 + 至多一次纠正重试；失败如实返回 error 信封。"""
    import llm_service

    if not llm_service._is_available():
        return {"ok": False, "error": "llm_unavailable",
                "detail": "系统级 LLM 不可用（env key 未配置），本周军师停摆，下周自动恢复"}
    messages = [{"role": "system", "content": "你是严谨的量化策略研究员，只输出规定格式的 JSON。"},
                {"role": "user", "content": _prompt(candidate, strategy_config, parent_matrix)}]
    correction = ""
    for attempt in range(2):
        try:
            choice = llm_service.chat_completion(messages + (
                [{"role": "user", "content": correction}] if correction else []),
                temperature=0.2, max_tokens=800)
            text = choice.get("message", {}).get("content", "")
        except Exception as exc:  # noqa: BLE001 —— LLM 故障是停摆不是崩溃
            return {"ok": False, "error": "llm_failed", "detail": str(exc)[:200]}
        hypothesis = _parse(text)
        if not hypothesis:
            correction = "输出里找不到 JSON 块，只输出规定格式的 JSON。"
            continue
        problems = _validate(hypothesis, candidate)
        if not problems:
            hypothesis["pathology_id"] = candidate.get("pathologyId")
            return {"ok": True, "hypothesis": hypothesis}
        correction = ("你的输出违反了纪律：" + "；".join(problems)
                      + "。请修正后重新输出完整 JSON。")
    return {"ok": False, "error": "contract_violation",
            "detail": "军师输出两次不满足纪律，如实放弃（候选保留，下周可重试）"}


def describe() -> dict:
    return {"module": "strategist", "dsl_fields": list(DSL_FIELDS),
            "budget": "每周最多 K 个假设（Java 侧实验注册把守）"}
