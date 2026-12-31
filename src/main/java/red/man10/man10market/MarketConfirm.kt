package red.man10.man10market

import net.kyori.adventure.text.Component.text
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.entity.Player
import red.man10.man10itembank.service.ApiResult
import red.man10.man10market.Util.format
import red.man10.man10market.Util.msg
import red.man10.man10market.Util.prefix
import java.util.UUID

/**
 * 成行注文のコマンドの確認。
 *
 * 個数の打ち間違いや、薄い板で、想定より多く買ってしまうことを防ぐため、今の板での個数と金額を見せて、
 * 確定のボタンを押してもらってから注文する。確定した注文は、見せた「最大」(売りは「最低」)の金額の範囲で
 * 全て約定するか、何も約定しないかのどちらかになる。板が動いて約定しなかった時は、新しい金額で確認し直す。
 *
 * メニューからの注文は、ボタンに金額が出ていて、シフトを求めているので、確認は出さない。
 */
object MarketConfirm {

    /** 銀行が1回で受け付ける上限(1兆円) */
    private const val MAX_TOTAL_PRICE = 1_000_000_000_000.0

    /** 約定の内訳に並べる値段の数 */
    private const val MAX_SHOWN_FILLS = 10

    /** 買いと売りで変わる言葉 */
    private enum class Side(
        val apiName: String,
        val color: String,
        val verb: String,
        val action: String,
        val totalLabel: String,
        val limitLabel: String,
        val book: String,
        val best: String,
        val worse: String,
        val worseMove: String,
    ) {
        BUY(Market.BUY, "§a", "買い", "購入", "必要金額", "最大", "売注文", "最安値", "高", "値上がり"),
        SELL(Market.SELL, "§c", "売り", "売却", "受取金額", "最低", "買注文", "最高値", "安", "値下がり"),
    }

    /** 注文したい内容 */
    private class Order(val item: String, val itemId: Int, val side: Side, val lot: Int)

    /** 金額を見せて、確定を待っている注文 */
    private class Pending(val order: Order, val quote: MarketQuote, val body: MarketOrderBody)

    private lateinit var settings: MarketOrderSettings
    private lateinit var confirmations: ConfirmationBook<Pending>

    //onEnableでよぶ
    fun setup(config: ConfigurationSection) {
        settings = MarketOrderSettings.from(config)
        confirmations = ConfirmationBook(settings.confirmSeconds * 1_000L) { System.nanoTime() / 1_000_000 }
    }

    ////////////////////////////////////////////////////////////
    //      コマンドとボタン
    ////////////////////////////////////////////////////////////

    fun requestBuy(p: Player, item: String, lot: Int) = request(p, item, lot, Side.BUY)

    fun requestSell(p: Player, item: String, lot: Int) = request(p, item, lot, Side.SELL)

    private fun request(p: Player, item: String, lot: Int, side: Side) {
        val itemId = Market.checkMarketOrder(p, item, lot) ?: return
        ask(p, Order(item, itemId, side, lot))
    }

    /** 確定のボタンが押された */
    fun confirm(p: Player, id: UUID) {
        when (val result = confirmations.confirm(p.uniqueId, id)) {
            is ConfirmationBook.Result.Confirmed -> send(p, result.value)
            is ConfirmationBook.Result.AlreadyConfirmed ->
                msg(p, "§7この注文は確定済みです(二重には${result.value.order.side.verb}ません)")
            ConfirmationBook.Result.Invalid -> showInvalid(p)
        }
    }

    /** やめるボタンが押された */
    fun cancel(p: Player, id: UUID) {
        if (confirmations.cancel(p.uniqueId, id)) {
            msg(p, "§7注文をやめました")
        } else {
            showInvalid(p)
        }
    }

    private fun showInvalid(p: Player) {
        msg(p, "§7この確認は無効です。もう一度入力してください")
    }

    ////////////////////////////////////////////////////////////
    //      見積もりと注文
    ////////////////////////////////////////////////////////////

    /**
     * 今の板での個数と金額を見せて、確かめてもらう。
     *
     * @param stopped 確定したが、板が動いていて約定しなかった注文。最初の確認では null
     */
    private fun ask(p: Player, order: Order, stopped: Pending? = null) {

        Market.getOrderBook(order.item) { book ->

            val levels = if (order.side == Side.BUY) book?.sell else book?.buy
            val quote = MarketQuote.of(order.lot, levels.orEmpty())

            if (stopped != null) showStopped(p, stopped, quote)

            when {
                book == null -> msg(p, "§c§l存在しない銘柄か、取引所に接続できません")

                quote == null -> msg(p, "§c§l現在、この銘柄の${order.side.book}はありません")

                quote.totalPrice > MAX_TOTAL_PRICE ->
                    msg(p, "§c§l1回に取引できる金額(1兆円)を超えるため、注文できません")

                //出来高は、個数が多い時にだけ使う
                quote.amount < settings.warnAmount -> show(p, order, quote, null)

                else -> Market.getDailyVolume(order.itemId) { show(p, order, quote, it) }
            }
        }
    }

    private fun send(p: Player, pending: Pending) {

        val side = pending.order.side

        Market.postMarketOrder(pending.order.item, pending.body) { result ->

            //何も約定しなかった
            if (result !is ApiResult.Success) confirmations.discard(p.uniqueId, pending.body.requestId)

            when {
                result is ApiResult.Success -> {
                    Market.showMarketResult(p, result.value)
                    showPriceMove(p, pending, result.value)
                }

                result is ApiResult.Rejected && result.code == "OrderBookChanged" ->
                    ask(p, pending.order, stopped = pending)

                result is ApiResult.Rejected && result.code == "InsufficientFunds" ->
                    msg(p, "§c§l銀行の残高が足りないため、${side.action}しませんでした")

                result is ApiResult.Rejected && result.code == "InsufficientStock" && side == Side.SELL ->
                    msg(p, "§c§lアイテムバンクの在庫が足りないため、${side.action}しませんでした")

                else -> msg(p, Market.errorText(result))
            }
        }
    }

    ////////////////////////////////////////////////////////////
    //      表示
    ////////////////////////////////////////////////////////////

    /** 確認を出す。チャットの幅は限られているので、1行を短くすること */
    private fun show(p: Player, order: Order, quote: MarketQuote, dailyVolume: Double?) {

        val side = order.side
        val warning = MarketOrderWarning.of(quote, dailyVolume, settings)

        //注文する個数は、見せた個数(板にある分)にする
        val body = Market.marketOrder(p, order.itemId, side.apiName, quote.amount).let {
            if (side == Side.BUY) it.copy(maxTotalPrice = quote.maxTotalPrice(settings.tolerancePercent))
            else it.copy(minTotalPrice = quote.minTotalPrice(settings.tolerancePercent))
        }
        val limit = (body.maxTotalPrice ?: body.minTotalPrice!!).toDouble()

        //ボタンの ID には、注文の requestId をそのまま使う。1つのボタンが、1つの注文にあたる
        confirmations.open(p.uniqueId, body.requestId, Pending(order, quote, body))

        val short = if (quote.amount < quote.requested) " §7(${format(quote.requested.toDouble())}個のうち)" else ""

        msg(p, "${side.color}§l=====[ 成行${side.verb}の確認 ]=====")
        msg(p, "§f${order.item} ${emphasize("${format(quote.amount.toDouble())}個", warning.amount)}$short")
        msg(p, "§f${side.totalLabel}: ${emphasize("${format(quote.totalPrice)}円", warning.totalPrice)} §7(${side.limitLabel} ${format(limit)}円)")
        p.sendMessage(text("$prefix§f1個あたり: ${unitPriceText(quote)}").hoverEvent(HoverEvent.showText(text(fillsText(quote)))))

        if (warning.amount) {
            msg(p, "§c注文数を確認してください(通常出来高${format(dailyVolume ?: 0.0)}個/日)")
        }

        if (warning.priceGap) {
            msg(p, "§c${side.best}より平均${format(quote.priceGapPercent)}%${side.worse}い値段で${side.verb}ます")
        }

        if (short.isNotEmpty()) {
            msg(p, "§c${side.book}の数は${format(quote.amount.toDouble())}個です")
        }

        p.sendMessage(
            text(prefix)
                .append(
                    text("${if (warning.any) "§c" else "§b"}§l§n[${side.action}を確定する]")
                        .clickEvent(ClickEvent.runCommand("/mce marketconfirm ${body.requestId}"))
                )
                .append(text("  "))
                .append(text("§7§n[やめる]").clickEvent(ClickEvent.runCommand("/mce marketcancel ${body.requestId}")))
                .append(text(" §7${settings.confirmSeconds}秒以内"))
        )
    }

    /** 数字を目立たせる。普段は黄色、確かめてほしい時は赤 */
    private fun emphasize(value: String, warn: Boolean): String =
        if (warn) "§c§l§n$value§r" else "§e§l$value§r"

    private fun unitPriceText(quote: MarketQuote): String =
        if (quote.fills.size == 1) "${format(quote.bestPrice)}円"
        else "${format(quote.bestPrice)}〜${format(quote.worstPrice)}円 §7(平均 ${format(quote.averagePrice)}円)"

    /** 約定の内訳。「1個あたり」の行にマウスを乗せると出る */
    private fun fillsText(quote: MarketQuote): String {

        val lines = quote.fills.take(MAX_SHOWN_FILLS).map { "§f${format(it.price)}円 × ${format(it.amount.toDouble())}個" }
        val rest = quote.fills.size - lines.size

        return (listOf("§7約定の内訳") + lines + (if (rest > 0) listOf("§7ほか${rest}件") else emptyList())).joinToString("\n")
    }

    /** 確定したが、板が動いていて約定しなかったことを伝える。この後に、新しい金額での確認を出す */
    private fun showStopped(p: Player, stopped: Pending, quote: MarketQuote?) {

        val side = stopped.order.side

        if ((quote?.amount ?: 0) < stopped.quote.amount) {
            msg(p, "§c${side.book}が減ったため${side.action}を止めました")
        } else {
            msg(p, "§c大幅な${side.worseMove}があったため${side.action}を止めました")
        }
    }

    /** 見せた金額より不利な金額で約定した時に、その差を伝える */
    private fun showPriceMove(p: Player, pending: Pending, result: MarketOrderResponse) {

        val side = pending.order.side
        val difference = result.totalPrice - pending.quote.totalPrice
        val worse = if (side == Side.BUY) difference else -difference

        if (worse > 0) {
            msg(p, "§7確認した時より${format(worse)}円${side.worse}くなりました")
        }
    }
}
