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
 *
 * サービスが、元の入金と同じ照会番号で、定期的に自動で払い直す(失敗から 6 日以内。Man10MarketService 0.1.2 以降)。
 * 運営は /mce op repay で、すぐに払い直すこともできる。同じ照会番号で送るので、二重払いにはならない。
 * 運営がサービスの外(/bankop give など)で入金した場合だけ、/mce op resolve で対応済みにする。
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

            if (failures.all { it.autoRepay }) {
                msg(p, "§c§l銀行に入金できていない取引があります。§c自動で払い直しています")
                msg(p, "§c数時間たっても届かない場合は、運営に連絡してください")
            } else {
                msg(p, "§c§l銀行に入金できていない取引があります。運営に連絡してください")
            }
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
                val state = if (it.autoRepay) "§a(自動で払い直し中)" else "§c(要確認)"
                requester.sendMessage("§e${it.player ?: it.uuid} ${describe(it)} 照会番号:${it.bankRequestId ?: "なし"} $state")
            }
            requester.sendMessage("§l自動で払い直し中のものは、数分ごとに同じ照会番号で払い直しています")
            requester.sendMessage("§l・すぐに払い直す: /mce op repay <取引番号> または /mce op repay all")
            if (failures.any { !it.autoRepay }) {
                requester.sendMessage("§l・要確認のものは、失敗から6日以上たっています。銀行の入出金ログで届いていないことを")
                requester.sendMessage("§l  確かめてから、/mce op repay <取引番号> confirm で払い直してください")
            }
            requester.sendMessage("§l・サービスの外(/bankop give など)で入金した時だけ: /mce op resolve <取引番号>")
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

            requester.sendMessage("§l取引番号${executionId}を対応済みにしました(サービスは入金していません)")
        }
    }

    /**
     * 入金失敗を払い直す(運営用)。元の入金と同じ照会番号で送るので、二重払いにはならない。
     *
     * @param force 失敗から 6 日以上たっていても払い直すか。銀行が照会番号を覚えていないので、
     * 運営が銀行の入出金ログで、元の入金が届いていないことを確かめてから指定する
     */
    fun repay(requester: CommandSender, executionId: Int, force: Boolean) {

        sender.post(
            "入金失敗の払い直し executionId=$executionId force=$force",
            "/api/Executions/$executionId/repay${if (force) "?force=true" else ""}",
            emptyMap<String, String>(), BankFailureRepaidResponse::class.java
        ) { result ->

            if (result is ApiResult.Rejected && result.code == "RepayExpired") {
                requester.sendMessage("§c§l取引番号${executionId}は、入金に失敗してから6日以上たっています")
                requester.sendMessage("§c銀行が照会番号を覚えていないので、元の入金が届いていた場合に二重払いになります")
                requester.sendMessage("§c銀行の入出金ログで届いていないことを確かめてから、/mce op repay $executionId confirm で払い直してください")
                return@post
            }

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + Market.errorText(result))
                return@post
            }

            val repaid = result.value
            requester.sendMessage(
                "§l${repaid.player ?: repaid.uuid}に${format(repaid.amount)}円を払い直しました" +
                        "(取引番号:${repaid.executionIds.orEmpty().joinToString(",")})"
            )
        }
    }

    /** 失敗から 6 日以内の入金失敗を、全て払い直す(運営用)。サービスも数分ごとに同じことを行う */
    fun repayAll(requester: CommandSender) {

        sender.post(
            "入金失敗の一括払い直し", "/api/Executions/bank-failures/repay",
            emptyMap<String, String>(), BankFailureRepayAllResponse::class.java
        ) { result ->

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + Market.errorText(result))
                return@post
            }

            val summary = result.value
            requester.sendMessage("§l払い直しました: ${summary.repaid}件(${format(summary.repaidAmount)}円)")

            if (summary.failed > 0) {
                requester.sendMessage("§c払い直せなかった: ${summary.failed}件(銀行に断られたか、接続できません。/mce op status で確認)")
            }

            if (summary.expired > 0) {
                requester.sendMessage("§c失敗から6日以上たっていて対象外: ${summary.expired}件(/mce op bankfailures で確認)")
            }
        }
    }

    private fun describe(failure: BankFailureDetailResponse): String =
        "取引番号:${failure.executionId} ${failure.exeType ?: ""} ${failure.itemKey ?: ""} ${failure.amount}個 " +
                "未入金:${format(failure.totalPrice)}円 ${failure.datetime?.replace('T', ' ') ?: ""}"
}
