package red.man10.man10market

import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import red.man10.man10itembank.ItemData
import red.man10.man10itembank.Man10ItemBank
import red.man10.man10itembank.service.ApiResult
import red.man10.man10market.Util.prefix

/**
 * 取引所(Man10MarketService)の状態を表示する(/mce op status)。運営が、取引できる状態かを確かめるためのもの。
 *
 * 接続には Man10ItemBank のクライアントを使うので、接続先や価格の取得の詳しい状態は /mibop status で見る。
 * ここでは、取引に関わること(銀行に繋がるか、市場が開いているか、入金の失敗が残っていないか)を出す。
 *
 * 確認は、通常の通信の列に並ばせず、別のスレッドで行う。通信が詰まっている時こそ状態を見たいためである。
 * Man10ItemBank 2.1.0 で公開されている部品だけを使い、どちらか片方だけ入れ替えても動くようにしている。
 */
object StatusReport {

    fun show(sender: CommandSender) {

        Bukkit.getScheduler().runTaskAsynchronously(Man10Market.instance, Runnable { report(sender) })
    }

    private fun report(sender: CommandSender) {

        fun line(text: String) = sender.sendMessage(prefix + text)

        val client = Man10ItemBank.client

        line("§d§l===== Man10Market の状態 =====")

        line(
            if (client.isAvailable) "§f通信: §a正常"
            else "§f通信: §c接続を控えています §7(応答が続けて無かったため。復帰を確かめ続けています)"
        )

        healthLines().forEach { line(it) }

        // 取得できなくなっている間は、最後に取得できた値をそのまま持っている
        val stale = if (client.isAvailable) "" else " §7(最後に取得できた値)"

        line(
            when {
                !ItemData.isMarketStateKnown -> "§f市場: §7不明 (サービスから取得できていません)"
                ItemData.isMarketOpen -> "§f市場: §a開場中$stale"
                else -> "§f市場: §c閉場中$stale"
            }
        )

        line("§f銘柄: §e${Market.getItemIndex().size} §f通信中の操作: §e${ItemData.getQueueSize()}")
        line(bankFailureLine())
        line("§7接続先や価格の取得の状態は、/mibop status で確認できます")
    }

    /** サービスの稼働確認の結果。応答にかかった時間と、データベース・銀行に繋がるか */
    private fun healthLines(): List<String> {

        val started = System.nanoTime()
        val result = Man10ItemBank.client.get("/api/Health", HealthResponse::class.java)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        return when (result) {
            is ApiResult.Success -> {
                val health = result.value
                listOfNotNull(
                    "§fサービス: §a応答あり §7(${elapsedMs}ms)",
                    "§fデータベース: ${okText(health.database)} §f銀行: ${bankText(health)}" +
                            if (health.bank) "" else " §7(お金が動く注文は断られます)",
                    bankHint(health),
                )
            }

            is ApiResult.Rejected -> listOf("§fサービス: §cエラーが返りました §7(${result.message})")
            is ApiResult.NotSent -> listOf("§fサービス: §c確かめられません §7(${result.message})")
            is ApiResult.Unknown -> listOf("§fサービス: §c応答がありません §7(${result.message})")
        }
    }

    /** 未解決の入金の失敗(取引は成立したのに、代金が銀行に届かなかったもの)の件数。全プレイヤーの分 */
    private fun bankFailureLine(): String {

        val result = Man10ItemBank.client.get("/api/Executions/bank-failures", BankFailureListResponse::class.java)

        if (result !is ApiResult.Success) {
            return "§f入金の失敗: §7確かめられません"
        }

        val count = result.value.failures.orEmpty().size

        return if (count == 0) "§f入金の失敗: §a0件"
        else "§f入金の失敗: §c${count}件 §7(/mce op bankfailures で確認)"
    }

    private fun okText(ok: Boolean): String = if (ok) "§a接続" else "§c接続できません"

    /** 銀行の状態。サービスが bankStatus を返さない版(0.1.2 まで)なら、bank だけで表す */
    private fun bankText(health: HealthResponse): String = when (health.bankStatus) {
        null, "Ok", "Unavailable" -> okText(health.bank)
        "Unauthorized" -> "§c認証できません"
        "Forbidden" -> "§c権限が足りません"
        else -> "§c想定外の応答"
    }

    /** 銀行に届くのに使えない時に、運営が確かめること */
    private fun bankHint(health: HealthResponse): String? = when (health.bankStatus) {
        null, "Ok", "Unavailable" -> null
        "Unauthorized" -> "§7銀行が、サービスの API キーを受け付けていません。サービスの Bank__ApiKey と、銀行に登録したキーを確かめてください"
        "Forbidden" -> "§7サービスの API キーに、銀行の admin スコープがありません"
        else -> "§7銀行が想定していない応答を返しました(${health.bankStatus})。サービスのログを確かめてください"
    }
}
