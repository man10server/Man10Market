package red.man10.man10market

import java.util.UUID

/*
 * Man10MarketService の API でやり取りする本文の形。
 * 項目名は API の JSON と同じにしてある(Man10MarketService の docs/API.md を参照)。
 * 値が null の項目は、送る時に省かれる。
 */

////////////////////////////////
//      要求
////////////////////////////////

/**
 * 成行注文。side は Buy か Sell。
 *
 * maxTotalPrice(買い)か minTotalPrice(売り)を付けると、数量が全て、その範囲の合計額で約定する時だけ約定する。
 * そうでなければ、何も変更されずに OrderBookChanged が返る。Man10MarketService 0.1.7 以降。
 * それより前のサービスでは無視され、付けていない場合と同じになる
 */
data class MarketOrderBody(
    val requestId: UUID,
    val uuid: UUID,
    val playerName: String,
    val itemId: Int,
    val side: String,
    val amount: Int,
    val maxTotalPrice: Long? = null,
    val minTotalPrice: Long? = null,
)

/** 指値注文。price は 1 以上の整数 */
data class LimitOrderBody(
    val requestId: UUID,
    val uuid: UUID,
    val playerName: String,
    val itemId: Int,
    val side: String,
    val amount: Int,
    val price: Long,
)

/**
 * 指値注文の取り消し。
 *
 * @param uuid 取り消しを求めたプレイヤー。本人の注文しか取り消せない。
 *             運営による取り消しでは playerName と共に null にし、誰の注文でも取り消せる
 */
data class CancelOrderBody(
    val requestId: UUID,
    val uuid: UUID?,
    val playerName: String?,
)

////////////////////////////////
//      応答
////////////////////////////////

/**
 * 取引は成立したのに、代金や返金を銀行に入金できなかったもの。
 * 自動では再入金されないので、運営が確認して対応する。
 */
data class BankFailureResponse(
    val executionId: Int,
    val uuid: String,
    val amount: Double,
    val bankRequestId: String?,
)

data class FillResponse(val price: Double, val amount: Int)

/**
 * 成行注文の結果。
 *
 * @param stopReason 注文した数量に達する前に止まった理由。
 *                   Filled(全て約定) / NoMatchingOrders(板が尽きた) /
 *                   InsufficientFunds(残高不足) / InsufficientStock(在庫不足)
 */
data class MarketOrderResponse(
    val itemId: Int,
    val itemKey: String,
    val side: String,
    val requestedAmount: Int,
    val filledAmount: Int,
    val totalPrice: Double,
    val fills: List<FillResponse>?,
    val stopReason: String?,
    val bankFailures: List<BankFailureResponse>?,
)

data class LimitOrderResponse(
    val orderId: Int,
    val itemId: Int,
    val itemKey: String,
    val side: String,
    val price: Double,
    val amount: Int,
    val totalPrice: Double,
)

/** 取り消しの結果。買いは refundAmount を銀行へ返金し、売りは amount 個を倉庫へ戻している */
data class CancelOrderResponse(
    val orderId: Int,
    val itemKey: String,
    val side: String,
    val amount: Int,
    val refundAmount: Double,
    val bankFailures: List<BankFailureResponse>?,
)

data class PlayerOrdersResponse(val uuid: String, val orders: List<OrderResponse>?)

/** 出している指値注文。lot は、まだ約定していない残りの数量 */
data class OrderResponse(
    val orderId: Int,
    val itemKey: String,
    val side: String,
    val price: Double,
    val lot: Int,
    val entryDate: String?,
)

/** 指値を出している全てのプレイヤーの、件数と額(運営用)。指値買いの額の多い順。Man10MarketService 0.1.6 以降 */
data class PlayerOrderTotalsListResponse(val players: List<PlayerOrderTotalsResponse>?)

/**
 * 1人のプレイヤーが出している指値の、件数と額(単価 × 残りの個数の合計)。
 * buyAmount は、注文を出した時に銀行から引き落として、サービスが預かっているお金。
 * sellAmount は、預かっているアイテムを注文の値段で数えた額で、お金ではない。
 * player は、その人の最も新しい指値に記録された名前
 */
data class PlayerOrderTotalsResponse(
    val uuid: String,
    val player: String?,
    val buyOrders: Long,
    val buyAmount: Double,
    val sellOrders: Long,
    val sellAmount: Double,
)

/** サーバー全体に出ている指値の合計と、銘柄ごとの内訳(指値買いの額の多い順)。Man10MarketService 0.1.6 以降 */
data class OrderSummaryResponse(
    val buy: OrderSideSummaryResponse,
    val sell: OrderSideSummaryResponse,
    val items: List<ItemOrderSummaryResponse>?,
)

/** 片側(買いか売り)に出ている指値全体。lots は残りの個数の合計 */
data class OrderSideSummaryResponse(val orders: Long, val players: Long, val lots: Long, val amount: Double)

data class ItemOrderSummaryResponse(
    val itemKey: String,
    val buyOrders: Long,
    val buyLots: Long,
    val buyAmount: Double,
    val sellOrders: Long,
    val sellLots: Long,
    val sellAmount: Double,
)

/** 板。同じ価格の指値をまとめてある。sell は安い順、buy は高い順 */
data class OrderBookResponse(
    val itemId: Int,
    val itemKey: String,
    val bid: Double,
    val ask: Double,
    val sell: List<OrderBookLevelResponse>?,
    val buy: List<OrderBookLevelResponse>?,
)

data class OrderBookLevelResponse(val price: Double, val lot: Long, val orders: Long)

/** 時間足・日足。値動きの無かった期間の足は含まれない */
data class CandleListResponse(val candles: List<CandleResponse>?)

/** 足1本。time は足の始まりの時刻(2026-11-29T00:00:00)、volume は約定した個数 */
data class CandleResponse(val time: String, val volume: Long)

/** 所有アイテムの評価額。倉庫の在庫と、売りの指値に出している分を、現在の買値で評価した合計 */
data class EstateResponse(val uuid: String, val estate: Double)

data class MarketStateResponse(val marketOpen: Boolean)

/**
 * サービスの稼働確認(GET /api/Health)。サービスが動いていれば常に 200 で返る。
 * データベースが使えない場合は database が、銀行で入金・出金ができない場合は bank が false になる。
 * bankStatus は銀行の状態(Ok、Unavailable、Unauthorized、Forbidden、Unexpected)。
 * Man10MarketService 0.1.2 までは返らないので、null になる。
 */
data class HealthResponse(
    val service: String?,
    val uptimeSeconds: Long,
    val database: Boolean,
    val bank: Boolean,
    val bankStatus: String?,
)

data class BankFailureListResponse(val failures: List<BankFailureDetailResponse>?)

/**
 * 未解決の入金失敗。totalPrice が、入金されていない金額。
 * autoRepay が true なら、サービスが自動で払い直す(失敗から 6 日以内。Man10MarketService 0.1.2 以降)。
 */
data class BankFailureDetailResponse(
    val executionId: Int,
    val uuid: String,
    val player: String?,
    val itemKey: String?,
    val amount: Int,
    val totalPrice: Double,
    val exeType: String?,
    val bankRequestId: String?,
    val datetime: String?,
    val autoRepay: Boolean,
)

data class BankFailureResolvedResponse(val executionId: Int, val bankStatus: String?)

/** 入金失敗を払い直した結果。同じ照会番号の行(1 回の入金にまとまっていた行)を、まとめて払い直す */
data class BankFailureRepaidResponse(
    val bankRequestId: String?,
    val uuid: String,
    val player: String?,
    val amount: Double,
    val executionIds: List<Int>?,
    val bankStatus: String?,
)

/**
 * 入金失敗をまとめて払い直した結果。
 *
 * @param repaid 払い直した入金の数
 * @param failed 銀行に断られた、または接続できずに払い直せなかった数(未解決のまま残る)
 * @param expired 失敗してから日数がたっているため、払い直さなかった数
 */
data class BankFailureRepayAllResponse(val repaid: Int, val repaidAmount: Double, val failed: Int, val expired: Int)
