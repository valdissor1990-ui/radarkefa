package ru.kefa.app

/** Один цикл: регистрация, снимок, команды. Используется и экраном, и фоновой работой. */
object Sync {
    suspend fun once(): Snapshot {
        Api.registerIfNeeded()
        val snap = Api.snapshot()
        if (Store.crashPending) {
            runCatching {
                val sent = Api.sendLogs(Log.pendingPayload())
                Store.crashPending = false
                Log.info("crash", "sent $sent lines")
            }.onFailure { Log.warn("crash", "send failed: ${it.message}") }
        }
        for (cmd in Api.commands()) {
            Log.info("cmd", "got ${cmd.type} ${cmd.id}")
            when (cmd.type) {
                "collect_logs" -> {
                    val sent = Api.sendLogs(Log.pendingPayload())
                    Api.ack(cmd.id, "ok", "logs=$sent")
                }
                "refresh" -> Api.ack(cmd.id, "ok", "cells=${snap.cells.size}")
                else -> Api.ack(cmd.id, "ignored")
            }
        }
        return snap
    }
}
