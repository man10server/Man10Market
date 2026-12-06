package red.man10.man10market

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import org.bukkit.command.CommandSender
import red.man10.man10itembank.Man10ItemBank
import red.man10.man10itembank.service.ApiResult
import red.man10.man10market.Util.format
import red.man10.man10market.Util.prefix

/**
 * 板に出ている指値の集計(運営用)。板にどれだけのお金が預けられているかを確かめるためのもの。
 *
 * 指値買いの額は、注文を出した時に銀行から引き落として、サービスが預かっているお金である。
 * 指値売りの額は、預かっているアイテムを注文の値段で数えたもので、お金ではない
 * (相場から離れた高い値段の売りがあると、額だけが大きくなる)。そのため、プレイヤーは指値買いの額の多い順に並べる。
 */
object OrderAudit {

    private const val PAGE_SIZE = 10
    private const val TOP_ITEMS = 10

    private val client get() = Man10ItemBank.client
    private val sender get() = Man10ItemBank.sender

    /** 指値を出しているプレイヤーを、指値買いの額の多い順に 1 ページ分表示する。行を押すと、その人の指値の一覧を出す */
    fun showRanking(requester: CommandSender, page: Int) {

        sender.execute {

            val result = client.get("/api/Orders/players", PlayerOrderTotalsListResponse::class.java)

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + Market.errorText(result))
                return@execute
            }

            val players = result.value.players.orEmpty()

            if (players.isEmpty()) {
                requester.sendMessage("§l指値を出しているプレイヤーはいません")
                return@execute
            }

            val pages = (players.size + PAGE_SIZE - 1) / PAGE_SIZE
            val current = page.coerceIn(1, pages)

            requester.sendMessage("§l=====[ 現物の指値 $current/${pages}ページ(${players.size}人) ]=====")
            players.withIndex().drop((current - 1) * PAGE_SIZE).take(PAGE_SIZE).forEach { (index, player) ->
                requester.sendMessage(rankingLine(index + 1, player))
            }

            if (pages > 1) requester.sendMessage(pageLinks(current, pages))
        }
    }

    /** サーバー全体に出ている指値の合計と、指値買いの額の多い銘柄を表示する */
    fun showTotal(requester: CommandSender) {

        sender.execute {

            val result = client.get("/api/Orders/summary", OrderSummaryResponse::class.java)

            if (result !is ApiResult.Success) {
                requester.sendMessage(prefix + Market.errorText(result))
                return@execute
            }

            val summary = result.value

            requester.sendMessage("§l=====[ 現物の指値(全体) ]=====")
            requester.sendMessage(sideLine("§a§l指値買い", summary.buy, "預かっているお金"))
            requester.sendMessage(sideLine("§c§l指値売り", summary.sell, "注文の値段での額"))

            val items = summary.items.orEmpty()

            if (items.isEmpty()) return@execute

            requester.sendMessage("§l--- 指値買いの額が多い銘柄(上位${TOP_ITEMS}) ---")
            items.take(TOP_ITEMS).forEach { requester.sendMessage(itemLine(it)) }
        }
    }

    private fun rankingLine(rank: Int, player: PlayerOrderTotalsResponse): Component = text(
        "§e$rank. §f${player.player ?: player.uuid} " +
                "§a買 §l${format(player.buyAmount)}円§a(${player.buyOrders}件) " +
                "§c売 ${format(player.sellAmount)}円(${player.sellOrders}件)"
    )
        .hoverEvent(HoverEvent.showText(text("§fUUID: ${player.uuid}\n§e押すと、この人の指値の一覧を出します")))
        .clickEvent(ClickEvent.runCommand("/mce op showorder ${player.uuid} readonly"))

    private fun pageLinks(current: Int, pages: Int): Component {

        var links = text("")

        if (current > 1) {
            links = links.append(text("§b§l[<< 前へ]").clickEvent(ClickEvent.runCommand("/mce op orderrank ${current - 1}")))
        }

        if (current < pages) {
            links = links.append(text("  §b§l[次へ >>]").clickEvent(ClickEvent.runCommand("/mce op orderrank ${current + 1}")))
        }

        return links
    }

    private fun sideLine(label: String, side: OrderSideSummaryResponse, amountLabel: String): Component = text(
        "$label: §f${String.format("%,d", side.orders)}件 / ${String.format("%,d", side.players)}人 / " +
                "$amountLabel §l${format(side.amount)}円"
    )
        .hoverEvent(HoverEvent.showText(text("§f個数: ${String.format("%,d", side.lots)}個")))

    private fun itemLine(item: ItemOrderSummaryResponse): Component = text(
        "§e${item.itemKey} §a買 ${format(item.buyAmount)}円(${item.buyOrders}件) §c売 ${format(item.sellAmount)}円(${item.sellOrders}件)"
    )
        .hoverEvent(HoverEvent.showText(text("§a買 ${String.format("%,d", item.buyLots)}個 §c売 ${String.format("%,d", item.sellLots)}個")))
}
