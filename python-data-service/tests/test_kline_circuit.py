"""K 线源级熔断（2026-11-27 事故的回归钉）。

事故形状：腾讯 ifzq 整源故障 8 天，单请求重试虽有界（3 次），但每个调用方都在
全价重试——14.7 万条日志（约每 5 秒一轮 × 多调用方），每次都是 3 连击白等。

这里钉住熔断的四条纪律：
1. 一轮重试烧穿 → 该源进入冷却；
2. 冷却期内快速失败：**不碰网络**（fetch 零调用）、不打重试日志；
3. 成功即复位（源恢复的第一次请求清掉故障状态）；
4. 按源分账：腾讯挂了不连坐新浪分钟线（反之亦然）。
"""
import time

import pytest

import akshare_client as ac


class FakeTime:
    """替掉 akshare_client 模块里的 time 引用：sleep 记账不真等，time 受控。"""

    def __init__(self):
        self.now = 1_000_000.0
        self.slept = []

    def time(self):
        return self.now

    def sleep(self, seconds):
        self.slept.append(seconds)
        self.now += seconds


@pytest.fixture()
def fake_time(monkeypatch):
    ft = FakeTime()
    monkeypatch.setattr(ac, "time", ft)
    for source in ac._kline_source_failed_at:
        ac._kline_source_failed_at[source] = 0.0
    return ft


def _always_fail():
    def fetch():
        raise ValueError("Expecting value: line 1 column 1 (char 0)")
    return fetch


def test_exhausted_retries_open_the_circuit(fake_time):
    with pytest.raises(ValueError):
        ac._retry_kline_fetch("腾讯K线 sz000001", _always_fail(), source="tencent-day")

    assert ac._kline_source_failed_at["tencent-day"] > 0
    assert len(fake_time.slept) == 2   # 3 次尝试，2 次退避，全价烧穿才开断


def test_cooldown_fails_fast_without_touching_the_network(fake_time):
    with pytest.raises(ValueError):
        ac._retry_kline_fetch("腾讯K线 sz000001", _always_fail(), source="tencent-day")

    calls = []
    with pytest.raises(ac.KlineSourceCircuitOpen):
        ac._retry_kline_fetch("腾讯K线 sh600519",
                              lambda: calls.append(1) or "payload",
                              source="tencent-day")

    assert calls == [], "熔断期内不许碰网络"
    assert fake_time.slept == [2.0, 4.0], "快速失败不许再有退避等待"


def test_success_resets_the_circuit(fake_time):
    with pytest.raises(ValueError):
        ac._retry_kline_fetch("腾讯K线 sz000001", _always_fail(), source="tencent-day")

    # 冷却到期 → 第一次真实请求探测成功 → 故障状态清零
    fake_time.now += ac.KLINE_SOURCE_COOLDOWN_S + 1
    assert ac._retry_kline_fetch("腾讯K线 sz000001",
                                 lambda: "payload", source="tencent-day") == "payload"
    assert ac._kline_source_failed_at["tencent-day"] == 0.0


def test_sources_are_isolated(fake_time):
    """腾讯日线烧穿开断，新浪分钟线照常全价尝试——两条独立管道不连坐。"""
    with pytest.raises(ValueError):
        ac._retry_kline_fetch("腾讯K线 sz000001", _always_fail(), source="tencent-day")

    calls = []
    assert ac._retry_kline_fetch("新浪分钟K sz000001",
                                 lambda: calls.append(1) or "df",
                                 source="sina-minute") == "df"
    assert calls == [1]
    assert ac._kline_source_failed_at["sina-minute"] == 0.0


def test_non_network_errors_do_not_open_the_circuit(fake_time):
    """参数类错误（KeyError 等）是调用方的错，重试与熔断都不该管。"""
    def fetch():
        raise KeyError("bad param")

    with pytest.raises(KeyError):
        ac._retry_kline_fetch("腾讯K线 sz000001", fetch, source="tencent-day")

    assert ac._kline_source_failed_at["tencent-day"] == 0.0
    assert fake_time.slept == [], "非网络错误一次都不退避"
