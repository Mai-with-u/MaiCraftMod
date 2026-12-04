// SPDX-License-Identifier: GPL-3.0-only
package org.maiwithu.maicraft.compat;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.google.gson.JsonObject;

import org.maiwithu.maicraft.game.serverlink.ClientRequest;

/**
 * 一个读取键的问话账：哪些键问出去还没收回答、最近一次收到的回答与时刻、连续几次没答上。
 * 键由使用方定：整网读数按网编号，单格设备读数按设备坐标。
 * 只记账与下判断，不碰游戏：要不要再问、读数在不在路上，都从这里出，离线可测。
 *
 * <p>判定口径：手里留着上一轮的旧答案不算"已经答了"——只要这一轮的问话还没收回，读数就还在路上，
 * 交付方要等本轮答案到账，不能拿旧答案交差；一答没答上（请求被会话轮换退场、被拒）也不能当现状缓存，
 * 到点就重问。
 *
 * @param <K> 读取键：一次问话按它区分，同一个键同时只有一问在路上
 */
final class AskLedger<K> {

    /** 最近一次收到的回答与收到时刻；failed 表示这一问没答上，回答里写的是原因。 */
    record Answer(JsonObject reply, long at, boolean failed) {
    }

    /** 问出去还没收回答的键 → 请求编号。 */
    private final Map<K, UUID> asking = new LinkedHashMap<>();
    /** 键 → 最近一次回答。 */
    private final Map<K, Answer> answers = new LinkedHashMap<>();
    /** 键 → 这一轮问话已经重问过的次数；答上了就清零。 */
    private final Map<K, Integer> retries = new LinkedHashMap<>();

    /** 这个键此刻有没有没收回的问话。 */
    boolean pending(K key) {
        return asking.containsKey(key);
    }

    /** 这个键还没收回回答时的请求编号；没有给空。 */
    UUID inFlight(K key) {
        return asking.get(key);
    }

    /** 这个键最近一次收到的回答；从来没答上过给空。 */
    Answer answer(K key) {
        return answers.get(key);
    }

    /** 这个键现在要不要问：手里没有答、上一答没答上、或答的时刻过了保质期；正在问的不重复问。 */
    boolean needsAsk(K key, long now, long freshMillis) {
        if (asking.containsKey(key)) return false;
        Answer answer = answers.get(key);
        return answer == null || answer.failed() || now - answer.at() > freshMillis;
    }

    /** 记下问出去的请求；没问成（拿不到请求编号）不记，下次还按"要问"判。 */
    void asked(K key, Optional<UUID> request) {
        request.ifPresent(id -> asking.put(key, id));
    }

    /**
     * 收回答：问话的请求结算了（答了、被拒、退场）就记下来并腾出问话位。
     * 没答上且重问次数没到上限时不算完——返回 true 让读取接口马上重问，没答上的原因照留作交代。
     */
    boolean settled(K key, Optional<ClientRequest.Snapshot> snapshot, long now, int maxRetries) {
        UUID request = asking.get(key);
        if (request == null) return false;
        if (snapshot.isPresent() && !snapshot.get().settled()) return false;
        asking.remove(key);
        boolean failed = snapshot.isEmpty() || snapshot.get().status() != ClientRequest.Status.SUCCEEDED;
        answers.put(key, new Answer(replyOf(snapshot), now, failed));
        if (!failed) {
            retries.remove(key);
            return false;
        }
        int tried = retries.getOrDefault(key, 0);
        if (tried >= maxRetries) {
            retries.remove(key);
            return false;
        }
        retries.put(key, tried + 1);
        return true;
    }

    /** 忘掉这个键手里的回答与在途问话：设备刚被改过、旧读数不再可信时用，下次查看重新问。 */
    void forget(K key) {
        asking.remove(key);
        answers.remove(key);
        retries.remove(key);
    }

    // 答上了抄结果，没答上把原因写成回答，读取接口照实转述。
    private static JsonObject replyOf(Optional<ClientRequest.Snapshot> snapshot) {
        if (snapshot.isPresent() && snapshot.get().status() == ClientRequest.Status.SUCCEEDED) {
            return snapshot.get().result();
        }
        JsonObject reply = new JsonObject();
        reply.addProperty("failed", snapshot.map(ClientRequest.Snapshot::message).orElse("请求已经退场"));
        return reply;
    }
}
