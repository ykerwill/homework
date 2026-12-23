package com.abcbank.transaction.performance;

import java.math.BigDecimal;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/** rate 为 0 时，每个用户收到响应后等 sleepMs 毫秒再发请求。 */
record LoadPlan(String scenario, int users, int seconds, int warmup, int ramp, int sleepMs, int rate,
                int accounts, BigDecimal opening, BigDecimal amount, int hot, int repeats, int seed) {

    static final int MAX_REQUESTS = 200_000;

    static LoadPlan parse(JsonNode json) {
        return parse(json, 300);
    }

    static LoadPlan batch(JsonNode json) {
        if ("spike".equals(json.path("scenario").asString(""))) {
            return new LoadPlan("spike", 128, 210, 30, 0, 12, 0, 10000,
                    new BigDecimal("100000.00"), new BigDecimal("1.00"), 0, 0, 42);
        }
        LoadPlan plan = parse(json, 3600);
        if (plan.seconds() > 300 && plan.rate() == 0) {
            throw new IllegalArgumentException("长时间测试需要固定速率");
        }
        return plan;
    }

    private static LoadPlan parse(JsonNode json, int maxSeconds) {
        String scenario = json.path("scenario").asString("");
        if (!Set.of("transfer", "debit", "balance", "summary", "receipt", "mixed").contains(scenario)) {
            throw new IllegalArgumentException("请选择测试场景");
        }
        int seconds = number(json, "seconds", 1, maxSeconds);
        int rate = number(json, "rate", 0, 5000);
        int sleep = number(json, "sleepMs", 0, 5000);
        int ramp = number(json, "ramp", 0, Math.min(60, seconds));
        if (rate > 0 && (sleep != 0 || ramp != 0)) {
            throw new IllegalArgumentException("固定速率模式无需等待时间和升压时间");
        }
        int warmup = number(json, "warmup", 0, 60);
        if (rate * seconds > MAX_REQUESTS || rate * warmup > MAX_REQUESTS) {
            throw new IllegalArgumentException("每阶段最多发起 200,000 次请求，请降低速率或缩短时间");
        }
        BigDecimal opening = money(json, "opening");
        BigDecimal amount = money(json, "amount");
        if ("receipt".equals(scenario) && opening.compareTo(amount) < 0) {
            throw new IllegalArgumentException("回执查询需要先完成一笔转账，请提高单户期初余额");
        }
        return new LoadPlan(scenario, number(json, "users", 1, 300), seconds,
                warmup, ramp, sleep, rate, number(json, "accounts", 2, 10000),
                opening, amount, number(json, "hot", 0, 100),
                number(json, "repeats", 0, 50), number(json, "seed", 0, 99999999));
    }

    private static int number(JsonNode json, String key, int min, int max) {
        JsonNode value = json.path(key);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max) {
            throw new IllegalArgumentException(key + " 应为 " + min + " 至 " + max + " 的整数");
        }
        return value.intValue();
    }

    private static BigDecimal money(JsonNode json, String key) {
        String value = json.path(key).asString("");
        if (!value.matches("[0-9]{1,9}([.][0-9]{1,2})?") || new BigDecimal(value).signum() <= 0) {
            throw new IllegalArgumentException("金额必须为正数，最多 9 位整数和 2 位小数");
        }
        return new BigDecimal(value).setScale(2);
    }
}
