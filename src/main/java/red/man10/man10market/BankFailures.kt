package red.man10.man10market

import org.bukkit.command.CommandSender
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import red.man10.man10itembank.Man10ItemBank
import red.man10.man10itembank.service.ApiResult
import red.man10.man10market.Util.format
import red.man10.man10market.Util.msg
import red.man10.man10market.Util.prefix

/**
 * 入金の失敗(取引は成立したのに、代金や返金が銀行に届かなかったもの)の表示と対応。
 *
 * 取引した本人には、その場で結果と一緒に表示される。
 * 指値を出していた側は、約定した時にオンラインとは限らないので、ログインした時に表示する。
 * サービスは自動では再入金しない。運営が銀行側で入金してから「対応済み」にするまで、ログインのたびに表示される。
 */
object BankFailures : Listener {

    private val client get() = Man10ItemBank.client
    private val sender get() = Man10ItemBank.sender

    @EventHandler
    fun onJoin(e: PlayerJoinEvent) {

        val p = e.player

        sender.execute {

            val result = client.get("/api/Executions/bank-failures/player/${p.uniqueId}", BankFailureListResponse::class.java)

            //取得できなかった場合は何も出さない。次のログインでもう一度確かめる
            val failures = (result as? ApiResult.Success)?.value?.failures.orEmpty()

            if (failures.isEmpty()) return@execute

            msg(p, "§c§l銀行に入金できていない取引があります。運営に連絡してください")
            failures.forEach { msg(p, "§c${describe(it)}") }
        }
    }

    /** 全プレイヤーの、未解決の入金失敗を表示する(運営用) */
    fun showAll(requester: CommandSender) {

        sender.execute {

            val result = client.get("/api/Executions/bank-failures", BankFailureListResponse::class.java)

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + Market.errorText(result))
                return@execute
            }

            val failures = result.value.failures.orEmpty()

            if (failures.isEmpty()) {
                requester.sendMessage("§l未解決の入金失敗はありません")
                return@execute
            }

            requester.sendMessage("§l未解決の入金失敗: ${failures.size}件")
            failures.forEach {
                requester.sendMessage("§e${it.player ?: it.uuid} ${describe(it)} 照会番号:${it.bankRequestId ?: "なし"}")
            }
            requester.sendMessage("§l銀行側で入金した後、/mce op resolve <取引番号> で対応済みにしてください")
        }
    }

    /**
     * 入金失敗を対応済みにする(運営用)。
     * サービスは入金しないので、先に銀行側で入金しておくこと。
     */
    fun resolve(requester: CommandSender, executionId: Int) {

        //本文は要らない操作だが、形式を揃えるため空のオブジェクトを送る。何度実行しても結果は同じ
        sender.post(
            "入金失敗の対応済み executionId=$executionId", "/api/Executions/$executionId/resolve",
            emptyMap<String, String>(), BankFailureResolvedResponse::class.java
        ) { result ->

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + Market.errorText(result))
                return@post
            }

            requester.sendMessage("§l取引番号${executionId}を対応済みにしました")
        }
    }

    private fun describe(failure: BankFailureDetailResponse): String =
        "取引番号:${failure.executionId} ${failure.exeType ?: ""} ${failure.itemKey ?: ""} ${failure.amount}個 " +
                "未入金:${format(failure.totalPrice)}円 ${failure.datetime?.replace('T', ' ') ?: ""}"
}
